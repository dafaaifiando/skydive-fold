package com.skydive.fold.core.live

import kotlin.math.*

/**
 * Streaming mono PCM16, 16 kHz. A new instance per recording. No allocations per hop.
 * High-pass plus soft spectral subtraction with a rolling minimum of smoothed
 * power. Two overlapping sine windows sum to unity after analysis and synthesis.
 * One window of delay (16 ms), independent of AudioRecord read size.
 */
internal class SpeechDenoiser {
    private companion object { const val N=256; const val H=N/2 }
    private val re=DoubleArray(N)
    private val im=DoubleArray(N)
    private val rev=IntArray(N){Integer.reverse(it) ushr 24}
    private val win=DoubleArray(N){sin(PI*(it+.5)/N)}
    private val cosTable=DoubleArray(H){cos(2*PI*it/N)}
    private val sinTable=DoubleArray(H){sin(2*PI*it/N)}
    private val input=DoubleArray(N)
    private val tail=DoubleArray(H)
    private val output=DoubleArray(H)
    private val smooth=DoubleArray(H+1)
    private val gain=DoubleArray(H+1){1.0}
    private val minima=Array(5){DoubleArray(H+1){Double.POSITIVE_INFINITY}}
    private var pos=0
    private var frame=0
    private var last=0.0
    private var hp=0.0

    fun process(bytes:ByteArray, length:Int) {
        require(length in 0..bytes.size && length%2==0)
        var i=0
        while(i<length){
            val x=((bytes[i].toInt() and 255) or (bytes[i+1].toInt() shl 8)).toDouble()
            hp=.985*(x-last)+.970*hp
            last=x
            input[H+pos]=hp
            val y=output[pos].roundToInt().coerceIn(-32768,32767)
            bytes[i]=y.toByte()
            bytes[i+1]=(y shr 8).toByte()
            if(++pos==H){hop();pos=0}
            i+=2
        }
    }
    private fun hop(){
        for(i in 0 until N){re[i]=input[i]*win[i];im[i]=0.0}
        fft(false)
        // Each bucket spans 320 ms. Wait for enough history before applying gain.
        val bucket=minima[frame/40%minima.size]
        if(frame%40==0)bucket.fill(Double.POSITIVE_INFINITY)
        for(k in 0..H){
            val power=re[k]*re[k]+im[k]*im[k]
            smooth[k]=if(frame==0)power else .86*smooth[k]+.14*power
            bucket[k]=min(bucket[k],smooth[k])
            var low=bucket[k]
            for(b in minima)low=min(low,b[k])
            val noise=low*1.85
            val floor=if(k in 3..70).33 else .22
            val target=if(frame<40)1.0 else sqrt((1.0-noise/(1.0+.7*smooth[k]+.3*power)).coerceIn(floor*floor,1.0))
            // Open quickly for consonants and attenuate sustained noise gradually.
            gain[k]+=(target-gain[k])*(if(target>gain[k]).85 else .24)
            re[k]*=gain[k];im[k]*=gain[k]
            if(k in 1 until H){re[N-k]*=gain[k];im[N-k]*=gain[k]}
        }
        fft(true)
        for(i in 0 until H){
            output[i]=tail[i]+re[i]*win[i]/N
            tail[i]=re[i+H]*win[i+H]/N
            input[i]=input[i+H]
        }
        frame++
    }

    private fun fft(inverse:Boolean){
        for(i in 0 until N){
            val j=rev[i]
            if(j<=i)continue
            val a=re[i];re[i]=re[j];re[j]=a
            val b=im[i];im[i]=im[j];im[j]=b
        }
        var half=1
        while(half<N){
            val stride=H/half
            var base=0
            while(base<N){
                for(j in 0 until half){
                    val k=j*stride
                    val c=cosTable[k];val s=if(inverse)sinTable[k] else -sinTable[k]
                    val a=base+j;val b=a+half
                    val r=re[b]*c-im[b]*s;val v=im[b]*c+re[b]*s
                    re[b]=re[a]-r;im[b]=im[a]-v
                    re[a]+=r;im[a]+=v
                }
                base+=2*half
            }
            half*=2
        }
    }
}
