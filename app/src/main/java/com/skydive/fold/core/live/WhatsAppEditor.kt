package com.skydive.fold.core.live

import android.accessibilityservice.AccessibilityService
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Bind to the current WhatsApp conversation only. Never type into a search bar
 * or fall back to coordinates, the clipboard, a different window or an IME action. */
internal class WhatsAppEditor(private val window:Window):ChatEditor {
    fun interface Window { fun activeRoot():AccessibilityNodeInfo? }
    constructor(service:AccessibilityService):this(Window { service.rootInActiveWindow })
    var allowChange:(ChatState)->Boolean={true}
    private data class View(val root:AccessibilityNodeInfo,val state:ChatState,val field:AccessibilityNodeInfo)
    private fun node(root:AccessibilityNodeInfo,vararg ids:String):AccessibilityNodeInfo? =
        ids.asSequence().flatMap { id ->
            root.findAccessibilityNodeInfosByViewId("${root.packageName}:id/$id").asSequence()
        }.filter { it.isVisibleToUser && it.windowId==root.windowId && it.packageName==root.packageName }.singleOrNull()
    private fun view():View? {
        val root=window.activeRoot()?:return null
        val app=root.packageName?.toString()?:return null
        if(app!="com.whatsapp" && app!="com.whatsapp.w4b")return null
        val title=node(root,"conversation_contact_name","conversation_title")?.text?.toString()?.trim()
            ?.takeIf { it.isNotBlank() }?:return null
        val field=node(root,"entry")?.takeIf { it.isEditable && it.isEnabled && !it.isPassword }?:return null
        val text=field.text?.toString().orEmpty()
        val hint=field.isShowingHintText
        val checkControls=!hint && text=="Ketik pesan"
        val voiceReady=checkControls && node(root,"voice_note_btn")?.isEnabled==true
        // Multiple visible send controls are ambiguous, never treat that as absence.
        val sendVisible=checkControls && root.findAccessibilityNodeInfosByViewId("$app:id/send").any {
            it.isVisibleToUser
        }
        val draft=WhatsAppDraft.value(text,hint,voiceReady,sendVisible,field.textSelectionStart,field.textSelectionEnd)
        val status=node(root,"conversation_contact_status")
        val self=status!=null && (AutoMessage.selfStatus(status.text?.toString().orEmpty()) ||
            AutoMessage.selfStatus(status.contentDescription?.toString().orEmpty()))
        return View(root,ChatState(app,root.windowId,title,draft,self),field)
    }
    override suspend fun conversation():ChatState?=withContext(Dispatchers.Main.immediate){view()?.state}
    override suspend fun stage(plan:MessagePlan):Boolean=withContext(Dispatchers.Main.immediate){
        val active=view()?:return@withContext false
        if(!allowChange(active.state) || plan.step(active.state)!=MessagePlan.Step.WRITE)return@withContext false
        val args=Bundle().apply{
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,plan.command.body)
        }
        if(!active.field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,args))return@withContext false
        // WhatsApp can expose the previous empty editor until the send button
        // finishes replacing the mic. Wait for the UI, never repeat the write.
        for(attempt in 0..10){
            val after=view()?:return@withContext false
            if(!allowChange(after.state))return@withContext false
            when(plan.step(after.state)){
                MessagePlan.Step.HOLD -> return@withContext false
                MessagePlan.Step.WRITE -> Unit
                MessagePlan.Step.DRAFT_READY -> return@withContext true
                MessagePlan.Step.REVIEW -> {
                    val buttons=after.root.findAccessibilityNodeInfosByViewId(after.state.app+":id/send")
                        .filter { it.isVisibleToUser && it.windowId==after.root.windowId }
                    if(buttons.isNotEmpty())return@withContext buttons.size==1
                }
            }
            if(attempt<10)kotlinx.coroutines.delay(40L)
        }
        false
    }
    override suspend fun sendReviewed(plan:MessagePlan,approved:Boolean):Boolean=withContext(Dispatchers.Main.immediate){
        val active=view()?:return@withContext false
        val send=node(active.root,"send")?.takeIf { it.isEnabled && it.isClickable }?:return@withContext false
        if(!allowChange(active.state) || !plan.approve(active.state,approved))return@withContext false
        send.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }
}
