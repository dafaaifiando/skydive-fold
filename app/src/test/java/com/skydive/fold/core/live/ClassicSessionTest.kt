package com.skydive.fold.core.live

import org.junit.Assert.*
import org.junit.Test

class ClassicSessionTest {
    private val wa = "com.whatsapp"
    private val friend=ChatState(wa,2,"Dina","")
    @Test fun ordinarySpeechRemainsWithGemini(){
        for (utterance in listOf("Apa isi pesan terakhir?", "Isi pesan terakhir apa?", "Pesan terakhir dari siapa?",
            "Buka WhatsApp tanpa bicara", "Buka WhatsApp baca pesan terakhir", "Wacanen chat iki",
            "Cari sepatu tanpa tali", "Kalau sudah muncul ketuk Lanjut", "Ketik jangan lupa beli roti",
            "Ketuk tombol apa yang ada di layar", "Buka Tokopedia dan cari sepatu")) {
            assertNull(utterance,ClassicSession.message(utterance,wa,wa))
            val result=ClassicSession.context(utterance,"inspect","hasil")
            assertTrue(utterance,utterance in result && result.endsWith("hasil"))
        }
    }
    @Test fun otherAppsAndChangedWindows(){
        for(app in listOf("com.android.notes","org.telegram","com.android.chrome",null)){
            assertNull(ClassicSession.message("Tulis pesan di Catatan",app,app))
            assertNull(ClassicSession.message("Kirim pesan halo",app,wa))
            assertNull(ClassicSession.message("Kirim pesan halo",wa,app))
        }
        assertNotNull(ClassicSession.message("Kirim pesan halo",wa,wa))
        assertFalse(ClassicSession.messageTool("inspect_screen"))
        assertFalse(ClassicSession.messageTool("scroll_and_find"))
    }
    @Test fun literalNegationRemainsInPayload(){
        for (body in listOf("jangan lupa makan","ojo lali mangan","tunda rapat besok","aku OTW")) {
            val input="Kirim pesan ke Dina bilang $body"
            val parsed=SpokenMessage.decide(input,friend,SpokenMessage.Reading("send","Dina",body),null,100)
            assertEquals(body,body,parsed?.command?.body)
        }
    }
    @Test fun realRevocationRemainsEffective(){
        for(body in listOf("jangan kirim","ojo dikirim","makan dulu batal","sebentar, ralat","halo jangan dikirim")) {
            val input="Kirim pesan ke Dina bilang $body"
            assertNull(body,SpokenMessage.decide(input,friend,SpokenMessage.Reading("send","Dina",body),null,100))
        }
    }
    @Test fun neverInferTapDelivery(){
        assertTrue(ClassicSession.needsRefresh("DISPATCH_REJECTED"))
        assertTrue(ClassicSession.needsRefresh("TARGET_MOVED_OFFSCREEN: item"))
        assertTrue(ClassicSession.needsRefresh("ACTION_BLOCKED_VISUAL: (target_moved)"))
        for(r in listOf("OK","Gagal ketuk","ACTION_CANCELLED_BY_USER: x","ACTION_BLOCKED_VISUAL: (risk)"))
            assertFalse(r,ClassicSession.needsRefresh(r))
    }
    @Test fun onlyMessageClaimIsSingleUse(){
        val g=MessageAttempt()
        assertTrue(g.claim(7))
        assertFalse(g.claim(7))
        assertFalse(g.claim(5))
        assertTrue(g.claim(8))
        g.reset()
        assertTrue(g.claim(1))
    }
    @Test fun aFreshLookDoesNotEraseGoal(){
        val h=TaskHistory()
        h.record(1,"tap_element","Ketuk -> OK",true)
        val text=ClassicSession.context("buka lalu cari",h.record(1,"inspect_screen","",false),"item")
        assertTrue("tap_element=accepted" in text && "buka lalu cari" in text)
        assertFalse("tap_element" in h.record(2,"inspect_screen","",false))
    }
}
