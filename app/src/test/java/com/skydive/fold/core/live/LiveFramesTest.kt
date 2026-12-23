package com.skydive.fold.core.live
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class LiveFramesTest {
    @Test fun changedPixelsWithoutNodes(){assertTrue(LiveFrames.due(1000,0,null))}
    @Test fun noBurst(){assertFalse(LiveFrames.due(999,0,null))}
    @Test fun congestedSocket(){assertFalse(LiveFrames.due(1500,220001,null))}
    @Test fun longToolKeepsStreaming(){assertTrue(LiveFrames.due(1001,0,820))}
    @Test fun immediateToolCaptureFirst(){assertFalse(LiveFrames.due(2000,0,15))}
    @Test fun staleFramesDiscarded(){
        assertFalse(LiveFrames.current(7,8,true,false,"x"))
        assertFalse(LiveFrames.current(7,7,false,false,"x"))
    }
    @Test fun protectedFramesDiscarded(){
        assertFalse(LiveFrames.current(1,1,true,true,"x"))
        assertFalse(LiveFrames.current(1,1,true,false,null))
        assertTrue(LiveFrames.current(1,1,true,false,"x"))
    }
    @Test fun compatibleFallback(){
        assertTrue(LiveFrames.supported("models/gemini-4-live",false))
        assertFalse(LiveFrames.supported("gemini-4-live",true))
        assertFalse(LiveFrames.supported("other",false))
    }
    @Test fun noImageNoParts(){
        val item=LiveFrames.response("id","tap_xy","ok",null)
        assertFalse(item.containsKey("parts"))
        assertEquals("ok",item["response"]!!.jsonObject["result"]!!.jsonPrimitive.content)
    }
    @Test fun photoInOwnResponse(){
        val item=LiveFrames.response("123","tap_element","done","abc")
        assertEquals("123",item["id"]!!.jsonPrimitive.content)
        val data=item["parts"]!!.jsonArray.single().jsonObject["inlineData"]!!.jsonObject
        assertEquals("image/jpeg",data["mimeType"]!!.jsonPrimitive.content)
        assertEquals("abc",data["data"]!!.jsonPrimitive.content)
    }
    @Test fun videoTransport(){
        val v=LiveFrames.video("a")["realtimeInput"]!!.jsonObject["video"]!!.jsonObject
        assertEquals("a",v["data"]!!.jsonPrimitive.content)
        assertEquals("image/jpeg",v["mimeType"]!!.jsonPrimitive.content)
    }
}
