package com.skydive.fold.core.live

import org.junit.Assert.*
import org.junit.Test
class Classic169Test {
    private val chat=ChatState("com.whatsapp",9,"Contoh","")
    private val origin=WhatsAppRoute.Chat(chat.app,chat.title,null)
    private val input="Kirim ke Contoh aku pulang"
    private fun select(raw:String=input,typed:String?="aku pulang",contact:String="Contoh")=
        WhatsAppRoute.select(raw,origin,chat.copy(title=contact),null,null,1200,typed)
    @Test fun noDelimiter(){assertEquals("aku pulang",select()?.body)}
    @Test fun fullRecipient(){assertEquals("Dina Ayu",select("Kirim ke Dina Ayu aku pulang",contact="Dina Ayu")?.recipient)}
    @Test fun punctuation(){assertEquals("Aku pulang.",select("Kirim ke Contoh Aku pulang.")?.body)}
    @Test fun language(){assertEquals("wis teko buk",select("Kirim pesan ke Contoh wis teko buk","wis teko buk")?.body)}
    @Test fun shortRecipientDoesNotMatch(){assertNull(select("Kirim ke Contoh Dua aku pulang"))}
    @Test fun preserveSendBody(){assertNull(select(typed="saya pulang"))}
    @Test fun wrongName(){assertNull(select(contact="Budi"))}
    @Test fun blank(){assertNull(select(typed=""))}
    @Test fun noSpontaneousSend(){assertNull(select("Cari kirim ke Contoh aku pulang"))}
    @Test fun draftIsNotSend(){assertNull(select("Ketik pesan aku pulang"))}
    @Test fun bothToolsAgree(){
        assertEquals(select(),WhatsAppRoute.select(input,origin,chat,SpokenMessage.Reading("send","Contoh","aku pulang"),null,0,null))
    }
    @Test fun cancellationWins(){
        assertNull(WhatsAppRoute.select(input,origin,chat,null,SpokenMessage.Heard("batal",1190),1200,"aku pulang"))
    }
    @Test fun nextTurnWorks(){
        val recovery=ActionRecovery()
        assertTrue(recovery.retry(10,"MISSING_BOUNDARY"))
        assertFalse(recovery.retry(10,"READING_MISMATCH"))
        assertTrue(recovery.retry(11,"CHAT_UNAVAILABLE"))
        assertFalse(recovery.retry(10,"CHAT_UNAVAILABLE"))
        recovery.reset()
        assertTrue(recovery.retry(1,"DRAFT_SNAPSHOT"))
    }
    @Test fun noBlindRepeat(){
        for(s in listOf("DUPLICATE","EDITOR_UNCERTAIN","CONTACT_CHANGED","CANCELLED","DRAFT_EXISTS","INCOMPLETE")){
            assertFalse(ActionRecovery().retry(1,s))
            assertTrue(ActionRecovery.description(s).isNotBlank())
        }
    }
    @Test fun notifyIfSilent(){assertTrue(ActionRecovery.fallback(true,true,false,false))}
    @Test fun noInterrupt(){
        for(i in 0..15)assertEquals(i==3,ActionRecovery.fallback(i and 1!=0,i and 2!=0,i and 4!=0,i and 8!=0))
    }

    @Test fun localDraftAndLiveSend(){
        val c=MessageCommand.parse("Kirim pesan Halo")!!
        assertEquals(MessageCommand.Instruction.DRAFT,WhatsAppRoute.requestedDraft(c,null,
            SpokenMessage.Heard("ketik pesan Halo",300),450)?.instruction)
        assertNull(WhatsAppRoute.requestedDraft(c,null,SpokenMessage.Heard("ketik pesan Halo",300),4500))
    }
    @Test fun doNotPromoteDraft(){
        val c=MessageCommand.parse("Ketik pesan aku pulang")!!
        assertSame(c,WhatsAppRoute.requestedDraft(c,SpokenMessage.Reading("send","","aku pulang"),null,20))
    }
    @Test fun modelDraftKeepsLiteral(){
        val c=MessageCommand.parse("Kirim pesan Matur suwun")!!
        val out=WhatsAppRoute.requestedDraft(c,SpokenMessage.Reading("draft","","terima kasih"),null,20)!!
        assertEquals("Matur suwun",out.body)
        assertFalse(out.needsApproval)
    }
    @Test fun identicalDraftCanBeSentWhenRequested(){
        val filled=chat.copy(draft="aku pulang")
        assertNotNull(WhatsAppRoute.select(input,origin.copy(draft=filled.draft),filled,null,null,1,"aku pulang"))
        assertNull(WhatsAppRoute.select(input,origin,filled,null,null,1,"aku pulang"))
        val other=filled.copy(draft="berbeda")
        assertNull(WhatsAppRoute.select(input,origin.copy(draft=other.draft),other,null,null,1,"aku pulang"))
    }
}
