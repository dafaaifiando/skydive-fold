package com.skydive.fold.core.live

/** Evidence for opening an unsolicited audio turn only. Does not crop microphone PCM.
 * Use a slowly changing noise floor and require more than a single 40 ms pop. */
internal class SpeechActivity {
    private var floor=.009f
    private var consecutive=0
    fun observe(rms:Float, gated:Boolean):Boolean {
        if(gated){consecutive=0;return false}
        val hot=rms>=maxOf(.028f,floor*2.3f)
        val weight=if(rms<floor).11f else .032f
        floor += (rms.coerceIn(0f,.16f)-floor)*weight
        consecutive=if(hot)minOf(3,consecutive+1) else 0
        return consecutive==3
    }
}
