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
        val mode = parseMode(arguments, defaultMode)
        val options = parseOptions(arguments)
        val baseline =
            if (mode == "diff") {
                val snap = McpToolUtils.optionalString(arguments, "snap", "")
                snap.ifBlank { findBaseline(options).orEmpty() }
            } else {
                ""
            }
        val result =
            try {
                action()
            } catch (e: McpToolException.SnapshotExpired) {
                if (mode == "none") throw e
                val error = McpToolUtils.textResult(e.message ?: "Snapshot expired").copy(isError = true)
                return appendState(error, options, if (mode == "diff") e.snapId else "", settleByDefault = false)
            }
        val skipState = mode == "none" || (!includeOnError && result.isError == true)
        return if (skipState) result else appendState(result, options, baseline)
    }

    private fun parseMode(
        arguments: JsonObject?,
        defaultMode: String,
    ): String {
        val mode = McpToolUtils.optionalString(arguments, "return_state", defaultMode)
        if (mode !in MODES) throw McpToolException.InvalidParams("return_state must be diff, full or none")
        return mode
    }

    private fun parseOptions(arguments: JsonObject?): JsonObject? =
        arguments?.get("screen_state_options")?.let {
            it as? JsonObject ?: throw McpToolException.InvalidParams("screen_state_options must be an object")
        }

    private suspend fun findBaseline(options: JsonObject?): String? {
        val saved =
            try {
                registrar.screenBaseline?.invoke(options)
            } catch (_: McpToolException) {
                null
            }
        return saved ?: readState(
            buildJsonObject {
                for ((key, value) in options.orEmpty()) {
                    if (key in FORMAT_OPTIONS) put(key, value)
                }
            },
        )?.snapshotId()
    }

    private suspend fun appendState(
        result: CallToolResult,
        options: JsonObject?,
        baseline: String,
        settleByDefault: Boolean = true,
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
                    if (settleByDefault && options?.containsKey("settle") != true) put("settle", true)
                },
            )
        val unavailable =
            if (result.isError == true) "Screen state unavailable." else "Action succeeded; screen state unavailable."
        val extra = state?.content ?: listOf(TextContent(text = unavailable))
        val warning = McpToolUtils.UNTRUSTED_CONTENT_WARNING + "\n"
        val alreadyWarned = result.content.any { it is TextContent && it.text.startsWith(warning) }
        val appended =
            if (alreadyWarned) {
                extra.map { if (it is TextContent) it.copy(text = it.text.removePrefix(warning)) else it }
            } else {
                extra
            }
        return result.copy(content = result.content + appended)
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
        val FORMAT_OPTIONS = setOf("include_offscreen", "include_hierarchy", "include_node_ids", "interactive_only")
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
