package com.skydive.fold.core.live

/** A model may mark a boundary or flag uncertainty. Its wording is never
 * inserted into a conversation. Only quoted spans from the current voice turn
 * can reach the WhatsApp editor. */
internal object SpokenMessage {
    data class Reading(val intent:String,val recipient:String,val body:String)
    data class Heard(val raw:String,val end:Long)
    data class Result(val source:String,val command:MessageCommand,val basis:String)
    private fun same(a:String,b:String)=AutoMessage.key(a)==AutoMessage.key(b)
    private fun names(a:String?,b:String?)=if(a.isNullOrBlank()) b.isNullOrBlank()
        else !b.isNullOrBlank() && MessageCommand.sameContact(a,b)
    fun interpret(raw:String,reading:Reading?):String? {
        val parsed=MessageCommand.parse(raw)?:return null
        if(parsed.ready)return raw
        if(parsed.hold!="recipient_boundary" || reading==null || reading.intent!="send")return null
        val who=reading.recipient.trim()
        val body=reading.body.trim()
        if(who.isBlank() || body.isBlank() || who.length>80 || body.length>1000)return null
        val text=raw.trim().replace(Regex("""\s+""")," ")
        val literal=text.trimEnd('.', '!', '?')
        val phrase=body.trimEnd('.', '!', '?')
        if(phrase.isBlank() || !literal.endsWith(" $who $phrase",ignoreCase=true))return null
        val start=literal.length-phrase.length
        // Insert a delimiter only, never characters from the proposal.
        val split=text.take(start).trimEnd()+": "+text.drop(start)
        val m=MessageCommand.parse(split)?:return null
        return split.takeIf{m.needsApproval && names(m.recipient,who) && same(m.body,body)}
    }
    fun decide(live:String,chat:ChatState,reading:Reading?,heard:Heard?,at:Long,currentChat:Boolean=false):Result? {
        val text=interpret(live,reading)?:return null
        val m=MessageCommand.parse(text)?:return null
        if(!AutoMessage.eligible(text,m,chat,currentChat=currentChat))return null
        if(reading!=null && (reading.intent!="send" || !names(reading.recipient,m.recipient) ||
            reading.body.isBlank()))return null
        val local=heard?.takeIf { at-it.end in -400L..2400L }
        val alternative=local?.let{interpret(it.raw,reading)}
        val m2=alternative?.let{MessageCommand.parse(it)}
        if(local!=null && (UtterancePolicy.cancelled(local.raw) ||
            MessageCommand.parse(local.raw)?.instruction==MessageCommand.Instruction.DRAFT))return null
        if(m2!=null && (!names(m.recipient,m2.recipient) ||
            !AutoMessage.eligible(alternative,m2,chat,currentChat=currentChat)))return null
        // A conflicting, complete second transcript warrants clarification.
        // A model paraphrase alone is never a substitute for missing words.
        if(m2!=null && !same(m.body,m2.body))return null
        if(reading!=null && !same(reading.body,m.body))return null
        if(m2==null && reading==null)return null
        return Result(text,m,if(m2!=null)"two_transcripts" else "live_and_intent")
    }
}
