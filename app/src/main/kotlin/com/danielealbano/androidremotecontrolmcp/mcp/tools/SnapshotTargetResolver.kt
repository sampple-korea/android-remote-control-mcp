package com.danielealbano.androidremotecontrolmcp.mcp.tools

import com.danielealbano.androidremotecontrolmcp.mcp.McpCaller
import com.danielealbano.androidremotecontrolmcp.mcp.McpToolException
import com.danielealbano.androidremotecontrolmcp.privacy.PrivacyToolGate
import com.danielealbano.androidremotecontrolmcp.services.accessibility.AccessibilityServiceProvider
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
) {
    suspend fun singular(arguments: JsonObject?): JsonObject? {
        if (arguments == null || "index" !in arguments) return arguments
        if (arguments.keys.any { it in CONFLICTING_TARGETS }) {
            throw McpToolException.InvalidParams("index and snap cannot be combined with another target")
        }
        val id = snapshot(arguments).nodeId(McpToolUtils.requireInt(arguments, "index"))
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
        val numbers = readIndexArray(arguments)
        val snapshot = snapshot(arguments)
        val ids =
            numbers.map { entry ->
                val value =
                    (entry as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
                        ?: throw McpToolException.InvalidParams("indices must contain positive integers")
                JsonPrimitive(snapshot.nodeId(value))
            }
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

    private suspend fun snapshot(arguments: JsonObject): IndexedSnapshot {
        val id = McpToolUtils.optionalString(arguments, "snap", "")
        if (id.isBlank()) throw McpToolException.InvalidParams("snap is required with a numeric target")
        val caller = currentCoroutineContext()[McpCaller]?.id ?: McpCaller.OPEN
        val signature = gate.policySignature()
        return store.get(caller, id)?.takeIf {
            it.policySignature == signature &&
                it.uiStructureVersion == service.uiStructureVersion() && it.screenInfo == service.getScreenInfo() &&
                it.packageName == service.getCurrentPackageName() && it.activityName == service.getCurrentActivityName()
        } ?: throw McpToolException.NodeNotFound("Snapshot expired or screen changed; refresh get_screen_state")
    }

    private fun IndexedSnapshot.nodeId(index: Int): String =
        entries[index]?.nodeId
            ?: throw McpToolException.NodeNotFound("Unknown or ambiguous index $index; refresh screen")

    private companion object {
        val CONFLICTING_TARGETS = setOf("node_id", "by", "value", "x", "y")
    }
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
