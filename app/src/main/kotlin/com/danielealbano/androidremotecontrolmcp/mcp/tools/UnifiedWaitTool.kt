package com.danielealbano.androidremotecontrolmcp.mcp.tools

import android.os.SystemClock
import com.danielealbano.androidremotecontrolmcp.mcp.McpToolException
import com.danielealbano.androidremotecontrolmcp.privacy.PrivacyToolGate
import com.danielealbano.androidremotecontrolmcp.services.accessibility.AccessibilityNodeCache
import com.danielealbano.androidremotecontrolmcp.services.accessibility.AccessibilityServiceProvider
import com.danielealbano.androidremotecontrolmcp.services.accessibility.AccessibilityTreeParser
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

internal class UnifiedWaitTool(
    private val service: AccessibilityServiceProvider,
    private val parser: AccessibilityTreeParser,
    private val cache: AccessibilityNodeCache,
    private val resolver: NodeTargetResolver,
    private val privacyToolGate: PrivacyToolGate,
) {
    fun register(
        registrar: LoggedToolRegistrar,
        prefix: String,
    ) {
        val responder = ActionStateResponder(registrar, prefix)
        registrar.addTool(
            NAME,
            "$prefix$NAME",
            "Wait for idle, node or text appearance/disappearance, or a foreground package.",
            ToolSchema(properties = properties(prefix), required = emptyList()),
        ) { request -> responder.execute(request.arguments, defaultMode = "none") { execute(request.arguments) } }
    }

    private suspend fun execute(arguments: JsonObject?): CallToolResult {
        val condition = McpToolUtils.optionalString(arguments, "condition", "idle")
        val timeout = McpToolUtils.optionalLong(arguments, "timeout", DEFAULT_TIMEOUT_MS)
        McpToolUtils.validatePositiveRange(timeout, "timeout", MAX_TIMEOUT_MS)
        return when (condition) {
            "idle" -> {
                waitForIdle(arguments, timeout)
            }

            "node_appears", "node_disappears", "text_contains", "text_disappears" -> {
                val selector = readSelector(arguments, condition)
                awaitNode(selector, timeout, condition)
            }

            "package_is" -> {
                val packageId = McpToolUtils.requireString(arguments, "package_id")
                if (packageId.isBlank()) throw McpToolException.InvalidParams("package_id must not be blank")
                awaitPackage(packageId, timeout)
            }

            else -> {
                throw McpToolException.InvalidParams("Unknown wait condition")
            }
        }
    }

    private suspend fun waitForIdle(
        arguments: JsonObject?,
        timeout: Long,
    ): CallToolResult =
        if (arguments?.containsKey("match_percentage") == true) {
            WaitForIdleTool(service).execute(
                buildJsonObject {
                    arguments.forEach { (key, value) -> put(key, value) }
                    put("timeout", timeout)
                },
            )
        } else if (ScreenSettler(service).awaitIdle(timeout)) {
            McpToolUtils.textResult("Screen is idle")
        } else {
            McpToolUtils.textResult("Wait timed out: idle").copy(isError = true)
        }

    private suspend fun readSelector(
        arguments: JsonObject?,
        condition: String,
    ): NodeSelector {
        val target =
            if (condition == "text_contains" || condition == "text_disappears") {
                resolver.parse(
                    buildJsonObject {
                        put("by", "text")
                        put("value", McpToolUtils.requireString(arguments, "text"))
                        put("exact_match", false)
                    },
                )
            } else {
                resolver.parse(arguments)
            }
        return (target as? NodeTarget.BySelector)?.selector
            ?: throw McpToolException.InvalidParams("This wait condition requires a selector")
    }

    private suspend fun awaitNode(
        selector: NodeSelector,
        timeout: Long,
        condition: String,
    ): CallToolResult {
        val start = SystemClock.elapsedRealtime()
        var remaining = timeout
        var attempts = 0
        var outcome: CallToolResult? = null
        while (remaining > 0 && outcome == null) {
            attempts++
            val windows =
                try {
                    getFreshWindows(parser, service, cache).windows
                } catch (_: McpToolException.ActionFailed) {
                    null
                }
            if (windows != null) {
                val match = resolver.matches(selector, windows, onScreenOnly = true).firstOrNull()
                if (condition == "node_disappears" || condition == "text_disappears") {
                    if (match == null) outcome = McpToolUtils.textResult("Condition met: $condition")
                } else if (match != null) {
                    val redacted = McpToolUtils.redactElements(privacyToolGate, windows, listOf(match)).single()
                    val result =
                        buildJsonObject {
                            put("found", true)
                            put("elapsedMs", SystemClock.elapsedRealtime() - start)
                            put("attempts", attempts)
                            put("node", McpToolUtils.buildNodeJson(redacted))
                        }
                    outcome = McpToolUtils.untrustedTextResult(result.toString())
                }
            }
            remaining = timeout - (SystemClock.elapsedRealtime() - start)
            if (remaining > 0 && outcome == null) delay(minOf(POLL_MS, remaining))
        }
        return outcome ?: McpToolUtils.textResult("Wait timed out: $condition").copy(isError = true)
    }

    private suspend fun awaitPackage(
        packageId: String,
        timeout: Long,
    ): CallToolResult {
        val start = SystemClock.elapsedRealtime()
        var remaining = timeout
        while (remaining > 0) {
            if (service.isForegroundPackage(packageId)) return McpToolUtils.textResult("Condition met: package_is")
            delay(minOf(POLL_MS, remaining))
            remaining = timeout - (SystemClock.elapsedRealtime() - start)
        }
        return McpToolUtils.textResult("Wait timed out: package_is").copy(isError = true)
    }

    private fun properties(prefix: String): JsonObject =
        JsonObject(
            buildJsonObject {
                putNodeTargetProperties(prefix)
                putJsonObject("condition") {
                    put("type", "string")
                    put(
                        "description",
                        "idle, node_appears, node_disappears, text_contains, text_disappears, package_is",
                    )
                }
                putJsonObject("text") { put("type", "string") }
                putJsonObject("package_id") { put("type", "string") }
                putJsonObject("timeout") {
                    put("type", "integer")
                    put("default", DEFAULT_TIMEOUT_MS)
                }
                putJsonObject("match_percentage") { put("type", "integer") }
                putJsonObject("snap") { put("type", "string") }
                addActionStateProperties("none")
            }.filterKeys { it != "node_id" },
        )

    companion object {
        const val NAME = "wait"
        private const val POLL_MS = 100L
        private const val DEFAULT_TIMEOUT_MS = 5_000L
        private const val MAX_TIMEOUT_MS = 30_000L
    }
}

/** The active root is not an arbitrary window from a split-screen or background application. */
internal fun AccessibilityServiceProvider.isForegroundPackage(packageId: String): Boolean {
    if (!isReady()) return false
    val rootPackage = getRootNode()?.packageName?.toString()
    return (rootPackage ?: getCurrentPackageName()) == packageId
}
