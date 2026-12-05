package com.danielealbano.androidremotecontrolmcp.mcp.tools

import android.os.SystemClock
import android.util.Log
import com.danielealbano.androidremotecontrolmcp.data.model.AppFilter
import com.danielealbano.androidremotecontrolmcp.data.model.AppInfo
import com.danielealbano.androidremotecontrolmcp.data.model.ToolPermissionsConfig
import com.danielealbano.androidremotecontrolmcp.mcp.McpToolException
import com.danielealbano.androidremotecontrolmcp.privacy.PrivacyToolGate
import com.danielealbano.androidremotecontrolmcp.services.accessibility.AccessibilityServiceProvider
import com.danielealbano.androidremotecontrolmcp.services.apps.AppManager
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.coroutines.delay
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import javax.inject.Inject

// ─────────────────────────────────────────────────────────────────────────────
// open_app
// ─────────────────────────────────────────────────────────────────────────────

/**
 * MCP tool handler for `open_app`.
 *
 * Opens (launches) an application by package ID or unique app name.
 *
 * **Input**: `{ "package_id": "<string>" }`
 * **Output**: `{ "content": [{ "type": "text", "text": "Application '<package_id>' launched successfully." }] }`
 */
class OpenAppHandler
    @Inject
    constructor(
        private val appManager: AppManager,
        private val service: AccessibilityServiceProvider? = null,
        private val privacyToolGate: PrivacyToolGate? = null,
    ) {
        @Suppress("TooGenericExceptionCaught")
        suspend fun execute(arguments: JsonObject?): CallToolResult {
            val hasPackage = arguments?.containsKey("package_id") == true
            val hasName = arguments?.containsKey("app_name") == true
            if (hasName == hasPackage) {
                throw McpToolException.InvalidParams("Provide exactly one of package_id or app_name")
            }
            val key = if (hasPackage) "package_id" else "app_name"
            val value = McpToolUtils.requireString(arguments, key).trim()
            if (value.isEmpty()) throw McpToolException.InvalidParams("Parameter '$key' must not be empty")
            return if (hasPackage) launch(value, arguments) else launchByName(value, arguments)
        }

        private suspend fun launchByName(
            name: String,
            arguments: JsonObject?,
        ): CallToolResult {
            val matches = appManager.listInstalledApps(nameQuery = name)
            val candidates = matches.filter { it.name.equals(name, ignoreCase = true) }.ifEmpty { matches }
            return when (candidates.size) {
                0 -> McpToolUtils.textResult("No installed app matches app_name.").copy(isError = true)
                1 -> launch(candidates.single().packageId, arguments)
                else -> ambiguous(candidates)
            }
        }

        private suspend fun ambiguous(apps: List<AppInfo>): CallToolResult {
            val preview = apps.take(MAX_APP_CANDIDATES)
            val names = privacyToolGate?.texts(preview.map { it.name to "app name" }) ?: preview.map { it.name }
            val choices =
                buildJsonArray {
                    preview.forEachIndexed { index, app ->
                        add(
                            buildJsonObject {
                                put("package_id", app.packageId)
                                names[index]?.let { put("name", it) }
                            },
                        )
                    }
                }
            return McpToolUtils
                .untrustedTextResult(
                    "Multiple apps match (${apps.size}); choose a package_id. No app was opened. Candidates: $choices",
                ).copy(isError = true)
        }

        private suspend fun launch(
            packageId: String,
            arguments: JsonObject?,
        ): CallToolResult {
            val wait = McpToolUtils.optionalBoolean(arguments, "wait_until_ready", true)
            val timeout = McpToolUtils.optionalLong(arguments, "timeout_ms", DEFAULT_READY_TIMEOUT_MS)
            McpToolUtils.validatePositiveRange(timeout, "timeout_ms", MAX_READY_TIMEOUT_MS)
            Log.d(TAG, "Executing open_app for package: $packageId")
            val result = appManager.openApp(packageId)
            result.onFailure { e ->
                throw McpToolException.ActionFailed("Failed to open application '$packageId': ${e.message}")
            }
            val ready = !wait || service == null || awaitPackage(service, packageId, timeout)
            val status = if (ready) "" else " Target was not confirmed ready before timeout."
            return McpToolUtils.textResult("Application '$packageId' launched successfully.$status")
        }

        private suspend fun awaitPackage(
            service: AccessibilityServiceProvider,
            packageId: String,
            timeout: Long,
        ): Boolean {
            val start = SystemClock.elapsedRealtime()
            var remaining = timeout
            while (remaining > 0 && service.isReady()) {
                if (service.isForegroundPackage(packageId)) {
                    if (!ScreenSettler(service).awaitIdle(remaining)) break
                    if (service.isForegroundPackage(packageId)) return true
                }
                delay(minOf(READY_POLL_MS, remaining))
                remaining = timeout - (SystemClock.elapsedRealtime() - start)
            }
            return false
        }

        fun register(
            registrar: LoggedToolRegistrar,
            toolNamePrefix: String,
        ) {
            val responder = ActionStateResponder(registrar, toolNamePrefix)
            registrar.addTool(
                toolName = TOOL_NAME,
                name = "$toolNamePrefix$TOOL_NAME",
                description =
                    "Opens (launches) an application by package ID or unique app name. " +
                        "The app must be installed and have a launchable activity. " +
                        "Waits for the target by default and returns its screen state.",
                inputSchema =
                    ToolSchema(
                        properties =
                            buildJsonObject {
                                addActionStateProperties("full")
                                putJsonObject("wait_until_ready") {
                                    put("type", "boolean")
                                    put("default", true)
                                }
                                putJsonObject("timeout_ms") {
                                    put("type", "integer")
                                    put("default", DEFAULT_READY_TIMEOUT_MS)
                                }
                                putJsonObject("app_name") {
                                    put("type", "string")
                                    put("description", "Exact or unique partial app label; omit package_id.")
                                }
                                putJsonObject("package_id") {
                                    put("type", "string")
                                    put("description", "The application package name (e.g., 'com.example.app')")
                                }
                            },
                        required = emptyList(),
                    ),
            ) { request -> responder.execute(request.arguments, defaultMode = "full") { execute(request.arguments) } }
        }

        companion object {
            const val TOOL_NAME = "open_app"
            private const val DEFAULT_READY_TIMEOUT_MS = 5_000L
            private const val MAX_READY_TIMEOUT_MS = 30_000L
            private const val READY_POLL_MS = 50L
            private const val MAX_APP_CANDIDATES = 10
            private const val TAG = "MCP:OpenAppHandler"
        }
    }

// ─────────────────────────────────────────────────────────────────────────────
// list_apps
// ─────────────────────────────────────────────────────────────────────────────

/**
 * MCP tool handler for `list_apps`.
 *
 * Lists installed applications on the device with optional filtering.
 *
 * **Input**: `{ "filter": "all"|"user"|"system" (optional), "name_query": "<string>" (optional) }`
 * **Output**: `{ "content": [{ "type": "text",
 *   "text": "[{\"package_id\":\"...\",\"name\":\"...\", ...}]" }] }`
 */
class ListAppsHandler
    @Inject
    constructor(
        private val appManager: AppManager,
        private val privacyToolGate: PrivacyToolGate,
    ) {
        @Suppress("TooGenericExceptionCaught")
        suspend fun execute(arguments: JsonObject?): CallToolResult {
            val filterStr = McpToolUtils.optionalString(arguments, "filter", "all")
            val filter =
                when (filterStr.lowercase()) {
                    "all" -> AppFilter.ALL

                    "user" -> AppFilter.USER

                    "system" -> AppFilter.SYSTEM

                    else -> throw McpToolException.InvalidParams(
                        "Parameter 'filter' must be one of: 'all', 'user', 'system'. Got: '$filterStr'",
                    )
                }

            val nameQuery = McpToolUtils.optionalString(arguments, "name_query", "").ifEmpty { null }

            Log.d(TAG, "Executing list_apps with filter=$filter, nameQuery=$nameQuery")
            val apps = appManager.listInstalledApps(filter, nameQuery)
            val redactedNames = privacyToolGate.texts(apps.map { it.name to "app name" })

            val jsonResult =
                buildJsonArray {
                    apps.forEachIndexed { index, app ->
                        add(
                            buildJsonObject {
                                put("package_id", app.packageId)
                                put("name", redactedNames[index])
                                if (app.versionName != null) {
                                    put("version_name", app.versionName)
                                }
                                put("version_code", app.versionCode)
                                put("is_system", app.isSystemApp)
                            },
                        )
                    }
                }

            return McpToolUtils.untrustedTextResult(Json.encodeToString(jsonResult))
        }

        fun register(
            registrar: LoggedToolRegistrar,
            toolNamePrefix: String,
        ) {
            registrar.addTool(
                toolName = TOOL_NAME,
                name = "$toolNamePrefix$TOOL_NAME",
                description =
                    "Lists installed applications on the device. " +
                        "Can filter by type (user, system, all) and by name substring.",
                inputSchema =
                    ToolSchema(
                        properties =
                            buildJsonObject {
                                putJsonObject("filter") {
                                    put("type", "string")
                                    put(
                                        "enum",
                                        buildJsonArray {
                                            add(JsonPrimitive("all"))
                                            add(JsonPrimitive("user"))
                                            add(JsonPrimitive("system"))
                                        },
                                    )
                                    put("description", "Filter by app type: 'all', 'user', or 'system'")
                                    put("default", "all")
                                }
                                putJsonObject("name_query") {
                                    put("type", "string")
                                    put("description", "Case-insensitive substring to filter by app name")
                                }
                            },
                        required = listOf(),
                    ),
            ) { request -> execute(request.arguments) }
        }

        companion object {
            const val TOOL_NAME = "list_apps"
            private const val TAG = "MCP:ListAppsHandler"
        }
    }

// ─────────────────────────────────────────────────────────────────────────────
// close_app
// ─────────────────────────────────────────────────────────────────────────────

/**
 * MCP tool handler for `close_app`.
 *
 * Kills a background application process.
 *
 * **Input**: `{ "package_id": "<string>" }`
 * **Output**: `{ "content": [{ "type": "text",
 *   "text": "Kill signal sent for application '<package_id>'..." }] }`
 */
class CloseAppHandler
    @Inject
    constructor(
        private val appManager: AppManager,
    ) {
        @Suppress("TooGenericExceptionCaught")
        suspend fun execute(arguments: JsonObject?): CallToolResult {
            val packageId = McpToolUtils.requireString(arguments, "package_id")
            if (packageId.isEmpty()) {
                throw McpToolException.InvalidParams("Parameter 'package_id' must not be empty")
            }

            Log.d(TAG, "Executing close_app for package: $packageId")
            val result = appManager.closeApp(packageId)
            result.onFailure { e ->
                throw McpToolException.ActionFailed("Failed to close application '$packageId': ${e.message}")
            }
            return McpToolUtils.textResult(
                "Kill signal sent for application '$packageId'. " +
                    "Note: this only affects background processes.",
            )
        }

        fun register(
            registrar: LoggedToolRegistrar,
            toolNamePrefix: String,
        ) {
            registrar.addTool(
                toolName = TOOL_NAME,
                name = "$toolNamePrefix$TOOL_NAME",
                description =
                    "Kills a background application process. This only works for apps " +
                        "that are in the background. For foreground apps that are hung or " +
                        "unresponsive, first use the '${toolNamePrefix}press_home' tool to send the app to the " +
                        "background, then call this tool. Note: some system " +
                        "processes may restart automatically after being killed.",
                inputSchema =
                    ToolSchema(
                        properties =
                            buildJsonObject {
                                putJsonObject("package_id") {
                                    put("type", "string")
                                    put("description", "The application package name (e.g., 'com.example.app')")
                                }
                            },
                        required = listOf("package_id"),
                    ),
            ) { request -> execute(request.arguments) }
        }

        companion object {
            const val TOOL_NAME = "close_app"
            private const val TAG = "MCP:CloseAppHandler"
        }
    }

// ─────────────────────────────────────────────────────────────────────────────
// Registration function
// ─────────────────────────────────────────────────────────────────────────────

/**
 * Registers all app management tools with the given [Server].
 */
fun registerAppManagementTools(
    registrar: LoggedToolRegistrar,
    appManager: AppManager,
    privacyToolGate: PrivacyToolGate,
    toolNamePrefix: String,
    perms: ToolPermissionsConfig,
    service: AccessibilityServiceProvider? = null,
) {
    if (perms.isToolEnabled(OpenAppHandler.TOOL_NAME)) {
        OpenAppHandler(appManager, service, privacyToolGate).register(registrar, toolNamePrefix)
    }
    if (perms.isToolEnabled(ListAppsHandler.TOOL_NAME)) {
        ListAppsHandler(appManager, privacyToolGate).register(registrar, toolNamePrefix)
    }
    if (perms.isToolEnabled(CloseAppHandler.TOOL_NAME)) CloseAppHandler(appManager).register(registrar, toolNamePrefix)
}
