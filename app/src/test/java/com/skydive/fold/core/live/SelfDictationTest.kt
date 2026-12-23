package com.skydive.fold.core.live

import org.junit.Assert.*
import org.junit.Test

class SelfDictationTest {
    private val mine=ChatState("com.whatsapp",34,"Self","",true)
    private val check=SelfMessageCheck("aku wis tekan mas",mine)
    private val decoder=SelfDictation(check)
    private val raw="kirim pesan aku wis tekan mas"
    @Test fun localOutput(){ assertEquals(raw,decoder.accept("KIRIM PESAN AKUWIS TEKAN MAS",1)) }
    @Test fun noSubstitution(){
        for(t in listOf("aku wes tekan mas","aku wis tekan mbak","aku wis tekan","wis aku tekan mas","aku wis tekan mas lagi"))
            assertNull(decoder.accept("kirim pesan $t",10))
    }
    @Test fun noImplicitVerb(){
        for(t in listOf("aku wis tekan mas","ketik pesan aku wis tekan mas","jangan $raw","$raw batal","$raw? jangan","$raw ralat","$raw dan"))
            assertNull(decoder.accept(t,5))
    }
    @Test fun split(){
        assertNull(decoder.accept("Kirim",1))
        assertNull(decoder.accept("pesan aku",800))
        assertEquals(raw,decoder.accept("wis tekan mas",2200))
    }
    @Test fun timeOut(){
        decoder.accept("kirim pesan",200)
        assertNull(decoder.accept("aku wis tekan mas",2600))
    }
    @Test fun cancelled(){
        decoder.accept("kirim pesan",200)
        decoder.accept("jangan",500)
        assertNull(decoder.accept("aku wis tekan mas",780))
    }
    @Test fun noOtherChat(){
        for(origin in listOf(mine.copy(self=false),mine.copy(app="com.other"),mine.copy(draft="old"))){
            assertNull(SelfDictation(SelfMessageCheck(check.expected,origin)).accept(raw,1))
        }
    }
    @Test fun otherWords(){
        val d=SelfDictation(SelfMessageCheck("aku di jalan",mine))
        assertEquals("kirim pesan aku di jalan",d.accept("kirim pesan aku dijalan",100))
        assertNull(d.accept(raw,200))
    }
    @Test fun oneShot(){check.consumed=true;assertNull(decoder.accept(raw,50))}
    @Test fun dictationPause(){
        val b=SpeechBoundary(360L)
        for(i in 0L..6L)b.update(i*40+10,.075f)
        for(i in 7L..14L)assertEquals(SpeechBoundary.Event.CONTINUE,b.update(i*40+10,0f))
        assertEquals(SpeechBoundary.Event.FLUSH,b.update(610,0f))
    }
}
