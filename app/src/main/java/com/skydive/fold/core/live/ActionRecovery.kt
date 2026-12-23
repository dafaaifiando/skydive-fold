package com.skydive.fold.core.live

/** Only an attempt that never reached the editor is recoverable. Never infer
 * non-delivery from a missing receipt. A new user turn is independent. */
internal class ActionRecovery {
    private var last = -1L
    @Synchronized fun reset(){last=-1L}
    @Synchronized fun retry(turn:Long,reason:String):Boolean {
        if(turn<=last || reason !in setOf("CHAT_UNAVAILABLE","MISSING_BOUNDARY","READING_MISMATCH","DRAFT_SNAPSHOT"))return false
        last=turn
        return true
    }
    companion object {
        fun description(code:String)=when(code){
            "CHAT_UNAVAILABLE" -> "Chat tujuan belum terbuka."
            "MISSING_BOUNDARY" -> "Nama penerima dan isi belum bisa dipisahkan."
            "READING_MISMATCH" -> "Nama atau isi belum cocok dengan ucapan."
            "DRAFT_SNAPSHOT" -> "Draf tidak terlihat atau sudah berubah."
            "DRAFT_EXISTS" -> "Ada draf lain di kolom pesan."
            "CONTACT_CHANGED" -> "Nama penerima berbeda dari chat yang terbuka."
            "VOICE_CHANGED" -> "Ucapan berubah sebelum pesan dikirim."
            "INCOMPLETE" -> "Isi pesan belum lengkap."
            "DISABLED" -> "Kirim otomatis WhatsApp sedang mati."
            "DUPLICATE" -> "Pengiriman tidak diulang. Periksa chat."
            "EDITOR_UNCERTAIN" -> "Status pesan belum pasti. Periksa chat."
            "TARGET" -> "Target belum bisa ditemukan di layar."
            "CANCELLED" -> "Dibatalkan."
            else -> "Aksi belum berhasil."
        }
        fun fallback(current:Boolean,active:Boolean,answered:Boolean,working:Boolean)=
            current && active && !answered && !working
    }
}
