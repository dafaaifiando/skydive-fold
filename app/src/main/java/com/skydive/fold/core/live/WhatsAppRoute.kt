package com.skydive.fold.core.live

import com.skydive.fold.core.perception.ScreenSnapshot
import com.skydive.fold.core.perception.UiNode

/** A query in WhatsApp filters as we type. Never turn it into Enter or a
 * coordinate tap on a nearby submit button. Use the chat editor for sends. */
internal object WhatsAppRoute {
    fun active(app:String?) = app=="com.whatsapp" || app=="com.whatsapp.w4b"
    fun imeSubmit(app:String?,requested:Boolean) = requested && !active(app)
    fun searchButton(app:String,node:UiNode) = active(app) &&
        node.viewId.substringAfterLast('/') in setOf("menuitem_search","search","search_button","search_src_text","search_bar") &&
        (node.windowPackage.isBlank() || node.windowPackage==app) && !node.isPassword
    private val sendDraft=Regex("""(?i)^(?:sky[, ]+)?(?:tolong )?(?:kirim(?:kan)?(?: saja| sekarang| aja| draf ini| draft ini| pesan ini)?|ketuk (?:tombol )?kirim)[.! ]*$""")
    fun draftRequest(raw:String)=sendDraft.matches(raw.trim())
    data class Chat(val app:String,val title:String,val draft:String?)
    fun capture(s:ScreenSnapshot?):Chat? {
        if(s==null || !active(s.packageName) || s.isFlagSecureDetected)return null
        val local=s.nodes.filter{!it.isPassword && !it.isDisabled &&
            (it.windowPackage.isBlank() || it.windowPackage==s.packageName)}
        val title=local.singleOrNull{it.viewId.substringAfterLast('/') in setOf("conversation_contact_name","conversation_title")}
            ?.text?.trim()?.takeIf{it.isNotEmpty()} ?: return null
        val entry=local.singleOrNull{it.viewId.substringAfterLast('/')=="entry" && it.isEditable}?:return null
        val draft=entry.text.takeIf{it.isNotBlank() && local.count{n->n.viewId.substringAfterLast('/')=="send" && n.isClickable}==1}
        return Chat(s.packageName,title,draft)
    }
    fun same(start:Chat?,now:ChatState)=start!=null && start.app==now.app &&
        MessageCommand.sameContact(start.title,now.title)
    fun draft(raw:String,start:Chat?,now:ChatState,heard:SpokenMessage.Heard?=null,at:Long=0):MessageCommand? {
        if(heard!=null && at-heard.end in -400L..2400L && UtterancePolicy.cancelled(heard.raw))return null
        if(!draftRequest(raw) || !same(start,now) || now.draft.isBlank() || start?.draft!=now.draft)return null
        return MessageCommand(MessageCommand.Instruction.SEND,now.title,now.draft)
    }

    /** A draft instruction stays a draft even if the model changes tools.
     * Keep the literal user words, never an assistant-generated paraphrase. */
    fun requestedDraft(command:MessageCommand?,reading:SpokenMessage.Reading?,
                       heard:SpokenMessage.Heard?,at:Long):MessageCommand? {
        if(command==null || !command.ready)return null
        if(command.instruction==MessageCommand.Instruction.DRAFT)return command
        val local=heard?.takeIf{at-it.end in -400L..2400L}?.let{MessageCommand.parse(it.raw)}
        if(reading?.intent=="draft" || local?.instruction==MessageCommand.Instruction.DRAFT)
            return command.copy(instruction=MessageCommand.Instruction.DRAFT)
        return null
    }

    // Separate recognition of an instruction from the tool name chosen by Live.
    // For a generic type/tap, only the user's complete literal command can authorize a send.
    fun select(raw:String,start:Chat?,now:ChatState,reading:SpokenMessage.Reading?,
               heard:SpokenMessage.Heard?,at:Long,typed:String?):MessageCommand? {
        val parsed=MessageCommand.parse(raw)?:return null
        if(parsed.instruction!=MessageCommand.Instruction.SEND)return null
        // Resolve missing punctuation against the complete active title. Check the
        // literal suffix before comparing a type_text suggestion to the body.
        val proposal=reading ?: if(parsed.hold=="recipient_boundary") {
            val body=typed?.takeIf{it.isNotBlank()}?:return null
            SpokenMessage.Reading("send",now.title,body)
        } else SpokenMessage.Reading("send",parsed.recipient.orEmpty(),parsed.body)
        val current=parsed.recipient==null && same(start,now)
        // A newly dictated message can match an existing draft exactly. It can
        // only use that draft if unchanged since the beginning of this turn.
        val sameDraft=now.draft.isNotBlank() && same(start,now) && start?.draft==now.draft
        val empty=if(sameDraft)now.copy(draft="") else now
        val match=SpokenMessage.decide(raw,empty,proposal,heard,at,current)?.command?:return null
        if(sameDraft && match.body!=now.draft)return null
        if(typed!=null && (typed.isBlank() || AutoMessage.key(typed)!=AutoMessage.key(match.body)))return null
        return match
    }
}
