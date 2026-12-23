// Adapted from Joyride, MIT. See assets/licenses/Joyride.txt.
package com.skydive.fold.ui.overlay

import androidx.compose.ui.graphics.toArgb
import com.skydive.fold.R
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.FrameLayout

/** The cursor tip, pulse and injected touch all share the same screen coordinate.
 * Only the images move. Gesture delivery never waits for an animation. */
internal class SkydivePointer(context: Context, val isControl:Boolean=false) : FrameLayout(context) {
    // The compact touch control owns the resting position. The full-screen renderer
    // stays touch-transparent. A weak reference never extends a window's lifetime.
    private var connected=false
    private var thinking=false
    private var speaking=false
    private val d = resources.displayMetrics.density
    private val glide = PathInterpolator(.2f, 0f, .15f, 1f)
    private val ink = 0xff424e65.toInt()
    // A visual position only. Input authorization and gesture coordinates belong to the current window.
    private var destination: PointF? = null
    private var available = false
    private val glyph = requireNotNull(context.getDrawable(R.drawable.sky_cloud)).mutate()
    private val controlTip=PointF(CursorDock.INNER_DP*d,CursorDock.INNER_DP*d)
    private var landing:PointF?=null
    var onLand:((Float,Float)->Unit)?=null
    private val origin=IntArray(2)
    fun placeTip(x:Float,y:Float) {
        if(!isControl)return
        controlTip.set(x,y)
        cursor.animate().cancel()
        cursor.alpha=0f
        move(x,y,false,0L)
    }
    private var number = 0
    fun badge(value: Int) {
        if (number == value) return
        number = value
        cursor.invalidate()
    }
    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
        textSize = 9.5f * d
    }
    private val cursor = object : View(context) {
        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            glyph.setBounds(0, 0, w, h)
        }

        override fun onDraw(canvas: Canvas) {
            glyph.draw(canvas)
            // Keep the Live status inside the lower wing of the pointer.
            if (isControl && (thinking || connected)) {
                badgePaint.color = ink
                if (thinking) {
                    val phase = android.os.SystemClock.uptimeMillis() / 140.0
                    for (i in 0..2) {
                        val wave = (.5 + .5 * kotlin.math.sin(phase - i * 1.25)).toFloat()
                        canvas.drawCircle((9.6f + 3.4f * i) * d, (17.8f - wave) * d,
                            (.72f + .46f * wave) * d, badgePaint)
                    }
                } else {
                    canvas.drawCircle(13f * d, 17f * d, 2.25f * d, badgePaint)
                    if (speaking) {
                        badgePaint.color = Color.WHITE
                        canvas.drawCircle(13f * d, 17f * d, 1.22f * d, badgePaint)
                    }
                }
            }
            if (number <= 0) return
            val style = SkyCursorPalette.styleForIndex(number - 1)
            val x = 28f * d
            val y = 26f * d
            canvas.save()
            canvas.scale(if (scaleX < 0) -1f else 1f, if (scaleY < 0) -1f else 1f, x, y)
            badgePaint.color = style.rimStart.toArgb()
            canvas.drawCircle(x, y, 7.2f * d, badgePaint)
            badgePaint.color = style.badgeBg.toArgb()
            canvas.drawCircle(x, y, 6.2f * d, badgePaint)
            badgePaint.color = Color.WHITE
            canvas.drawText(number.toString(), x, y - (badgePaint.ascent()+badgePaint.descent())/2, badgePaint)
            canvas.restore()
        }
    }.apply {
        setLayerType(LAYER_TYPE_SOFTWARE, Paint().apply {
            setShadowLayer(1.35f*d, 0f, 0.7f*d, 0x67101a3a)
        })
    }
    // Animate only rotation, around the tip. Gliding and pressing own translation and scale.
    private val idle = CursorIdle()
    private val rocking = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = CursorIdle.PERIOD_MS
        repeatCount = ValueAnimator.INFINITE
        addUpdateListener {
            cursor.rotation = idle.angle(it.currentPlayTime)
            if(isControl && thinking)cursor.invalidate()
        }
    }
    private val pulse = object : View(context) {
        private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        override fun onDraw(canvas: Canvas) {
            pen.color = ink
            pen.strokeWidth = 2.6f * d
            canvas.drawCircle(width/2f, height/2f, 21*d, pen)
            pen.color = 0xfff3f6ff.toInt()
            pen.strokeWidth = 1.6f * d
            canvas.drawCircle(width/2f, height/2f, 21*d, pen)
        }
    }
    init {
        isClickable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        clipChildren = false
        // Touch coordinates and the parked cursor are measured from the left edge.
        layoutDirection = LAYOUT_DIRECTION_LTR
        addView(pulse, (62*d).toInt(), (62*d).toInt())
        addView(cursor, (CursorDock.ART_DP*d).toInt(), (CursorDock.ART_DP*d).toInt())
        cursor.pivotX = CursorDock.PIVOT_DP * d
        cursor.pivotY = CursorDock.PIVOT_DP * d
        targetChanged(false)
    }

    fun targetChanged(available: Boolean) {
        this.available = available
        pulse.animate().cancel()
        pulse.alpha = 0f
        if (available) showIfReady() else {
            cursor.animate().cancel()
            cursor.alpha = 0f
            stopIdle()
        }
    }

    // WindowManager dispatches the 48 dp control directly to its tap/drag listener.
    override fun onInterceptTouchEvent(ev:android.view.MotionEvent):Boolean =
        isControl || super.onInterceptTouchEvent(ev)

    fun indicate(active:Boolean,busy:Boolean,talking:Boolean) {
        if(connected==active && thinking==busy && speaking==talking)return
        connected=active;thinking=busy;speaking=talking
        cursor.invalidate()
    }
    // Landing and an explicit screenshot can finish in either order.
    // Only show the touch control when both operations are complete.
    private var inFlight = false
    private var capturing = false
    fun hideForCapture(hidden: Boolean) {
        capturing = hidden
        refreshControlVisibility()
    }
    private fun refreshControlVisibility() {
        if (isControl) visibility = if (capturing || inFlight) INVISIBLE else VISIBLE
    }
    private var away=false
    fun depart() {
        if(away)return
        val home=control?.get()?:return
        if(!home.isAttachedToWindow || home.width==0)return
        val xy=IntArray(2)
        home.getLocationOnScreen(xy)
        getLocationOnScreen(origin)
        cursor.alpha=0f
        move(xy[0]+home.controlTip.x-origin[0],xy[1]+home.controlTip.y-origin[1],false,0)
        landing=null
        // No invisible hit target at the previous position while the pointer flies.
        home.inFlight = true
        home.refreshControlVisibility()
        alpha=1f
        away=true
    }

    fun park() {
        if(away) {
            val home=control?.get()
            if(home!=null && home.isAttachedToWindow) {
                try {
                    landing?.let { home.onLand?.invoke(it.x,it.y) }
                } finally {
                    home.inFlight = false
                    home.refreshControlVisibility()
                }
            }
        }
        alpha=0f
        landing=null
        away=false
    }
    private fun stopIdle() {
        rocking.cancel()
        cursor.rotation = 0f
        idle.reset()
    }

    override fun onDetachedFromWindow() {
        if(away)park()
        if(control?.get()===this)control=null
        stopIdle()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (oldw > 0 && oldh > 0) {
            cursor.animate().cancel()
            cursor.alpha = 0f
            destination = null
            landing = null
        }
        showIfReady()
    }

    private fun showIfReady() {
        if (!available || width == 0 || height == 0) return
        // Show connection status before Home is ready without enabling input.
        if (cursor.alpha == 0f) {
            val last = destination
            // The transient layer starts at the current control tip.
            val startX = if(isControl)controlTip.x else width * .38f - cursor.measuredWidth / 2f + cursor.pivotX
            val startY = if(isControl)controlTip.y else height / 3f - 17*d + cursor.pivotY
            move(last?.x ?: startX, last?.y ?: startY, false, 0)
        }
        if (isAttachedToWindow && !rocking.isStarted && ValueAnimator.areAnimatorsEnabled()) rocking.start()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if(isControl)control=java.lang.ref.WeakReference(this)
        showIfReady()
    }

    fun point(x: Float, y: Float, press: Boolean = false, travelMs: Long = 100) {
        if (!available) return
        if(away)landing=PointF(x+origin[0],y+origin[1])
        move(x, y, press, travelMs)
    }

    private fun move(x: Float, y: Float, press: Boolean, travelMs: Long) {
        val moved = destination?.equals(x, y) != true
        if (moved) destination = PointF(x, y)
        if (width == 0 || height == 0) return
        if (rocking.isStarted && (moved || press)) {
            idle.move(rocking.currentPlayTime, if (press) maxOf(travelMs, PRESS_MS) else travelMs)
        }
        val left = x - cursor.pivotX
        val top = y - cursor.pivotY
        val sx = if (if(isControl) x>width/2f else CursorDock.axis(x,width,(CursorDock.CONTROL_DP*d).toInt(),d).flip) -1f else 1f
        val sy = if (if(isControl) y>height/2f else CursorDock.axis(y,height,(CursorDock.CONTROL_DP*d).toInt(),d).flip) -1f else 1f
        // A move and its click often arrive before the same display frame. Scale independently
        // so the click never cancels the trip to the point or delays the injected gesture.
        if (moved || cursor.alpha == 0f) {
            cursor.animate().cancel()
            cursor.scaleX = sx
            cursor.scaleY = sy
            if (cursor.alpha == 0f) {
                cursor.translationX = left
                cursor.translationY = top
                cursor.alpha = 1f
            } else {
                cursor.animate().translationX(left).translationY(top)
                    .setDuration(travelMs).setInterpolator(glide).start()
            }
        }
        if (!press) return
        pulse.animate().cancel()
        pulse.translationX = x - 31*d
        pulse.translationY = y - 31*d
        pulse.alpha = 1f
        pulse.scaleX = .25f
        pulse.scaleY = .25f
        pulse.animate().scaleX(1f).scaleY(1f).alpha(0f).setDuration(310).start()
        cursor.scaleX = sx * .82f
        cursor.scaleY = sy * .74f
        cursor.animate().scaleX(sx).scaleY(sy).setDuration(PRESS_MS)
            .setInterpolator(android.view.animation.OvershootInterpolator(2f)).start()
    }

    private companion object {
        var control:java.lang.ref.WeakReference<SkydivePointer>?=null
        const val PRESS_MS = 190L
    }
}
