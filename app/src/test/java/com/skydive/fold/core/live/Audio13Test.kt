package com.skydive.fold.core.live

import android.media.AudioDeviceInfo
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class Audio13Test {
    private fun audio(n:Int,signal:(Int)->Double):ByteArray {
        val out=ByteArray(n*2)
        repeat(n){i->
            val x=signal(i).roundToInt().coerceIn(-32768,32767)
            out[i*2]=x.toByte()
            out[i*2+1]=(x shr 8).toByte()
        }
        return out
    }
    private fun rms(a:ByteArray,from:Int,until:Int):Double {
        return sqrt((from until until).sumOf { i->
            val x=((a[i*2].toInt() and 255) or (a[i*2+1].toInt() shl 8)).toDouble()
            x*x
        }/(until-from))
    }
    @Test fun suppressesStationaryHumAndKeepsNewSpeechBand() {
        val input=audio(40000){i->2000*sin(2*PI*i*80/16000)+
            (if(i>=32000)6000*sin(2*PI*i*875/16000) else 0.0)}
        val output=input.copyOf()
        SpeechDenoiser().process(output,output.size)
        val hum=rms(output,18000,31000)/rms(input,18000,31000)
        val tone=rms(output,32512,35900)/rms(input,32512,35900)
        println("hum_db="+20*log10(hum)+" transient_db="+20*log10(tone))
        assertTrue(hum<.45)
        assertTrue(tone>.80)
    }
    @Test fun stationaryHiss(){
        val r=java.util.Random(57)
        val input=audio(48000){900*r.nextGaussian()}
        val output=input.copyOf()
        SpeechDenoiser().process(output,output.size)
        val ratio=rms(output,22000,48000)/rms(input,22000,48000)
        println("white_db="+20*log10(ratio))
        assertTrue(ratio<.85)
    }
    @Test fun causalAndIndependentOfReadSizes(){
        val input=audio(32000){if(it%333==0)32000.0 else 0.0}
        val expected=input.copyOf()
        SpeechDenoiser().process(expected,expected.size)
        assertEquals(512,expected.indexOfFirst { it.toInt()!=0 })
        val d=SpeechDenoiser()
        var start=0
        for(n in listOf(642,20,1800,200,61338)){
            val part=input.copyOfRange(start,start+n)
            d.process(part,n)
            assertArrayEquals(expected.copyOfRange(start,start+n),part)
            start+=n
        }
    }
    @Test fun noSyntheticActivityFromSilence(){
        val buf=ByteArray(1280)
        val filter=SpeechDenoiser()
        repeat(100){filter.process(buf,buf.size)}
        assertArrayEquals(ByteArray(1280),buf)
    }
    @Test fun distinguishShortNoisesFromSpeech(){
        val gate=SpeechActivity()
        assertFalse(gate.observe(.1f,false))
        assertFalse(gate.observe(.01f,false))
        assertFalse(gate.observe(.1f,true))
        assertFalse(gate.observe(.1f,false))
        assertFalse(gate.observe(.1f,false))
        assertTrue(gate.observe(.1f,false))
        repeat(90){gate.observe(.035f,false)}
        assertFalse(gate.observe(.035f,false))
    }
    @Test fun bluetoothCarRequiresEchoGate(){
        assertFalse(GeminiLiveEngine.bypassEchoGate(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP))
        assertFalse(GeminiLiveEngine.bypassEchoGate(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        assertTrue(GeminiLiveEngine.bypassEchoGate(AudioDeviceInfo.TYPE_WIRED_HEADPHONES))
    }
    @Test fun shortStutterGuard(){
        assertTrue(LiveSpeechPolicy.isShortReplyLoop("Maaf. Maaf. Maaf.","buka aplikasi"))
        assertTrue(LiveSpeechPolicy.isShortReplyLoop("Tidak bisa. Tidak bisa. Tidak bisa.","kirim pesan"))
        assertFalse(LiveSpeechPolicy.isShortReplyLoop("Maaf. Maaf. Maaf.","ulangi tiga kali"))
        assertFalse(LiveSpeechPolicy.isShortReplyLoop("Pesan belum terkirim.","apa statusnya"))
    }
    @Test fun everydayIndonesianAndNoFalseSubstitutions(){
        for(s in listOf("Tolong pencetin yang warna birunya","Klikkan tombolnya biru","tekanin yang biru dong"))
            assertEquals(QuickIntent.Visual("biru"),QuickIntent.parse(s))
        for(s in listOf("ketupat merah","ketik biru","pencet kirim","ga usah pencet biru","ketuk biru atau hijau","ketuk biru lalu bayar","ketuk biru?","gak jadi ketuk merah"))
            assertNull(QuickIntent.parse(s))
    }
}
