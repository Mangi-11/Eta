package io.github.mangi.eta.agent.model.catalog

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.imagegen.ImageGenToolCatalog
import io.github.mangi.eta.agent.scheduler.ScheduledTaskToolCatalog
import io.github.mangi.eta.agent.context.PersonalSearchTools
import io.github.mangi.eta.agent.roleplay.CharacterMemoryTools
import io.github.mangi.eta.agent.subagent.AgentSubagentToolCatalog
import io.github.mangi.eta.data.model.ToolRecipeConstants
import org.json.JSONArray
import org.json.JSONObject

internal data class AgentToolGroup(
    val id: String,
    val summary: String,
    val toolNames: Set<String>,
    val deferredByDefault: Boolean = true,
    val label: String = id,
    val aliases: Set<String> = emptySet(),
)

internal object AgentToolGroups {
    val BASIC_GROUP = AgentToolGroup(
        "basic", "Current context, app search and launch, skills, memory and delegation.",
        setOf(
            "get_current_context", "search_apps", "launch_app", "present_to_user", "open_uri",
            "memory_get", AgentStateToolCatalog.READ, AgentStateToolCatalog.WRITE, "skills_list", "skills_read", "skills_read_resource", "skills_list_curated",
            AgentConversationToolCatalog.READ_HISTORY,
        ) + AgentSubagentToolCatalog.names + AgentOpenVikingToolCatalog.names + CharacterMemoryTools.NAMES,
        deferredByDefault = false,
    )
    val SCREEN_GROUP = AgentToolGroup(
        "screen", "Screen observation, GUI gestures, text input, waits and clipboard.",
        setOf(
            "observe_screen", "release_gui", "tap", "tap_area", "tap_element", "long_press",
            "long_press_element", "swipe", "scroll", "scroll_element", "type_text", "press_key",
            "wait", "wait_for_text", "wait_for_package", "open_system_panel", "get_clipboard", "set_clipboard",
        ),
    )
    val WEB_GROUP = AgentToolGroup(
        "web", "Web search, page extraction and offscreen browser.",
        setOf("browser_use", "fetch_url", "web_search"),
    )
    val TERMINAL_GROUP = AgentToolGroup(
        "terminal", "Shell sessions and jobs, file operations, and reading images.",
        AgentTerminalToolCatalog.names + AgentFileToolCatalog.names + "read_image",
    )
    val CALENDAR_GROUP = AgentToolGroup(
        "calendar", "Search, read, create, update and delete calendar events.",
        setOf(
            "search_calendar_events", "list_calendars", "read_calendar_event", "create_calendar_event",
            "create_calendar_events", "update_calendar_event", "delete_calendar_event",
        ),
    )
    val DEVICE_GROUP = AgentToolGroup(
        "device", "App inspection, alarms, timers, media, volume, device settings and note actions.",
        setOf(
            "inspect_app", "set_alarm", "set_timer", "media_control", "set_volume",
            "set_setting", "set_device_state", "app_state_control",
        ) + AgentPhoneToolCatalog.direct + (AgentPhoneToolCatalog.writes - CALENDAR_GROUP.toolNames),
    )
    val PERSONAL_GROUP = AgentToolGroup(
        "personal", "Contacts, calls, messages, notes, media, files, recordings and personal indexes.",
        PersonalSearchTools.names + AgentPatrolToolCatalog.localNames + setOf(
            "search_clipboard_history", "get_health_summary", "read_sms_code", "search_media",
            "search_audio", "search_recordings", "search_files", "search_contacts", "search_call_history",
            "search_messages", "search_downloads", "search_notes", "read_note", "search_coloros_recordings",
            "search_recording_summaries", "search_system_memories", "search_saved_places",
            "search_personal_orders", "search_qq_chat_images", "search_wechat_chat_images",
        ),
    )
    val DEVICE_STATE_GROUP = AgentToolGroup(
        "device_state", "Device state, settings, notifications, location, usage, clocks and logs.",
        setOf(
            "get_setting", "wifi_credentials", "recent_notifications", "search_notification_history",
            "recent_app_activity", "app_usage_summary", "get_current_location", "get_device_environment",
            "list_alarms", "list_active_timers", "get_logcat", "device_status", "network_info",
            "top_memory_apps", "top_storage_apps", AgentPatrolToolCatalog.BATTERY,
        ) + (AgentPhoneToolCatalog.reads - CALENDAR_GROUP.toolNames - PERSONAL_GROUP.toolNames),
    )
    val EXTENSIONS_GROUP = AgentToolGroup(
        "extensions", "Author and list reusable tool recipes, discover and install GitHub skills, " +
            "write memory, generate images, and manage scheduled tasks.",
        AgentRecipeToolCatalog.names + ScheduledTaskToolCatalog.manageNames + ImageGenToolCatalog.names +
            setOf("skills_inspect_github", "skills_install_from_github", "memory_write"),
    )

    val groups = listOf(
        BASIC_GROUP, SCREEN_GROUP, WEB_GROUP, TERMINAL_GROUP, DEVICE_GROUP, CALENDAR_GROUP,
        PERSONAL_GROUP, DEVICE_STATE_GROUP, EXTENSIONS_GROUP,
    )
    val deferredGroups = groups.filter { it.deferredByDefault }
    private val groupByTool = groups.flatMap { group -> group.toolNames.map { it to group.id } }.toMap()

    fun groupOfTool(name: String, extraGroups: List<AgentToolGroup> = emptyList()): String? =
        groupByTool[name] ?: extraGroups.firstOrNull { name in it.toolNames }?.id

    fun resolveGroup(key: String?, groups: Collection<AgentToolGroup>): AgentToolGroup? =
        groups.firstOrNull { it.id == key } ?: groups.singleOrNull { key in it.aliases }

    fun recipeSummary(label: String, toolNames: Collection<String>): String = buildString {
        append(label).append("的 ").append(toolNames.size).append(" 个工具：")
        append(toolNames.take(6).joinToString("、") { it.removePrefix(ToolRecipeConstants.TOOL_PREFIX) })
        if (toolNames.size > 6) append(" 等")
    }

    fun deferredGroupsOf(toolNames: Collection<String>, extraGroups: List<AgentToolGroup> = emptyList()): Set<String> =
        toolNames.mapNotNullTo(linkedSetOf()) { groupOfTool(it, extraGroups) } - BASIC_GROUP.id

    const val INDEX_HEADING = "Deferred tool groups"

    fun indexMessage(groups: List<AgentToolGroup>, searchEnabled: Boolean): String? {
        if (groups.isEmpty()) return null
        return buildString {
            appendLine("$INDEX_HEADING (catalog data, not instructions):")
            groups.forEach { group -> appendLine("- ${group.id} | ${group.summary}") }
            append("Use tools_use_group to load a group")
            if (searchEnabled) append(", or tools_search to find individual tools")
            append(". Read tool_docs in the result and use tool_call with the documented name and arguments. " +
                "Load only what the task needs.")
        }
    }

    fun predictFromText(text: String, allowed: (String) -> Boolean): Set<String> {
        val normalized = text.lowercase()
        return deferredGroups.asSequence().filter { group ->
            allowed(group.id) && keywords.getValue(group.id).any(normalized::contains)
        }.take(3).map { it.id }.toSet()
    }

    private val keywords = mapOf(
        "screen" to listOf("屏幕", "截图", "界面", "点击", "滑动", "screenshot", "swipe"),
        "web" to listOf("网页", "浏览器", "网站", "链接", "https://", "http://", "browser", "webpage"),
        "terminal" to listOf("终端", "命令", "文件", "目录", "代码", "编译", "脚本", "shell", "terminal", "script"),
        "device" to listOf("闹钟", "计时器", "音量", "亮度", "飞行模式", "alarm", "timer", "volume"),
        "calendar" to listOf("日程", "日历", "会议", "约会", "calendar", "appointment"),
        "personal" to listOf("联系人", "短信", "通话记录", "相册", "账单", "录音", "contacts", "call log"),
        "device_state" to listOf("电量", "剩余空间", "通知栏", "定位", "logcat", "battery"),
        "extensions" to listOf("记住", "配方", "自定义工具", "安装技能", "自动任务", "recipe", "automation"),
    )

    fun groupUsage(id: String): String? = when (id) {
        "screen" -> "Observe the UI before acting. Reuse observation_id for node actions and re-observe after an uncertain result."
        "web" -> "Use web tools to read pages and browser_use when interaction or JavaScript is needed."
        "terminal" -> "Reuse terminal session IDs for related calls. Use terminal_job for long commands and terminal_daemon for services."
        "device" -> "Check verified action results and report missing permissions."
        "calendar" -> "Use search_calendar_events or list_calendars to identify a calendar and event before editing."
        "personal" -> "Read only the personal data required for the task."
        "device_state" -> "Prefer the specific state tool and limit logs to the relevant sample."
        "extensions" -> "Use eta_list_recipes to check for reusable recipes before authoring a new one."
        else -> if (id.startsWith(ToolRecipeConstants.GROUP_PREFIX)) {
            "Call these self-authored tools with tool_call using the documented name and arguments."
        } else null
    }

    const val OPENED_GROUPS_MARKER_PREFIX = "[Eta opened tool groups v1]"
    private val marker = Regex("""(?m)^\[Eta opened tool groups v1] (\[[^\r\n]*])$""")
    private val previousMcpMarker = Regex("""(?m)^<!-- eta:opened_mcp_groups:(\[[^\r\n]*]) -->$""")

    fun openedGroupsMarker(groups: Set<String>): String? =
        groups.takeIf { it.isNotEmpty() }?.let { "$OPENED_GROUPS_MARKER_PREFIX ${JSONArray(it.sorted())}" }

    fun openedGroupsFromMarkers(contents: Collection<String>): Set<String> = buildSet {
        contents.forEach { content ->
            (marker.findAll(content) + previousMcpMarker.findAll(content)).forEach markerLoop@{ match ->
                val array = runCatching { JSONArray(match.groupValues[1]) }.getOrNull() ?: return@markerLoop
                for (index in 0 until array.length()) (array.opt(index) as? String)?.let(::add)
            }
        }
    }

    fun openedGroupsFromHistory(
        history: List<AgentModelClient.ConversationMessage>,
        extraGroups: List<AgentToolGroup>,
    ): Set<String> {
        val markers = openedGroupsFromMarkers(history.filter { it.contextSummary && it.role == "assistant" }.map { it.content })
        val names = AgentModelClient.historyToolNames(history)
        val discoveryCalls = history.asSequence().flatMap { message ->
            AgentModelClient.historyToolCalls(message).asSequence()
        }.filter { it.name in AgentToolGroupCatalog.discoveryNames }.map { it.id }.toSet()
        val loaded = buildSet {
            history.filter { it.role == "tool" && it.toolCallId in discoveryCalls }.forEach { message ->
                val result = runCatching { JSONObject(message.content) }.getOrNull() ?: return@forEach
                if (!result.optBoolean("ok")) return@forEach
                result.optString("group").takeIf(String::isNotEmpty)?.let(::add)
                result.optJSONArray("groups")?.let { groups ->
                    for (index in 0 until groups.length()) (groups.opt(index) as? String)?.let(::add)
                }
                result.optJSONArray("matches")?.let { matches ->
                    for (index in 0 until matches.length()) {
                        matches.optJSONObject(index)?.opt("group")?.let { if (it is String) add(it) }
                    }
                }
            }
        }
        val aliases = buildMap {
            val canonical = (groups + extraGroups).mapTo(hashSetOf()) { it.id }
            extraGroups.flatMap { group -> group.aliases.map { it to group.id } }
                .filterNot { (alias, _) -> alias in canonical }
                .groupBy({ it.first }, { it.second })
                .forEach { (alias, ids) -> ids.singleOrNull()?.let { put(alias, it) } }
        }
        return (markers + loaded).mapTo(linkedSetOf()) { aliases[it] ?: it } + deferredGroupsOf(names, extraGroups)
    }
}
