package com.skydive.fold.core.live

import kotlin.math.*

/** Local only. All geometry in this file is in pixels of the small projection. */
internal enum class SpeechIntent { ACT, ANSWER, BOTH, UNSURE }

internal object VoiceRoute {
    private val action = Regex("""\b(ketuk|ketukkan|tekan|tekanin|klik|klikkan|pencet|pencetin|tap|buka|bukakan|jalankan|cari|carikan|pindah|geser|gulir|scroll|kembali|tutup|pilih|ketik|putar|naikkan|turunkan|zoom|seret|usap|hentikan)\b""")
    private val ask = Regex("""\b(jelaskan|sebutkan|bacakan|bacain|baca|beri tahu|kasih tau|kasih tahu|jawab|ceritakan|laporkan|bandingkan|rangkum|informasi|apa|berapa|siapa|kenapa|mengapa|bagaimana|gimana|di mana|dimana|kapan|artinya|tunjukkan caranya)\b""")
    private val negative = Regex("""\b(jangan|batal|batalkan|tidak usah|nggak usah|gak usah|ga usah|enggak usah|nggak jadi|tidak jadi|gak jadi|tanpa|simulasi|misalnya|contohnya|seandainya|kalau|jika)\b""")
    private val question = Regex("""^(cara|tolong jelaskan|apa|bagaimana|gimana|kenapa|mengapa|apakah|bisa jelaskan|di mana|dimana|kapan|kalau|jika)\b""")
    private fun normalize(raw: String) = raw.lowercase().trim().replace(Regex("""[,.!?]+"""), " ").replace(Regex("""\s+"""), " ").trim()
    fun classify(raw: String): SpeechIntent {
        MessageCommand.parse(raw)?.let { return if(it.ready)SpeechIntent.ACT else SpeechIntent.UNSURE }
        val s = normalize(raw)
        if (raw.trimEnd().endsWith("?") && action.containsMatchIn(s) && !ask.containsMatchIn(s))
            return SpeechIntent.ANSWER
        if (negative.containsMatchIn(s) || question.containsMatchIn(s)) return SpeechIntent.ANSWER
        val act = action.containsMatchIn(s)
        val answer = ask.containsMatchIn(s)
        return when {
            act && answer -> SpeechIntent.BOTH
            act -> SpeechIntent.ACT
            answer || raw.contains('?') -> SpeechIntent.ANSWER
            else -> SpeechIntent.UNSURE
        }
    }
    // A numeric accessibility ID alone cannot override an explicit visible name.
    private val separator = Regex("""[^\p{L}\p{N}]+""")
    fun labelMatches(request:String, label:String):Boolean {
        if(request.isBlank())return true
        fun canonical(s:String)=s.lowercase().replace(separator, " ").trim()
        val name=canonical(request)
        if(name.isEmpty())return request.trim()==label.trim()
        return (" "+canonical(label)+" ").contains(" "+name+" ")
    }

    // Only an unambiguous single tap can bypass a server-side round trip.
    private val visual = Regex("""(?:(?:tolong|coba|langsung|silakan|sky) )*(?:ketuk|ketukkan|tekan|tekanin|klik|klikkan|pencet|pencetin|tap)(?: (?:pakai koordinat|dengan koordinat|gunakan koordinat|koordinat|tombol|kotak|ikon|yang|berwarna|warna|warnanya|tombolnya|bagian|lingkaran|kartu|gambar|bintang))* (merah|biru|hijau|ungu|kuning|oranye|jingga|pink|toska)(?:nya)?(?: (?:itu|nya|sekarang|ya|dong|pakai koordinat|dengan koordinat|sekali))*""")
    fun color(raw:String): String? {
        if (raw.contains('?')) return null
        return visual.matchEntire(normalize(raw))?.groupValues?.get(1)?.replace("jingga","oranye")
    }
}

internal data class Spot(val x:Int, val y:Int, val w:Int, val h:Int) {
    fun closeTo(other: Spot, dt: Long): Boolean =
        abs(w-other.w) <= max(4,w/4) && abs(h-other.h) <= max(4,h/4) &&
        abs(x-other.x)+abs(y-other.y) <= max(8,dt.toInt()*2/3+5)
}
internal data class VisionFrame(val time:Long,val w:Int,val h:Int,val rgb:IntArray, val generation:Long=0) {
    fun at(x:Int,y:Int) = rgb[y*w+x]
    fun distance(a:Int,b:Int) = abs((a shr 16 and 255)-(b shr 16 and 255))+
        abs((a shr 8 and 255)-(b shr 8 and 255))+abs((a and 255)-(b and 255))
    fun changed(other:VisionFrame):Boolean {
        if(w!=other.w || h!=other.h || generation!=other.generation) return true
        var changed=0
        for(i in rgb.indices step 23) if(distance(rgb[i],other.rgb[i])>100 && ++changed>rgb.size/23/30) return true
        return false
    }
    fun compatible(other:VisionFrame) = w==other.w && h==other.h && generation==other.generation
    fun hue(p:Int):String? {
        val r=(p shr 16) and 255; val g=(p shr 8) and 255; val b=p and 255
        val hi=maxOf(r,g,b); val d=hi-minOf(r,g,b)
        if(hi<43 || d<32 || (hi<96 && d*100<hi*(if(b==hi)82 else 54)) || d*100<hi*38) return null
        val v=when(hi){r -> ((g-b)*60/d+360)%360;g->120+(b-r)*60/d;else->240+(r-g)*60/d}
        return when(v){in 0..13,in 342..359 ->"merah";in 14..41->"oranye";in 42..69->"kuning";in 70..166->"hijau";in 167..190->"toska";in 191..250->"biru";in 251..295->"ungu";else->"pink"}
    }
    /** Connected regions, not a hard-coded set of screen positions. Reject small icons,
     * large backgrounds, ambiguous duplicates and partially covered rectangles. */
    // One index per immutable capture. Preparing candidates never sends input.
    // Reuse only within this frame. The executor still checks the newest pair.
    private val spots by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { indexColors() }
    fun prepare(){ spots }
    fun locate(color:String):Spot? = spots[color]
    private fun indexColors():Map<String,Spot?> {
        val low=h*7/100*w
        val high=h*94/100*w
        val scratch=workspace.get()!!
        scratch.size(w*h)
        val mask=scratch.labels
        val q=scratch.queue
        for(i in low until high) mask[i]=hue(rgb[i])
        val found=HashMap<String,Spot?>()
        for(i in low until high){
            val color=mask[i]?:continue
            var l=w;var r=0;var t=h;var b=0;var end=1;var k=0
            q[0]=i;mask[i]=null
            while(k<end){
                val p=q[k++];val x=p%w;val y=p/w
                l=min(l,x);r=max(r,x);t=min(t,y);b=max(b,y)
                if(x>0 && mask[p-1]==color){mask[p-1]=null;q[end++]=p-1}
                if(x<w-1 && mask[p+1]==color){mask[p+1]=null;q[end++]=p+1}
                if(p-w>=low && mask[p-w]==color){mask[p-w]=null;q[end++]=p-w}
                if(p+w<high && mask[p+w]==color){mask[p+w]=null;q[end++]=p+w}
            }
            val bw=r-l+1;val bh=b-t+1
            if(t<=low/w || b>=high/w-1 || l==0 || r==w-1) continue
            if(bw<w/10 || bh<max(9,h/45) || bw>w*94/100 || bh>h/3 ||
                bw*bh<w*h/120 || end*100<bw*bh*68 || bw>bh*12) continue
            // Each interior quadrant must still contain the requested colour.
            var support=0
            for(a in 1..4) for(j in 1..4) if(hue(at(l+bw*a/5,t+bh*j/5))==color) support++
            if(support<11)continue
            found[color]=if(found.containsKey(color)) null else Spot((l+r)/2,(t+b)/2,bw,bh)
        }
        return found
    }
    private class Buffers {
        var labels=arrayOfNulls<String>(0)
        var queue=IntArray(0)
        fun size(n:Int){
            if(n>queue.size){labels=arrayOfNulls(n);queue=IntArray(n)}
        }
    }
    private companion object {
        val workspace=object:ThreadLocal<Buffers>(){override fun initialValue()=Buffers()}
    }
    /** Re-identify a textured patch around an old coordinate. Reject ambiguous or lost matches. */
    fun follow(old:VisionFrame, x:Int,y:Int):Pair<Int,Int>? {
        if(!compatible(old) || x !in 10 until w-10 || y !in 10 until h-10)return null
        val anchor=old.at(x,y)
        var texture=0
        for(dy in -9..9 step 3) for(dx in -9..9 step 3)
            if(distance(anchor,old.at(x+dx,y+dy))>72)texture++
        fun loss(cx:Int,cy:Int,limit:Int):Int{
            var score=0
            for(dy in -9..9 step 3) for(dx in -9..9 step 3){
                score+=min(240,distance(at(cx+dx,cy+dy),old.at(x+dx,y+dy)))
                if(score>limit)return score
            }
            return score
        }
        if(loss(x,y,520)<=520 && !changed(old))return x to y
        if(texture<6)return null
        var best=1750;var bx=-1;var by=-1
        val x0=max(10,x-w/6);val x1=min(w-11,x+w/6)
        val y0=max(10,y-h/3);val y1=min(h-11,y+h/3)
        for(cy in y0..y1)for(cx in x0..x1){
            val score=loss(cx,cy,best)
            if(score<best){best=score;bx=cx;by=cy}
        }
        if(bx<0)return TextureTrack.match(old,this,x,y,w/6,h/3)
        for(cy in y0..y1)for(cx in x0..x1){
            if(abs(cx-bx)+abs(cy-by)>9 && loss(cx,cy,best+380)<=best+380)return null
        }
        return bx to by
    }
}
internal object LiveMotion {
    data class Aim(val x:Int,val y:Int,val frame:VisionFrame, val velocity:Int)
    fun aim(a:VisionFrame,b:VisionFrame,color:String,now:Long):Aim? {
        val dt=b.time-a.time
        if(!b.compatible(a)||dt !in 8..180 || now-b.time !in 0..145)return null
        val old=a.locate(color)?:return null
        val p=b.locate(color)?:return null
        if(!p.closeTo(old,dt) || !TextureTrack.consistent(a,old,b,p))return null
        val lead=(now-b.time+46).coerceIn(0,95)
        fun extrapolate(v:Int,size:Int)=((v*lead)/dt).toInt().coerceIn(-size/2,size/2)
        val x=p.x+extrapolate(p.x-old.x,p.w)
        val y=p.y+extrapolate(p.y-old.y,p.h)
        if(x-p.w/2<1 || x+p.w/2>=b.w-1 || y-p.h/2<b.h*7/100 || y+p.h/2>=b.h*94/100)return null
        return Aim(x*1000/b.w,y*1000/b.h,b,((abs(p.x-old.x)+abs(p.y-old.y))*1000/dt).toInt())
    }
    fun retry(safe:Boolean, rejected:Boolean, fresh:Boolean, attempt:Int) =
        attempt==0 && safe && rejected && fresh
}
