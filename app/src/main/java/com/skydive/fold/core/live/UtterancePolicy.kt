package com.skydive.fold.core.live

/** Policy uses monotonic milliseconds, never UI labels or benchmark timing events. */
internal object UtterancePolicy {
    private val cancel=Regex("""\b(jangan|batal(?:kan)?|(?:tidak|gak|ga|nggak|enggak) (?:jadi|usah|perlu)|stop|setop|tunda|enggak jadi|ga jadi)\b""")
    private val correction=Regex("""\b(koreksi|maksud saya|maksudku|maksud aku|maksudnya|ralat|ganti jadi|eh bukan)\b""")
    private val dictation=Regex("""\b(kirim\w*|pesan|ketik\w*|tulis\w*|balas\w*|dikte|bilang\w*|posting|bayar|transfer|hapus)\b""")
    private val incomplete=Regex("""\b(tombol|yang|warna|berwarna|ikon|lalu|dan|kemudian|untuk|ke|di|tapi|jika|kalau|kecuali|jangan|bukan|koreksi|maksudku|ralat|bernama|dengan|atau|terus|yaitu|berjudul)$""")
    private val splits=Regex("""\b(ke tuk|ket uk|kli k|te kan|tom bol|war na|ber warna|hi jau|bi ru|u ngu|me rah|ja ngan|ba tal|ko reksi)\b""")
    private val missing=Regex("""(?:tolong |coba )?(?:buka|bukakan|jalankan|buka aplikasi|cari|carikan|ketik|ketikkan|tuliskan|pilih|gulir ke|kirim pesan ke|kirim pesan|tekan|klik|ketuk|pencet|tap)""")
    fun clean(text:String):String {
        val s=text.replace('▁',' ').replace('\u200B',' ').lowercase().trim().trimEnd('.','!').replace(Regex("""[,\s]+""")," ").trim()
        return splits.replace(s){it.value.replace(" ","")}
    }
    fun cancelled(text:String)=MessageCommand.parse(text)?.let {it.hold=="cancelled"} ?: cancel.containsMatchIn(clean(text))
    fun unfinished(text:String):Boolean {
        MessageCommand.parse(text)?.let { return !it.ready }
        val s=clean(text)
        return missing.matches(s) || incomplete.containsMatchIn(s) || prefix.matches(s)
    }
    fun ready(text:String)=text.isNotBlank() && !cancelled(text) && !unfinished(text)
    // A colour alone never authorizes an action. A narrow, recent, unfinished
    // tap prefix may be completed once, including across server turn boundaries.
    private val prefix=Regex("""(?:(?:tolong|coba|langsung|silakan|sky) )*(?:ketuk|ketukkan|klik|tekan|tap|pencet)(?: (?:tombol|tombolnya|kotak|ikon|warna|yang|berwarna|bagian|kartu|gambar|bintang|lingkaran|pakai koordinat))*""")
    fun openTap(s:String)=prefix.matches(clean(s))
    fun complete(prior:String, next:String, gap:Long):String? {
        if(gap !in 0..3200 || !openTap(prior) || '?' in next || cancelled(next))return null
        val merged=clean(prior)+" "+clean(next)
        return merged.takeIf { it.length<=120 && (openTap(it) || QuickIntent.parse(it)!=null) }
    }
    fun corrected(text:String):String? {
        val s=clean(text)
        if(cancelled(s) || '?' in s || dictation.containsMatchIn(s)) return null
        val marker=correction.find(s)?:return null
        val first=s.substring(0,marker.range.first).trim().trimEnd('.')
        val last=s.substring(marker.range.last+1).trim()
        // Accept only an explicit replacement of a single visual command.
        if(first.isNotEmpty() && VoiceRoute.color(first)==null)return null
        if(VoiceRoute.color(last)!=null)return last
        if(VoiceRoute.color(first)==null)return null
        return "ketuk $last".takeIf { VoiceRoute.color(it)!=null }
    }
}

/** Single-use, app-scoped prefix. The TTL evicts context and never schedules an action. */
internal class CommandContext {
    private var prefix=""
    private var at=0L
    private var owner:String?=null
    data class Result(val text:String,val joined:Boolean,val pending:Boolean)
    fun clear(){prefix="";owner=null;at=0L}
    fun accept(raw:String,app:String?,begin:Long,end:Long=begin):Result {
        val words=UtterancePolicy.clean(raw)
        val joined=if(!app.isNullOrBlank() && app==owner && words.isNotBlank())
            UtterancePolicy.complete(prefix,words,begin-at) else null
        val text=joined?:words
        val pending=UtterancePolicy.openTap(text)
        if(pending && !app.isNullOrBlank() && text.length<=120){
            if(joined==null)at=end
            prefix=text;owner=app
        }else clear()
        return Result(text,joined!=null,pending)
    }
}

/** A single loud 40 ms frame can be a screen tap. Do not invalidate a decoded turn on it alone. */
internal class SpeechEvidence {
    private var hotAt=-1L
    fun accept(t:Long,hot:Boolean):Boolean {
        val sustained=hot && hotAt>=0 && t-hotAt in 0L..90L
        hotAt=if(hot)t else -1L
        return sustained
    }
}

/** Continually estimate background, even while the detector thinks speech is active.
 * Track the quiet fifth of recent 40 ms blocks, separately from short consonants. */
internal class AcousticFloor {
    private val history=FloatArray(60)
    private val work=FloatArray(history.size)
    private var used=0
    private var index=0
    var floor=.002f
        private set
    fun accept(level:Float) {
        history[index]=level
        index=(index+1)%history.size
        used=minOf(used+1,history.size)
        if(used>=12 && index%4==0){
            history.copyInto(work,0,0,used)
            java.util.Arrays.sort(work,0,used)
            val candidate=work[used/5].coerceIn(.001f,.05f)
            floor+= (candidate-floor)*(if(candidate<floor).6f else .28f)
        }
    }
    fun onset()=maxOf(.009f,floor*2.8f)
    fun tail(peak:Float)=maxOf(.005f,floor*1.95f,minOf(.032f,peak*.105f))
}
