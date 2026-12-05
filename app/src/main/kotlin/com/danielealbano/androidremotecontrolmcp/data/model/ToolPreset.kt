package com.danielealbano.androidremotecontrolmcp.data.model

/** Presets select which tools to advertise; they do not grant platform or shell permissions. */
enum class ToolPreset {
    ALL,
    UI_AGENT_CORE,
    DAILY_ASSISTANT,
    DEV_ROOT,
    ;

    fun disabledTools(allToolNames: Set<String>): Set<String> =
        when (this) {
            ALL -> emptySet()
            UI_AGENT_CORE -> allToolNames - CORE_TOOLS
            DAILY_ASSISTANT -> allToolNames.filterNot { it in CORE_TOOLS || isAssistantTool(it) }.toSet()
            DEV_ROOT -> allToolNames.filterNot { it in CORE_TOOLS || isDevelopmentTool(it) }.toSet()
        }

    companion object {
        private val CORE_TOOLS =
            setOf(
                "get_screen_state",
                "get_node_screenshots",
                "tap",
                "scroll",
                "gesture",
                "perform_node_action",
                "find_nodes",
                "edit_text",
                "press_key",
                "system_action",
                "wait",
                "batch_actions",
                "get_node_details",
                "get_clipboard",
                "set_clipboard",
                "open_app",
                "list_apps",
            )

        private val ASSISTANT_TOOLS =
            setOf(
                "get_location",
                "list_phone_accounts",
                "get_sim_phone_numbers",
                "get_call_state",
                "place_call",
                "answer_call",
                "reject_call",
                "end_call",
                "search_call_log",
                "get_shared_content",
            )

        private val DEVELOPMENT_TOOLS =
            setOf(
                "list_storage_locations",
                "list_files",
                "read_file",
                "write_file",
                "file_edit",
                "download_from_url",
                "delete_file",
                "transfer_file",
                "install_apk",
                "uninstall_app",
                "reboot_device",
                "read_logcat",
                "send_intent",
                "open_uri",
                "share_file_via_web",
                "close_app",
            )

        fun detect(
            disabledTools: Set<String>,
            allToolNames: Set<String>,
        ): ToolPreset? = entries.firstOrNull { it.disabledTools(allToolNames) == disabledTools }

        private fun isAssistantTool(name: String): Boolean =
            name in ASSISTANT_TOOLS || name.startsWith("notification_") || "contact" in name

        private fun isDevelopmentTool(name: String): Boolean = name in DEVELOPMENT_TOOLS || name.startsWith("shell_")
    }
}
