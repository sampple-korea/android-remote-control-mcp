package com.danielealbano.androidremotecontrolmcp.mcp.tools

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.danielealbano.androidremotecontrolmcp.mcp.McpCaller
import com.danielealbano.androidremotecontrolmcp.mcp.McpToolException
import com.danielealbano.androidremotecontrolmcp.privacy.PrivacyToolGate
import com.danielealbano.androidremotecontrolmcp.services.accessibility.AccessibilityNodeCache
import com.danielealbano.androidremotecontrolmcp.services.accessibility.AccessibilityServiceProvider
import com.danielealbano.androidremotecontrolmcp.services.accessibility.AccessibilityTreeParser
import com.danielealbano.androidremotecontrolmcp.services.accessibility.BoundsData
import com.danielealbano.androidremotecontrolmcp.services.accessibility.CachedNode
import com.danielealbano.androidremotecontrolmcp.services.accessibility.IndexedNode
import com.danielealbano.androidremotecontrolmcp.services.accessibility.IndexedSnapshot
import com.danielealbano.androidremotecontrolmcp.services.accessibility.ScreenStateIndexStore
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

class SnapshotTargetResolver(
    private val store: ScreenStateIndexStore,
    private val service: AccessibilityServiceProvider,
    private val gate: PrivacyToolGate,
    private val parser: AccessibilityTreeParser? = null,
    private val cache: AccessibilityNodeCache? = null,
) {
    suspend fun singular(arguments: JsonObject?): JsonObject? {
        if (arguments == null || "index" !in arguments) return arguments
        if (arguments.keys.any { it in CONFLICTING_TARGETS }) {
            throw McpToolException.InvalidParams("index and snap cannot be combined with another target")
        }
        val id = resolve(arguments, listOf(McpToolUtils.requireInt(arguments, "index")), action = true).single()
        return buildJsonObject {
            arguments.forEach { (key, value) -> if (key != "index") put(key, value) }
            put("node_id", id)
        }
    }

    suspend fun plural(arguments: JsonObject?): JsonObject? {
        if (arguments == null || "indices" !in arguments) return arguments
        if (McpToolUtils.PARAM_NODE_IDS in arguments) {
            throw McpToolException.InvalidParams("Provide node_ids or indices, not both")
        }
        val numbers =
            readIndexArray(arguments).map { entry ->
                (entry as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
                    ?: throw McpToolException.InvalidParams("indices must contain positive integers")
            }
        val ids = resolve(arguments, numbers, action = false).map { JsonPrimitive(it) }
        return buildJsonObject {
            arguments.forEach { (key, value) -> if (key != "indices") put(key, value) }
            put(McpToolUtils.PARAM_NODE_IDS, JsonArray(ids))
        }
    }

    private fun readIndexArray(arguments: JsonObject): JsonArray {
        val numbers =
            arguments["indices"] as? JsonArray
                ?: throw McpToolException.InvalidParams("indices must be an array of positive integers")
        if (numbers.isEmpty() || numbers.size > GetNodeScreenshotsTool.MAX_NODE_IDS) {
            throw McpToolException.InvalidParams(
                "indices must contain 1 to ${GetNodeScreenshotsTool.MAX_NODE_IDS} items",
            )
        }
        return numbers
    }

    private suspend fun resolve(
        arguments: JsonObject,
        indices: List<Int>,
        action: Boolean,
    ): List<String> {
        val snapshot = readSnapshot(arguments)
        val targets =
            indices.map { index ->
                snapshot.entries[index]
                    ?: throw McpToolException.NodeNotFound("Unknown or ambiguous index $index; refresh screen")
            }
        if (snapshot.uiStructureVersion != service.uiStructureVersion()) verify(snapshot, targets, action)
        return targets.map { it.nodeId }
    }

    private suspend fun readSnapshot(arguments: JsonObject): IndexedSnapshot {
        val id = McpToolUtils.optionalString(arguments, "snap", "")
        if (id.isBlank()) throw McpToolException.InvalidParams("snap is required with a numeric target")
        val caller = currentCoroutineContext()[McpCaller]?.id ?: McpCaller.OPEN
        return store.get(caller, id)?.takeIf { matchesContext(it) } ?: throw expired(id)
    }

    private suspend fun matchesContext(snapshot: IndexedSnapshot): Boolean =
        snapshot.policySignature == gate.policySignature() && snapshot.screenInfo == service.getScreenInfo() &&
            snapshot.packageName == service.getCurrentPackageName() &&
            snapshot.activityName == service.getCurrentActivityName()

    private suspend fun verify(
        snapshot: IndexedSnapshot,
        targets: List<IndexedNode>,
        action: Boolean,
    ) {
        val parser = parser ?: throw expired(snapshot.snapId)
        val version = service.uiStructureVersion()
        val fresh = readFresh(snapshot, parser)
        val expected = targets.associateBy { it.nodeId }
        val appearances = countWindowMatches(fresh, expected)
        val verified = expected.values.all { appearances[it.nodeId] == 1 && matchesLive(parser, fresh, it, action) }
        if (!verified || !matchesContext(snapshot) || version != service.uiStructureVersion()) {
            throw expired(snapshot.snapId)
        }
    }

    private fun readFresh(
        snapshot: IndexedSnapshot,
        parser: AccessibilityTreeParser,
    ): FreshRead {
        val cache = cache ?: throw expired(snapshot.snapId)
        return readFreshOrExpired(snapshot, parser, cache)
    }

    private fun readFreshOrExpired(
        snapshot: IndexedSnapshot,
        parser: AccessibilityTreeParser,
        cache: AccessibilityNodeCache,
    ): FreshRead =
        try {
            getFreshRead(parser, service, cache)
        } catch (e: McpToolException.ActionFailed) {
            throw expired(snapshot.snapId, e)
        } catch (e: McpToolException.PermissionDenied) {
            throw expired(snapshot.snapId, e)
        }

    private fun expired(
        id: String,
        cause: Throwable? = null,
    ): McpToolException.SnapshotExpired =
        McpToolException.SnapshotExpired(id, "Snapshot expired or screen changed; refresh get_screen_state", cause)

    private companion object {
        val CONFLICTING_TARGETS = setOf("node_id", "by", "value", "x", "y")
    }
}

private fun countWindowMatches(
    fresh: FreshRead,
    expected: Map<String, IndexedNode>,
): Map<String, Int> {
    val appearances = mutableMapOf<String, Int>()
    for (window in fresh.result.windows) {
        val nodes = ArrayDeque(listOf(window.tree))
        while (nodes.isNotEmpty()) {
            val node = nodes.removeLast()
            expected[node.id]?.let {
                if (window.windowId != it.windowId || node.bounds != it.bounds) return emptyMap()
                appearances[node.id] = (appearances[node.id] ?: 0) + 1
            }
            nodes.addAll(node.children)
        }
    }
    return appearances
}

private fun matchesLive(
    parser: AccessibilityTreeParser,
    fresh: FreshRead,
    target: IndexedNode,
    action: Boolean,
): Boolean {
    val cached = fresh.nodes[target.nodeId] ?: return false
    val node = cached.node
    return eligible(node, target.windowId, action) && recomputeNodeMatches(parser, cached, target)
}

private fun eligible(
    node: AccessibilityNodeInfo,
    windowId: Int,
    action: Boolean,
): Boolean = node.refresh() && node.windowId == windowId && (!action || isActionable(node))

private fun isActionable(node: AccessibilityNodeInfo): Boolean = node.isVisibleToUser && node.isEnabled

private fun recomputeNodeMatches(
    parser: AccessibilityTreeParser,
    cached: CachedNode,
    target: IndexedNode,
): Boolean {
    val node = cached.node
    val rect = Rect().also(node::getBoundsInScreen)
    val bounds = BoundsData(rect.left, rect.top, rect.right, rect.bottom)
    return bounds == target.bounds &&
        parser.generateNodeId(node, bounds, cached.depth, cached.index, cached.parentId) == target.nodeId
}

internal fun JsonObjectBuilder.addSnapshotTargetProperties(plural: Boolean = false) {
    if (plural) {
        putJsonObject("indices") {
            put("type", "array")
            put("description", "Numbered targets from snap; mutually exclusive with node_ids.")
            putJsonObject("items") { put("type", "integer") }
        }
    } else {
        putJsonObject("index") {
            put("type", "integer")
            put("minimum", 1)
            put("description", "Numbered target from snap; mutually exclusive with other target types.")
        }
    }
    putJsonObject("snap") {
        put("type", "string")
        put("description", "Snapshot token from get_screen_state.")
    }
}
