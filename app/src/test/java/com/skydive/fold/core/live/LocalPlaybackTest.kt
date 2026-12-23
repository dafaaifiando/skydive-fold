package com.skydive.fold.core.live

import org.junit.Assert.*
import org.junit.Test

class LocalPlaybackTest {
    private val sound = mutableListOf<Int>()
    private val events = mutableListOf<String>()
    private val gate = LocalPlayback({ sound.add(it.first().toInt()) }, { mode,_,_ -> events.add(mode) })
    private val tap = listOf("tap_element" to null)
    private val ok = listOf("Ketuk 'item' -> OK.\nIzin gagal login")
    private fun arm(text: String = "Tekan mulai dan ketuk kata yang akan muncul di layar") =
        gate.afterTools(1, text, tap, ok)
    private fun voice(i: Int = 1) = gate.pcm(1, byteArrayOf(i.toByte()))
    @Test fun successRemainsSilent() {
        arm(); voice(); gate.transcript(1,"Sudah selesai."); voice(2); gate.complete(1)
        assertTrue(sound.isEmpty()); assertEquals(listOf("review","quiet"),events)
    }
    @Test fun ordinaryQuestionNeverWaits() {
        arm("Buka lalu bacakan pesan ini"); voice(); assertEquals(listOf(1),sound)
    }
    @Test fun mixedRequestsStayAudible() {
        val requests=listOf("Ketuk lalu berapa harganya","Buka dan jelaskan", "Bukak terus wacakno", "Lalu opo isine", "Press then tell me")
        for(t in requests){ arm(t);voice() }
        assertEquals(requests.size,sound.size)
    }
    @Test fun standaloneQuestionPasses() {
        voice(); gate.complete(1); assertEquals(listOf(1),sound)
    }
    @Test fun clarificationReplaysPrefixInOrder() {
        arm(); voice(); gate.transcript(1,"Sudah saya buka"); voice(2)
        gate.transcript(1,"Sudah saya buka. Pilih yang mana?"); voice(3); gate.complete(1)
        assertEquals(listOf(1,2,3),sound)
    }
    @Test fun failedActionPassesImmediately() {
        for(r in listOf("Gagal ketuk","UI_TREE_UPDATED: target","ACTION_BLOCKED","DISPATCH_REJECTED","TARGET_MOVED","Periksa status di chat.")){
            gate.afterTools(1,"Klik",tap,listOf(r)); voice()
        }
        assertEquals(6,sound.size)
    }
    @Test fun mixedToolsKeepSpeech() {
        gate.afterTools(1,"Klik",tap+("inspect_screen" to null),ok+"OK");voice()
        assertEquals(listOf(1),sound)
    }
    @Test fun neverMuteWithoutTranscript() {
        arm();voice();gate.complete(1);assertEquals(listOf(1),sound)
    }
    @Test fun interruptionDropsOldAudio() {
        arm();voice();gate.clear();gate.pcm(2,byteArrayOf(2));assertEquals(listOf(2),sound)
    }
    @Test fun warningBeforePcmPasses() {
        arm();gate.transcript(1,"Saya butuh izin");voice();assertEquals(listOf(1),sound)
    }
    @Test fun memoryBoundReleasesAudio() {
        arm();voice();gate.pcm(1,ByteArray(384000));assertEquals(listOf(1,0),sound)
    }
    @Test fun nextTurnNotAffected() {
        arm("lagi");gate.transcript(1,"Berhasil");voice();gate.complete(1)
        gate.pcm(2,byteArrayOf(2));assertEquals(listOf(2),sound)
    }
    @Test fun staleResultsCannotMuteNewTurn() {
        arm();voice();gate.pcm(2,byteArrayOf(2));gate.complete(1)
        assertEquals(listOf(2),sound)
    }
    @Test fun secondActionDoesNotFlushOldSpeechToSpeaker() {
        arm();voice();arm("lagi");voice(2);gate.transcript(1,"Gagal")
        assertEquals(listOf(2),sound)
    }
    @Test fun multipleToolsRequireAllPositiveResults() {
        gate.afterTools(1,"Ketuk dua tombol",tap+tap,ok+"Gagal");voice()
        assertEquals(listOf(1),sound)
    }
}
