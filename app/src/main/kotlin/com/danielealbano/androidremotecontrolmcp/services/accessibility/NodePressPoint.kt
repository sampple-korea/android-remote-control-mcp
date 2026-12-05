package com.danielealbano.androidremotecontrolmcp.services.accessibility

import android.graphics.Rect
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

internal data class NodePressPoint(
    val x: Float,
    val y: Float,
)

/** Physical touch is usable only if the live node center belongs to the intended display and window. */
internal fun unobstructedNodeCenter(node: AccessibilityNodeInfo): NodePressPoint? {
    val service = McpAccessibilityService.instance ?: return null
    val rect = Rect().also(node::getBoundsInScreen)
    val screen = service.getScreenInfo()
    val x = rect.exactCenterX()
    val y = rect.exactCenterY()
    val inBounds = rect.width() > 0 && rect.height() > 0 && x >= 0 && y >= 0 && x < screen.width && y < screen.height
    return if (inBounds && centerBelongsToWindow(service, node.windowId, x.toInt(), y.toInt())) {
        NodePressPoint(x, y)
    } else {
        null
    }
}

private fun centerBelongsToWindow(
    service: McpAccessibilityService,
    windowId: Int,
    x: Int,
    y: Int,
): Boolean {
    val windows = service.getAccessibilityWindows()
    try {
        val target = windows.firstOrNull { it.id == windowId } ?: return false
        val bounds = Rect()
        target.getBoundsInScreen(bounds)
        val isOverlay = target.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY
        return target.displayId == Display.DEFAULT_DISPLAY && !isOverlay &&
            bounds.contains(x, y) &&
            windows.none { other ->
                other.displayId == Display.DEFAULT_DISPLAY && other.layer > target.layer &&
                    bounds.also(other::getBoundsInScreen).contains(x, y)
            }
    } finally {
        @Suppress("DEPRECATION")
        windows.forEach(AccessibilityWindowInfo::recycle)
    }
}

/** Called only after the original Accessibility click returned false. */
internal fun promoteNodeClick(node: AccessibilityNodeInfo): Boolean {
    val target = Rect().also(node::getBoundsInScreen)
    val bounds = Rect()
    var current = node.parent
    for (attempt in 0 until MAX_ANCESTOR_PROMOTION) {
        val parent = current ?: break
        try {
            parent.getBoundsInScreen(bounds)
            val eligible = parent.isVisibleToUser && parent.isEnabled && parent.isClickable
            if (eligible && bounds.contains(target) &&
                parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            ) {
                return true
            }
            current = parent.parent
        } finally {
            @Suppress("DEPRECATION")
            parent.recycle()
        }
    }
    @Suppress("DEPRECATION")
    current?.recycle()
    return false
}

private const val MAX_ANCESTOR_PROMOTION = 4
