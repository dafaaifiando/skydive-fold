package com.skydive.fold.core.live

import org.junit.Assert.assertEquals
import org.junit.Test

class WhatsAppDraftTest {
    private val hint="Ketik pesan"
    private fun value(text:String=hint,voice:Boolean=true,send:Boolean=false,start:Int=0,end:Int=start) =
        WhatsAppDraft.value(text,false,voice,send,start,end)

    @Test fun standardFields() {
        assertEquals("",WhatsAppDraft.value("Type a message",true,false,false,-1,-1))
        assertEquals("",value("",voice=false))
    }
    @Test fun unlabeledWhatsAppHint() {
        assertEquals("",value())
        assertEquals("",value(start=-1))
    }
    @Test fun literalMessageIsPreserved() {
        assertEquals(hint,value(send=true))
        assertEquals(hint,value(voice=false))
        assertEquals(hint,value(voice=false,send=true))
        assertEquals(hint,value(start=hint.length))
        assertEquals(hint,value(start=0,end=hint.length))
        assertEquals(hint,value(start=-1,end=0))
    }
    @Test fun preserveDraftVerbatimEvenWithStaleControls() {
        for(text in listOf("aku wis tekan mas","Ketik pesan ","ketik pesan","Ketik pesan!","Pesan","  ","\n","😊"))
            assertEquals(text,value(text))
    }
    @Test fun hintDoesNotMasqueradeAsTheRequestedDraft() {
        val state=ChatState("com.whatsapp",1,"Contoh",value())
        val plan=MessagePlan(requireNotNull(MessageCommand.parse("Kirim pesan Ketik pesan")),state)
        assertEquals(MessagePlan.Step.WRITE,plan.step(state))
        assertEquals(MessagePlan.Step.REVIEW,plan.step(state.copy(draft=value(send=true))))
        assertEquals(MessagePlan.Step.HOLD,plan.step(state.copy(draft=value("draf lain"))))
    }
}
