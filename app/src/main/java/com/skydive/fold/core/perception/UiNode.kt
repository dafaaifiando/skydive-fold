package com.skydive.fold.core.perception

import com.skydive.fold.core.fold.DisplayGeometry
import kotlinx.serialization.Serializable

@Serializable
data class NodeRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val centerX: Int get() = left + width / 2
    val centerY: Int get() = top + height / 2
    val area: Int get() = width * height
}

@Serializable
data class UiNode(
    val somId: Int,
    val text: String = "",
    val contentDescription: String = "",
    val viewId: String = "",
    val role: String = "View",
    val isClickable: Boolean = false,
    val isEditable: Boolean = false,
    val isScrollable: Boolean = false,
    val isVisualControl: Boolean = false,
    val isPassword: Boolean = false,
    val isChecked: Boolean? = null,
    val isFocused: Boolean = false,
    val isSelected: Boolean = false,
    val isAggregatedCard: Boolean = false,
    val isDisabled: Boolean = false,
    val canScrollForward: Boolean = false,
    val canScrollBackward: Boolean = false,
    val windowPackage: String = "",
    val boundsPx: NodeRect,
    val boundsNorm: NodeRect
) {
    val isUnlabeled: Boolean
        get() = text.isBlank() && contentDescription.isBlank()

    val displayLabel: String
        get() = when {
            text.isNotBlank() && contentDescription.isNotBlank() &&
                !text.equals(contentDescription, ignoreCase = true) -> "$text ($contentDescription)"
            text.isNotBlank() -> text
            contentDescription.isNotBlank() -> contentDescription
            viewId.isNotBlank() -> viewId.substringAfterLast('/')
            else -> role
        }
}

data class RawAccessibilityElement(
    val text: String,
    val contentDescription: String,
    val viewId: String,
    val className: String,
    val isClickable: Boolean,
    val isEditable: Boolean,
    val isScrollable: Boolean,
    val isCheckable: Boolean,
    val isChecked: Boolean,
    val isVisible: Boolean,
    val isEnabled: Boolean,
    val boundsPx: NodeRect,
    val isLeaf: Boolean = false,
    val isPassword: Boolean = false,
    val isFocused: Boolean = false,
    val isSelected: Boolean = false,
    val isAggregatedCard: Boolean = false,
    val canScrollForward: Boolean = false,
    val canScrollBackward: Boolean = false,
    val windowPackage: String = ""
)

data class ScreenSnapshot(
    val packageName: String,
    val nodes: List<UiNode>,
    val geometry: DisplayGeometry,
    val timestampMs: Long = System.currentTimeMillis(),
    val screenshotBase64Jpeg: String? = null,
    val isFlagSecureDetected: Boolean = false,
    val installedAppsHint: String = "",
    val visibleWindowPackages: List<String> = emptyList(),
    val isKeyboardOpen: Boolean = false
) {
    /** Include the middle of lists, text suffixes, focus, keyboard and geometry. */
    val stateFingerprint:String by lazy(LazyThreadSafetyMode.PUBLICATION) {
        var h=17L
        fun mix(v:Int){h=h*1000003L+v}
        mix(packageName.hashCode())
        mix(geometry.hashCode())
        mix(isKeyboardOpen.hashCode())
        mix(visibleWindowPackages.hashCode())
        for(n in nodes){
            mix(n.somId);mix(n.displayLabel.hashCode());mix(n.viewId.hashCode())
            mix(n.boundsNorm.centerX/10);mix(n.boundsNorm.centerY/10)
            mix(n.boundsNorm.width/10);mix(n.boundsNorm.height/10)
            mix(n.isFocused.hashCode());mix(n.isChecked.hashCode())
            mix(n.isSelected.hashCode());mix(n.isDisabled.hashCode())
        }
        h.toString()+"/"+nodes.size
    }
}
