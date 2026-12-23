package com.skydive.fold.core.live

import android.os.SystemClock
import android.util.Log
import com.skydive.fold.core.device.BankingAppDetector
import com.skydive.fold.core.perception.ScreenSnapshot
import com.skydive.fold.core.routing.*
import com.skydive.fold.service.LocalVision
import kotlinx.coroutines.*
import kotlin.math.abs

internal object MotionExecutor {
    private fun now()=SystemClock.elapsedRealtime()
    private fun usable(s:ScreenSnapshot,f:VisionFrame):Boolean {
        val p=s.packageName
        if(p.isBlank() || p=="android" || p.startsWith("com.android.systemui") ||
            p.contains("permissioncontroller") || p.contains("packageinstaller") ||
            BankingAppDetector.isBankingOrWalletApp(p) || s.isFlagSecureDetected ||
            s.nodes.any{it.isPassword} || s.visibleWindowPackages.distinct().size>1)return false
        val g=s.geometry
        return abs(f.w.toDouble()*g.heightPx/(f.h*g.widthPx)-1.0)<0.028 && LocalVision.current(f.generation)
    }
    private fun safeAt(s:ScreenSnapshot,x:Int,y:Int):Boolean {
        val at=s.nodes.filter{n->n.boundsNorm.run { x in left..right && y in top..bottom }}
        if(at.any{n->n.isPassword||n.isEditable||n.isDisabled||
                FastPathEngine.classifyActionRisk(n.displayLabel,viewId=n.viewId,packageName=s.packageName)!=ActionRiskLevel.NONE})return false
        return at.none{n->n.windowPackage.isNotBlank() && n.windowPackage!=s.packageName}
    }
    private fun cancel(reason:String):String{
        Log.i("ClassicRT","hold=$reason")
        return "ACTION_BLOCKED_VISUAL: Sasaran tidak aman atau tidak terlihat ($reason). Jangan menekan tempat lain. Tunggu perintah baru."
    }

    suspend fun quick(request:QuickIntent,executor:DeviceExecutorBridge,expectedApp:String?,allowed:()->Boolean,
                      annotate:(AgentAction,ScreenSnapshot)->Unit):String {
        if(request is QuickIntent.Visual)return tapColor(request.color,executor,expectedApp,allowed,annotate)
        val snap=executor.captureSnapshot(false,true)
        val frame=LocalVision.frames?.second?:return cancel("no_frames")
        if(snap.packageName!=expectedApp || snap.isKeyboardOpen || !usable(snap,frame) ||
            now()-frame.time>150 || !allowed())return cancel("window")
        val action=when(request){
            is QuickIntent.Scroll -> {
                if(snap.nodes.none { it.isScrollable && !it.isDisabled })return cancel("no_scroll")
                AgentAction.Swipe(if(request.down)SwipeDirection.DOWN else SwipeDirection.UP,distanceFraction=.36f)
            }
            is QuickIntent.Navigate -> {
                val n=snap.nodes.singleOrNull { it.isClickable && !it.isDisabled &&
                    it.displayLabel.trim().equals(request.name,true) }?:return cancel("ambiguous_name")
                val rect=n.boundsNorm
                if(rect.centerX !in 10..990 || rect.centerY !in 65..950 ||
                    !safeAt(snap,rect.centerX,rect.centerY))return cancel("risk")
                AgentAction.TapNode(n.somId,request.name)
            }
            else -> return cancel("unsupported")
        }
        currentCoroutineContext().ensureActive()
        if(!allowed())return cancel("interrupted")
        val outcome=executor.executeAction(action,snap)
        if(outcome!="OK")return cancel("not_confirmed")
        annotate(action,snap)
        return "Tindakan lokal telah dikirim. Jangan ulangi."
    }

    private suspend fun tapColor(color:String,executor:DeviceExecutorBridge,expectedApp:String?,allowed:()->Boolean,
                         annotate:(AgentAction,ScreenSnapshot)->Unit):String {
        val t0=now()
        val first=executor.captureSnapshot(false,true)
        if(!expectedApp.isNullOrBlank() && expectedApp!=first.packageName)return cancel("changed_app")
        Log.i("ClassicRT","initial_check_ms="+(now()-t0))
        repeat(2){attempt->
            if(!allowed() || now()-t0 > 900)return cancel("interrupted")
            val current=if(attempt==0)first else executor.captureSnapshot(false,true)
            if(current.packageName!=first.packageName || current.geometry!=first.geometry || current.isKeyboardOpen)return cancel("window")
            val frames=LocalVision.frames?:return cancel("no_frames")
            if(!usable(current,frames.second))return cancel("protected")
            var aim=LiveMotion.aim(frames.first,frames.second,color,now())
            if(aim==null){
                // One reacquisition on a *new* sample. Never reuse an old coordinate.
                delay(43)
                val next=LocalVision.frames?:return cancel("stopped")
                if(next.second.time<=frames.second.time || !usable(current,next.second))return cancel("stale")
                aim=LiveMotion.aim(next.first,next.second,color,now())?:return cancel("lost_or_ambiguous")
            }
            if(!safeAt(current,aim.x,aim.y))return cancel("risk")
            if(!allowed() || !LocalVision.current(aim.frame.generation) || now()-aim.frame.time>145)return cancel("expired")
            currentCoroutineContext().ensureActive()
            val action=AgentAction.TapNormalized(aim.x,aim.y,"Ketuk $color")
            Log.i("ClassicRT","local_dispatch attempt=$attempt frameAge=${now()-aim.frame.time} planMs=${now()-t0} speed=${aim.velocity}")
            val result=executor.executeAction(action,current)
            Log.i("ClassicRT","dispatch_done_ms="+(now()-t0))
            if(result=="OK")annotate(action,current)
            delay(72)
            val after=executor.captureSnapshot(false,true)
            val sameWindow=after.packageName==current.packageName && after.geometry==current.geometry
            val fresh=LocalVision.frames?.second
            val newFrame=fresh!=null && fresh.time>aim.frame.time && fresh.compatible(aim.frame)
            val changed=!sameWindow || after.stateFingerprint!=current.stateFingerprint ||
                (newFrame && fresh!!.changed(aim.frame))
            Log.i("ClassicRT","local_receipt dispatched=${result=="OK"} changed=$changed fresh=$newFrame ms=${now()-t0}")
            // A successful gesture can toggle a control even if the UI appears unchanged.
            // A cancellation or a timeout has an unknown delivery state. Only retry a rejected dispatch.
            if(!LiveMotion.retry(sameWindow && !changed && allowed(),result=="DISPATCH_REJECTED",newFrame,attempt)){
                return if(result=="OK") "Sentuhan dikirim. Perubahan tampilan=$changed. Jangan ulangi tindakan ini."
                       else cancel("not_confirmed")
            }
        }
        return cancel("limit")
    }

    suspend fun guardedPoint(
        executor:DeviceExecutorBridge, old:ScreenSnapshot, anchor:VisionFrame?,
        x:Int,y:Int,reason:String, allowed:()->Boolean,
        annotate:(AgentAction,ScreenSnapshot)->Unit
    ):String {
        val live=executor.captureSnapshot(false,true)
        if(old.packageName!=live.packageName || old.geometry!=live.geometry || old.isFlagSecureDetected)
            return cancel("changed_app")
        var nx=x;var ny=y
        if(LocalVision.enabled){
            val frames=LocalVision.frames?:return cancel("no_frames")
            val recent=frames.second
            val ref=anchor?:return cancel("no_reference")
            if(!usable(live,recent)||!ref.compatible(recent)||now()-recent.time>160)return cancel("expired")
            val u=x*ref.w/1000;val v=y*ref.h/1000
            val match=recent.follow(ref,u,v)?:return cancel("target_moved")
            val prev=frames.first
            val dt=recent.time-prev.time
            val prior=if(dt in 10..140) TextureTrack.match(recent,prev,match.first,match.second,24,40) else null
            val lead=(now()-recent.time+40).coerceIn(0,90)
            fun predict(cur:Int,old:Int?)=cur+if(old==null)0 else ((cur-old)*lead/dt).toInt().coerceIn(-8,8)
            nx=predict(match.first,prior?.first)*1000/recent.w
            ny=predict(match.second,prior?.second)*1000/recent.h
            if(nx !in 15..985 || ny !in 65..940)return cancel("edge")
            if(!safeAt(live,nx,ny) || now()-recent.time>170)return cancel("risk_or_stale")
        }else if(live.stateFingerprint!=old.stateFingerprint)return cancel("changed_screen")
        if(!allowed())return cancel("interrupted")
        currentCoroutineContext().ensureActive()
        val act=AgentAction.TapNormalized(nx,ny,reason)
        val outcome=executor.executeAction(act,live)
        if(outcome=="OK")annotate(act,live)
        return outcome
    }
}
