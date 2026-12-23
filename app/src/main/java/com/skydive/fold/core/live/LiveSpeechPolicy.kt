package com.skydive.fold.core.live

import java.util.Locale

/**
 * Controls Silent Action Mode for Skydive Live:
 * - Pure UI / hardware action commands ("geser ke bawah", "buka Instagram", "naikkan volume",
 *   "kembali", "ketuk tombol") execute cleanly WITHOUT redundant verbal confirmations.
 * - Verbal speech is ALWAYS preserved when the user asks a question, requests status/info,
 *   converses, or when an action fails / needs confirmation / clarification.
 */
object LiveSpeechPolicy {

    private val queryDeviceControls = setOf(
        "get_time",
        "get_battery",
        "get_volume",
        "get_storage",
        "get_network",
        "clipboard_read",
        "show_alarms",
        "show_timers"
    )

    private val pureActionTools = setOf(
        "tap_element",
        "tap_xy",
        "long_press_element",
        "long_press_xy",
        "double_tap",
        "drag_xy",
        "pinch_zoom",
        "run_action_batch",
        "type_text",
        "swipe_screen",
        "scroll_and_find",
        "open_app",
        "deep_action",
        "guide_highlight",
        "system_key",
        "save_working_note",
        "recall_skill",
        "wait_moment"
    )

    private val verbalExpectationPatterns = listOf(
        Regex("\\?"),
        Regex("\\b(apa|apakah|berapa|siapa|kapan|dimana|di\\s+mana|kenapa|mengapa|bagaimana|gimana|mana)\\b"),
        Regex("\\b(jelaskan|jelasin|ceritakan|ceritain|bacakan|bacain|baca|sebutkan|sebutin|kasih\\s+tahu|kasih\\s+tau|beri\\s+tahu|jawab)\\b"),
        Regex("\\b(cek|periksa|status|hitung|bandingkan|rangkum|ringkas|terjemahkan|artinya|maksudnya|info|lihat|liat|liatin|harga|rekomendasi|saran|menurut\\s+kamu)\\b"),
        Regex("\\b(ada\\s+(?:\\S+\\s+){0,3}(?:gak|nggak|tidak|ga)|sudah\\s+belum|bisa\\s+(?:gak|nggak|ga))\\b"),
        Regex("\\b(halo|hallo|hello|hai|hi|makasih|terima\\s+kasih|thanks|kabar|siapa\\s+kamu)\\b")
    )

    private val errorOrQuestionSignals = listOf(
        "SENSITIVE_CONFIRMATION_REQUIRED",
        "TARGET_MOVED_OFFSCREEN",
        "CONTINUE_CLOUD:",
        "tidak ditemukan",
        "tidak dikenal",
        "tidak tersedia",
        "gagal",
        "error",
        "izin",
        "belum aktif"
    )

    private val importantModelSpeechPatterns = listOf(
        Regex("\\?"),
        Regex("\\b(maaf|gagal|tidak\\s+bisa|tidak\\s+ketemu|tidak\\s+ditemukan|konfirmasi|yakin|mau\\s+pilih|pilih\\s+yang\\s+mana|pilihan\\s+mana|mana\\s+yang|butuh)\\b"),
        Regex("\\b(izin\\s+(akses|mikrofon|kamera|penyimpanan|lokasi|aksesibilitas)|memerlukan\\s+izin|butuh\\s+izin)\\b"),
        Regex("\\b(login|masuk\\s+akun|otp|captcha|verifikasi|stok\\s+habis|habis|kosong|offline|koneksi|tidak\\s+tersedia|terkunci)\\b")
    )

    private val passiveUserInstructionChatterRegex = Regex(
        "\\b(?:selanjutnya\\s+)?silakan\\s+(?:pilih|ketuk|klik|tekan|geser|lanjutkan)\\b"
    )

    data class StopListeningMatch(
        val snoozeMinutes: Int? = null,
        val matchedPhrase: String = "",
        val isAmbiguousSingleWord: Boolean = false
    )

    private val stopExclusionActionRegex = Regex(
        "\\b(cari|search|putar|play|mainkan|ketik|tulis|kirim|balas|lagu|musik|video|film|youtube|spotify|tokopedia|shopee|pesan)\\b"
    )

    private val stopListeningCommandPatterns = listOf(
        Regex("\\b(berhenti|stop|setop|udahan|cukup|matikan|tutup|nonaktifkan|jeda|pause)\\s+(?:dulu\\s+)?(mendengarkan|mendengar|dengar|dengerin|denger|merespons|merespon|mic|mikrofon|live|sesi|suara\\s+kamu)\\b"),
        Regex("\\b(jangan|stop|gak\\s+usah|nggak\\s+usah|tidak\\s+perlu|tak\\s+perlu)\\s+(dengar\\w*|denger\\w*|mendengar\\w*|merespon\\w*|bicara|ngomong)\\b"),
        Regex("\\b(sky|skydive|orb)\\s+(diam|diem|berhenti|stop|tidur|istirahat|matikan|tutup|selesai|cukup)\\b"),
        Regex("\\b(diam|diem|tidur|istirahat)\\s+(dulu|ya|sebentar|selama|sky|orb)\\b"),
        Regex("^(diam|diem|stop|berhenti|tutup\\s+sesi|matikan\\s+live|cukup|sudah\\s+cukup|selesai|dadah|bye|bye\\s+sky|stop\\s+listening|go\\s+to\\s+sleep|mute\\s+yourself)[.!?,\\s]*$"),
        Regex("\\b(stop\\s+listening|pause\\s+listening|mute\\s+mic|turn\\s+off\\s+listening|go\\s+to\\s+sleep)\\b")
    )

    private val indonesianSpokenNumberWords = mapOf(
        "satu" to 1, "se" to 1, "dua" to 2, "tiga" to 3, "empat" to 4, "lima" to 5,
        "enam" to 6, "tujuh" to 7, "delapan" to 8, "sembilan" to 9, "sepuluh" to 10,
        "lima belas" to 15, "dua puluh" to 20, "tiga puluh" to 30, "setengah" to 30
    )

    /**
     * Deterministically detects when the user tells Sky to stop listening / go quiet / sleep
     * (optionally with a snooze duration like "berhenti mendengarkan 5 menit" or "diam dulu 10 menit").
     * Guarantees instant <100ms mute/stop even if the LLM only responds verbally without calling a tool!
     */
    private val ambiguousSingleStopWords = setOf("diam", "diem", "stop", "berhenti", "cukup", "selesai")

    fun parseStopListeningCommand(userUtterance: String): StopListeningMatch? {
        if(MessageCommand.parse(userUtterance)!=null)return null
        val clean = normalizeSpeech(userUtterance)
        if (clean.length < 3) return null
        if (stopExclusionActionRegex.containsMatchIn(clean)) return null
        val matched = stopListeningCommandPatterns.firstOrNull { it.containsMatchIn(clean) } ?: return null
        return StopListeningMatch(
            snoozeMinutes = extractSnoozeMinutes(clean),
            matchedPhrase = matched.find(clean)?.value.orEmpty(),
            isAmbiguousSingleWord = clean in ambiguousSingleStopWords
        )
    }

    private fun extractSnoozeMinutes(normalized: String): Int? {
        // Check explicit digit durations: "5 menit", "10 minute", "1 jam", "2 hour"
        Regex("\\b(\\d{1,3})\\s*(menit|minute|minutes|min)\\b").find(normalized)?.let { m ->
            return m.groupValues[1].toIntOrNull()?.coerceIn(1, 180)
        }
        Regex("\\b(\\d{1,2})\\s*(jam|hour|hours)\\b").find(normalized)?.let { m ->
            return m.groupValues[1].toIntOrNull()?.let { (it * 60).coerceIn(1, 180) }
        }
        if (normalized.contains("setengah jam")) return 30
        if (normalized.contains("sejam") || normalized.contains("satu jam")) return 60
        // Spoken Indonesian numbers: "lima menit", "sepuluh menit", "tiga puluh menit"
        for ((word, num) in indonesianSpokenNumberWords) {
            if (Regex("\\b${Regex.escape(word)}\\s+menit\\b").containsMatchIn(normalized)) {
                return num.coerceIn(1, 180)
            }
        }
        return null
    }

    fun isPureActionTool(toolName: String, controlArg: String? = null): Boolean {
        if (toolName in pureActionTools) return true
        if (toolName == "device_control") {
            val ctrl = controlArg?.lowercase(Locale.ROOT)?.trim().orEmpty()
            return ctrl.isNotBlank() && ctrl !in queryDeviceControls
        }
        return false
    }

    fun userExpectsVerbalAnswer(userUtterance: String): Boolean {
        val clean = userUtterance.trim().lowercase(Locale.ROOT)
        if (clean.isEmpty()) return false
        return verbalExpectationPatterns.any { it.containsMatchIn(clean) }
    }

    fun toolResultNeedsSpeech(resultText: String): Boolean {
        if (resultText.startsWith("ACTION_BLOCKED_AMBIGUOUS_APP")) return true
        if (resultText.startsWith("ACTION_BLOCKED_") ||
            resultText.startsWith("ACTION_CANCELLED_BY_USER") ||
            resultText.startsWith("UI_TREE_UPDATED:")
        ) {
            return false
        }
        val lower = resultText.lowercase(Locale.ROOT)
        return errorOrQuestionSignals.any { lower.contains(it.lowercase(Locale.ROOT)) }
    }

    fun shouldSilencePostToolChatter(
        userUtterance: String,
        executedTools: List<Pair<String, String?>>,
        toolResults: List<String>
    ): Boolean {
        if (executedTools.isEmpty()) return false
        if (userExpectsVerbalAnswer(userUtterance)) return false
        if (executedTools.any { (name, ctrl) -> !isPureActionTool(name, ctrl) }) return false
        if (toolResults.any { toolResultNeedsSpeech(it) }) return false
        return true
    }

    fun isImportantModelReply(outputText: String): Boolean {
        val lower = outputText.trim().lowercase(Locale.ROOT)
        if (lower.isEmpty()) return false
        if (passiveUserInstructionChatterRegex.containsMatchIn(lower) && !lower.contains("?")) {
            return false
        }
        return importantModelSpeechPatterns.any { it.containsMatchIn(lower) }
    }

    private val explicitForeignLanguageRequestRegex = Regex(
        "\\b(terjemah\\w*|translate|arti\\s+kata|artinya\\s+dalam|bahasa\\s+(inggris|jepang|korea|mandarin|cina|arab|prancis|jerman|spanyol)|english|in\\s+english|pakai\\s+inggris|ngomong\\s+inggris|ucapkan\\s+dalam|arti\\s+bahasa)\\b"
    )

    private val explicitRepeatRequestRegex = Regex(
        "\\b(ulang\\w*|repeat|dua\\s+kali|2\\s+kali|sebutkan\\s+lagi)\\b"
    )

    // Non-Latin scripts: Japanese (Hiragana/Katakana), CJK, Korean Hangul, Arabic, Cyrillic, Thai, Devanagari
    private val nonLatinScriptRegex = Regex(
        "[\\u3040-\\u30FF\\u4E00-\\u9FFF\\uAC00-\\uD7AF\\u0600-\\u06FF\\u0400-\\u04FF\\u0E00-\\u0E7F\\u0900-\\u097F]"
    )

    private val unmistakableEnglishPhrasePatterns = listOf(
        Regex("\\b(i\\s+(?:can|will|would|have|am|did|cannot|can't|won't|don't|didn't|just|also|see))\\b"),
        Regex("\\b(i'm|i'll|i've|i'd|you're|you've|you'll|that's|there's|here's|it's|what's|let's|don't|can't|won't|didn't|doesn't|isn't|aren't|couldn't|wouldn't)\\b"),
        Regex("\\b(here\\s+(?:is|are)|how\\s+can\\s+i|what\\s+would\\s+you|would\\s+you\\s+like|do\\s+you\\s+want|let\\s+me|of\\s+course|no\\s+problem|you\\s+are\\s+welcome|thank\\s+you)\\b"),
        Regex("\\b(the\\s+(?:screen|app|battery|volume|time|phone|page|button|video|song|weather|settings|device|storage|alarm|timer))\\b"),
        Regex("\\b(sure\\s*,|certainly\\s*,|sorry\\s*,|got\\s+it\\s*[.,!?]?|all\\s+set\\s*[.,!?]?|please\\s+(?:let|tell|wait|try|confirm)|hello\\s*,?\\s*how|hi\\s+there|good\\s+(?:morning|afternoon|evening))\\b"),
        Regex("^(?:okay\\s*,?\\s*|sure\\s*,?\\s*|alright\\s*,?\\s*)?(?:opening|closing|scrolling|tapping|turning|lowering|raising|increasing|decreasing|checking|searching|playing|setting|showing)\\s+[a-z0-9]"),
        Regex("^(?:done|alright|certainly|absolutely|understood|got\\s+it|no\\s+problem|you're\\s+welcome)\\s*[.!?]*$")
    )

    private val englishGrammarStopWords = setOf(
        "the", "is", "are", "was", "were", "your", "you", "this", "that", "with", "from",
        "have", "has", "will", "would", "could", "should", "can", "please", "now",
        "currently", "about", "into", "for", "and", "not", "here", "there", "what",
        "which", "where", "when", "how", "my", "me", "we", "they", "their", "been",
        "being", "just", "very", "also", "going", "need", "want", "help", "sure", "sorry"
    )

    private val indonesianCommonWords = setOf(
        "yang", "dan", "di", "ke", "dari", "ini", "itu", "saya", "aku", "kamu", "anda",
        "sudah", "udah", "belum", "bisa", "tidak", "tak", "gak", "nggak", "mau", "ada",
        "untuk", "buat", "dengan", "lagi", "sekarang", "layar", "baterai", "buka", "tutup",
        "geser", "ketuk", "cari", "jam", "menit", "detik", "persen", "halo", "hai", "baik",
        "siap", "maaf", "tolong", "ya", "nih", "deh", "dong", "kalau", "kalo", "atau",
        "tapi", "pada", "dalam", "akan", "saja", "aja", "masih", "sedang", "telah", "hp"
    )

    private val duplicateStopWords = setOf(
        "ya", "oke", "ok", "baik", "siap", "dan", "di", "ke", "yang", "ini", "itu", "nya", "nih", "deh"
    )

    /**
     * Detects when a preview Live model spontaneously repeats the same or paraphrased reply
     * without any new user speech (e.g., triggered by acoustic residual or stale turn state).
     */
    fun isDuplicateUnpromptedReply(
        currentReply: String,
        previousReply: String,
        elapsedSincePreviousMs: Long,
        hadNewUserInput: Boolean
    ): Boolean {
        if (hadNewUserInput) return false
        if (elapsedSincePreviousMs > 30_000L) return false
        val cur = normalizeSpeech(currentReply)
        val prev = normalizeSpeech(previousReply)
        if (cur.length < 8 || prev.length < 8) return false
        if (cur == prev || prev.startsWith(cur) || cur.startsWith(prev)) return true

        // Catch lightly paraphrased repeats (e.g. "Baterai kamu 85 persen" vs "Baterai 85 persen sekarang")
        val curTokens = meaningfulWords(cur)
        val prevTokens = meaningfulWords(prev)
        if (curTokens.size >= 3 && prevTokens.size >= 3) {
            val shared = curTokens.count { it in prevTokens }
            val minSize = minOf(curTokens.size, prevTokens.size)
            if (shared >= 2 && (shared.toFloat() / minSize.toFloat()) >= 0.55f) {
                return true
            }
        }
        return false
    }

    /**
     * Detects when a native-audio model stutters or repeats the exact same sentence/phrase
     * multiple times inside a SINGLE turn (e.g. "Baterai 80 persen. Baterai 80 persen.").
     */
    // Existing long-sentence detector misses "Maaf. Maaf. Maaf." and short two-word loops.
    internal fun isShortReplyLoop(reply:String, user:String):Boolean {
        if (explicitRepeatRequestRegex.containsMatchIn(user.lowercase(Locale.ROOT))) return false
        val tokens=normalizeSpeech(reply).split(' ').filter { it.isNotBlank() }
        val n=tokens.size
        for (width in 1..3) {
            if (n < 3*width) continue
            val last=tokens.subList(n-width,n)
            if (last.sumOf { it.length } < 3 || last.any { it.any(Char::isDigit) }) continue
            if (last == tokens.subList(n-2*width,n-width) &&
                last == tokens.subList(n-3*width,n-2*width)) return true
        }
        return false
    }

    fun hasIntraTurnRepetition(
        currentTurnText: String,
        lastUserUtterance: String = ""
    ): Boolean {
        if (explicitRepeatRequestRegex.containsMatchIn(lastUserUtterance.lowercase(Locale.ROOT))) {
            return false
        }
        // 1. Check repeated sentences separated by punctuation
        val sentences = currentTurnText
            .split(Regex("[.!?\\n]+"))
            .map { normalizeSpeech(it) }
            .filter { it.length >= 14 }
        if (sentences.size >= 2) {
            val latest = sentences.last()
            val latestTokens = meaningfulWords(latest)
            for (i in 0 until sentences.lastIndex) {
                val earlier = sentences[i]
                if (latest == earlier || latest.startsWith(earlier) || earlier.startsWith(latest)) {
                    return true
                }
                val earlierTokens = meaningfulWords(earlier)
                if (latestTokens.size >= 3 && earlierTokens.size >= 3) {
                    val shared = latestTokens.count { it in earlierTokens }
                    val minSize = minOf(latestTokens.size, earlierTokens.size)
                    if (shared >= 3 && (shared.toFloat() / minSize.toFloat()) >= 0.75f) {
                        return true
                    }
                }
            }
        }
        // 2. Check repeated contiguous 4-word phrases even without punctuation
        val words = normalizeSpeech(currentTurnText).split(" ").filter { it.isNotEmpty() }
        if (words.size >= 8) {
            val seenNgrams = HashSet<String>()
            for (i in 0..(words.size - 4)) {
                val gram = "${words[i]} ${words[i + 1]} ${words[i + 2]} ${words[i + 3]}"
                if (gram.length >= 16 && !seenNgrams.add(gram)) {
                    return true
                }
            }
        }
        return false
    }

    private val assistantChoiceQuestionRegex = Regex(
        "(\\?|\\b(atau|pilih|mana|yakin|mau|apakah|boleh|lanjut)\\b)"
    )

    /**
     * Detects when built-in phone speaker echo sneaks into Gemini's inputTranscription right after
     * Sky finishes speaking, preventing acoustic feedback from triggering another reply loop.
     *
     * CRITICAL ANTI-DEADLOCK:
     * - Tight <= 580ms post-speaker window (not 1800ms!) so legitimate rapid user replies are NEVER dropped.
     * - If Sky just asked the user a choice/confirmation question ("Kiri atau kanan?", "Shopee atau Tokopedia?"),
     *   NEVER drop short 1-3 word answers ("Yang kanan", "Shopee", "Kirim") as self-echo!
     */
    fun isLikelySelfEchoTranscript(
        userDelta: String,
        lastAssistantReply: String,
        elapsedSinceSpeakerActiveMs: Long,
        isHeadsetConnected: Boolean
    ): Boolean {
        if (isHeadsetConnected) return false
        if (elapsedSinceSpeakerActiveMs > 1_150L) return false
        val normDelta = normalizeSpeech(userDelta)
        if (normDelta.isEmpty()) return true
        // Tiny 1-2 char acoustic pops right after speaker stops
        if (normDelta.length <= 2 && elapsedSinceSpeakerActiveMs <= 550L) return true
        val normReply = normalizeSpeech(lastAssistantReply)
        if (normReply.isEmpty()) return false
        // ANTI-DEADLOCK: If Sky just asked a question/choice ("Kiri atau kanan?", "Shopee atau Tokopedia?"),
        // NEVER drop short 1-4 word user answers ("Yang kanan", "Shopee", "Kirim") as self-echo!
        val deltaWords = normDelta.split(" ").filter { it.isNotEmpty() }
        if (deltaWords.size <= 4 && assistantChoiceQuestionRegex.containsMatchIn(lastAssistantReply.lowercase(Locale.ROOT))) {
            return false
        }
        if (normDelta.length >= 5 && normReply.contains(normDelta)) return true
        val sigDeltaWords = deltaWords.filter { it.length >= 3 }
        if (sigDeltaWords.isEmpty()) return false
        val replyWords = normReply.split(" ").filter { it.length >= 3 }.toSet()
        val overlap = sigDeltaWords.count { it in replyWords }
        return overlap.toFloat() / sigDeltaWords.size.toFloat() >= 0.65f
    }

    /**
     * Detects when Gemini Live drifts into English or another foreign language despite the
     * Bahasa Indonesia system lock, while honoring `preferredLanguageTag` (e.g. en-US) AND allowing
     * Sky to quote English/CJK/Arabic titles/buttons naturally inside an Indonesian sentence!
     */
    fun isForeignLanguageDrift(
        modelOutput: String,
        lastUserUtterance: String,
        preferredLanguageTag: String = "id-ID"
    ): Boolean {
        if (preferredLanguageTag.lowercase(Locale.ROOT).startsWith("en")) return false
        val raw = modelOutput.trim()
        if (raw.length < 4) return false
        val userLower = lastUserUtterance.trim().lowercase(Locale.ROOT)
        if (userLower.isNotEmpty() && explicitForeignLanguageRequestRegex.containsMatchIn(userLower)) {
            return false
        }

        // Strip quoted titles/button labels ("How Can I Build AI", 'No Problem') before language checks
        val unquoted = raw.replace(Regex("[\"'][^\"']{1,90}[\"']"), " ").trim()
        val lower = unquoted.lowercase(Locale.ROOT)
        val words = normalizeSpeech(lower).split(" ").filter { it.isNotEmpty() }
        val indoCount = words.count { it in indonesianCommonWords }

        // 1. Non-Latin script (allow quoted foreign titles when surrounded by >=2 Indonesian words!)
        val nonLatinCount = nonLatinScriptRegex.findAll(unquoted).count()
        if (nonLatinCount >= 2 && indoCount < 2) return true

        // 2. Unmistakable English assistant / grammar phrases (skip if clearly speaking Indonesian!)
        if (indoCount < 2 && unmistakableEnglishPhrasePatterns.any { it.containsMatchIn(lower) }) {
            return true
        }

        // 3. English grammar word ratio check for multi-word outputs
        if (words.size >= 4) {
            val engCount = words.count { it in englishGrammarStopWords }
            if (engCount >= 3 && indoCount == 0) return true
            if (words.size >= 6 && engCount >= 3 && engCount >= indoCount * 3) return true
        }
        return false
    }

    private val multiStepOrFollowUpMarkers = Regex(
        "\\b(lalu|terus|trus|kemudian|habis\\s+itu|setelah\\s+itu|sambil|dan\\s+(?:cari\\w*|ketik\\w*|tulis\\w*|kirim\\w*|balas\\w*|putar|mainkan|play|scroll|geser|pilih|klik|ketuk|pencet|buka|cek|lihat|liat|tonton|nonton|telepon|telpon|buat|bikin|posting|post|hapus|pesan|beli|upload|unggah|matikan|nyalakan))\\b"
    )

    private val typingOrSearchIntentMarkers = Regex(
        "\\b(cari\\w*|search|find|ketik\\w*|tulis\\w*|type|write|" +
            "kirim\\w*|send|balas\\w*|reply|jawab|chat|pesan|dm|komentar|komen|comment|bilang\\w*|ucap\\w*|sapa|" +
            "posting|post|unggah|upload|buat|bikin|caption|judul|subjek|subject|isi\\w*|masukk?an|masukin|input|" +
            "putar|play|mainkan|setel|dengar\\w*|denger\\w*|nonton|tonton|lagu|video|film|" +
            "rute\\w*|arah\\w*|navigasi|maps|lokasi|alamat\\w*|pulang|rumah\\w*|kantor\\w*|url|website|link|" +
            "beli|order|checkout|banding\\w*|cek\\s+harga|harga|rekomendasi|tanya\\w*|terjemah\\w*|translate|" +
            "tambah\\w*|ubah|ganti|edit|rename|namai|simpan|catat|jadwal|alarm|pengingat|reminder|daftar\\w*|pakai|" +
            "yang\\s+tadi|lanjut\\w*|ulang\\w*|sama\\s+kayak|seperti\\s+tadi|itu\\s+tadi|barang\\s+yang\\s+sama|cek\\s+juga)\\b"
    )

    private val secondaryActionInOpenAppRegex = Regex(
        "\\b(lihat|liat|liatin|cek|story|stories|telepon|telpon|call|tonton|nonton|scroll|geser|klik|ketuk|pencet|" +
            "pilih|saldo|foto|hapus|matikan|nyalakan|setting|pengaturan|profil|keranjang|chat|pesan|video|lagu|dm)\\b"
    )

    private val openAppCorrectionMarkers = Regex(
        "\\b(buka|bukain|bukakan|open|launch|jalankan|masuk\\s+ke|pindah\\s+ke|bukan\\s+\\w+)\\b"
    )

    private val openAppFillerWords = setOf(
        "coba", "tolong", "halo", "hai", "sky", "skydive", "buka", "bukain", "bukakan",
        "open", "launch", "jalankan", "masuk", "pindah", "ke", "aplikasi", "app",
        "sekarang", "dong", "ya", "aja", "saja", "dong", "nih", "deh", "dulu", "bukan"
    )

    /**
     * Context-Aware Pure App-Open Detector:
     * Returns true ONLY when the user's utterance is purely asking to open/switch to an app
     * (e.g. "Coba buka Shopee sekarang", "Buka Tokopedia", "Shopee bukan Shop") with ZERO
     * secondary task/action tokens!
     * - If [openedAppName] is provided, verifies that 0 non-app action tokens remain so
     *   "Buka IG liat story Dafa", "Buka WA telepon Mama", "Buka chat Dafa", "Buka BCA cek saldo"
     *   are NEVER prematurely cut off!
     */
    fun isPureOpenAppUtterance(
        userUtterance: String,
        openedAppName: String = "",
        openedPackage: String = ""
    ): Boolean {
        val clean = normalizeSpeech(userUtterance)
        if (clean.isEmpty()) return false
        if (multiStepOrFollowUpMarkers.containsMatchIn(clean)) return false
        if (typingOrSearchIntentMarkers.containsMatchIn(clean)) return false
        if (secondaryActionInOpenAppRegex.containsMatchIn(clean)) return false
        if (!openAppCorrectionMarkers.containsMatchIn(clean)) return false

        if (openedAppName.isNotBlank() || openedPackage.isNotBlank()) {
            val appTokens = buildAppMatchTokenSet(openedAppName, openedPackage)
            val remaining = clean.split(" ").filter { tok ->
                tok.isNotBlank() &&
                    tok !in openAppFillerWords &&
                    !matchesAppToken(tok, appTokens) &&
                    // Allow corrected misheard app word immediately after "bukan" (e.g. "Shopee bukan Shop")
                    !(clean.contains("bukan $tok"))
            }
            if (remaining.isNotEmpty()) return false
        }
        return true
    }

    /**
     * Context-Aware Guard against hallucinated `type_text` / search queries:
     * - Blocks unrequested hallucinations (e.g. "casing samsung z fold 7" when user only said "Buka Shopee").
     * - Honors natural Indonesian suffixes (`-in`, `-nya`), 2-turn confirmations (`"Iya, gas"` after
     *   Sky proposed a draft/search), cross-app carry-over (`"Cek juga di Shopee"`), and saved
     *   personal memory facts (`"Ayo pulang ke rumah"` -> saved home address)!
     */
    fun isTypeOrSearchAuthorized(
        userUtterance: String,
        textOrQuery: String,
        recentUserTurns: List<String> = emptyList(),
        memoryFactValues: List<String> = emptyList()
    ): Boolean {
        val cleanUser = normalizeSpeech(userUtterance)
        if (cleanUser.isEmpty()) return false
        // Explicit pure app-open in current turn NEVER authorizes typing/searching!
        if (isPureOpenAppUtterance(cleanUser)) return false
        if (typingOrSearchIntentMarkers.containsMatchIn(cleanUser)) return true

        val normQuery = normalizeSpeech(textOrQuery)
        val textWords = meaningfulWords(normQuery)

        // 1. Direct overlap with words user just spoke (e.g. dictation into an open input)
        val userWords = meaningfulWords(cleanUser)
        if (textWords.isNotEmpty() && userWords.any { it in textWords }) return true

        // 2. Multi-turn context: short affirmative confirmation ("iya", "gas", "oke", "lanjut") or
        //    cross-app carry-over when a recent turn (within last 2 turns) had typing/search intent or overlap!
        val isShortAffirmative = Regex("^(?:iya|ya|oke|ok|gas|lanjut|boleh|sip|setuju|benar|betul|kirim|bener)(?:\\s+\\w+){0,3}$")
            .matches(cleanUser)
        if (recentUserTurns.isNotEmpty() && (isShortAffirmative || cleanUser.contains("juga") || cleanUser.contains("sama"))) {
            val recentCombined = recentUserTurns.joinToString(" ") { normalizeSpeech(it) }
            if (typingOrSearchIntentMarkers.containsMatchIn(recentCombined)) return true
            val recentWords = meaningfulWords(recentCombined)
            if (textWords.isNotEmpty() && recentWords.any { it in textWords }) return true
        }

        // 3. Grounded in saved personal memory facts (e.g. "Ayo pulang ke rumah" -> saved address!)
        if (textWords.isNotEmpty() && memoryFactValues.isNotEmpty()) {
            val factWords = memoryFactValues.flatMap { meaningfulWords(normalizeSpeech(it)) }.toSet()
            val overlap = textWords.count { it in factWords }
            if (overlap >= 2 || (textWords.size == 1 && overlap == 1)) return true
        }

        return false
    }

    private val appSynonymGroups: List<Set<String>> = listOf(
        setOf("whatsapp", "wa", "watsap", "whatsap", "chat", "pesan"),
        setOf("instagram", "ig", "insta", "story", "reels"),
        setOf("youtube", "yt", "yutub", "video"),
        setOf("tokopedia", "tokped", "toko"),
        setOf("shopee", "shope", "shopy", "sopi", "shopi"),
        setOf("tiktok", "tt", "tik"),
        setOf("twitter", "x", "twit", "tweet"),
        setOf("telegram", "tele", "tg"),
        setOf("spotify", "musik", "music", "lagu"),
        setOf("maps", "gmaps", "peta", "rute", "navigasi", "lokasi"),
        setOf("camera", "kamera", "foto", "selfie"),
        setOf("gallery", "galeri", "album", "foto"),
        setOf("settings", "setelan", "pengaturan"),
        setOf("chrome", "browser", "web", "google"),
        setOf("gmail", "email", "mail", "surel"),
        setOf("notes", "catatan", "note", "memo"),
        setOf("calendar", "kalender", "jadwal"),
        setOf("clock", "jam", "alarm", "timer"),
        setOf("facebook", "fb", "pesbuk"),
        setOf("gojek", "goride", "gofood", "gocar", "gopay"),
        setOf("grab", "grabfood", "grabcar", "grabbike"),
        setOf("playstore", "play", "store"),
        setOf("files", "myfiles", "berkas", "file"),
        setOf("voicenote", "recorder", "perekam"),
        setOf("dialer", "phone", "telepon", "telpon"),
        setOf("contacts", "kontak"),
        setOf("messages", "sms", "pesan"),
        setOf("bca", "mbca", "mybca"),
        setOf("bri", "brimo"),
        setOf("bni", "wondr"),
        setOf("mandiri", "livin"),
        setOf("chatgpt", "gpt"),
        setOf("mobilelegends", "ml", "mlbb")
    )

    private val implicitAppLaunchTaskRegex = Regex(
        "\\b(cari\\w*|kirim\\w*|balas\\w*|chat|pesan|dm|telepon|telpon|call|video|lagu|musik|putar|mainkan|nonton|tonton|film|" +
            "rute\\w*|arah\\w*|navigasi|foto|rekam|selfie|story|posting|post|buat|bikin|catat|alarm|timer|jadwal|" +
            "email|belanja|beli|cek|lihat|liat|baca|pesan\\s+makan|ojek|taksi|transfer|bayar|scan|qris|edit|main|game|" +
            "balik\\s+ke\\s+aplikasi|aplikasi\\s+tadi|favorit\\w*)\\b"
    )

    private fun buildAppMatchTokenSet(appName: String, resolvedPackage: String): Set<String> {
        val rawTokens = normalizeSpeech("$appName ${resolvedPackage.substringAfterLast('.')}")
            .split(" ")
            .filter { it.isNotBlank() && it !in setOf("com", "android", "app", "id", "mobile", "pro") }
            .toMutableSet()
        // Add space-joined form ("cap cut" <-> "capcut", "my files" <-> "myfiles")
        val joined = normalizeSpeech(appName).replace(" ", "")
        if (joined.length >= 3) rawTokens.add(joined)
        val synGroup = appSynonymGroups.firstOrNull { grp ->
            rawTokens.any { t -> t in grp || grp.any { g -> g.length >= 4 && t.contains(g) } }
        }
        if (synGroup != null) rawTokens.addAll(synGroup)
        return rawTokens
    }

    private fun matchesAppToken(userWord: String, targetTokens: Set<String>): Boolean {
        if (userWord in targetTokens) return true
        if (userWord.length >= 3 && targetTokens.any { t ->
                t.length >= 3 && (t.contains(userWord) || userWord.contains(t)) &&
                    (minOf(t.length, userWord.length).toFloat() / maxOf(t.length, userWord.length).toFloat() >= 0.60f)
            }
        ) {
            return true
        }
        if (userWord.length >= 4 && targetTokens.any { t -> t.length >= 4 && normalizedSimilarity(userWord, t) >= 0.62f }) {
            return true
        }
        return false
    }

    /**
     * Universal App-Name Grounding Guard for `open_app`:
     * Prevents guessing an unrelated app from a clipped 1-word fragment like "Tobi" -> "Tokopedia",
     * while supporting space-split ASR ("Cap cut" -> "CapCut", "Bli bli" -> "Blibli"), short bank/app
     * names ("mBCA", "BRI", "SMS", "GPT", "ML"), Indonesian aliases ("Berkas", "Telepon", "Kontak"),
     * and legitimate multi-word task launches!
     */
    fun isOpenAppAuthorized(
        userUtterance: String,
        appName: String,
        resolvedPackage: String = ""
    ): Boolean {
        val cleanUser = normalizeSpeech(userUtterance)
        if (cleanUser.isEmpty()) return false
        val targetTokens = buildAppMatchTokenSet(appName, resolvedPackage)
        if (targetTokens.isEmpty()) return true

        val userWords = cleanUser.split(" ").filter { it.isNotBlank() }
        val nonFillerWords = userWords.filter { it !in openAppFillerWords && it !in duplicateStopWords }
        // Check individual tokens AND space-joined bigrams ("cap" + "cut" -> "capcut", "bli" + "bli" -> "blibli")
        val bigrams = if (nonFillerWords.size >= 2) {
            (0 until nonFillerWords.lastIndex).map { "${nonFillerWords[it]}${nonFillerWords[it + 1]}" }
        } else emptyList()

        val hasDirectOrFuzzyAppMatch = (nonFillerWords + bigrams).any { uw ->
            matchesAppToken(uw, targetTokens)
        }
        if (hasDirectOrFuzzyAppMatch) return true

        // Allow legitimate multi-word task commands or back-to-previous-app commands
        if (userWords.size >= 2 &&
            !isPureOpenAppUtterance(cleanUser) &&
            implicitAppLaunchTaskRegex.containsMatchIn(cleanUser)
        ) {
            return true
        }

        return false
    }

    private fun normalizedSimilarity(a: String, b: String): Float {
        val maxLen = maxOf(a.length, b.length)
        if (maxLen == 0) return 1f
        val dist = levenshteinDistance(a, b)
        return 1f - (dist.toFloat() / maxLen.toFloat())
    }

    private fun levenshteinDistance(a: String, b: String): Int {
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]
            dp[0] = i
            for (j in 1..b.length) {
                val temp = dp[j]
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                dp[j] = minOf(dp[j] + 1, dp[j - 1] + 1, prev + cost)
                prev = temp
            }
        }
        return dp[b.length]
    }

    /**
     * Universal Unprompted Tool Call Guard (protects ALL apps — Tokopedia, WhatsApp, Instagram, etc.):
     * Ensures Gemini Live NEVER executes autonomous UI/device tools merely because the user manually
     * opened an app or a live screen frame arrived, unless the user explicitly issued a command
     * in the current active turn (or we are continuing an already-authorized multi-step tool chain).
     */
    fun isToolCallAuthorized(
        hasAuthorizedUserTurn: Boolean,
        awaitingPostToolChain: Boolean,
        includeTranscription: Boolean,
        lastGenuineMicSpeechAtMs: Long,
        lastTurnResetAtMs: Long,
        postToolChainGraceActive: Boolean = false
    ): Boolean {
        if (hasAuthorizedUserTurn || awaitingPostToolChain || postToolChainGraceActive) return true
        // Fallback ONLY when server inputTranscription is disabled on legacy models:
        // require genuine physical user speech strictly AFTER the previous turn ended.
        if (!includeTranscription && lastGenuineMicSpeechAtMs > lastTurnResetAtMs) return true
        return false
    }

    private fun meaningfulWords(normalized: String): Set<String> =
        normalized.split(" ")
            .filter { it.length >= 2 && it !in duplicateStopWords }
            .toSet()

    private fun normalizeSpeech(raw: String): String =
        raw.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
}
