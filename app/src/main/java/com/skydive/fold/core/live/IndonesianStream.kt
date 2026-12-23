package com.skydive.fold.core.live

import android.content.res.AssetManager
import android.os.SystemClock
import android.util.Log
import com.k2fsa.sherpa.onnx.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.BufferOverflow

/**
 * One decoder per Live session. The existing, echo-gated microphone is the only source.
 * Only the bounded queue and a small pre-roll are retained. No PCM or hypotheses in logs.
 */
internal class IndonesianStream(
    assets:AssetManager, scope:CoroutineScope,
    private val app:()->String?,
    private val observe:((String,Long)->Unit)?=null,
    private val vocabulary:String="",
    private val dictation:((String,Long,Long)->Unit)?=null,
    private val deliver:(QuickIntent,Long,Long,Boolean)->Unit
) {
    private class Audio(val bytes:ByteArray,val rms:Float,val time:Long)
    private val pipe=Channel<Audio>(12,BufferOverflow.DROP_OLDEST)
    @Volatile var ready=false
        private set
    @Volatile private var closed=false
    @Volatile var latestVoice=0L
        private set
    private fun now()=SystemClock.elapsedRealtime()
    private val speech=SpeechEvidence()
    private val liveFloor=AcousticFloor()
    @Volatile var vetoAt=0L
        private set
    fun offer(bytes:ByteArray,n:Int,rms:Float,muted:Boolean){
        if(closed)return
        val t=now()
        if(!muted)liveFloor.accept(rms)
        val hot=!muted && rms>=liveFloor.onset()
        if(speech.accept(t,hot))latestVoice=t
        if(hot && dictation==null)com.skydive.fold.service.LocalVision.anticipate(t)
        pipe.trySend(Audio(if(muted)ByteArray(0) else bytes.copyOf(n),rms,t))
    }
    private val worker=scope.launch(Dispatchers.Default) {
        var engine:OnlineRecognizer?=null
        var active:OnlineStream?=null
        try {
            val init=now()
            val hints=if(vocabulary.isBlank())"" else assets.open("asr_id/tokens.txt").bufferedReader().useLines{ lines->
                DictationVocabulary.build(vocabulary,lines.map { it.substringBefore(' ') }.toSet())
            }
            val model=OnlineModelConfig(
                transducer=OnlineTransducerModelConfig(encoder="asr_id/encoder.onnx",
                    decoder="asr_id/decoder.onnx",joiner="asr_id/joiner.onnx"),
                tokens="asr_id/tokens.txt",numThreads=2,provider="cpu",debug=false,modelType="")
            val recognizer=OnlineRecognizer(assets,OnlineRecognizerConfig(
                featConfig=FeatureConfig(sampleRate=16000,featureDim=80),
                modelConfig=model,enableEndpoint=false,decodingMethod="modified_beam_search",
                maxActivePaths=if(dictation!=null)10 else 6,hotwordsFile="asr_id/controls.txt",hotwordsScore=if(hints.isEmpty())1.55f else 2.3f))
            engine=recognizer
            val tail=FloatArray(16000*9/10)
            val warm=recognizer.createStream("")
            try {
                warm.acceptWaveform(tail,16000)
                while(recognizer.isReady(warm))recognizer.decode(warm)
            } finally { warm.release() }
            ready=true
            Log.i("ClassicRT","asr_ready_ms="+(now()-init))
            // Allow short pauses inside a message without slowing navigation.
            val boundary=SpeechBoundary(if(dictation!=null)360L else 155L)
            val pre=ArrayDeque<FloatArray>()
            var previous=0L
            var guardUntil=0L
            val context=CommandContext()
            var origin:String?=null
            var blocked=false
            var reason="none"
            var partial=false
            fun clear(){
                active?.release();active=null
                boundary.clear();pre.clear();partial=false
            }
            for(chunk in pipe) {
                ensureActive()
                val t=chunk.time
                val gap=previous!=0L && t-previous>180
                previous=t
                if(chunk.bytes.isEmpty() || gap || now()-t>220) {
                    clear();context.clear()
                    if(dictation!=null && !closed)dictation.invoke("",t,t)
                    reason=if(chunk.bytes.isEmpty())"echo_or_media" else "gap"
                    guardUntil=t+240
                    continue
                }
                val a=chunk.bytes
                val pcm=FloatArray(a.size/2){i->((a[i*2].toInt() and 255) or (a[i*2+1].toInt() shl 8))/32768f}
                val event=boundary.update(t,chunk.rms)
                when(event){
                    SpeechBoundary.Event.SILENT -> {
                        if(pre.size>=6)pre.removeFirst()
                        pre.addLast(pcm)
                        continue
                    }
                    SpeechBoundary.Event.BEGIN -> {
                        origin=app()
                        blocked=t<guardUntil
                        active=recognizer.createStream(hints)
                        for(p in pre)active?.acceptWaveform(p,16000)
                        pre.clear()
                    }
                    SpeechBoundary.Event.DROP -> {
                        // A noise timeout has no lexical content. Only keep it as a veto
                        // if the decoder actually heard a preceding fragment.
                        if(dictation!=null && !closed)dictation.invoke("",t,t)
                        if(boundary.voiced>=4 && active?.let { recognizer.getResult(it).text.isNotBlank() }==true){
                            context.clear();guardUntil=t+650;reason="fragment"
                        }
                        clear()
                        continue
                    }
                    else -> Unit
                }
                val stream=active?:continue
                stream.acceptWaveform(pcm,16000)
                val ending=event==SpeechBoundary.Event.FLUSH
                if(ending){
                    // Pad only the local decoder to flush its remaining right context.
                    stream.acceptWaveform(tail,16000)
                    stream.inputFinished()
                }
                while(recognizer.isReady(stream)){
                    ensureActive()
                    recognizer.decode(stream)
                    if(dictation==null && !ending && !partial && QuickIntent.parse(recognizer.getResult(stream).text)!=null) {
                        partial=true
                        Log.i("ClassicRT","asr_partial_ms="+(now()-boundary.started))
                    }
                }
                if(!ending)continue
                val words=recognizer.getResult(stream).text.trim()
                val sameApp=origin!=null && origin==app()
                if(!sameApp)context.clear()
                val part=context.accept(words,if(sameApp)origin else null,boundary.started,boundary.lastVoiced)
                val request=QuickIntent.parse(part.text)
                val veto=UtterancePolicy.cancelled(part.text)
                if(veto)vetoAt=now()
                if(part.joined && reason=="continuation" && request!=null)blocked=false
                if(!sameApp || (blocked && reason!="continuation"))context.clear()
                if(!sameApp)blocked=true
                val end=boundary.lastVoiced
                val begin=boundary.started
                val fresh=now()-end<=(if(dictation!=null)1050L else 420L) && latestVoice<=end+45
                if(words.isNotBlank()) {
                    Log.i("ClassicRT","asr_done start="+begin+" voice_ms="+(end-begin)+
                        " end_to_result_ms="+(now()-end)+" quick="+(request!=null)+
                        " joined="+part.joined+" pending="+part.pending+" fresh="+fresh+" blocked="+blocked+" guard="+(if(blocked)reason else "none")+
                        " class="+VoiceRoute.classify(words)+" word_count="+words.split(Regex("""\s+""")).size+
                        " has_color="+Regex("""\b(biru|hijau|merah|ungu|kuning|oranye|pink|jingga|toska)\b""").containsMatchIn(words.lowercase()))
                    if(!closed && !blocked && now()-end<=800L && (sameApp || origin==null))
                        observe?.invoke(words,end)
                    if(!closed && dictation!=null) {
                        if(fresh && sameApp && !blocked && !veto)dictation.invoke(words,begin,end)
                        else dictation.invoke("",begin,end)
                    }else if(!closed && fresh && !blocked && request!=null) deliver(request,begin,end,part.joined)
                    reason=if(veto)"negative" else "continuation"
                    guardUntil=t+if(veto)1500L else 480L
                }
                clear()
            }
        } catch(e:CancellationException){throw e}
        catch(t:Throwable){Log.w("ClassicRT","asr_error="+t.javaClass.simpleName)}
        finally{
            closed=true;pipe.cancel()
            active?.release();engine?.release()
        }
    }
    fun close(){closed=true;worker.cancel();pipe.cancel()}
}
