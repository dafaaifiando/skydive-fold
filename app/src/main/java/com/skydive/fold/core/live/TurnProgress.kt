package com.skydive.fold.core.live

import com.skydive.fold.core.perception.UiNode

/** A hint for the existing Live tool response. It cannot authorize a new
 * turn, add a tool call, cancel a gesture, or decide that an action failed. */
internal class TurnProgress {
    private var turn=-1L
    private var done=0
    private val connector=Regex("""(?i)\s+(?:lalu|kemudian|setelah itu|terus|habis itu|selanjutnya|bar kuwi|banjur|terusno|then|and then)\s+""")
    private val verbs=Regex("""(?i)\b(?:buka(?:kan)?|jalankan|klik|ketuk|tekan|pencet|tap|pilih|cari(?:kan)?|geser|gulir|scroll|tutup|atur|masuk|lihat|cek|baca(?:kan)?|temukan|jawab|sebutkan|bandingkan|putar)\b""")
    private val write=Regex("""(?i)\b(?:kirim\w*|pesan|ketik\w*|tulis\w*|dikte|bayar|beli|hapus|transfer|jangan|batal\w*|ralat|jika|kalau)\b""")
    private val successTools=setOf("tap_element","tap_xy","open_app","deep_action","swipe_screen","system_key")
    @Synchronized fun clear(){turn=-1;done=0}
    /** Keep the original, unfinished clause available to the planner. Never
     * pull instructions from displayed text or from the model's explanation. */
    @Synchronized fun next(epoch:Long,request:String,tool:String,outcome:String):String? {
        if(epoch!=turn){turn=epoch;done=0}
        if(request.length>500 || write.containsMatchIn(request) || '"' in request || '“' in request ||
            VoiceRoute.classify(request) !in setOf(SpeechIntent.ACT,SpeechIntent.BOTH))return null
        val first=outcome.substringBefore('\n')
        if(tool !in successTools || !LiveContinuity.attempted(first) ||
            !(" -> OK" in first || "Aplikasi dibuka" in first))return null
        val parts=connector.split(request.trim()).map(String::trim)
        if(parts.size<2 || !parts.all{verbs.containsMatchIn(it)})return null
        done++
        if(done>=parts.size)return null
        return parts.drop(done).joinToString(" lalu ")
    }
    companion object {
        /** Resolve an explicit, unique name that the user actually pronounced
         * even if the model had no current numeric accessibility ID. */
        fun bySpokenLabel(nodes:List<UiNode>,label:String,request:String):UiNode? {
            val target=label.trim()
            if(target.length !in 2..100 || !VoiceRoute.labelMatches(target,request))return null
            return nodes.filter { !it.isUnlabeled && it.displayLabel.trim().equals(target,true) }
                .singleOrNull()?.takeIf { it.isClickable && !it.isDisabled && !it.isPassword && !it.isEditable }
        }
    }
}

/** Task history is scoped to one user turn. Observations never replace
 * completed operations. No UI text, tool arguments or raw speech are stored. */
internal class TaskHistory {
    private var turn=-1L
    private val events=ArrayDeque<String>()
    private var reads=0
    @Synchronized fun clear(){turn=-1L;events.clear();reads=0}
    @Synchronized fun record(epoch:Long,name:String,result:String,changed:Boolean):String {
        if(turn!=epoch){clear();turn=epoch}
        val first=result.substringBefore('\n')
        if(name=="inspect_screen" || name=="wait_moment" || first.startsWith("UI_TREE_UPDATED:")){
            reads++
        }else if(LiveContinuity.attempted(first) && name in setOf("tap_element","tap_xy","open_app",
            "swipe_screen","system_key","run_action_batch","deep_action","scroll_and_find","type_text")){
            val state=when{
                first.contains("Gagal",true) || first.contains("REJECTED") ||
                    first.contains("tidak ditemukan",true) -> "failed"
                first.contains(" -> OK") || first.contains("Aplikasi dibuka") -> "accepted"
                else -> "unverified"
            }
            if(events.size>=6)events.removeFirst()
            events.addLast(name+"="+state+if(changed)"(layar berubah)" else "(layar serupa)")
            reads=0
        }
        return events.joinToString(" | ").ifEmpty{"belum ada aksi"}+"; inspeksi beruntun="+reads
    }
    companion object {
        fun eligible(request:String)=request.length in 3..700 && MessageCommand.parse(request)==null &&
            !UtterancePolicy.cancelled(request) && VoiceRoute.classify(request)!=SpeechIntent.ANSWER
    }
}
