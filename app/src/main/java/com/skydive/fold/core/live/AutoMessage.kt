package com.skydive.fold.core.live

/** Only a literal, user-authored send instruction can authorize an automatic click.
 * No label, generated tool argument or pre-existing draft grants permission. */
internal object AutoMessage {
    private val send=Regex("""(?i)^(?:(?:sky|tolong|coba|mohon|langsung|bantu aku|tulung|mbok|pls|please)[,\s]+)*(?:kirim(?:kan|in|no|ke)?|ngirim(?:ke|no)?|kintun(?:ake)?)\s+(?:pesan|pesen|pèsèn|chat|wa|whatsapp|watsap|whats app|ke|kepada|nang|kanggo|menyang)\b""")
    private val uncertain=Regex("""(?i)\b(?:jangan|batal(?:kan)?|ralat|koreksi|maksudku|maksud saya|eh bukan|gak jadi|nggak jadi|tidak jadi|ojo|aja dikirim|tunda|stop|kirim(?:kan|no)? (?:pesan|chat|wa|ke)|ketik pesan|transfer uang|bayar sekarang)\b""")
    // Inside an explicitly dictated body, ordinary negation belongs to the message.
    private val unsafeDictation=Regex("""(?i)\b(?:jangan (?:di)?kirim|ojo (?:di)?kirim|aja (?:di)?kirim|batal(?:kan)?|ralat|koreksi|maksudku|maksud saya|eh bukan|gak jadi|nggak jadi|tidak jadi|stop|kirim(?:kan|no)? (?:pesan|chat|wa|ke)|ketik pesan|transfer uang|bayar sekarang)\b|(?:^|\s)(?:jangan|ojo|tunda)[.!? ]*$""")
    private val dangling=Regex("""(?i)(?:^|\s)(?:dan|atau|lalu|tapi|kalau|jika|ke|untuk|bilang|isinya|yang|kanggo|nang|sekarang juga kirim)[.,!? ]*$""")
    private val unclearTarget=Regex("""(?i)^(?:dia|mereka|semua|siapa|itu|yang tadi|terakhir|nomor ini|grup ini|dia tadi|kontak ini)$""")
    fun key(text:String)=text.trim().lowercase().replace(Regex("""\s+""")," ").trimEnd('.','!','?')
    fun selfStatus(status:String):Boolean{
        val s=status.replace('\u00a0',' ').replace('\u202f',' ').replace(Regex("[\u200e\u200f\u2066-\u2069]"),"").trim().lowercase()
        return Regex("""(?:^|\s)\((anda|you)\)$""").containsMatchIn(s) ||
            s in setOf("kirim pesan ke diri sendiri","kirim pesan ke diri anda sendiri","message yourself")
    }
    fun sameChat(a:ChatState,b:ChatState)=a.app==b.app && a.window==b.window && a.self==b.self &&
        MessageCommand.sameContact(a.title,b.title)
    @JvmOverloads fun eligible(raw:String,m:MessageCommand,chat:ChatState,expected:String?=null,currentChat:Boolean=false):Boolean {
        if(!m.needsApproval || !send.containsMatchIn(raw.trim()) || MessageCommand.parse(raw)!=m ||
           chat.app !in setOf("com.whatsapp","com.whatsapp.w4b") || chat.title.isBlank() ||
           chat.draft.isNotEmpty() || m.body.length>1000 || m.body.none{it.isLetterOrDigit()} ||
           m.body.any{it.isISOControl()} || unsafeDictation.containsMatchIn(m.body) ||
           dangling.containsMatchIn(m.body) || UtterancePolicy.corrected(raw)!=null)return false
        if(expected!=null && (!chat.self || chat.app!="com.whatsapp" || key(expected)!=key(m.body)))return false
        val to=m.recipient ?:return chat.self || (currentChat && expected==null)
        return !unclearTarget.matches(to) && !uncertain.containsMatchIn(to) &&
            MessageCommand.sameContact(to,chat.title)
    }
}

/** Recover a split prefix only in an explicitly armed self-check and only if
 * the spoken continuation matches the expected text. Never invent a payload. */
internal class SelfMessageCheck(val expected:String,val origin:ChatState){
    @Volatile var consumed=false
    private var prefix:String?=null
    private var at=0L
    private var epoch=0L
    @Synchronized fun transcript(raw:String,turn:Long,now:Long):String {
        if(consumed)return raw
        val text=raw.trim()
        if(text.matches(Regex("""(?i)(?:kirim(?:kan|no)?|ngirim) (?:pesan|pesen|wa|chat)[.:,! ]*"""))){
            prefix=text.trimEnd(' ',':',',','.','!')
            epoch=turn
            at=now
            return raw
        }
        val start=prefix
        prefix=null
        if(start!=null && turn==epoch+1 && now-at in 0L..2200L &&
            AutoMessage.key(expected)==AutoMessage.key(text))return "$start $text"
        return raw
    }
}

/** A self-test may restore spaces in the spoken letters. No spelling substitutions,
 * no rearranging letters, no guessed recipient and no inference of a send verb. */
internal class SelfDictation(private val check:SelfMessageCheck) {
    private var pending=""
    private var last=0L
    private val simple=Regex("[a-z ]{1,120}")
    private val begin=Regex("""(?i)^(kirim(?:kan|no)?|ngirim)[,.: ]+(pesan|pesen|chat|wa)(?:[,.: ]+|$)""")
    private val verb=Regex("""(?i)^(?:kirim(?:kan|no)?|ngirim)[,.: ]*$""")
    private val wanted=AutoMessage.key(check.expected)
    private val letters=wanted.replace(" ","")
    @Synchronized fun reset(){pending="";last=0}
    @Synchronized fun accept(chunk:String,now:Long):String? {
        if(check.consumed || !check.origin.self || check.origin.app!="com.whatsapp")return null
        val text=chunk.lowercase().trim().replace(Regex("""\s+""")," ")
        val before=pending.takeIf{now-last in 0L..2200L}.orEmpty()
        reset()
        if(text.isBlank() || text.length>256 || UtterancePolicy.cancelled(text))return null
        val whole=if(before.isNotEmpty() && !begin.containsMatchIn(text) && !verb.matches(text))
            "$before $text" else text
        if(verb.matches(whole)){
            pending=whole.trimEnd('.',':',',');last=now
            return null
        }
        val head=begin.find(whole)?:return null
        val start=head.groupValues[1]+" "+head.groupValues[2]
        val body=AutoMessage.key(whole.drop(head.range.last+1))
        val collapsed=body.replace(" ","")
        val spacesOnly=simple.matches(wanted) && simple.matches(body) && letters==collapsed
        if(body!=wanted && !spacesOnly) {
            if(body.isEmpty() || (simple.matches(body) && letters.startsWith(collapsed))){
                pending=("$start $body").trim()
                last=now
            }
            return null
        }
        val restored=if(body==wanted)body else buildString {
            var i=0
            for(c in wanted)append(if(c==' ')' ' else collapsed[i++])
        }
        val raw="$start $restored"
        val command=MessageCommand.parse(raw)?:return null
        return raw.takeIf{AutoMessage.eligible(raw,command,check.origin,check.expected)}
    }
}
