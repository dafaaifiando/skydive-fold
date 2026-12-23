package com.skydive.fold.ui.overlay

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.skydive.fold.SkydiveApp
import com.skydive.fold.core.routing.AgentPhase
import com.skydive.fold.ui.theme.SkydiveColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlin.math.roundToInt

/** The original annotation stream drives the native Sky pointer. */
@Composable
fun VisualAnnotationOverlay() {
    val annotationState by remember {
        SkydiveApp.instance.orchestrator.uiState
            .map { it.visualAnnotation }
            .distinctUntilChanged()
    }.collectAsState(initial = SkydiveApp.instance.orchestrator.uiState.value.visualAnnotation)
    val annotation = annotationState

    val phase by remember {
        SkydiveApp.instance.orchestrator.uiState
            .map { it.phase }
            .distinctUntilChanged()
    }.collectAsState(initial = SkydiveApp.instance.orchestrator.uiState.value.phase)

    val liveActive by remember {
        SkydiveApp.instance.liveEngine.state
            .map { it.isActive }
            .distinctUntilChanged()
    }.collectAsState(initial = SkydiveApp.instance.liveEngine.state.value.isActive)

    val enableGlidingCursor by remember {
        SkydiveApp.instance.configStore.config
            .map { it.enableGlidingCursor }
            .distinctUntilChanged()
    }.collectAsState(initial = SkydiveApp.instance.configStore.config.value.enableGlidingCursor)

    val sessionActive = liveActive ||
        phase == AgentPhase.THINKING ||
        phase == AgentPhase.ACTING

    // Preserve the original guidance and ripple-only modes. Only the cursor renderer changes.
    val rippleProgress = remember { Animatable(1f) }
    LaunchedEffect(annotation?.createdAtMs, enableGlidingCursor) {
        if (annotation?.tapPointNorm != null && !annotation.isGuidance && !enableGlidingCursor) {
            rippleProgress.snapTo(0f)
            rippleProgress.animateTo(1f, tween(360, easing = FastOutSlowInEasing))
        }
    }
    if (annotation == null && !(sessionActive && enableGlidingCursor)) return
    val guidanceArrowPath = remember { Path() }
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val widthPx = with(density) { maxWidth.toPx() }
        val heightPx = with(density) { maxHeight.toPx() }

        Canvas(modifier = Modifier.fillMaxSize()) {
            val pending = annotation?.multiTargetsNorm.orEmpty()
            if (enableGlidingCursor && pending.size > 1 && annotation?.isGuidance == false) {
                pending.take(annotation.multiActiveIndex.coerceIn(0, pending.size)).forEach { p ->
                    val center = Offset(p.first * size.width / 1000f, p.second * size.height / 1000f)
                    drawCircle(SkydiveColors.Emerald, 9.dp.toPx(), center, style = Stroke(2.dp.toPx()))
                    drawCircle(SkydiveColors.Emerald, 3.dp.toPx(), center)
                }
            }
            // 1. Guidance Mode ONLY: Highlight box + pointer arrow
            if (annotation != null && annotation.isGuidance) {
                val accentColor = SkydiveColors.Amber
                annotation.boundsNorm?.let { b ->
                    val left = (b.left / 1000f) * size.width
                    val top = (b.top / 1000f) * size.height
                    val w = ((b.right - b.left) / 1000f) * size.width
                    val h = ((b.bottom - b.top) / 1000f) * size.height

                    drawRoundRect(
                        color = accentColor.copy(alpha = 0.14f),
                        topLeft = Offset(left, top),
                        size = Size(w.coerceAtLeast(16f), h.coerceAtLeast(16f)),
                        cornerRadius = CornerRadius(18f, 18f)
                    )
                    drawRoundRect(
                        color = accentColor.copy(alpha = 0.92f),
                        topLeft = Offset(left, top),
                        size = Size(w.coerceAtLeast(16f), h.coerceAtLeast(16f)),
                        cornerRadius = CornerRadius(18f, 18f),
                        style = Stroke(width = 4.5f)
                    )

                    val targetX = left + w / 2f
                    val pointFromAbove = top > size.height * 0.22f
                    val tipY = if (pointFromAbove) top - 12f else top + h + 12f
                    val tailY = if (pointFromAbove) tipY - 64f else tipY + 64f

                    drawLine(
                        color = accentColor,
                        start = Offset(targetX, tailY),
                        end = Offset(targetX, tipY),
                        strokeWidth = 6f,
                        cap = StrokeCap.Round
                    )
                    guidanceArrowPath.reset()
                    val dir = if (pointFromAbove) -1f else 1f
                    guidanceArrowPath.moveTo(targetX - 15f, tipY + 18f * dir)
                    guidanceArrowPath.lineTo(targetX, tipY)
                    guidanceArrowPath.lineTo(targetX + 15f, tipY + 18f * dir)
                    drawPath(
                        path = guidanceArrowPath,
                        color = accentColor,
                        style = Stroke(width = 6f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    )
                }
            }

            if (annotation?.isGuidance != true) {
                if (!enableGlidingCursor && annotation?.tapPointNorm != null) {
                    val rp = rippleProgress.value
                    val cx = (annotation.tapPointNorm.first / 1000f) * size.width
                    val cy = (annotation.tapPointNorm.second / 1000f) * size.height
                    drawCircle(
                        color = SkydiveColors.Sky.copy(alpha = (1f - rp) * 0.45f),
                        radius = 18f + (rp * 50f),
                        center = Offset(cx, cy),
                        style = Stroke(width = 3.5f)
                    )
                }
            }
        }

        if (enableGlidingCursor && annotation?.isGuidance != true) {
            val points = annotation?.multiTargetsNorm.orEmpty()
            val step = annotation?.multiActiveIndex ?: 0
            val batch = points.size > 1
            if (!batch || step < points.size) {
                SkyPointerLayer(annotation?.tapPointNorm ?: points.getOrNull(step),
                    annotation?.swipeEndNorm, annotation?.createdAtMs, true,
                    if (batch) step + 1 else if (annotation?.secondaryStartNorm != null) 1 else 0, primary = true)
            }
            if (annotation?.secondaryStartNorm != null && annotation.secondaryEndNorm != null) {
                SkyPointerLayer(annotation.secondaryStartNorm, annotation.secondaryEndNorm,
                    annotation.createdAtMs, true, 2)
            }
            if (batch) points.forEachIndexed { index, point ->
                if (index > step) androidx.compose.runtime.key(index) {
                    SkyPointerLayer(point, null, annotation?.createdAtMs, false, index+1)
                }
            }
        }
        // 3. Guidance Mode Tooltip ONLY (Action Mode stays ultra-clean — zero extra box beside cursor!)
        if (annotation != null && annotation.isGuidance && annotation.caption.isNotBlank() && annotation.boundsNorm != null) {
            val b = annotation.boundsNorm
            val targetX = ((b.centerX / 1000f) * widthPx).roundToInt()
            val above = b.top > 260
            val tooltipEstW = with(density) { 260.dp.toPx() }
            val marginPx = with(density) { 12.dp.toPx() }
            val aboveOffsetPx = with(density) { 78.dp.toPx() }
            val belowOffsetPx = with(density) { 42.dp.toPx() }
            val minTopPx = with(density) { 64.dp.toPx() }
            val maxBottomMarginPx = with(density) { 96.dp.toPx() }

            val yPx = if (above) {
                (((b.top / 1000f) * heightPx) - aboveOffsetPx).coerceAtLeast(minTopPx).roundToInt()
            } else {
                (((b.bottom / 1000f) * heightPx) + belowOffsetPx).coerceAtMost((heightPx - maxBottomMarginPx).coerceAtLeast(minTopPx)).roundToInt()
            }
            val maxX = (widthPx - tooltipEstW - marginPx).coerceAtLeast(marginPx)
            val xPx = (targetX - (tooltipEstW / 2f)).coerceIn(marginPx, maxX).roundToInt()

            Box(
                modifier = Modifier
                    .offset { IntOffset(xPx, yPx) }
                    .widthIn(min = 160.dp, max = 280.dp)
                    .background(SkydiveColors.PillBackground, RoundedCornerShape(14.dp))
                    .border(1.dp, SkydiveColors.Amber.copy(alpha = 0.65f), RoundedCornerShape(14.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Text(
                    text = annotation.caption,
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    lineHeight = 18.sp
                )
            }
        }
    }
}

@Composable
private fun SkyPointerLayer(start: Pair<Int, Int>?, end: Pair<Int, Int>?, stamp: Long?, press: Boolean, badge: Int, primary:Boolean=false) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val pointer = remember(context) { SkydivePointer(context).apply { if(primary)alpha=0f } }
    androidx.compose.ui.viewinterop.AndroidView(
        factory = { pointer }, modifier = Modifier.fillMaxSize(), update = { it.badge(badge) }
    )
    androidx.compose.runtime.DisposableEffect(pointer) {
        pointer.targetChanged(true)
        onDispose { if(primary)pointer.park();pointer.targetChanged(false) }
    }
    LaunchedEffect(pointer, start, end, stamp) {
        if (start == null) {
            if(primary)pointer.park()
            return@LaunchedEffect
        }
        while (pointer.width == 0 || pointer.height == 0) androidx.compose.runtime.withFrameNanos { }
        if(primary){pointer.depart();pointer.alpha=1f}
        fun move(p: Pair<Int, Int>, down: Boolean, ms: Long) {
            pointer.point(p.first.coerceIn(0,1000) * pointer.width / 1000f,
                p.second.coerceIn(0,1000) * pointer.height / 1000f, down, ms)
        }
        move(start, press && end == null, if (press) 100L else 0L)
        if (end != null) {
            delay(100)
            move(end, true, 310L)
        }
    }
}

/** Distinguish simultaneous contacts by number and a muted badge, leaving the cloud white. */
data class SkyCursorStyle(val name: String, val rimStart: Color, val badgeBg: Color)

object SkyCursorPalette {
    val styles = listOf(
        SkyCursorStyle("Slate", Color(0xFFE5ECF7), Color(0xFF455D7B)),
        SkyCursorStyle("Clay", Color(0xFFF7EBEB), Color(0xFF875B5D)),
        SkyCursorStyle("Pine", Color(0xFFE0F2EF), Color(0xFF38675F)),
        SkyCursorStyle("Sand", Color(0xFFF7EFE1), Color(0xFF78603F)),
        SkyCursorStyle("Iris", Color(0xFFF0EAFB), Color(0xFF655683))
    )

    fun styleForIndex(index: Int): SkyCursorStyle {
        val safeIdx = ((index % styles.size) + styles.size) % styles.size
        return styles[safeIdx]
    }
}
