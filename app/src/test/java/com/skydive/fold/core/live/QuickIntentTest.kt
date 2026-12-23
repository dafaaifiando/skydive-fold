package com.skydive.fold.core.live
import org.junit.Assert.*
import org.junit.Test

class QuickIntentTest {
    @Test fun harmlessOnly(){
        for(t in listOf("jangan ketuk biru","ketuk bayar","ketuk merah lalu kirim","ketuk hijau?","ketik hijau","biru","jangan gulir ke atas","coba ketuk biru dua kali","kalau ketuk merah","klik hapus"))assertNull(t,QuickIntent.parse(t))
    }
    @Test fun acceptsClearCommands(){
        assertEquals(QuickIntent.Visual("hijau"),QuickIntent.parse("KETUK PAKAI KOORDINAT WARNA HIJAU."))
        assertEquals(QuickIntent.Visual("ungu"),QuickIntent.parse("Ketuk ungu"))
        assertEquals(QuickIntent.Navigate("beranda"),QuickIntent.parse("Tekan tombol Beranda"))
        assertEquals(QuickIntent.Scroll(true),QuickIntent.parse("Gulir ke bawah"))
    }
    @Test fun localTokenBoundariesAndContext(){
        assertEquals(QuickIntent.Visual("biru"),QuickIntent.parse("▁KETUK▁BIRU"))
        assertNull(QuickIntent.parse("▁UNTUK▁BIRU"))
        assertNull(QuickIntent.parse("JANGAN KETUK UNGU"))
        assertNull(QuickIntent.parse("KETIK MERAH"))
        assertNull(QuickIntent.parse("KETUK HIJAU LALU HAPUS"))
        assertEquals(QuickIntent.Visual("biru"),QuickIntent.parse("Ketuk koordinat. Warna biru."))
    }
    @Test fun voiceGapDoesNotSplitSyllables(){
        val s=SpeechBoundary()
        assertEquals(SpeechBoundary.Event.BEGIN,s.update(120,.04f))
        for(i in 1L..4L)s.update(120+40*i,.02f)
        assertEquals(SpeechBoundary.Event.CONTINUE,s.update(360,.001f))
        s.update(400,.061f)
        assertEquals(SpeechBoundary.Event.CONTINUE,s.update(520,.001f))
        assertEquals(SpeechBoundary.Event.FLUSH,s.update(600,.001f))
        assertEquals(400L,s.lastVoiced)
    }
    @Test fun noiseSpikeDoesNotCount(){
        val s=SpeechBoundary()
        repeat(150){assertEquals(SpeechBoundary.Event.SILENT,s.update(200L+40*it,.0001f))}
        s.update(6700,.1f)
        assertEquals(SpeechBoundary.Event.DROP,s.update(6900,.001f))
    }
    private fun patch(y:Int,offset:Int=0,second:Boolean=false):VisionFrame{
        val a=IntArray(120*190){0x444444+offset}
        fun stamp(top:Int){
            val r=java.util.Random(111)
            for(i in -14..14)for(j in -14..14){
                val c=36+r.nextInt(150)
                a[(top+i)*120+52+j]=c*0x10101+offset
            }
        }
        stamp(y);if(second)stamp(139)
        return VisionFrame(80,120,190,a)
    }
    @Test fun shapeMatchIsIndependentOfBrightness(){
        assertEquals(52 to 76,TextureTrack.match(patch(89),patch(76,0x242424),52,89,25,55))
    }
    @Test fun occlusionAndDuplicateProtection(){
        val f=patch(89)
        assertNull(TextureTrack.match(f,patch(76,0,true),52,89,25,65))
        assertNull(TextureTrack.match(f,f.copy(rgb=IntArray(120*190)),52,89,25,65))
        assertNull(TextureTrack.match(f,patch(76).copy(generation=2),52,89,25,65))
    }
    @Test fun darkModeContrast(){
        assertEquals("hijau",patch(89).hue(0x225438))
        assertEquals("biru",patch(89).hue(0x001765))
        assertNull(patch(89).hue(0x273a47))
    }
}
