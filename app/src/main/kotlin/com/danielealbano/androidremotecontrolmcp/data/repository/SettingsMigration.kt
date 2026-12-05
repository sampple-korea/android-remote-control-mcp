package com.danielealbano.androidremotecontrolmcp.data.repository

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import com.danielealbano.androidremotecontrolmcp.data.model.BindingAddress
import com.danielealbano.androidremotecontrolmcp.data.model.ScreenshotFormat
import com.danielealbano.androidremotecontrolmcp.data.model.ScreenshotResolution
import com.danielealbano.androidremotecontrolmcp.data.model.ServerConfig
import com.danielealbano.androidremotecontrolmcp.data.model.ToolPermissionsConfig
import com.danielealbano.androidremotecontrolmcp.data.model.TunnelProviderType
import kotlin.random.Random

internal fun migrateSettings(prefs: MutablePreferences) {
    val existingInstall = isExistingInstall(prefs)
    // One-time bearer-enabled migration (idempotent; guarded).
    if (prefs[BEARER_TOKEN_ENABLED_INITIALIZED_KEY] != true) {
        val wasInitialized = prefs[BEARER_TOKEN_INITIALIZED_KEY] == true
        val hadToken = !prefs[BEARER_TOKEN_KEY].isNullOrEmpty()
        prefs[BEARER_TOKEN_ENABLED_KEY] = if (wasInitialized) hadToken else true
        prefs[BEARER_TOKEN_ENABLED_INITIALIZED_KEY] = true
    }
    // Bearer-token auto-generation: only when bearer is enabled and empty.
    if (prefs[BEARER_TOKEN_INITIALIZED_KEY] != true) {
        if (prefs[BEARER_TOKEN_ENABLED_KEY] == true && prefs[BEARER_TOKEN_KEY].isNullOrEmpty()) {
            prefs[BEARER_TOKEN_KEY] = generateTokenString()
        }
        prefs[BEARER_TOKEN_INITIALIZED_KEY] = true
    }
    migrateTunnelProvider(prefs)
    migrateOptimalDefaultsIfNeeded(prefs)
    initTunnelLocalPort(prefs, existingInstall)
}

/**
 * One-time tunnel-provider migration: an install that ever wrote a tunnel setting without choosing a
 * provider was using the old default (Cloudflare) and keeps it; a fresh install (no tunnel key at all)
 * gets the default, Cloudflare.
 */
private fun migrateTunnelProvider(prefs: MutablePreferences) {
    if (prefs[TUNNEL_PROVIDER_MIGRATED_KEY] == true) return
    if (tunnelSettingKeys().any { prefs.contains(it) } && prefs[TUNNEL_PROVIDER_KEY] == null) {
        prefs[TUNNEL_PROVIDER_KEY] = TunnelProviderType.CLOUDFLARE.name
    }
    prefs[TUNNEL_PROVIDER_MIGRATED_KEY] = true
}

/** The tunnel settings other than the provider. */
private fun tunnelSettingKeys(): List<Preferences.Key<*>> =
    listOf(
        TUNNEL_ENABLED_KEY,
        NGROK_AUTHTOKEN_KEY,
        NGROK_DOMAIN_KEY,
        CLOUDFLARE_TUNNEL_MODE_KEY,
        CLOUDFLARE_TUNNEL_TOKEN_KEY,
        CLOUDFLARE_TUNNEL_EXTRA_ARGS_KEY,
    )

/**
 * Whether [prefs] were saved with HTTPS on and a Cloudflare/ngrok tunnel enabled on Localhost or Network: the tunnel
 * never ran, as it could not while the server served HTTPS. Read after [migrateTunnelProvider].
 */
private fun httpsKeptTunnelOff(prefs: Preferences): Boolean =
    prefs[HTTPS_ENABLED_KEY] == true &&
        prefs[TUNNEL_ENABLED_KEY] == true &&
        prefs[TUNNEL_PROVIDER_KEY] in setOf(TunnelProviderType.CLOUDFLARE.name, TunnelProviderType.NGROK.name) &&
        prefs[BINDING_ADDRESS_KEY] != BindingAddress.SPECIFIC.name

private val CONSOLIDATED_TOOL_GROUPS =
    mapOf(
        "tap" to setOf("long_press", "double_tap", "click_node", "long_click_node", "tap_node"),
        "gesture" to setOf("swipe", "pinch", "custom_gesture"),
        "system_action" to
            setOf(
                "press_back",
                "press_home",
                "press_recents",
                "open_notifications",
                "open_quick_settings",
                "dismiss_keyboard",
            ),
        "wait" to setOf("wait_for_idle", "wait_for_node"),
        "list_cameras" to setOf("list_camera_photo_resolutions", "list_camera_video_resolutions"),
        "file_edit" to setOf("append_file", "file_replace"),
        "transfer_file" to setOf("read_file_chunk", "write_file_chunk", "file_info", "read_root_file"),
        "notification_interact" to
            setOf(
                "notification_open",
                "notification_dismiss",
                "notification_snooze",
                "notification_action",
                "notification_reply",
            ),
    )

private fun migrateToolPermissions(rawJson: String): String {
    val original = ToolPermissionsConfig.fromJson(rawJson) ?: return rawJson
    val disabled = original.disabledTools.toMutableSet()
    val params = original.disabledParams.toMutableMap()
    for ((replacement, legacy) in CONSOLIDATED_TOOL_GROUPS) {
        if (legacy.any { it in disabled || !params[it].isNullOrEmpty() }) disabled.add(replacement)
        disabled.removeAll(legacy)
        legacy.forEach { params.remove(it) }
    }
    if (disabled.remove("type_virtual_keyboard") || !params["type_virtual_keyboard"].isNullOrEmpty()) {
        params["edit_text"] = params["edit_text"].orEmpty() + "vkbd"
    }
    params.remove("type_virtual_keyboard")
    return ToolPermissionsConfig(disabled, params).toJson()
}

private fun migrateOptimalDefaultsIfNeeded(prefs: MutablePreferences) {
    if ((prefs[SETTINGS_SCHEMA_VERSION_KEY] ?: 0) >= CURRENT_SETTINGS_SCHEMA_VERSION) return
    prefs[SCREENSHOT_FORMAT_KEY] = ScreenshotFormat.WEBP.name
    prefs[SCREENSHOT_RESOLUTION_KEY] = ScreenshotResolution.MEDIUM.name
    prefs[ROOT_INPUT_ENABLED_KEY] = true
    prefs[TOOL_CALL_INDICATOR_ENABLED_KEY] = false
    prefs[TOOL_PERMISSIONS_KEY]?.let { prefs[TOOL_PERMISSIONS_KEY] = migrateToolPermissions(it) }
    prefs[SETTINGS_SCHEMA_VERSION_KEY] = CURRENT_SETTINGS_SCHEMA_VERSION
}

/**
 * Whether [prefs] were saved by an earlier run of the app: every first run since bearer tokens are generated marks
 * [BEARER_TOKEN_INITIALIZED_KEY], and a server port or tunnel setting is only saved by a user. MUST be read before
 * the first-run writes of [SettingsRepositoryImpl.ensureAuthModelMigrated].
 */
private fun isExistingInstall(prefs: Preferences): Boolean =
    prefs[BEARER_TOKEN_INITIALIZED_KEY] == true ||
        prefs.contains(PORT_KEY) ||
        prefs.contains(TUNNEL_PROVIDER_KEY) ||
        tunnelSettingKeys().any { prefs.contains(it) }

/**
 * One-time tunnel local port. An existing install keeps forwarding its Cloudflare/ngrok tunnel to the server port,
 * as it did so far (a Cloudflare named tunnel's dashboard points at it); a fresh install gets a random port, so that
 * a tunnel listener of its own never takes the server port. So does an existing install whose HTTPS kept its
 * tunnel off ([httpsKeptTunnelOff]): on the server port that tunnel would now keep the server from starting.
 */
private fun initTunnelLocalPort(
    prefs: MutablePreferences,
    existingInstall: Boolean,
) {
    if (prefs.contains(TUNNEL_LOCAL_PORT_KEY)) return
    prefs[TUNNEL_LOCAL_PORT_KEY] =
        if (existingInstall && !httpsKeptTunnelOff(prefs)) {
            prefs[PORT_KEY] ?: ServerConfig.DEFAULT_PORT
        } else {
            Random.nextInt(ServerConfig.TUNNEL_LOCAL_PORT_RANDOM_MIN, ServerConfig.TUNNEL_LOCAL_PORT_RANDOM_MAX + 1)
        }
}
