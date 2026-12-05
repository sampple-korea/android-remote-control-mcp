package com.danielealbano.androidremotecontrolmcp.mcp.tools

import android.util.Log
import com.danielealbano.androidremotecontrolmcp.mcp.McpToolException
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequest
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequestParams
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** Reads only through the registered screen-state handler, including its screenshot restrictions. */
internal class ActionStateResponder(
    private val registrar: LoggedToolRegistrar,
    private val toolNamePrefix: String,
) {
    suspend fun execute(
        arguments: JsonObject?,
        defaultMode: String = "diff",
        includeOnError: Boolean = false,
        action: suspend () -> CallToolResult,
    ): CallToolResult {
        val mode = McpToolUtils.optionalString(arguments, "return_state", defaultMode)
        if (mode !in MODES) throw McpToolException.InvalidParams("return_state must be diff, full or none")
        val options =
            arguments?.get("screen_state_options")?.let {
                it as? JsonObject ?: throw McpToolException.InvalidParams("screen_state_options must be an object")
            }
        val baseline =
            if (mode == "diff") {
                val snap = McpToolUtils.optionalString(arguments, "snap", "")
                snap.ifBlank { readState(buildJsonObject {})?.snapshotId().orEmpty() }
            } else {
                ""
            }
        val result = action()
        val skipState = mode == "none" || (!includeOnError && result.isError == true)
        return if (skipState) result else appendState(result, options, baseline)
    }

    private suspend fun appendState(
        result: CallToolResult,
        options: JsonObject?,
        baseline: String,
    ): CallToolResult {
        val state =
            readState(
                buildJsonObject {
                    for ((key, value) in options.orEmpty()) {
                        if (key !in OWNED_OPTIONS) put(key, value)
                    }
                    if (baseline.isNotBlank()) {
                        put("baseline_snap", baseline)
                        put("diff", true)
                    }
                    if (options?.containsKey("settle") != true) put("settle", true)
                },
            )
        val extra = state?.content ?: listOf(TextContent(text = "Action succeeded; screen state unavailable."))
        return result.copy(content = result.content + extra)
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun readState(arguments: JsonObject): CallToolResult? {
        val name = GetScreenStateHandler.TOOL_NAME
        val handler = registrar.handlerFor(name) ?: return null
        return try {
            handler(CallToolRequest(CallToolRequestParams(name = "$toolNamePrefix$name", arguments = arguments)))
                .takeUnless { it.isError == true }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("MCP:ActionState", "Screen state read failed (${e.javaClass.simpleName})")
            null
        }
    }

    private fun CallToolResult.snapshotId(): String? =
        content
            .filterIsInstance<TextContent>()
            .firstOrNull()
            ?.text
            ?.lineSequence()
            ?.firstOrNull { it.startsWith("snap:") }
            ?.removePrefix("snap:")

    private companion object {
        val MODES = setOf("none", "full", "diff")
        val OWNED_OPTIONS = setOf("cursor", "diff", "baseline_snap")
    }
}

internal fun JsonObjectBuilder.addActionStateProperties(defaultMode: String = "diff") {
    putJsonObject("return_state") {
        put("type", "string")
        put("description", "diff, full, or none")
        put("default", defaultMode)
    }
    putJsonObject("screen_state_options") { put("type", "object") }
}
