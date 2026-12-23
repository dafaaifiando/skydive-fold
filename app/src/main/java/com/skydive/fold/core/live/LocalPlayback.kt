package com.skydive.fold.core.live

/**
 * Output only. This object owns no authorization, mic, tool, or turn state.
 * An action's PCM stays out of the speaker queue until we can distinguish a
 * routine acknowledgement from a warning. All callbacks are non-blocking.
 */
internal class LocalPlayback(
    private val play: (ByteArray) -> Unit,
    private val report: (String, Long, Int) -> Unit
) {
    private var epoch = -1L
    private var reviewing = false
    private var bytes = 0
    private var hasWords = false
    private val held = ArrayList<ByteArray>()

    @Synchronized fun clear() {
        reviewing = false
        held.clear()
        bytes = 0
        hasWords = false
        epoch = -1L
    }

    // Only accept positive tool outcomes. Ignore screen contents following the
    // result header. An inspect-only turn never qualifies for quiet playback.
    @Synchronized fun afterTools(
        turn: Long, user: String, tools: List<Pair<String, String?>>, results: List<String>
    ) {
        clear()
        if (user.isBlank() || tools.isEmpty() || tools.size != results.size) return
        if (LiveSpeechPolicy.userExpectsVerbalAnswer(user) || requestInfo.containsMatchIn(user)) return
        if (!tools.indices.all { i ->
            val (name, control) = tools[i]
            val header = results[i].substringBefore('\n').trim()
            LiveSpeechPolicy.isPureActionTool(name, control) &&
                (header == "OK" || header.endsWith(" -> OK.") ||
                    (name == "open_app" && header.substringAfterLast(" -> ").startsWith("Aplikasi dibuka")))
        }) return
        epoch = turn
        reviewing = true
        report("review", epoch, 0)
    }

    @Synchronized fun transcript(turn: Long, accumulated: String) {
        if (!reviewing || epoch != turn || accumulated.isBlank()) return
        hasWords = true
        if (LiveSpeechPolicy.isImportantModelReply(accumulated) ||
            important.containsMatchIn(accumulated)) release("important")
    }

    @Synchronized fun pcm(turn: Long, chunk: ByteArray) {
        if (reviewing && epoch != turn) clear()
        if (reviewing && chunk.size > MAX_BYTES - bytes) release("limit")
        if (!reviewing) {
            play(chunk)
            return
        }
        held.add(chunk)
        bytes += chunk.size
    }

    @Synchronized fun complete(turn: Long) {
        if (reviewing && turn == epoch) {
            if (!hasWords) release("unknown")
            else report("quiet", epoch, bytes)
        }
        clear()
    }

    private fun release(reason: String) {
        report(reason, epoch, bytes)
        held.forEach(play)
        clear()
    }

    private companion object {
        // 24 kHz mono signed 16-bit. Never buffer an unbounded answer.
        const val MAX_BYTES = 8 * 48_000
        val requestInfo = Regex(
            """(?i)\b(?:laporkan|informasikan|terangkan|deskripsikan|kabari|bacalah|bacain|bilang|sebut|jelasno|wacanen|wacakno|piro|pira|opo|apa|sopo|piye|endi|kapan|read|tell|say|explain|what|who|where|when|why|how|summari[sz]e)\b"""
        )
        val important = Regex(
            """(?i)[?？]|\b(?:tidak|tak|nggak|ngga|gak|ga|belum|ora|durung|ra iso|mboten|gagal|ditolak|salah|berbeda|sulit|kendala|masalah|terhambat|tertutup|terblokir|dibatalkan|hati.hati|peringatan|perhatian|bahaya|risiko|pastikan|periksa|persetujuan|konfirmasi|izin|memerlukan|perlu|harus|mohon|silakan|apakah|mana|siapa|pilihannya|pilihan lain|bukan|sayangnya|yakin|tunggu|error|failed|cannot|can't|unable|permission|warning|which|confirm|please)\b"""
        )
    }
}
