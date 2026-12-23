package com.skydive.fold.core.live

/** Some WhatsApp builds expose the placeholder as EditText.text even though
 * isShowingHintText is false. Never discard a value on the wording alone. */
internal object WhatsAppDraft {
    fun value(text:String, showingHint:Boolean, voiceButtonReady:Boolean, sendVisible:Boolean,
              selectionStart:Int, selectionEnd:Int):String {
        if(text.isEmpty() || showingHint)return ""
        // Only use the fallback for the accessibility layout verified on WhatsApp.
        // Unknown selection (-1,-1) and a caret at the beginning (0,0) are normal.
        val noSelection=selectionStart==selectionEnd && selectionStart in -1..0
        return if(text=="Ketik pesan" && noSelection && voiceButtonReady && !sendVisible) "" else text
    }
}
