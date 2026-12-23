package com.skydive.fold.core.live

/** Decode hints, not an utterance template. Use only vocabulary in the local
 * model, disallow special symbols, discard word order and never bias a verb. */
internal object DictationVocabulary {
    private val safe=Regex("[A-Z]{2,22}")
    private val verbs=setOf("KIRIM","PESAN","KIRIMKAN","KIRIMNO","PESEN","CHAT","WA","NGIRIM")
    fun build(words:String,tokens:Set<String>):String{
        val unique=words.uppercase().split(Regex("[^A-Z]+")).filter {
            safe.matches(it) && it !in verbs
        }.distinct().sorted().take(16)
        return unique.mapNotNull { encode(it,tokens) }.joinToString("/")
    }
    private fun encode(word:String,tokens:Set<String>):String? {
        var remaining="▁$word"
        val parts=mutableListOf<String>()
        while(remaining.isNotEmpty()){
            val n=(remaining.length downTo 1).firstOrNull { remaining.take(it) in tokens }?:return null
            parts+=remaining.take(n)
            remaining=remaining.drop(n)
        }
        return parts.joinToString(" ")
    }
}
