package com.skydive.fold.core.live
import org.junit.Assert.*
import org.junit.Test

class ResponseTimingTest {
    @Test fun coldStartDoesNotWait(){assertEquals(0L,LiveFrames.waitForCapture(200,0,360))}
    @Test fun requestWaitsOnlyRemainder(){assertEquals(70L,LiveFrames.waitForCapture(1290,1000,360))}
    @Test fun elapsedGapIsFree(){assertEquals(0L,LiveFrames.waitForCapture(1360,1000,360))}
    @Test fun throttledDeviceFallsBack(){
        assertEquals(550L,LiveFrames.onThrottle(LiveFrames.captureInterval))
        assertEquals(1080L,LiveFrames.onThrottle(550))
        assertEquals(1080L,LiveFrames.onThrottle(1080))
    }
    @Test fun toolUsesOneTransport(){assertTrue(LiveFrames.inlineOnly("gemini-4-live",false,true,0))}
    @Test fun videoFallbackUnaffected(){
        assertFalse(LiveFrames.inlineOnly("gemini-4-live",true,true,0))
        assertFalse(LiveFrames.inlineOnly("other",false,true,0))
    }
    @Test fun backgroundVideoUnaffected(){assertFalse(LiveFrames.inlineOnly("gemini-4-live",false,false,0))}
    @Test fun queueLimitUnchanged(){
        assertFalse(LiveFrames.inlineOnly("gemini-4-live",false,true,220001))
        assertEquals(1000L,LiveFrames.interval)
    }
}
