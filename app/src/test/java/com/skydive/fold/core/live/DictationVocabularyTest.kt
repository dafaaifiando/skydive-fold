package com.skydive.fold.core.live
import org.junit.Assert.*
import org.junit.Test
class DictationVocabularyTest {
    private val tokens=setOf("▁A","KU","▁WI","S","▁TE","KA","N","▁MA","▁KIRIM","▁PESAN")
    @Test fun unorderedHints() {
        val hints=DictationVocabulary.build("aku wis tekan mas",tokens)
        assertEquals("▁A KU/▁MA S/▁TE KA N/▁WI S",hints)
        assertEquals(hints,DictationVocabulary.build("mas WIS wis aku tekan",tokens))
    }
    @Test fun verbNotBiased(){
        assertEquals("",DictationVocabulary.build("kirim pesan",tokens))
    }
    @Test fun rejectUnknownTokens(){
        assertEquals("▁A KU",DictationVocabulary.build("aku /12345:zoz",tokens))
    }
}
