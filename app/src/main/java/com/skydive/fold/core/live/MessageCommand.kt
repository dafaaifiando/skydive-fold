package com.skydive.fold.core.live

/** The user's transcript is the only source of the payload. Never use lowercased
 * command tokens, contact memory or the assistant's paraphrase as message text. */
internal data class MessageCommand(
    val instruction: Instruction,
    val recipient: String?,
    val body: String,
    val hold: String? = null
) {
    enum class Instruction { SEND, DRAFT }
    val ready get() = hold == null && body.isNotBlank()
    val needsApproval get() = ready && instruction == Instruction.SEND
    companion object {
        private val head = Regex(
            """^(?:(?:sky|tolong|coba|mohon|langsung|bantu aku|tulung|mbok|pls|please)[,\s]+)*(kirim(?:kan|in|no|ke)?|krim|ngirim(?:ke|no)?|kintun(?:ake)?|balas(?:kan)?|bales(?:in)?|ketik(?:kan|in)?|tulis(?:kan|in)?|buat draf)\s+(pesan|pesen|pèsèn|chat|wa|whatsapp|watsap|whats app|ke|kepada|nang|kanggo|menyang)(?=\s|[,:“"‘']|$)""",
            RegexOption.IGNORE_CASE)
        private val address = Regex("""^(?:ke|kepada|nang|marang|menyang|kanggo|buat|untuk|karo)\b\s*""",RegexOption.IGNORE_CASE)
        private val delimiter = Regex("""\s*[:，,]\s*|\s+(?=[“"‘'])|\s+(?:isi(?:nya|ne)?|pesan(?:nya)?|pesen(?:e)?|bilang(?:in)?|bunyi(?:nya)?|tulis(?:an)?|ngomong|kandha|kandane|isinipun)\b[\s,:]*""",RegexOption.IGNORE_CASE)
        private val marker = Regex("""^(?:isinya|isine|isinipun|bunyinya|pesannya|bilang|bilangin|kandane)\b[\s,:]*""", RegexOption.IGNORE_CASE)
        private val quoted = mapOf('“' to '”','"' to '"','‘' to '’','\'' to '\'')
        private val ambiguous = Regex("""\b(?:dan|atau|utawa|karo|semua|mereka|dia|dheweke|grup ini|yang tadi|terakhir)\b""", RegexOption.IGNORE_CASE)
        private val revoke = Regex("""(?:^|[,.;!\s])(?:batal(?:kan)?|gak jadi|nggak jadi|ga jadi|tidak jadi|ojo dikirim|aja dikirim|jangan (?:di)?kirim|stop)(?:[.!?\s]*)$""",RegexOption.IGNORE_CASE)
        private val space=Regex("""\s+""")
        fun sameContact(a:String,b:String):Boolean {
            val x=a.trim().replace(space," ")
            return x.isNotBlank() && x.equals(b.trim().replace(space," "),ignoreCase=true)
        }
        fun parse(raw:String):MessageCommand? {
            val input=raw.trim()
            val m=head.find(input)?:return null
            val verb=m.groupValues[1].lowercase()
            val noun=m.groupValues[2]
            val bareAddress=address.matches(noun)
            if(bareAddress && (verb=="krim" || verb.startsWith("ketik") || verb.startsWith("tulis")))return null
            val kind=if(verb.startsWith("ketik") || verb.startsWith("tulis") || verb=="buat draf")
                Instruction.DRAFT else Instruction.SEND
            var recipient:String?=null
            fun hold(reason:String)=MessageCommand(kind,recipient,"",reason)
            var tail=input.substring(m.range.last+1).trimStart()
            if(bareAddress)tail="$noun $tail"
            if(verb.startsWith("kirim") && noun.lowercase() in setOf("pesan","pesen"))
                tail=tail.replaceFirst(Regex("""^(?:via |lewat |di )?(?:whatsapp|wa)\s+(?=ke |kepada |nang |kanggo )""",RegexOption.IGNORE_CASE),"")
            val to=address.find(tail)
            if(to!=null){
                val target=tail.substring(to.range.last+1).trimStart()
                val split=delimiter.find(target)?:return hold("recipient_boundary")
                val who=target.take(split.range.first).trim()
                if(who.isEmpty() || who.length>80 || ambiguous.containsMatchIn(who) ||
                    who.none { it.isLetterOrDigit() } || who.any { it in "\n\r?;<>@&\"“”" })return hold("recipient_ambiguous")
                recipient=who
                tail=target.substring(split.range.last+1).trimStart()
            }
            tail=tail.trimStart(' ',':',',')
            tail=tail.replaceFirst(marker,"").trimStart()
            if(tail.length>4096)return hold("too_long")
            if(tail.isEmpty() || tail.all { it in ".!? " })return hold("missing_body")
            val closing=quoted[tail.first()]
            if(closing!=null){
                val end=tail.lastIndexOf(closing)
                if(end<1 || tail.substring(end+1).any { !it.isWhitespace() && it !in ".!?" })return hold("unfinished_quote")
                tail=tail.substring(1,end)
            }else{
                if(revoke.containsMatchIn(tail))return hold("cancelled")
                if(tail.any { it in "“”\"" })return hold("ambiguous_quote")
            }
            if(tail.isBlank())return hold("missing_body")
            return MessageCommand(kind,recipient,tail)
        }
    }
}

/** Validate the active conversation before editing and repeat all checks after approval. */
internal data class ChatState(val app:String,val window:Int,val title:String,val draft:String,val self:Boolean=false)
internal class MessagePlan(val command:MessageCommand,val original:ChatState) {
    enum class Step { HOLD, WRITE, REVIEW, DRAFT_READY }
    fun step(current:ChatState):Step {
        if(!command.ready || current.app!=original.app || current.window!=original.window || current.self!=original.self ||
            !MessageCommand.sameContact(original.title,current.title) ||
            (command.recipient!=null && !MessageCommand.sameContact(command.recipient,current.title)))return Step.HOLD
        if(current.draft==command.body)return if(command.needsApproval)Step.REVIEW else Step.DRAFT_READY
        if(original.draft.isEmpty() && current.draft.isEmpty())return Step.WRITE
        return Step.HOLD
    }
    private var consumed=false
    @Synchronized fun approve(current:ChatState,confirmed:Boolean):Boolean {
        if(consumed)return false
        consumed=true
        return confirmed && step(current)==Step.REVIEW
    }
}

internal interface ChatEditor {
    suspend fun conversation():ChatState?
    suspend fun stage(plan:MessagePlan):Boolean
    suspend fun sendReviewed(plan:MessagePlan,approved:Boolean):Boolean
}

/** The editor and the UI approval are injected so the complete sequence can
 * also run in an isolated, network-free Android test activity. */
internal object MessageFlow {
    enum class Result { INCOMPLETE, WRONG_CHAT, EXISTING_DRAFT, NOT_VERIFIED, DRAFT, CANCELLED, CLICKED }
    suspend fun run(command:MessageCommand,editor:ChatEditor,valid:()->Boolean,
        confirm:suspend (String)->Boolean):Result {
        if(!command.ready)return Result.INCOMPLETE
        if(!valid())return Result.CANCELLED
        val original=editor.conversation()?:return Result.WRONG_CHAT
        val plan=MessagePlan(command,original)
        if(plan.step(original)==MessagePlan.Step.HOLD){
            if(command.recipient!=null && !MessageCommand.sameContact(original.title,command.recipient))return Result.WRONG_CHAT
            return Result.EXISTING_DRAFT
        }
        if(plan.step(original)==MessagePlan.Step.WRITE){
            if(!valid() || !editor.stage(plan))return Result.NOT_VERIFIED
        }
        val staged=editor.conversation()?:return Result.NOT_VERIFIED
        if(!valid())return Result.CANCELLED
        return when(plan.step(staged)){
            MessagePlan.Step.DRAFT_READY -> Result.DRAFT
            MessagePlan.Step.REVIEW -> {
                val approved=confirm(staged.title)
                if(!approved || !valid())Result.CANCELLED
                else if(editor.sendReviewed(plan,approved))Result.CLICKED else Result.NOT_VERIFIED
            }
            else -> Result.NOT_VERIFIED
        }
    }
}
