package com.danielealbano.androidremotecontrolmcp.data.repository

import androidx.datastore.preferences.core.mutablePreferencesOf
import com.danielealbano.androidremotecontrolmcp.data.model.ScreenshotFormat
import com.danielealbano.androidremotecontrolmcp.data.model.ScreenshotResolution
import com.danielealbano.androidremotecontrolmcp.data.model.ToolPermissionsConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SettingsMigrationTest {
    @Test
    fun `legacy install receives new defaults once and retains tool restrictions`() {
        val oldPermissions =
            ToolPermissionsConfig(
                disabledTools = setOf("click_node", "type_virtual_keyboard"),
                disabledParams = mapOf("get_screen_state" to setOf("include_screenshot")),
            )
        val prefs = mutablePreferencesOf(TOOL_PERMISSIONS_KEY to oldPermissions.toJson())

        migrateSettings(prefs)

        assertEquals(ScreenshotFormat.WEBP.name, prefs[SCREENSHOT_FORMAT_KEY])
        assertEquals(ScreenshotResolution.MEDIUM.name, prefs[SCREENSHOT_RESOLUTION_KEY])
        assertEquals(true, prefs[ROOT_INPUT_ENABLED_KEY])
        assertEquals(false, prefs[TOOL_CALL_INDICATOR_ENABLED_KEY])
        val permissions = ToolPermissionsConfig.fromJsonOrDefault(prefs[TOOL_PERMISSIONS_KEY])
        assertFalse(permissions.isToolEnabled("tap"))
        assertTrue(permissions.isToolEnabled("edit_text"))
        assertFalse(permissions.isParamEnabled("edit_text", "vkbd"))
        assertFalse(permissions.isParamEnabled("get_screen_state", "include_screenshot"))

        prefs[SCREENSHOT_FORMAT_KEY] = ScreenshotFormat.JPEG.name
        prefs[ROOT_INPUT_ENABLED_KEY] = false
        val before = prefs.toPreferences()
        migrateSettings(prefs)
        assertEquals(before, prefs.toPreferences())
    }
}
