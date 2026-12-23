package com.skydive.fold.core.live

import org.junit.Assert.*
import org.junit.Test

class LiveMotionTest {
    private fun frame(t:Long, y:Int, color:Int = 0x115daa, dup:Boolean=false):VisionFrame {
        val rgb=IntArray(220*520){0xf3f3f3}
        for (row in y until y+24) for (col in 44..176){
            rgb[row*220+col]=color
            if (dup) rgb[(row+50)*220+col]=color
        }
        return VisionFrame(t,220,520,rgb)
    }
    @Test fun darkSurfacesAndFlexibleWordOrder() {
        assertEquals("biru",VoiceRoute.color("Ketuk pakai koordinat warna biru."))
        assertEquals("hijau",VoiceRoute.color("Ketuk dengan koordinat warna hijau"))
        assertEquals(SpeechIntent.ANSWER, VoiceRoute.classify("Ketuk biru?"))
        assertNotNull(LiveMotion.aim(frame(10,254,0x005535),frame(43,251,0x005535),"hijau",54))
        assertNull(frame(10,150,0x273a47).locate("biru"))
    }
    @Test fun neverTrustStaleElementIdOverExplicitName() {
        assertFalse(VoiceRoute.labelMatches("Hijau","Home"))
        assertFalse(VoiceRoute.labelMatches("Biru","Kebiruan"))
        assertFalse(VoiceRoute.labelMatches("Item 3","Item 30"))
        assertTrue(VoiceRoute.labelMatches("Hijau","Tombol HIJAU (aktif)"))
        assertTrue(VoiceRoute.labelMatches("","Kembali"))
    }
    @Test fun actionAndQuestion() {
        assertEquals(SpeechIntent.ACT, VoiceRoute.classify("Buka WhatsApp cari pesan Rendi"))
        assertEquals(SpeechIntent.ANSWER, VoiceRoute.classify("Bagaimana cara buka kamera?"))
        assertEquals(SpeechIntent.BOTH, VoiceRoute.classify("Buka kamera lalu jelaskan apa yang terlihat"))
        assertEquals(SpeechIntent.ANSWER, VoiceRoute.classify("Jangan ketuk merah"))
        assertEquals(SpeechIntent.UNSURE, VoiceRoute.classify("Hmm"))
    }
    @Test fun narrowCommandsOnly() {
        assertEquals("hijau",VoiceRoute.color("Ketuk kotak hijau pakai koordinat."))
        assertEquals("biru",VoiceRoute.color("Tolong klik tombol biru!"))
        for(s in listOf("Ketuk biru?","jangan tekan merah","ketuk merah dan kirim","klik ikon hijau dua kali","apa warna hijau","Biru"))
            assertNull(VoiceRoute.color(s))
    }
    @Test fun tracksAheadAndKeepsCenter() {
        val a = frame(100,300)
        val b = frame(140,292)
        val aim=LiveMotion.aim(a,b,"biru",158)!!
        assertEquals(500,aim.x)
        assertTrue(aim.y < 303000/520)
        assertEquals(200,aim.velocity)
    }
    @Test fun staleOrOccludedOrAmbiguous() {
        val a=frame(10,100)
        val b=frame(50,100)
        assertNull(LiveMotion.aim(a,b,"biru",230))
        assertNull(LiveMotion.aim(a,b.copy(generation=1),"biru",53))
        assertNull(LiveMotion.aim(a,frame(50,100,0xffe5bd),"biru",53))
        assertNull(LiveMotion.aim(a,frame(50,100,dup=true),"biru",53))
        assertNull(LiveMotion.aim(a,frame(50,230),"biru",53))
        assertNull(LiveMotion.aim(a,frame(50,28),"biru",53))
    }
    @Test fun stationaryColorAndControls() {
        for((h,c) in listOf(0x115daa to "biru",0xbf3345 to "merah",0x0e7657 to "hijau",0x7839b7 to "ungu")){
            assertNotNull(LiveMotion.aim(frame(30,300,h),frame(70,300,h),c,80))
        }
        assertNull(frame(10,250,0x103b50).locate("biru"))
    }
    @Test fun onlyRetryUnsentDispatch() {
        assertTrue(LiveMotion.retry(true,true,true,0))
        assertFalse(LiveMotion.retry(true,false,true,0))
        assertFalse(LiveMotion.retry(false,true,true,0))
        assertFalse(LiveMotion.retry(true,true,false,0))
        assertFalse(LiveMotion.retry(true,true,true,1))
    }
    @Test fun templateTracksTranslationButRefusesDuplicates() {
        fun pattern(frame:VisionFrame, y:Int){
            val random=java.util.Random(21)
            for(j in y-11..y+11) for(i in 89..111) frame.rgb[j*220+i]=random.nextInt(0xffffff)
        }
        val a=frame(20,350);val b=frame(50,350)
        pattern(a,200);pattern(b,174)
        assertEquals(100 to 174,b.follow(a,100,200))
        pattern(b,230)
        assertNull(b.follow(a,100,200))
    }
}
