package com.skydive.fold.core.live

import org.junit.Assert.*
import org.junit.Test

class Continuity15Test {
    private val c=CommandContext()
    @Test fun localFragmentsUseOnlyOneTarget(){
        assertTrue(c.accept("Tolong ke tuk tom bol","a",100,600).pending)
        assertTrue(c.accept("yang ber warna","a",1400,1800).pending)
        val result=c.accept("hi jau","a",2200)
        assertTrue(result.joined)
        assertEquals(QuickIntent.Visual("hijau"),QuickIntent.parse(result.text))
        assertFalse(c.accept("merah","a",2400).joined)
    }
    @Test fun labelsWorkAcrossPauses(){
        c.accept("tekan tombol","a",10)
        assertEquals(QuickIntent.Navigate("beranda"),QuickIntent.parse(c.accept("beranda","a",770).text))
    }
    @Test fun noAccidentalCommand(){
        for(s in listOf("ketupat merah","ketik merah","yang biru","ke tuk biru?","ja ngan ketuk ungu","batal ketuk merah","warna merah atau hijau"))
            assertNull(s,QuickIntent.parse(s))
    }
    @Test fun resetOnUnrelatedSpeech(){
        for(s in listOf("batal","jangan","ada apa?","nanti saja","musik","ketik")){
            c.accept("klik tombol","a",120)
            assertFalse(c.accept(s,"a",180).joined)
            assertFalse(c.accept("merah","a",340).joined)
        }
    }
    @Test fun failClosedAcrossAppOrSession(){
        c.accept("ketuk","a",10)
        assertFalse(c.accept("hijau","b",20).joined)
        c.accept("ketuk","a",30)
        c.clear()
        assertFalse(c.accept("ungu","a",70).joined)
        c.accept("ketuk",null,80)
        assertFalse(c.accept("merah",null,100).joined)
    }
    @Test fun contextExpiresWithoutExecuting(){
        c.accept("ketuk","a",500)
        c.accept("tombol","a",3100)
        assertFalse(c.accept("biru","a",3900).joined)
    }
    @Test fun allowOnlyUnambiguousSelfCorrection(){
        assertEquals(QuickIntent.Visual("ungu"),QuickIntent.parse("Ketuk merah, maksudku yang ungu."))
        assertNull(QuickIntent.parse("Maksudku yang ungu"))
        assertNull(QuickIntent.parse("Jangan ketuk merah, maksudku yang ungu"))
        assertNull(QuickIntent.parse("Ketik ketuk merah, maksudku yang ungu"))
    }
    @Test fun discardIsolatedPeaks(){
        val e=SpeechEvidence()
        assertFalse(e.accept(40,true))
        assertFalse(e.accept(80,false))
        assertFalse(e.accept(120,true))
        assertTrue(e.accept(160,true))
        assertFalse(e.accept(400,true))
    }
}
