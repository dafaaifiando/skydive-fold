package com.skydive.fold.core.live

import org.junit.Assert.*
import org.junit.Test

class SpokenMessageTest {
    private val me=ChatState("com.whatsapp",2,"Saya","",true)
    private val friend=ChatState("com.whatsapp",3,"Nia Sari","")
    private fun heard(text:String)=SpokenMessage.Heard(text,300L)
    private fun reading(text:String,who:String="")=SpokenMessage.Reading("send",who,text)
    private val voice="Kirim pesan Besok jam lima."
    @Test fun agreesAcrossDecoders(){
        val proposal=SpokenMessage.decide(voice,me,null,heard("kirim pesan besok jam lima"),600)
        assertEquals("Besok jam lima.",proposal?.command?.body)
    }
    @Test fun noNewContent(){
        assertNull(SpokenMessage.decide(voice,me,reading("Besok jam tujuh"),null,600))
        assertNull(SpokenMessage.decide(voice,me,reading("Besok jam lima"),heard("Kirim pesan besok jam tujuh"),600))
    }
    @Test fun modelNotPermission(){
        assertNull(SpokenMessage.decide("Aku arep bali",me,reading("Aku arep bali"),null,700))
        assertNull(SpokenMessage.decide("Ketik pesan halo",me,reading("halo"),null,700))
        assertNull(SpokenMessage.decide(voice,me,null,null,700))
    }
    @Test fun canSplitNameWithoutSpecificPhrasing(){
        val result=SpokenMessage.decide("Kirim pesan ke Nia Sari Aku durung mulih",friend,
            reading("aku durung mulih","nia sari"),null,500)
        assertEquals("Aku durung mulih",result?.command?.body)
        assertEquals("Nia Sari",result?.command?.recipient)
    }
    @Test fun wrongContact(){
        assertNull(SpokenMessage.decide("Kirim pesan ke Nia Sari aku mulih",friend,reading("aku mulih","Nia"),null,600))
        assertNull(SpokenMessage.decide("Kirim pesan ke Nia Sari aku mulih",me,reading("aku mulih","Nia Sari"),null,600))
    }
    @Test fun staleEvidence(){
        assertNull(SpokenMessage.decide(voice,me,null,heard(voice),4000))
    }
    @Test fun localCancellation(){
        assertNull(SpokenMessage.decide(voice,me,reading("Besok jam lima"),heard("batal"),500))
        assertNull(SpokenMessage.decide(voice,me,reading("Besok jam lima"),heard("ketik pesan besok jam lima"),500))
    }
    @Test fun uncertain(){
        for(intent in listOf("draft","cancel","uncertain","")){
            assertNull(SpokenMessage.decide(voice,me,reading("Besok jam lima").copy(intent=intent),heard(voice),600))
        }
    }
    @Test fun newBodies(){
        for (who in listOf("Puji","Rina Utami","Mas Ari","Devi"))for(body in listOf("Aku wis tekan","Kenapa tadi?","Kowe neng endi","Jam 19.20","Tunggu sebentar","Otw nang omah")){
            val result=SpokenMessage.decide("Kirim pesan ke $who bilang $body",friend.copy(title=who),reading(body,who),null,600)
            assertEquals(body,result?.command?.body)
        }
    }
}
