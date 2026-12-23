package com.skydive.fold.core.live

import org.junit.Assert.*
import org.junit.Test

class Adaptive14Test {
    @Test fun recombineWithoutGuessing(){
        assertEquals("tolong ketuk tombol yang berwarna hijau",UtterancePolicy.complete("Tolong ketuk tombol.", "Yang berwarna hijau.",1200))
        assertNull(UtterancePolicy.complete("ketuk tombol", "bayar",800))
        assertNull(UtterancePolicy.complete("ketuk tombol", "jangan ketuk merah",800))
        assertNull(UtterancePolicy.complete("ketuk tombol", "biru",4000))
        assertNull(UtterancePolicy.complete("ketuk tombol", "merah?",500))
        assertNull(UtterancePolicy.complete("batal ketuk", "merah",500))
    }
    @Test fun semanticReadinessWithoutDurationBudget(){
        for(s in listOf("Ketuk merah.","Gulir ke bawah","Buka WhatsApp","Cari sandal hitam","Tolong ketuk tombol merah"))
            assertTrue(s,UtterancePolicy.ready(s))
        for(s in listOf("","Tolong ketuk tombol", "Batalkan","Buka","Ketik","Kirim pesan ke","Buka aplikasi","cari yang"))
            assertFalse(s,UtterancePolicy.ready(s))
    }
    @Test fun changesTargetOnlyOnExplicitSingleCorrection(){
        assertEquals(QuickIntent.Visual("ungu"),QuickIntent.parse("Tolong ketuk tombol merah. Koreksi, ketuk yang ungu."))
        assertNull(QuickIntent.parse("ketuk merah atau ketuk ungu"))
        assertNull(QuickIntent.parse("jangan ketuk merah, koreksi ketuk ungu"))
        assertNull(QuickIntent.parse("ketuk merah koreksi ketuk ungu lalu kirim"))
        assertNull(QuickIntent.parse("ketuk merah, ralat, ketuk ungu?"))
    }
    @Test fun partialAndNegative(){
        assertTrue(UtterancePolicy.unfinished("Tolong ketuk tombol."))
        assertNull(QuickIntent.parse("Tolong ketuk tombol"))
        assertEquals(QuickIntent.Visual("hijau"),QuickIntent.parse("Tolong ketuk tombol yang berwarna hijau"))
        assertTrue(UtterancePolicy.cancelled("Tolong ketuk biru, batal jangan ketuk apa pun"))
        assertNull(QuickIntent.parse("Tolong ketuk biru, batal jangan ketuk apa pun"))
    }
    @Test fun learnsSteadyNoiseWhileBoundaryOpen(){
        val b=SpeechBoundary()
        var rest=0
        repeat(90){
            val event=b.update(50+it*40L,.021f)
            if(event==SpeechBoundary.Event.FLUSH || event==SpeechBoundary.Event.DROP)b.clear()
            if(it>70 && event==SpeechBoundary.Event.SILENT)rest++
        }
        assertTrue(rest>=18)
        assertEquals(SpeechBoundary.Event.BEGIN,b.update(3650,.12f))
        for(i in 1..15)b.update(3650+40L*i,.12f)
        for(i in 1..3)assertEquals(SpeechBoundary.Event.CONTINUE,b.update(4250L+i*40,.019f))
        assertEquals(SpeechBoundary.Event.FLUSH,b.update(4410,.019f))
    }
    private fun frame(t:Long,dupe:Boolean=false,covered:Boolean=false):VisionFrame {
        val p=IntArray(140*240){0xffffff}
        fun draw(y:Int,c:Int){for(i in y until y+30) for(j in 32..104)p[140*i+j]=c}
        draw(64,if(covered)0x666666 else 0xc32232)
        draw(145,if(dupe)0xc32232 else 0x008937)
        return VisionFrame(t,140,240,p,4)
    }
    @Test fun precomputedIndexTracksColorsAndRejectsMultipleMatches(){
        val f=frame(100)
        f.prepare()
        assertNotNull(f.locate("merah"))
        assertNotNull(f.locate("hijau"))
        assertNull(f.locate("ungu"))
        assertNull(frame(144,true).locate("merah"))
        assertNotNull(f.locate("merah"))
    }
    @Test fun neverReuseAnOccludedTarget(){
        val a=frame(100);val b=frame(135)
        a.prepare();b.prepare()
        assertNotNull(LiveMotion.aim(a,b,"merah",154))
        assertNull(LiveMotion.aim(b,frame(170,covered=true),"merah",185))
        assertNull(LiveMotion.aim(a,b,"merah",560))
        assertNull(LiveMotion.aim(a,b.copy(generation=9),"merah",154))
    }
}
