package com.skydive.fold.core.live

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MessageCommandTest {
    private fun parse(raw:String)=requireNotNull(MessageCommand.parse(raw))
    @Test fun punctuationBelongsToBody(){
        val input="""Kirim pesan "Wis tekan omah, Mas?"."""
        assertEquals("Wis tekan omah, Mas?",parse(input).body)
        assertNull(parse(input).recipient)
        assertEquals(SpeechIntent.ACT,VoiceRoute.classify(input))
        assertEquals(ReplyPolicy.Mode.SILENT,ReplyPolicy.classify(input))
        assertTrue(UtterancePolicy.ready(input))
        assertNull(QuickIntent.parse(input))
    }
    @Test fun preserveSpelling(){
        for(command in listOf("kirim pesan","krim pesan","kirimkan pesan","kirimno pesen","tulung kirimno pesen")){
            val input="$command aku wis tekan mas"
            assertEquals("aku wis tekan mas",parse(input).body)
            assertEquals(SpeechIntent.ACT,VoiceRoute.classify(input))
        }
    }
    @Test fun nameIsNotBody(){
        for(raw in listOf("Kirim pesan ke Dina Uji: Wis tekan durung?",
            "Tulung kirimno pesen nang Dina Uji, Wis tekan durung?",
            "Kirim WA ke Dina Uji bilang Wis tekan durung?",
            "Kirim ke Dina Uji “Wis tekan durung?”",
            "Kirim pesan kepada Dina Uji isinya Wis tekan durung?",
            "Kirim pesan ke Dina Uji, bilang Wis tekan durung?")){
            val m=parse(raw)
            assertEquals(raw,"Dina Uji",m.recipient)
            assertEquals(raw,"Wis tekan durung?",m.body)
        }
    }
    @Test fun commandLikeTextIsLiteral(){
        for(body in listOf("Batal","Jangan ketuk merah","Ketuk hijau","Stop mendengarkan","Di mana kamu?",
            "Besok ketemu jam 07:15, ya!","Ojo lali 😄","Gimana? Aku OTW.","Pesen  2 tahu")){
            val raw="Kirim pesan \"$body\"."
            assertTrue(raw,UtterancePolicy.ready(raw))
            assertEquals(body,parse(raw).body)
            assertNull(LiveSpeechPolicy.parseStopListeningCommand(raw))
            assertFalse(ReplyPolicy.cancelOnly(raw))
            assertNull(QuickIntent.parse(raw))
        }
    }
    @Test fun neverGuess(){
        for(raw in listOf("Kirim pesan","Kirim pesan ke","Kirim pesan ke Dina Uji",
            "Kirim pesan ke Dina dan Budi: hai","Kirim pesan ke dia: hai",
            "Kirim pesan ke Dina:","Kirim pesan \"Halo","Kirim pesan \"ok\" batal",
            "Kirim pesan baiklah jangan dikirim","Kirim pesan batal")){
            assertFalse(raw,parse(raw).ready)
            assertFalse(raw,UtterancePolicy.ready(raw))
        }
    }
    @Test fun questionsAndOtherActions(){
        for(raw in listOf("Bagaimana cara kirim pesan ke Dina?", "Jangan kirim pesan", "Baca pesan terakhir",
            "Cari pesan Rendi","Kirim uang ke Dina", "Berapa ongkos kirim pesan ini?", "Apakah tadi kamu kirim pesan?")){
            assertNull(raw,MessageCommand.parse(raw))
        }
    }
    @Test fun draftDoesNotAuthorizeSending(){
        val d=parse("Ketik pesan Apa kabar?")
        assertFalse(d.needsApproval)
        val state=ChatState("app",1,"Dina",d.body)
        assertFalse(MessagePlan(d,state).approve(state,true))
    }
    @Test fun staleConversationAndDraftAreRejected(){
        val m=parse("Kirim pesan ke Dina: OTW")
        val chat=ChatState("app",1,"Dina","")
        val valid=chat.copy(draft="OTW")
        for(state in listOf(valid.copy(window=2),valid.copy(app="lain"),valid.copy(title="Dina 2"),
            valid.copy(draft="OTW!"),valid.copy(draft=""),valid.copy(title=""))){
            assertFalse(MessagePlan(m,chat).approve(state,true))
        }
        val p=MessagePlan(m,chat)
        assertTrue(p.approve(valid,true))
        assertFalse(p.approve(valid,true))
        val cancelled=MessagePlan(m,chat)
        assertFalse(cancelled.approve(valid,false))
        assertFalse(cancelled.approve(valid,true))
    }
    private class Fake(var state:ChatState):ChatEditor {
        var invoked=false
        var staged=0
        override suspend fun conversation()=state
        override suspend fun stage(plan:MessagePlan):Boolean {
            staged++
            state=state.copy(draft=plan.command.body)
            return true
        }
        override suspend fun sendReviewed(plan:MessagePlan,approved:Boolean):Boolean {
            invoked=true
            return plan.approve(state,approved)
        }
    }
    @Test fun rejectBeforeWriting()=runBlocking {
        val m=parse("kirim pesan ke Dina: Aman?")
        for(c in listOf(ChatState("app",2,"Dina","lama"),ChatState("app",2,"Andi",""))){
            val e=Fake(c)
            MessageFlow.run(m,e,{true}){error("no review")}
            assertEquals(0,e.staged)
            assertFalse(e.invoked)
        }
    }
    @Test fun rejectAfterReview()=runBlocking {
        val m=parse("kirim pesan aku wis tekan mas")
        val e=Fake(ChatState("app",2,"Dina",""))
        val result=MessageFlow.run(m,e,{true}){false}
        assertEquals(MessageFlow.Result.CANCELLED,result)
        assertEquals(m.body,e.state.draft)
        assertFalse(e.invoked)
    }
}
