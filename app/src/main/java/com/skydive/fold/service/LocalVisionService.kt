package com.skydive.fold.service

import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.hardware.display.*
import android.media.ImageReader
import android.media.projection.*
import android.os.*
import android.util.Log
import android.view.WindowManager
import com.skydive.fold.R
import com.skydive.fold.SkydiveApp
import com.skydive.fold.core.live.VisionFrame
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.*

/** Session-scoped. No frame is written to storage or passed to any network client. */
internal object LocalVision {
    private val sequence = AtomicLong()
    private var request: ((Intent?) -> Unit)? = null
    @Volatile private var prepareUntil=0L
    fun anticipate(t:Long){ if(enabled)prepareUntil=t+1500 }
    fun prepare(f:VisionFrame){ if(current(f.generation) && f.time<=prepareUntil)f.prepare() }
    @Volatile var frames:Pair<VisionFrame,VisionFrame>? = null
        private set
    @Volatile var enabled=false
        private set
    fun current(id:Long) = enabled && id==sequence.get()
    @Synchronized fun publish(f:VisionFrame,prev:VisionFrame) {
        if(current(f.generation)) frames=prev to f
    }
    @Synchronized fun ask(c:Context, block:(Intent?)->Unit) {
        if(request!=null)return
        request=block
        try {
            c.startActivity(Intent(c,VisionConsentActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS))
        } catch(e:Exception){complete(null)}
    }
    fun complete(data:Intent?) {
        val cb = synchronized(this){ val old=request;request=null;old }
        cb?.invoke(data)
    }
    @Synchronized fun begin(c:Context,data:Intent){
        val id=sequence.incrementAndGet()
        enabled=true
        try {
            c.startForegroundService(Intent(c,LocalVisionService::class.java)
                .putExtra("token",data).putExtra("session",id))
        }catch(e:Exception){stop(c);throw e}
    }
    @Synchronized fun stop(c:Context){
        request=null
        val was=enabled
        enabled=false;sequence.incrementAndGet();frames=null;prepareUntil=0L
        if(was) c.stopService(Intent(c,LocalVisionService::class.java))
    }
}
class VisionConsentActivity:Activity(){
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        if(savedInstanceState==null){
            val m=getSystemService(MediaProjectionManager::class.java)
            val prompt=if(Build.VERSION.SDK_INT>=34)
                m.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
            else m.createScreenCaptureIntent()
            @Suppress("DEPRECATION")
            startActivityForResult(prompt,84)
        }
    }
    @Deprecated("Legacy activity result")
    override fun onActivityResult(code:Int,result:Int,data:Intent?){
        super.onActivityResult(code,result,data)
        if(code==84) LocalVision.complete(if(result==RESULT_OK)data else null)
        finish()
    }
    override fun onDestroy(){
        if(isFinishing)LocalVision.complete(null)
        super.onDestroy()
    }
}
class LocalVisionService:Service(){
    private val main=Handler(Looper.getMainLooper())
    private val thread=HandlerThread("Classic-frame")
    private lateinit var io:Handler
    private var projection:MediaProjection?=null
    private var display:VirtualDisplay?=null
    private var reader:ImageReader?=null
    private var id=-1L
    private var size=0 to 0
    private val off=object:BroadcastReceiver(){
        override fun onReceive(context:Context,intent:Intent){end()}
    }
    private val callback=object:MediaProjection.Callback(){
        override fun onStop(){end()}
        override fun onCapturedContentResize(width:Int,height:Int){
            if(width>0 && height>0 && LocalVision.current(id))runCatching { configure(width,height) }.onFailure{end()}
        }
    }
    private fun end(){
        if(LocalVision.current(id))SkydiveApp.instance.liveEngine.stopSession("Pelacakan layar berhenti")
        stopSelf()
    }
    override fun onCreate(){
        super.onCreate()
        thread.start();io=Handler(thread.looper)
        registerReceiver(off,IntentFilter(Intent.ACTION_SCREEN_OFF))
    }
    override fun onBind(p:Intent?)=null
    @Suppress("DEPRECATION")
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int{
        if(intent?.action=="stop"){end();return START_NOT_STICKY}
        id=intent?.getLongExtra("session",-1L)?:-1L
        if(!LocalVision.current(id)){stopSelf();return START_NOT_STICKY}
        try {
            val nm=getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel("local_vision","Pelacakan layar",NotificationManager.IMPORTANCE_LOW))
            val stop=PendingIntent.getService(this,83,Intent(this,javaClass).setAction("stop"),PendingIntent.FLAG_IMMUTABLE)
            val notification=Notification.Builder(this,"local_vision")
                .setContentTitle("Classic • Gemini Live aktif").setContentText("Ketuk untuk menghentikan sesi dan pelacakan layar")
                .setContentIntent(stop).setOngoing(true).setSmallIcon(R.drawable.ic_sky_status).build()
            startForeground(6148,notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            val token=intent?.getParcelableExtra<Intent>("token")?:error("permission")
            val m=getSystemService(MediaProjectionManager::class.java)
            val pr=m.getMediaProjection(Activity.RESULT_OK,token)?:error("projection")
            projection=pr;pr.registerCallback(callback,main)
            val wm=getSystemService(WindowManager::class.java)
            val bounds=if(Build.VERSION.SDK_INT>=30)wm.maximumWindowMetrics.bounds else {
                val pt=android.graphics.Point();wm.defaultDisplay.getRealSize(pt);android.graphics.Rect(0,0,pt.x,pt.y)
            }
            configure(bounds.width(),bounds.height())
        }catch(t:Exception){Log.w("ClassicRT","capture_error="+t.javaClass.simpleName);end()}
        return START_NOT_STICKY
    }
    private fun configure(sw:Int,sh:Int){
        if(size==(sw to sh))return
        size=sw to sh
        val factor=min(1f,544f/max(sw,sh))
        val w=(sw*factor).roundToInt().coerceAtLeast(2)
        val h=(sh*factor).roundToInt().coerceAtLeast(2)
        val density=resources.displayMetrics.densityDpi
        val next=ImageReader.newInstance(w,h,PixelFormat.RGBA_8888,3)
        val previous=reader;reader=next
        val sid=id
        var last:VisionFrame?=null
        var begin=SystemClock.elapsedRealtime();var count=0
        next.setOnImageAvailableListener({r->
            if(!LocalVision.current(sid))return@setOnImageAvailableListener
            val img=runCatching{r.acquireLatestImage()}.getOrNull()?:return@setOnImageAvailableListener
            try {
                val now=SystemClock.elapsedRealtime()
                val old=last
                if(old!=null && now-old.time<32)return@setOnImageAvailableListener
                if(img.width!=w||img.height!=h)return@setOnImageAvailableListener
                val plane=img.planes[0]
                val buf=plane.buffer.order(java.nio.ByteOrder.LITTLE_ENDIAN)
                val row=plane.rowStride;val step=plane.pixelStride
                val pixels=IntArray(w*h)
                for(y in 0 until h)for(x in 0 until w){
                    val raw=buf.getInt(y*row+x*step)
                    pixels[y*w+x]=((raw and 255) shl 16) or (raw and 0xff00) or ((raw ushr 16) and 255)
                }
                val frame=VisionFrame(now,w,h,pixels,sid);last=frame
                LocalVision.prepare(frame)
                if(old!=null) LocalVision.publish(frame,old)
                count++
                if(now-begin>=2000){
                    Log.i("ClassicRT","local_frames=$count elapsed_ms=${now-begin} size=${w}x$h")
                    count=0;begin=now
                }
            }catch(e:Exception){Log.w("ClassicRT","frame_drop="+e.javaClass.simpleName)}
            finally{img.close()}
        },io)
        if(display==null)display=projection!!.createVirtualDisplay("Classic local",w,h,density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,next.surface,null,main)
        else {display!!.resize(w,h,density);display!!.surface=next.surface}
        if(previous!=null)io.post{previous.close()}
    }
    override fun onDestroy(){
        unregisterReceiver(off)
        projection?.unregisterCallback(callback)
        display?.release()
        val r=reader;io.post{r?.close()};thread.quitSafely()
        projection?.stop()
        if(LocalVision.current(id))SkydiveApp.instance.liveEngine.stopSession("Sesi layar berakhir")
        super.onDestroy()
    }
}
