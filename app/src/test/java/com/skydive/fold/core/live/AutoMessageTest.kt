package com.skydive.fold.core.live

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AutoMessageTest {
    private val mine=ChatState("com.whatsapp",33,"Saya","",true)
    private val other=ChatState("com.whatsapp",34,"Dina Uji","")
    private val body="aku wis tekan mas"
    private val raw="Kirim pesan $body"
    private fun can(input:String,chat:ChatState=mine,expected:String?=null):Boolean {
        val m=MessageCommand.parse(input)?:return false
        return AutoMessage.eligible(input,m,chat,expected)
    }
    @Test fun ownChat(){ assertTrue(can(raw)); assertTrue(can("Kirim pesan Aku wis tekan mas.",mine,body)) }
    @Test fun identifiedRecipient(){
        assertTrue(can("Kirim pesan ke Dina Uji bilang wis tekan?",other))
        assertFalse(can("Kirim pesan ke Dina bilang hai",other))
        assertFalse(can("Kirim pesan ke Dina Uji bilang hai",mine))
        assertFalse(can(raw,other))
    }
    @Test fun differentApplication(){ assertFalse(can(raw,mine.copy(app="com.example.notes"))) }
    @Test fun neverUseModelPayload(){
        assertFalse(AutoMessage.eligible(raw,MessageCommand.parse("Kirim pesan sesuatu")!!,mine))
        assertFalse(can("Kirim pesan wis tekan omah mas",mine,body))
        assertFalse(can("Kirim pesan ke Dina Uji bilang $body",other,body))
    }
    @Test fun oldDraftIsOffLimits(){
        assertFalse(can(raw,mine.copy(draft="draf")))
        assertFalse(can(raw,mine.copy(draft=body)))
    }
    @Test fun draftAndCancel(){
        for(t in listOf("Ketik pesan $body","Tulis pesan $body","krim pesan $body","Kirim pesan","Kirim saja",
            "Kirim pesan ke dia: ya","Kirim pesan ojo dikirim","Kirim pesan $body batal","Kirim pesan oke dan",
            "Kirim pesan besok, ralat lusa","Jangan kirim pesan halo","Kirim pesan ke Dina Uji","Kirim pesan kirim pesan"))assertFalse(t,can(t))
    }
    @Test fun selfMarker(){
        for(t in listOf("(Anda)","Nomor (You)","Kirim pesan ke diri sendiri","Message yourself"))assertTrue(AutoMessage.selfStatus(t))
        for(t in listOf("kontak Anda","(Anda) online","","Ada"))assertFalse(AutoMessage.selfStatus(t))
    }
    @Test fun splitOnlyIfSelfCheckMatches(){
        val check=SelfMessageCheck(body,mine)
        check.transcript("Kirim pesan",1,1000)
        assertEquals(raw,check.transcript(body,2,2635))
        check.transcript("Kirim pesan",3,3000)
        assertEquals("beda",check.transcript("beda",4,3150))
        check.transcript("Kirim pesan",5,3450)
        assertEquals(body,check.transcript(body,6,5700))
    }
    @Test fun suppressDuplicateOnlyWithinOneCommand(){
        val attempts=MessageAttempt()
        assertTrue(attempts.claim(1))
        assertFalse(attempts.claim(1))
        assertTrue(attempts.claim(2))
        assertFalse(attempts.claim(1))
    }
    @Test fun guardChangesBeforeClick(){
        val plan=MessagePlan(MessageCommand.parse(raw)!!,mine)
        assertEquals(MessagePlan.Step.HOLD,plan.step(mine.copy(draft=body,self=false)))
        assertEquals(MessagePlan.Step.HOLD,plan.step(mine.copy(draft=body,window=35)))
        assertEquals(MessagePlan.Step.HOLD,plan.step(mine.copy(draft=body,title="Lain")))
        assertEquals(MessagePlan.Step.HOLD,plan.step(mine.copy(draft="salah")))
    }
    private class Fake(var active:ChatState,val swap:Boolean):ChatEditor {
        var writes=0
        var clicks=0
        override suspend fun conversation()=active
        override suspend fun stage(plan:MessagePlan):Boolean {
            writes++; active=active.copy(draft=plan.command.body);return true
        }
        override suspend fun sendReviewed(plan:MessagePlan,approved:Boolean):Boolean {
            if(swap)active=active.copy(self=false)
            if(!plan.approve(active,approved))return false
            clicks++
            return true
        }
    }
    @Test fun automaticFlow()=runBlocking {
        for(swap in listOf(false,true)){
            val f=Fake(mine,swap)
            val result=MessageFlow.run(MessageCommand.parse(raw)!!,f,{true}){can(raw,mine,body)}
            assertEquals(if(swap)MessageFlow.Result.NOT_VERIFIED else MessageFlow.Result.CLICKED,result)
            assertEquals(1,f.writes);assertEquals(if(swap)0 else 1,f.clicks);assertEquals(body,f.active.draft)
        }
    }
    @Test fun draftOnly()=runBlocking{
        val f=Fake(mine,false)
        val result=MessageFlow.run(MessageCommand.parse("Ketik pesan $body")!!,f,{true}){error("No approval for draft")}
        assertEquals(MessageFlow.Result.DRAFT,result)
        assertEquals(0,f.clicks)
    }
}
