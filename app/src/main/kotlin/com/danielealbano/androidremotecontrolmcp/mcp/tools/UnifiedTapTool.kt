package com.danielealbano.androidremotecontrolmcp.mcp.tools

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.danielealbano.androidremotecontrolmcp.mcp.McpToolException
import com.danielealbano.androidremotecontrolmcp.services.accessibility.AccessibilityNodeCache
import com.danielealbano.androidremotecontrolmcp.services.accessibility.AccessibilityServiceProvider
import com.danielealbano.androidremotecontrolmcp.services.accessibility.AccessibilityTreeParser
import com.danielealbano.androidremotecontrolmcp.services.accessibility.ActionExecutor
import com.danielealbano.androidremotecontrolmcp.services.accessibility.BoundsData
import com.danielealbano.androidremotecontrolmcp.services.accessibility.CachedNode
import com.danielealbano.androidremotecontrolmcp.services.accessibility.MultiWindowResult
import com.danielealbano.androidremotecontrolmcp.services.accessibility.NodeTouchCheck
import com.danielealbano.androidremotecontrolmcp.services.accessibility.WindowData
import com.danielealbano.androidremotecontrolmcp.services.accessibility.inspectNodeCenter
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

internal class UnifiedTapTool(
    private val executor: ActionExecutor,
    private val service: AccessibilityServiceProvider,
    private val parser: AccessibilityTreeParser,
    private val cache: AccessibilityNodeCache,
    private val resolver: NodeTargetResolver,
    private val scroller: ScrollToNodeTool,
    private val snapshots: SnapshotTargetResolver?,
) {
    fun register(
        registrar: LoggedToolRegistrar,
        prefix: String,
    ) {
        val responder = ActionStateResponder(registrar, prefix)
        registrar.addTool(
            NAME,
            "$prefix$NAME",
            "Tap by index+snap, node ID, selector, or device-pixel coordinates.",
            ToolSchema(properties = properties(prefix), required = emptyList()),
        ) { request -> responder.execute(request.arguments) { execute(request.arguments) } }
    }

    private suspend fun execute(arguments: JsonObject?): CallToolResult {
        val args = snapshots?.singular(arguments) ?: arguments
        val coordinates = args?.keys?.any { it == "x" || it == "y" } == true
        val options = TapOptions.parse(args, coordinates)
        return if (coordinates) {
            val x = McpToolUtils.requireFloat(args, "x")
            val y = McpToolUtils.requireFloat(args, "y")
            McpToolUtils.handleActionResult(touch(x, y, options), "Tap dispatched at ($x, $y)")
        } else {
            dispatchTarget(args, options)
        }
    }

    private suspend fun dispatchTarget(
        args: JsonObject?,
        options: TapOptions,
    ): CallToolResult {
        val target = resolver.parse(args)
        val screen = getFreshWindows(parser, service, cache)
        val visibleOnly = !options.autoScroll && McpToolUtils.optionalBoolean(args, "visible_only", true)
        return when (val resolution = resolve(target, screen, visibleOnly, args)) {
            is NodeResolution.Ambiguous -> {
                resolution.result
            }

            is NodeResolution.Resolved -> {
                val id = resolution.nodeId
                val node =
                    resolver.nodeOf(screen.windows, id)
                        ?: throw McpToolException.NodeNotFound("Target not found")
                if (node.visible || !options.autoScroll) {
                    dispatchNode(id, screen.windows, options)
                } else {
                    val direction =
                        requireScrollDirection(
                            buildJsonObject { put("direction", options.scrollDirection) },
                        )
                    when (val moved = scroller.scrollToVisible(target, direction)) {
                        is ScrollTargetResult.Ambiguous -> moved.result
                        is ScrollTargetResult.Visible -> dispatchNode(moved.node.id, moved.windows, options)
                    }
                }
            }
        }
    }

    private suspend fun resolve(
        target: NodeTarget,
        screen: MultiWindowResult,
        visibleOnly: Boolean,
        args: JsonObject?,
    ): NodeResolution {
        if (target !is NodeTarget.BySelector || args?.containsKey("nth") != true) {
            return resolver.resolve(target, screen.windows, visibleOnly)
        }
        val nth = McpToolUtils.requireInt(args, "nth")
        if (nth < 1) throw McpToolException.InvalidParams("nth must be positive")
        val selected =
            resolver.matches(target.selector, screen.windows, visibleOnly).getOrNull(nth - 1)
                ?: throw McpToolException.NodeNotFound("No selector match at position $nth")
        return NodeResolution.Resolved(selected.id)
    }

    private suspend fun dispatchNode(
        id: String,
        windows: List<WindowData>,
        options: TapOptions,
    ): CallToolResult {
        val accessibilityOnly = options.method == "accessibility"
        val result =
            when {
                options.requiresTouch -> touchNode(id, options)
                options.type == "long" -> executor.longClickNode(id, windows, accessibilityOnly)
                else -> executor.clickNode(id, windows, accessibilityOnly)
            }
        result.onFailure { mapNodeActionException(it, id) }
        return McpToolUtils.textResult("Tap dispatched on node '$id'")
    }

    private suspend fun touchNode(
        id: String,
        options: TapOptions,
    ): Result<Unit> {
        val cached = cache.get(id) ?: throw McpToolException.NodeNotFound("Node moved; read the screen again")
        val live = cached.node
        if (!live.refresh() || !live.isVisibleToUser || !live.isEnabled) {
            throw McpToolException.NodeNotFound("Node is no longer visible or enabled")
        }
        validateIdentity(id, cached)
        val point = requireTouchPoint(live)
        return touch(point.x, point.y, options)
    }

    private fun validateIdentity(
        id: String,
        cached: CachedNode,
    ) {
        val live = cached.node
        val rect = Rect().also(live::getBoundsInScreen)
        val bounds = BoundsData(rect.left, rect.top, rect.right, rect.bottom)
        if (parser.generateNodeId(live, bounds, cached.depth, cached.index, cached.parentId) != id) {
            throw McpToolException.NodeNotFound("Node changed; read the screen again")
        }
    }

    private fun requireTouchPoint(node: AccessibilityNodeInfo) =
        when (val check = inspectNodeCenter(node)) {
            is NodeTouchCheck.Clear -> check.point
            is NodeTouchCheck.Blocked -> throw McpToolException.NodeNotFound(check.reason)
        }

    private suspend fun touch(
        x: Float,
        y: Float,
        options: TapOptions,
    ): Result<Unit> =
        when (options.type) {
            "long" -> executor.longPress(x, y, options.duration)
            "double" -> executor.doubleTap(x, y)
            else -> executor.tap(x, y)
        }

    private fun properties(prefix: String): JsonObject =
        buildJsonObject {
            putNodeTargetProperties(prefix)
            addSnapshotTargetProperties()
            for (key in listOf("x", "y", "inset_percentage")) putJsonObject(key) { put("type", "number") }
            for (key in listOf("nth", "duration")) putJsonObject(key) { put("type", "integer") }
            for (key in listOf("auto_scroll", "visible_only")) putJsonObject(key) { put("type", "boolean") }
            putJsonObject("type") {
                put("type", "string")
                put("description", "normal (default), long, or double")
            }
            putJsonObject("method") {
                put("type", "string")
                put("description", "auto (default), accessibility, or touch")
            }
            putJsonObject("scroll_direction") {
                put("type", "string")
                put("description", "Auto-scroll direction; default down")
            }
            putJsonObject("return_state") {
                put("type", "string")
                put("description", "diff (default), full, or none")
            }
            putJsonObject("screen_state_options") { put("type", "object") }
        }

    companion object {
        const val NAME = "tap"
    }
}

private data class TapOptions(
    val method: String,
    val type: String,
    val duration: Long,
    val customDuration: Boolean,
    val autoScroll: Boolean,
    val scrollDirection: String,
) {
    val requiresTouch: Boolean get() = method == "touch" || type == "double" || customDuration

    companion object {
        private val METHODS = setOf("auto", "accessibility", "touch")
        private val TYPES = setOf("normal", "long", "double")
        private const val MAX_INSET = 50f
        private const val DEFAULT_INSET = 5f

        fun parse(
            args: JsonObject?,
            coordinates: Boolean,
        ): TapOptions {
            val method = McpToolUtils.optionalString(args, "method", "auto")
            val type = McpToolUtils.optionalString(args, "type", "normal")
            val autoScroll = McpToolUtils.optionalBoolean(args, "auto_scroll", false)
            val customDuration = args?.containsKey("duration") == true
            val direction = McpToolUtils.optionalString(args, "scroll_direction", "down")
            if (method !in METHODS || type !in TYPES) throw McpToolException.InvalidParams("Unknown tap method or type")
            validateTarget(args, coordinates, autoScroll)
            validateMethod(method, coordinates, type == "double" || customDuration)
            if (autoScroll && args?.containsKey("nth") == true) {
                throw McpToolException.InvalidParams("Select a unique target before using auto_scroll")
            }
            val inset = McpToolUtils.optionalFloat(args, "inset_percentage", DEFAULT_INSET)
            validateInset(inset)
            val duration = McpToolUtils.optionalLong(args, "duration", ActionExecutor.DEFAULT_LONG_PRESS_DURATION_MS)
            McpToolUtils.validatePositiveRange(duration, "duration", McpToolUtils.MAX_DURATION_MS)
            return TapOptions(method, type, duration, customDuration && type == "long", autoScroll, direction)
        }

        private fun validateTarget(
            args: JsonObject?,
            coordinates: Boolean,
            autoScroll: Boolean,
        ) {
            val hasNodeTarget = args?.keys?.any { it in NODE_TARGETS } == true
            if (coordinates && (autoScroll || hasNodeTarget)) {
                throw McpToolException.InvalidParams("Coordinates cannot be combined with node targets or auto_scroll")
            }
        }

        private fun validateMethod(
            method: String,
            coordinates: Boolean,
            needsTouch: Boolean,
        ) {
            if (method == "accessibility" && (coordinates || needsTouch)) {
                throw McpToolException.InvalidParams("Accessibility tap requires a node and supports normal or long")
            }
        }

        private fun validateInset(inset: Float) {
            if (inset !in 0f..MAX_INSET) throw McpToolException.InvalidParams("inset_percentage must be in 0..50")
        }

        private val NODE_TARGETS = setOf("node_id", "by", "value", "index")
    }
}
