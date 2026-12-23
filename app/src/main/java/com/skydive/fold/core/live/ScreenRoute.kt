package com.skydive.fold.core.live

import com.skydive.fold.core.perception.ScreenSnapshot
import com.skydive.fold.core.perception.UiNode

/** Resolve only the label chosen by Live. This never infers a user command.
 * TapNode still verifies the real window and target just before dispatch. */
internal object ScreenRoute {
    fun unique(snap: ScreenSnapshot, label: String, now: Long): UiNode? {
        val wanted = label.trim()
        if (wanted.isEmpty() || wanted.length > 160 || !wanted.any(Char::isLetterOrDigit)) return null
        if (snap.isFlagSecureDetected || snap.screenshotBase64Jpeg.isNullOrEmpty() ||
            now - snap.timestampMs !in 0L..1800L || snap.packageName.isBlank()) return null
        val match = snap.nodes.singleOrNull {
            !it.isUnlabeled && (it.text.trim().equals(wanted, true) ||
                it.contentDescription.trim().equals(wanted, true) ||
                it.displayLabel.trim().equals(wanted, true))
        } ?: return null
        val b = match.boundsPx
        if (match.isDisabled || !match.isClickable || match.isPassword || match.isEditable ||
            match.isAggregatedCard || b.width <= 0 || b.height <= 0 ||
            b.centerX !in 0 until snap.geometry.widthPx || b.centerY !in 0 until snap.geometry.heightPx ||
            (match.windowPackage.isNotBlank() && match.windowPackage != snap.packageName)) return null
        return match
    }
}

/** A model message can contain multiple simultaneous identical inspections.
 * Scope sharing to adjacent calls in that one message, never to the next turn.
 * The first response carries the image, each call gets its own response ID. */
internal class BatchInspection {
    private var last: ScreenSnapshot? = null
    private var apps = false
    private var at = 0L
    private var result = ""

    fun consume(name: String, includeApps: Boolean, screen: ScreenSnapshot?, now: Long): String? {
        val previous = last
        last = null
        return if (name == "inspect_screen" && previous != null && previous === screen &&
            apps == includeApps && now - at in 0L..80L) result else null
    }

    fun remember(screen: ScreenSnapshot?, includeApps: Boolean, text: String, now: Long) {
        last = screen?.takeIf { !it.isFlagSecureDetected && !it.screenshotBase64Jpeg.isNullOrEmpty() }
        apps = includeApps
        result = text
        at = now
    }
}
