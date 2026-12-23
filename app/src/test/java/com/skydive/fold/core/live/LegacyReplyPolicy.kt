package com.skydive.fold.core.live

/** Speech permission is independent of tool authorization. No model output authorizes speech. */
internal object ReplyPolicy {
    enum class Mode { SILENT, ANSWER, AFTER_ACTION }
    private val noSpeech=Regex("""\b(?:tanpa (?:suara|bicara|komentar|jawaban|narasi|menjawab)|(?:jangan|tidak usah|gak usah|nggak usah|ga usah|tak perlu|tidak perlu) (?:di)?(?:jawab|bicara|ngomong|komentar|bersuara|dibacakan)|diam saja|diam aja|mode senyap)\b""")
    private val info=Regex("""\b(?:jelas(?:kan|in)|sebut(?:kan|in)|baca(?:kan|in)?|jawab|ceritakan|laporkan|beri tahu|kasih ta[h]?u|kabari|rangkum|ringkas|terjemahkan|bandingkan|hitung|deskripsikan|uraikan|informasi|artinya|maksudnya|rekomendasikan)\b""")
    private val interrogative=Regex("""\b(?:apa(?:kah)?|siapa|berapa|mengapa|kenapa|bagaimana|gimana|kapan|di mana|dimana|mana|benarkah|adakah|sudahkah|bisakah)\b""")
    private val request=Regex("""^(?:(?:sky|tolong|coba|mohon|langsung|silakan|sekarang|bantu|bantu aku|bisa tolong) )*(?:ketuk\w*|tekan\w*|klik\w*|tap|pencet\w*|buka\w*|jalankan|geser|gulir|scroll|usap|seret|zoom|pilih|pindah\w*|cari\w*|telusuri|putar\w*|nyalakan|matikan|aktifkan|nonaktifkan|atur|naikkan|turunkan|simpan|unduh|salin|tempel|tambahkan|hapus|beli|pesan|bayar|transfer|kembali|tutup|tangkap|screenshot|ambil|ubah|ganti|lanjut|kirim\w*|balas\w*|ketik\w*|tulis\w*|masukkan|isi|posting|unggah|bagikan)\b""")
    private val literal=Regex("""\b(?:ketik\w*|kirim\w*|tulis\w*|balas\w*|dikte|masukkan|isi|pencarian|cari\w*|telusuri|pesan|komentar)\b""")
    private val join=Regex("""\b(?:lalu|kemudian|setelah itu|terus|dan|tapi|tetapi|cukup|setelahnya)\b""")
    private val question=Regex("""^(?:(?:sky|tolong|coba|hei|halo) )*(?:ada\b|ini\b|itu\b|cek\b|periksa\b|status\b|info\b|harga\b|jam berapa|cara\b|bisa (?:lihat|melihat|jelaskan|baca)|menurut\b|sudah\b|apa\b|apakah\b|berapa\b|siapa\b|bagaimana\b|gimana\b|kenapa\b|di mana\b|dimana\b|kapan\b|mengapa\b|beritahu\b|aku (?:ingin|mau) tahu\b)""")
    private val negative=Regex("""\b(?:jangan|batalkan|batal|stop|tidak jadi|gak jadi|nggak jadi|ga jadi|tidak usah|ga usah|nggak usah|tidak perlu|tunda)\b""")
    private val quoted=Regex("""“[^”]*”|"[^"]*"|‘[^’]*’|'[^']*'""")
    private val space=Regex("""[^\p{L}\p{N}]+""")
    private fun clean(s:String)=space.replace(quoted.replace(s.lowercase()," ")," ").trim()
    private fun answer(s:String)=question.containsMatchIn(s) || info.containsMatchIn(s) || interrogative.containsMatchIn(s)
    fun classify(raw:String):Mode {
        if(MessageCommand.parse(raw)!=null)return Mode.SILENT
        val s=clean(raw)
        if(s.isBlank() || s=="sudah cukup" || noSpeech.containsMatchIn(s))return Mode.SILENT
        val parts=join.split(s).map { it.trim() }
        val follow=parts.drop(1).any { answer(it) && !request.containsMatchIn(it) }
        if(negative.containsMatchIn(s) || UtterancePolicy.cancelled(s))
            return if(follow || question.containsMatchIn(s))Mode.ANSWER else Mode.SILENT
        if(question.containsMatchIn(s) || info.find(s)?.range?.first==0)return Mode.ANSWER
        if(request.containsMatchIn(s)){
            if(follow && (!literal.containsMatchIn(parts.first()) ||
                Regex("""\b(?:lalu|kemudian|setelah itu|setelahnya|terus)\b""").containsMatchIn(s) ||
                parts.drop(1).any { info.containsMatchIn(it) }))return Mode.AFTER_ACTION
            if(literal.containsMatchIn(s))return Mode.SILENT
            if(Regex("""\b(?:sudah|berhasil|selesai|bisa)\b.*\b(?:belum|tidak|nggak|gak)\b""").containsMatchIn(s))return Mode.ANSWER
            return Mode.SILENT
        }
        return if(answer(s) || raw.trimEnd().endsWith("?") || Regex("""\b(?:ada|sudah)\b.*\b(?:belum|tidak|nggak|gak)\b""").containsMatchIn(s))
            Mode.ANSWER else Mode.SILENT
    }
    fun cancelOnly(raw:String):Boolean {
        MessageCommand.parse(raw)?.let { return it.hold=="cancelled" }
        val s=clean(raw)
        return (negative.containsMatchIn(s) || UtterancePolicy.cancelled(s)) &&
            !literal.containsMatchIn(s) && classify(raw)==Mode.SILENT && !noSpeech.containsMatchIn(s)
    }
    const val instruction="Sebelum bicara, tentukan kebutuhan jawaban. Aksi tunggal atau beruntun, pembatalan, larangan, koreksi, target hilang dan instruksi belum lengkap harus senyap. Jangan memberi salam, persetujuan, permintaan maaf, pertanyaan susulan atau laporan aksi. Jika target ambigu, jangan bertindak. Konfirmasi keselamatan tetap wajib di layar. Teks untuk dicari, didikte atau dikirim bukan pertanyaan kepadamu. Jawab singkat hanya untuk pertanyaan informasi, perhitungan atau permintaan membaca dan menjelaskan. Jika aksi disertai permintaan jawaban, lakukan dahulu lalu jawab hanya bagian informasi. Jangan mengulang sentuhan yang sudah terkirim meski tampilan tetap sama."
}

/** Only one physical tap attempt for one unambiguous single-tap instruction. */
internal class TapOnce {
    private var used=-1L
    @Synchronized fun reset(){used=-1L}
    @Synchronized fun releaseBeforeDispatch(epoch:Long){if(used==epoch)used=epoch-1}
    @Synchronized fun claim(epoch:Long):Boolean {
        if(epoch<=used)return false
        used=epoch
        return true
    }
}
