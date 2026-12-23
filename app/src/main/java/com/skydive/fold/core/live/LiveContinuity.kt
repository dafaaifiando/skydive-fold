package com.skydive.fold.core.live

/** All ages in milliseconds. Unchanged screens should not congest audio. */
internal object LiveContinuity {
    fun due(age:Long,changed:Boolean,motion:Boolean,speech:Boolean,sparse:Boolean,
            queued:Long,toolBusy:Boolean):Boolean {
        if(toolBusy || queued>220_000L || age<1010L)return false
        return changed || motion || speech || (sparse && age>=4400L)
    }
    fun shouldFinishWaiting(initial:String,current:String,previous:String):Boolean =
        initial.isNotEmpty() && current.isNotEmpty() && current!=initial && current==previous
    fun canRefresh(sameTurn:Boolean,used:Boolean,commandReady:Boolean):Boolean =
        sameTurn && !used && commandReady
    fun stalePoint(result:String)=result.startsWith("ACTION_BLOCKED_VISUAL:") &&
        listOf("(target_moved)","(no_reference)","(changed_screen)").any{it in result}
    fun attempted(result:String)=!result.startsWith("ACTION_BLOCKED") &&
        !result.startsWith("UI_TREE_UPDATED:") && !result.startsWith("ACTION_CANCELLED") &&
        !result.startsWith("TARGET_MOVED")
}
