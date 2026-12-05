package com.danielealbano.androidremotecontrolmcp.services.accessibility

import android.graphics.Rect
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

internal data class NodePressPoint(
    val x: Float,
    val y: Float,
)

internal sealed interface NodeTouchCheck {
    data class Clear(
        val point: NodePressPoint,
    ) : NodeTouchCheck

    data class Blocked(
        val reason: String,
    ) : NodeTouchCheck
}

/** Physical touch is usable only if the live node center belongs to the intended display and window. */
internal fun unobstructedNodeCenter(node: AccessibilityNodeInfo): NodePressPoint? =
    (inspectNodeCenter(node) as? NodeTouchCheck.Clear)?.point

internal fun inspectNodeCenter(node: AccessibilityNodeInfo): NodeTouchCheck {
    val service = McpAccessibilityService.instance ?: return NodeTouchCheck.Blocked("Accessibility service unavailable")
    val rect = Rect().also(node::getBoundsInScreen)
    val screen = service.getScreenInfo()
    val point = NodePressPoint(rect.exactCenterX(), rect.exactCenterY())
    val inBounds =
        rect.width() > 0 && rect.height() > 0 &&
            point.x >= 0 && point.y >= 0 && point.x < screen.width && point.y < screen.height
    return if (inBounds) {
        checkWindows(service, node.windowId, point)
    } else {
        NodeTouchCheck.Blocked("Node touch point is outside the screen")
    }
}

private fun checkWindows(
    service: McpAccessibilityService,
    windowId: Int,
    point: NodePressPoint,
): NodeTouchCheck {
    val windows = service.getAccessibilityWindows()
    return try {
        inspectWindowCenter(windows, windowId, point)
    } finally {
        @Suppress("DEPRECATION")
        windows.forEach(AccessibilityWindowInfo::recycle)
    }
}

internal fun inspectWindowCenter(
    windows: List<AccessibilityWindowInfo>,
    windowId: Int,
    point: NodePressPoint,
): NodeTouchCheck {
    val bounds = Rect()
    val x = point.x.toInt()
    val y = point.y.toInt()
    val target = windows.firstOrNull { it.id == windowId }
    val valid =
        target != null && target.displayId == Display.DEFAULT_DISPLAY &&
            target.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY &&
            bounds.also(target::getBoundsInScreen).contains(x, y)
    if (!valid) return NodeTouchCheck.Blocked("Node touch point is outside its window")
    val blocker =
        windows
            .asSequence()
            .filter { other ->
                other.displayId == Display.DEFAULT_DISPLAY && other.layer > target.layer &&
                    bounds.also(other::getBoundsInScreen).contains(x, y)
            }.maxByOrNull { it.layer }
    return if (blocker == null) NodeTouchCheck.Clear(point) else describeBlocker(blocker)
}

private fun describeBlocker(blocker: AccessibilityWindowInfo): NodeTouchCheck.Blocked {
    val type = AccessibilityTreeParser.mapWindowType(blocker.type)
    val packageName =
        blocker.root
            ?.packageName
            ?.toString()
            ?.takeIf { PACKAGE_NAME.matches(it) }
    val owner = packageName?.let { " ($it)" }.orEmpty()
    val hint =
        if (blocker.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
            "; dismiss the keyboard (e.g. press back) or scroll before tapping"
        } else {
            ""
        }
    return NodeTouchCheck.Blocked("Node touch point is obstructed by $type$owner$hint")
}

private val PACKAGE_NAME = Regex("[A-Za-z0-9_]+(?:[.][A-Za-z0-9_]+)*")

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
