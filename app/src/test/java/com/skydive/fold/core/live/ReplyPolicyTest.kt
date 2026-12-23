package com.skydive.fold.core.live

import org.junit.Assert.*
import org.junit.Test

class ReplyPolicyTest {
    @Test fun scenarios(){
        val rows=checkNotNull(javaClass.getResourceAsStream("/response-id.tsv")).bufferedReader().readLines()
        val unique=mutableSetOf<String>()
        val errors=mutableListOf<String>()
        for(row in rows){
            val (expected,topic,samples)=row.split('\t')
            for(input in samples.split('|')){
                assertTrue(unique.add(input))
                val mode=ReplyPolicy.classify(input)
                if(mode.name!=expected)errors.add("$topic | $input → $mode, expected $expected")
            }
        }
        assertTrue(unique.size>=190)
        assertTrue(errors.joinToString("\n"),errors.isEmpty())
    }
    @Test fun cancellationNeverComesFromLiteral(){
        assertFalse(ReplyPolicy.cancelOnly("Ketik jangan ketuk biru"))
        assertFalse(ReplyPolicy.cancelOnly("Cari cara batal kirim"))
        assertFalse(ReplyPolicy.cancelOnly("Jangan buka, tapi sebutkan namanya"))
        assertTrue(ReplyPolicy.cancelOnly("Tolong ketuk tombol biru, batal, jangan ketuk apa pun"))
    }
    @Test fun discardRepeatAndStaleTap(){
        val t=TapOnce()
        assertTrue(t.claim(1));assertFalse(t.claim(1))
        assertTrue(t.claim(2));assertFalse(t.claim(1));assertFalse(t.claim(2))
        t.reset()
        assertTrue(t.claim(1))
    }
}
