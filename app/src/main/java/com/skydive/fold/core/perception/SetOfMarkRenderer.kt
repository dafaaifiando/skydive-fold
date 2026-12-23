package com.skydive.fold.core.perception

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.Base64
import java.io.ByteArrayOutputStream
import kotlin.math.min

/**
 * Renders minimalist Set-of-Mark numbered badges onto a downscaled JPEG screenshot
 * and detects FLAG_SECURE black frames.
 */
object SetOfMarkRenderer {

    // Crisp 768px short edge preserves small buttons, prices, chat text, and icons across Z Fold 7 Cover & Unfolded 8" displays!
    private const val TARGET_SHORT_EDGE = 768
    private const val JPEG_QUALITY = 83

    /**
     * Checks a pixel sample grid across the lower 80% of the screen (excluding the top 20% strip
     * where our visible Top-Center orb sits) to reliably detect FLAG_SECURE black screen frames.
     */
    fun isLikelyFlagSecureFrame(bitmap: Bitmap): Boolean {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 16 || h < 16) return false
        var nonBlackPixels = 0
        val steps = 10
        for (gx in 1 until steps) {
            val x = (w * gx) / steps
            // Start at gy = 2 (20% down) so the visible Top-Center floating orb never breaks detection
            for (gy in 2 until steps) {
                val y = (h * gy) / steps
                val pixel = bitmap.getPixel(x, y)
                val r = Color.red(pixel)
                val g = Color.green(pixel)
                val b = Color.blue(pixel)
                if (r > 8 || g > 8 || b > 8) {
                    nonBlackPixels++
                }
            }
        }
        return nonBlackPixels <= 2
    }

    fun renderAnnotatedBase64(
        source: Bitmap,
        nodes: List<UiNode>,
        drawMarks: Boolean = true,
        redactSecrets: Boolean = true,
        extraSensitiveRects: List<NodeRect> = emptyList()
    ): String {
        val shortEdge = min(source.width, source.height).coerceAtLeast(1)
        val scale = if (shortEdge > TARGET_SHORT_EDGE) {
            TARGET_SHORT_EDGE.toFloat() / shortEdge.toFloat()
        } else {
            1f
        }
        val outW = (source.width * scale).toInt().coerceAtLeast(1)
        val outH = (source.height * scale).toInt().coerceAtLeast(1)

        val scaled = Bitmap.createScaledBitmap(source, outW, outH, true)
        val working = scaled.copy(Bitmap.Config.ARGB_8888, true)
        if (scaled !== source && scaled !== working) {
            scaled.recycle()
        }

        val canvas = Canvas(working)

        // Local Privacy Shield (inspired by Benson): paint opaque redaction bars over passwords,
        // OTPs, credit card numbers, and API keys BEFORE any screenshot bytes leave the phone!
        if (redactSecrets && (nodes.isNotEmpty() || extraSensitiveRects.isNotEmpty())) {
            redactSensitiveNodesOnCanvas(canvas, nodes, extraSensitiveRects, outW, outH)
        }

        if (drawMarks && nodes.isNotEmpty()) {
            val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2f
                color = Color.argb(175, 56, 189, 248) // Skydive Sky Cyan
            }
            val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = Color.argb(230, 15, 23, 42) // Crisp dark slate pill
            }
            val badgeBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 1.5f
                color = Color.rgb(56, 189, 248)
            }
            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 20f
                isFakeBoldText = true
                textAlign = Paint.Align.CENTER
            }

            // Avoid covering text on chats, lists, articles and shopping grids.
            val interactiveNodes = nodes.filter { (it.isClickable || it.isEditable || it.isVisualControl) &&
                it.text.isBlank() && !it.isDisabled }.take(45)
            for (node in interactiveNodes) {
                val left = (node.boundsNorm.left / 1000f) * outW
                val top = (node.boundsNorm.top / 1000f) * outH
                val right = (node.boundsNorm.right / 1000f) * outW
                val bottom = (node.boundsNorm.bottom / 1000f) * outH
                val rect = RectF(left, top, right, bottom)
                canvas.drawRoundRect(rect, 8f, 8f, boxPaint)

                val label = node.somId.toString()
                val textW = textPaint.measureText(label)
                val badgeW = (textW + 16f).coerceAtLeast(26f)
                val badgeH = 25f
                // Keep small icon glyphs (e.g. Sort ↑↓, Filter sliders, Close X) completely visible!
                val isSmallTarget = rect.width() < badgeW + 6f || rect.height() < badgeH + 4f
                val bx = (if (isSmallTarget) rect.centerX() - badgeW / 2f else left)
                    .coerceIn(2f, (outW - badgeW - 2f).coerceAtLeast(2f))
                val preferredBy = if (isSmallTarget) {
                    if (top - badgeH - 2f >= 2f) top - badgeH - 2f else bottom + 2f
                } else {
                    top - 2f
                }
                val by = preferredBy.coerceIn(2f, (outH - badgeH - 2f).coerceAtLeast(2f))
                val badgeRect = RectF(bx, by, bx + badgeW, by + badgeH)
                canvas.drawRoundRect(badgeRect, 6f, 6f, badgeBgPaint)
                canvas.drawRoundRect(badgeRect, 6f, 6f, badgeBorderPaint)
                canvas.drawText(label, badgeRect.centerX(), badgeRect.centerY() + 7f, textPaint)
            }
        }

        val baos = ByteArrayOutputStream()
        working.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, baos)
        working.recycle()
        return Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
    }

    private fun redactSensitiveNodesOnCanvas(
        canvas: Canvas,
        nodes: List<UiNode>,
        extraSensitiveRects: List<NodeRect>,
        outW: Int,
        outH: Int
    ) {
        val rectsFromNodes = nodes.filter { n ->
            UiTreePruner.isSensitiveSecretText(n.text, n.isPassword) ||
                UiTreePruner.isSensitiveSecretText(n.contentDescription, false)
        }.map { it.boundsNorm }

        val allSensitiveRects = (rectsFromNodes + extraSensitiveRects).distinct()
        if (allSensitiveRects.isEmpty()) return

        val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.rgb(12, 16, 28)
        }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.5f
            color = Color.rgb(244, 63, 94) // Subtle rose privacy accent
        }
        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(248, 250, 252)
            textSize = 13f
            isFakeBoldText = true
            textAlign = Paint.Align.CENTER
        }

        for (b in allSensitiveRects) {
            val left = ((b.left / 1000f) * outW - 4f).coerceAtLeast(0f)
            val top = ((b.top / 1000f) * outH - 4f).coerceAtLeast(0f)
            val right = ((b.right / 1000f) * outW + 4f).coerceAtMost(outW.toFloat())
            val bottom = ((b.bottom / 1000f) * outH + 4f).coerceAtMost(outH.toFloat())
            val rect = RectF(left, top, right, bottom)
            canvas.drawRoundRect(rect, 8f, 8f, maskPaint)
            canvas.drawRoundRect(rect, 8f, 8f, borderPaint)
            if (rect.width() >= 60f && rect.height() >= 18f) {
                canvas.drawText("PRIVATE", rect.centerX(), rect.centerY() + 4.5f, labelPaint)
            }
        }
    }
}
