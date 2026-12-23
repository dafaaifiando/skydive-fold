package com.skydive.fold.core.live

import kotlinx.serialization.json.*

/** The video clock and the action path are independent. No frame id crosses the wire. */
internal object LiveFrames {
    // Allow for scheduler jitter above Android's 333 ms screenshot interval.
    const val captureInterval=360L
    fun onThrottle(current:Long)=if(current<550L)550L else 1080L
    fun waitForCapture(now:Long,last:Long,gap:Long):Long =
        if(last<=0L)0L else (gap-(now-last)).coerceIn(0L,gap)
    fun inlineOnly(model:String,videoOnly:Boolean,active:Boolean,queued:Long)=
        active && supported(model,videoOnly) && queued<=maxQueue
    const val interval=1000L
    const val maxQueue=220000L
    fun due(age:Long, queued:Long, toolAge:Long?):Boolean =
        age>=interval && queued<=maxQueue && (toolAge==null || toolAge>=800L)

    fun current(start:Long,revision:Long,connected:Boolean,secure:Boolean,jpeg:String?):Boolean =
        connected && start==revision && !secure && !jpeg.isNullOrEmpty()

    fun supported(model:String,disabled:Boolean)=!disabled && model.removePrefix("models/")=="gemini-4-live"

    fun response(id:String,name:String,result:String,image:String?)=buildJsonObject {
        if(id.isNotBlank())put("id",id)
        put("name",name)
        putJsonObject("response"){ put("result",result) }
        if(!image.isNullOrEmpty()) putJsonArray("parts"){
            add(buildJsonObject{
                putJsonObject("inlineData"){
                    put("mimeType","image/jpeg")
                    put("data",image)
                }
            })
        }
    }

    fun video(jpeg:String)=buildJsonObject {
        putJsonObject("realtimeInput"){
            putJsonObject("video"){
                put("mimeType","image/jpeg")
                put("data",jpeg)
            }
        }
    }
}
