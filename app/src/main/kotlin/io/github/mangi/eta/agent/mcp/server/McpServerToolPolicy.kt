package io.github.mangi.eta.agent.mcp.server

import io.github.mangi.eta.agent.context.PersonalSearchTools
import io.github.mangi.eta.agent.model.catalog.AgentFileToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentPhoneToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentTerminalToolCatalog
import io.github.mangi.eta.agent.tool.AgentConsolidatedTools
import org.json.JSONObject

/** Eta MCP 服务对外开放的能力分级；默认值即设置页首次展示的状态。 */
internal enum class McpExposureTier(val wireValue: String, val defaultEnabled: Boolean, val requiresConfirmation: Boolean) {
    BASIC("basic", defaultEnabled = true, requiresConfirmation = false),
    DEVICE_CONTROL("device_control", defaultEnabled = true, requiresConfirmation = false),
    SCREEN("screen", defaultEnabled = false, requiresConfirmation = false),
    PERSONAL("personal", defaultEnabled = false, requiresConfirmation = true),
    CREDENTIALS("credentials", defaultEnabled = false, requiresConfirmation = true),
    SYSTEM_MODIFY("system_modify", defaultEnabled = false, requiresConfirmation = true),
    TERMINAL("terminal", defaultEnabled = false, requiresConfirmation = false),
    WEB("web", defaultEnabled = false, requiresConfirmation = false);

    companion object {
        val defaults: Set<McpExposureTier> = entries.filterTo(linkedSetOf()) { it.defaultEnabled }

        fun fromWireValue(value: String): McpExposureTier? = entries.firstOrNull { it.wireValue == value }
    }
}

/**
 * 本地工具到对外分级的唯一映射。未登记的工具（记忆、心智书房 mind_*、Skills、Subagent、定时任务、生图、远程 MCP 等）
 * 一律不对外：新增工具必须在这里显式归类后才会出现在 Eta MCP 服务中。
 */
internal object McpServerToolPolicy {
    private val tiers: Map<String, McpExposureTier> = buildMap {
        fun assign(tier: McpExposureTier, names: Iterable<String>) = names.forEach { name ->
            check(put(name, tier) == null) { "Duplicate MCP exposure tier: $name" }
        }
        assign(
            McpExposureTier.BASIC,
            listOf(
                "get_current_context", "search_apps", "device_status", "inspect_app", "network_info",
                "top_memory_apps", "top_storage_apps", "list_alarms", "list_active_timers",
            ) + AgentPhoneToolCatalog.entries.filter { it.direct && !it.write }.map { it.name },
        )
        assign(
            McpExposureTier.DEVICE_CONTROL,
            listOf(
                "set_alarm", "set_timer", "set_volume", "media_control", "launch_app", "open_uri",
                "set_sound_mode", "set_do_not_disturb", "set_hotspot",
                "create_calendar_event", "create_calendar_events", "update_calendar_event",
                "update_alarm_time", "set_alarm_enabled", "create_note",
            ) + AgentPhoneToolCatalog.entries.filter { it.direct && it.write }.map { it.name },
        )
        assign(
            McpExposureTier.SCREEN,
            listOf(
                "observe_screen", "release_gui", "present_to_user", "tap", "tap_area", "tap_element",
                "long_press", "long_press_element", "swipe", "scroll", "scroll_element", "type_text",
                "input_text", "replace_text", "clear_text", "paste_text", "press_key", "set_clipboard",
                "wait", "wait_for_text", "wait_for_package", "open_system_panel",
            ),
        )
        assign(McpExposureTier.CREDENTIALS, listOf("read_sms_code", "wifi_credentials"))
        assign(
            McpExposureTier.SYSTEM_MODIFY,
            listOf(
                "set_setting", "set_device_state", "app_state_control",
                "delete_calendar_event", "delete_alarm", "delete_note",
            ),
        )
        assign(McpExposureTier.TERMINAL, AgentTerminalToolCatalog.names + AgentFileToolCatalog.names + "read_image")
        assign(McpExposureTier.WEB, listOf("web_search", "fetch_url", "browser_use"))
        assign(
            McpExposureTier.PERSONAL,
            (
                PersonalSearchTools.names +
                    AgentPhoneToolCatalog.entries.filter { it.personal }.map { it.name } +
                    listOf(
                        "read_personal_item", "summarize_bills", "get_clipboard", "get_setting", "get_logcat",
                        "recent_notifications", "search_notification_history", "recent_app_activity",
                        "app_usage_summary", "get_current_location", "get_device_environment",
                        "search_clipboard_history", "get_health_summary", "search_media", "search_audio",
                        "search_recordings", "search_files", "search_calendar_events", "search_contacts",
                        "search_call_history", "search_messages", "search_downloads", "search_notes",
                        "search_coloros_recordings", "search_recording_summaries", "search_system_memories",
                        "search_saved_places", "search_personal_orders", "search_qq_chat_images",
                        "search_wechat_chat_images",
                    )
                ).toSet(),
        )
    }

    val classifiedToolNames: Set<String>
        get() = tiers.keys + AgentConsolidatedTools.specs
            .filter { spec -> spec.members.all { it.legacyName in tiers } }
            .map { it.name }

    fun tierOf(toolName: String): McpExposureTier? {
        tiers[toolName]?.let { return it }
        val spec = AgentConsolidatedTools.find(toolName) ?: return null
        return spec.members.mapNotNull { tiers[it.legacyName] }.distinct().singleOrNull()
    }

    fun tiersOf(toolName: String): Set<McpExposureTier> {
        tiers[toolName]?.let { return setOf(it) }
        val spec = AgentConsolidatedTools.find(toolName) ?: return emptySet()
        return spec.members.mapNotNullTo(linkedSetOf()) { tiers[it.legacyName] }
    }

    fun tierOf(toolName: String, arguments: JSONObject): McpExposureTier? {
        val resolved = AgentConsolidatedTools.resolve(toolName, arguments)
        return if (resolved is AgentConsolidatedTools.Resolution.Matched) {
            tiers[resolved.legacyName]
        } else {
            null
        }
    }
}
