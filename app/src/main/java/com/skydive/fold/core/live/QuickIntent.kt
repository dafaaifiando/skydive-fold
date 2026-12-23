package com.skydive.fold.core.live

/** The local recognizer only has authority over a complete, single low-risk command. */
internal sealed interface QuickIntent {
    data class Visual(val color:String):QuickIntent
    data class Navigate(val name:String):QuickIntent
    data class Scroll(val down:Boolean):QuickIntent
    companion object {
        private val nav = Regex("""(?:tolong )?(?:ketuk|klik|tekan|pencet|tap) (?:tombol )?(beranda|pencarian|jelajahi|kategori|lihat semua|home|search|explore)""")
        private val scroll = Regex("""(?:tolong )?(?:gulir|scroll) (?:ke )?(atas|bawah)(?: sedikit)?""")
        fun parse(raw:String):QuickIntent? {
            val text=UtterancePolicy.clean(raw)
            if ('?' in text || VoiceRoute.classify(text)!=SpeechIntent.ACT) return null
            val s=text.lowercase().trim().trimEnd('.','!').replace(Regex("""\s+""")," ")
            VoiceRoute.color(UtterancePolicy.corrected(s) ?: s)?.let { return Visual(it) }
            nav.matchEntire(s)?.let { return Navigate(it.groupValues[1]) }
            scroll.matchEntire(s)?.let { return Scroll(it.groupValues[1]=="bawah") }
            return null
        }
    }
}

/** Audio frame times use elapsedRealtime. No speech is sent from this class. */
internal class SpeechBoundary(private val silenceMs:Long=155L) {
    private val noise=AcousticFloor()
    var started=0L
        private set
    var lastVoiced=0L
        private set
    var voiced=0
        private set
    private var peak=0f
    enum class Event { SILENT, BEGIN, CONTINUE, FLUSH, DROP }
    fun update(t:Long,rms:Float):Event {
        val open=started!=0L
        noise.accept(rms)
        val threshold = if(open) noise.tail(peak) else noise.onset()
        if(rms>=threshold){
            if(!open) started=t
            lastVoiced=t
            voiced++
            peak=maxOf(peak,rms)
        }else if(!open){
            return Event.SILENT
        }
        if(!open)return Event.BEGIN
        if(t-started>4800)return Event.DROP
        if(t-lastVoiced>=silenceMs)return if(voiced>=4 && peak>=.011f)Event.FLUSH else Event.DROP
        return Event.CONTINUE
    }
    fun clear(){started=0;lastVoiced=0;voiced=0;peak=0f}
}
