package io.github.mangi.eta.agent.tool

import io.github.mangi.eta.agent.context.PersonalSearchTools
import org.json.JSONArray
import org.json.JSONObject

internal enum class ToolRiskGroup {
    DIRECT,
    SENSITIVE_READ,
    SENSITIVE_ACTION,
}

/**
 * 领域归并工具的唯一双向映射表：
 * - 向上（目录 / 能力投影 / MCP / UI）：按每个子动作的底层风险组、设备能力、禁用开关与 MCP 分级，
 *   动态收窄判别器 enum 并裁剪无归属参数；
 * - 向下（执行 / 权限复核 / 子智能体护栏 / 轨迹摘要）：将归并调用无损解析回既有底层工具名与参数，
 *   同时完整保留历史会话、旧开关与旧测试对底层工具名的直接兼容。
 */
internal object AgentConsolidatedTools {
    data class Member(
        val selector: String,
        val legacyName: String,
        val riskGroup: ToolRiskGroup,
        val argRenames: Map<String, String> = emptyMap(),
    )

    data class Spec(
        val name: String,
        val discriminator: String,
        val members: List<Member>,
        /** 仅归属部分子动作的可选参数；当对应子动作全部被过滤后同步移除，避免目录出现空壳参数。 */
        val propertyMembers: Map<String, Set<String>> = emptyMap(),
    ) {
        private val bySelector: Map<String, Member> = members.associateBy { it.selector }

        val selectors: List<String> = members.map { it.selector }
        val legacyNames: Set<String> = members.mapTo(linkedSetOf()) { it.legacyName }

        fun member(selector: String): Member? = bySelector[selector]
    }

    sealed interface Resolution {
        data class Matched(
            val legacyName: String,
            val legacyArgs: JSONObject,
            val consolidatedName: String? = null,
            val selector: String? = null,
        ) : Resolution

        data class InvalidSelector(
            val consolidatedName: String,
            val discriminator: String,
            val provided: String,
            val validSelectors: List<String>,
        ) : Resolution {
            val message: String
                get() = if (provided.isEmpty()) {
                    "缺少必填参数 $discriminator，可选值：${validSelectors.joinToString(", ")}"
                } else {
                    "不支持的 $discriminator=\"$provided\"，可选值：${validSelectors.joinToString(", ")}"
                }
        }
    }

    val DEVICE_INFO = Spec(
        name = "device_info",
        discriminator = "target",
        members = listOf(
            Member("status", "device_status", ToolRiskGroup.DIRECT),
            Member("network", "network_info", ToolRiskGroup.DIRECT),
            Member("app", "inspect_app", ToolRiskGroup.DIRECT),
            Member("flashlight", "get_flashlight", ToolRiskGroup.DIRECT),
            Member("display", "get_display_state", ToolRiskGroup.DIRECT),
            Member("sound", "get_sound_state", ToolRiskGroup.DIRECT),
            Member("switch", "get_device_state", ToolRiskGroup.DIRECT, argRenames = mapOf("switch_target" to "target")),
            Member("hotspot", "get_hotspot", ToolRiskGroup.DIRECT),
            Member("top_memory", "top_memory_apps", ToolRiskGroup.DIRECT),
            Member("top_storage", "top_storage_apps", ToolRiskGroup.DIRECT),
            Member("setting", "get_setting", ToolRiskGroup.SENSITIVE_READ),
            Member("logcat", "get_logcat", ToolRiskGroup.SENSITIVE_READ),
        ),
        propertyMembers = mapOf(
            "package_name" to setOf("app"),
            "permission_offset" to setOf("app"),
            "permission_limit" to setOf("app"),
            "switch_target" to setOf("switch"),
            "limit" to setOf("top_memory", "top_storage"),
            "namespace" to setOf("setting"),
            "key" to setOf("setting"),
            "user_id" to setOf("app", "setting"),
            "query" to setOf("logcat"),
            "max_lines" to setOf("logcat"),
            "scan_lines" to setOf("logcat"),
            "pid" to setOf("logcat"),
            "tag" to setOf("logcat"),
            "level" to setOf("logcat"),
            "buffer" to setOf("logcat"),
            "since" to setOf("logcat"),
        ),
    )

    val DEVICE_CONTROL = Spec(
        name = "device_control",
        discriminator = "action",
        members = listOf(
            Member("volume", "set_volume", ToolRiskGroup.DIRECT),
            Member("media", "media_control", ToolRiskGroup.DIRECT, argRenames = mapOf("media_action" to "action")),
            Member("flashlight", "set_flashlight", ToolRiskGroup.DIRECT),
            Member("brightness", "set_brightness", ToolRiskGroup.DIRECT),
            Member("screen_timeout", "set_screen_timeout", ToolRiskGroup.DIRECT),
            Member("sound_mode", "set_sound_mode", ToolRiskGroup.SENSITIVE_ACTION),
            Member("dnd", "set_do_not_disturb", ToolRiskGroup.SENSITIVE_ACTION),
            Member("hotspot", "set_hotspot", ToolRiskGroup.SENSITIVE_ACTION),
            Member("switch", "set_device_state", ToolRiskGroup.SENSITIVE_ACTION),
            Member("setting", "set_setting", ToolRiskGroup.SENSITIVE_ACTION),
            Member("app_state", "app_state_control", ToolRiskGroup.SENSITIVE_ACTION, argRenames = mapOf("app_action" to "action")),
        ),
        propertyMembers = mapOf(
            "stream" to setOf("volume"),
            "percent" to setOf("volume", "brightness"),
            "media_action" to setOf("media"),
            "enabled" to setOf("flashlight", "hotspot", "switch"),
            "seconds" to setOf("screen_timeout"),
            "mode" to setOf("sound_mode", "dnd"),
            "target" to setOf("switch"),
            "namespace" to setOf("setting"),
            "key" to setOf("setting"),
            "value" to setOf("setting"),
            "package_name" to setOf("app_state"),
            "app_action" to setOf("app_state"),
            "user_id" to setOf("volume", "switch", "setting", "app_state"),
        ),
    )

    val CALENDAR = Spec(
        name = "calendar",
        discriminator = "action",
        members = listOf(
            Member("list_calendars", "list_calendars", ToolRiskGroup.SENSITIVE_READ),
            Member("search", "search_calendar_events", ToolRiskGroup.SENSITIVE_READ),
            Member("read", "read_calendar_event", ToolRiskGroup.SENSITIVE_READ),
            Member("create", "create_calendar_event", ToolRiskGroup.SENSITIVE_ACTION),
            Member("batch_create", "create_calendar_events", ToolRiskGroup.SENSITIVE_ACTION),
            Member("update", "update_calendar_event", ToolRiskGroup.SENSITIVE_ACTION),
            Member("delete", "delete_calendar_event", ToolRiskGroup.SENSITIVE_ACTION),
        ),
        propertyMembers = mapOf(
            "calendar_id" to setOf("create", "batch_create"),
            "event_id" to setOf("read", "update", "delete"),
            "title" to setOf("create", "update"),
            "start_time" to setOf("search", "create", "update"),
            "end_time" to setOf("search", "create", "update"),
            "timezone" to setOf("create", "update"),
            "all_day" to setOf("create", "update"),
            "location" to setOf("create", "update"),
            "description" to setOf("create", "update"),
            "reminder_minutes" to setOf("create", "update"),
            "events" to setOf("batch_create"),
            "scope" to setOf("delete"),
            "query" to setOf("search"),
            "limit" to setOf("search"),
            "offset" to setOf("search"),
            "sort" to setOf("search"),
        ),
    )

    val ALARM = Spec(
        name = "alarm",
        discriminator = "action",
        members = listOf(
            Member("list_alarms", "list_alarms", ToolRiskGroup.SENSITIVE_READ),
            Member("list_timers", "list_active_timers", ToolRiskGroup.SENSITIVE_READ),
            Member("create_alarm", "set_alarm", ToolRiskGroup.DIRECT),
            Member("create_timer", "set_timer", ToolRiskGroup.DIRECT),
            Member("update_time", "update_alarm_time", ToolRiskGroup.SENSITIVE_ACTION),
            Member("set_enabled", "set_alarm_enabled", ToolRiskGroup.SENSITIVE_ACTION),
            Member("delete", "delete_alarm", ToolRiskGroup.SENSITIVE_ACTION),
        ),
        propertyMembers = mapOf(
            "alarm_id" to setOf("update_time", "set_enabled", "delete"),
            "hour" to setOf("create_alarm", "update_time", "list_alarms"),
            "minute" to setOf("create_alarm", "update_time", "list_alarms"),
            "label" to setOf("create_alarm", "create_timer"),
            "repeat_days" to setOf("create_alarm"),
            "vibrate" to setOf("create_alarm"),
            "duration_seconds" to setOf("create_timer"),
            "enabled" to setOf("set_enabled"),
            "enabled_only" to setOf("list_alarms"),
            "query" to setOf("list_alarms"),
            "offset" to setOf("list_alarms"),
            "limit" to setOf("list_alarms", "list_timers"),
        ),
    )

    val NOTE = Spec(
        name = "note",
        discriminator = "action",
        members = listOf(
            Member("search", "search_notes", ToolRiskGroup.SENSITIVE_READ),
            Member("read", "read_note", ToolRiskGroup.SENSITIVE_READ),
            Member("create", "create_note", ToolRiskGroup.SENSITIVE_ACTION),
            Member("delete", "delete_note", ToolRiskGroup.SENSITIVE_ACTION),
        ),
        propertyMembers = mapOf(
            "note_id" to setOf("read", "delete"),
            "title" to setOf("create"),
            "content" to setOf("create"),
            "query" to setOf("search"),
            "start_time" to setOf("search"),
            "end_time" to setOf("search"),
            "limit" to setOf("search"),
            "offset" to setOf("search"),
            "sort" to setOf("search"),
            "current_only" to setOf("search"),
        ),
    )

    val PERSONAL_SEARCH = Spec(
        name = "personal_search",
        discriminator = "source",
        members = listOf(
            Member("notification_history", "search_notification_history", ToolRiskGroup.SENSITIVE_READ),
            Member("active_notifications", "recent_notifications", ToolRiskGroup.SENSITIVE_READ),
            Member("messages", "search_messages", ToolRiskGroup.SENSITIVE_READ),
            Member("contacts", "search_contacts", ToolRiskGroup.SENSITIVE_READ),
            Member("call_history", "search_call_history", ToolRiskGroup.SENSITIVE_READ),
            Member("media", "search_media", ToolRiskGroup.SENSITIVE_READ),
            Member("audio", "search_audio", ToolRiskGroup.SENSITIVE_READ),
            Member("recordings", "search_recordings", ToolRiskGroup.SENSITIVE_READ),
            Member("files", "search_files", ToolRiskGroup.SENSITIVE_READ),
            Member("downloads", "search_downloads", ToolRiskGroup.SENSITIVE_READ),
            Member("clipboard_history", "search_clipboard_history", ToolRiskGroup.SENSITIVE_READ),
            Member("qq_chat_images", "search_qq_chat_images", ToolRiskGroup.SENSITIVE_READ),
            Member("wechat_chat_images", "search_wechat_chat_images", ToolRiskGroup.SENSITIVE_READ),
            Member("coloros_recordings", "search_coloros_recordings", ToolRiskGroup.SENSITIVE_READ),
            Member("recording_summaries", "search_recording_summaries", ToolRiskGroup.SENSITIVE_READ),
            Member("system_memories", "search_system_memories", ToolRiskGroup.SENSITIVE_READ),
            Member("saved_places", "search_saved_places", ToolRiskGroup.SENSITIVE_READ),
            Member("personal_orders", "search_personal_orders", ToolRiskGroup.SENSITIVE_READ),
            Member("bills", "search_bills", ToolRiskGroup.SENSITIVE_READ),
            Member("todos", "search_todos", ToolRiskGroup.SENSITIVE_READ),
            Member("calendar_todos", "search_calendar_todos", ToolRiskGroup.SENSITIVE_READ),
            Member("memory_collections", "search_memory_collections", ToolRiskGroup.SENSITIVE_READ),
            Member("daily_events", "search_daily_events", ToolRiskGroup.SENSITIVE_READ),
            Member("flights", "search_flights", ToolRiskGroup.SENSITIVE_READ),
            Member("hotels", "search_hotels", ToolRiskGroup.SENSITIVE_READ),
            Member("trains", "search_trains", ToolRiskGroup.SENSITIVE_READ),
        ),
        propertyMembers = mapOf(
            "query" to setOf(
                "notification_history", "messages", "contacts", "call_history",
                "media", "audio", "recordings", "files", "downloads", "clipboard_history",
                "qq_chat_images", "wechat_chat_images", "coloros_recordings", "recording_summaries",
                "system_memories", "saved_places", "personal_orders", "bills", "todos",
                "calendar_todos", "memory_collections", "daily_events", "flights", "hotels", "trains",
            ),
            "package_name" to setOf("notification_history", "active_notifications"),
            "max_age_hours" to setOf("notification_history"),
            "match" to setOf("media", "files"),
            "start_time" to setOf(
                "media", "files", "system_memories", "bills", "todos", "calendar_todos",
                "memory_collections", "daily_events", "flights", "hotels", "trains",
            ),
            "end_time" to setOf(
                "media", "files", "system_memories", "bills", "todos", "calendar_todos",
                "memory_collections", "daily_events", "flights", "hotels", "trains",
            ),
            "offset" to setOf(
                "media", "files", "system_memories", "bills", "todos", "calendar_todos",
                "memory_collections", "daily_events", "flights", "hotels", "trains",
            ),
            "sort" to setOf(
                "media", "files", "system_memories", "bills", "todos", "calendar_todos",
                "memory_collections", "daily_events", "flights", "hotels", "trains",
            ),
        ),
    )

    val PERSONAL_ACTIVITY = Spec(
        name = "personal_activity",
        discriminator = "kind",
        members = listOf(
            Member("app_usage", "app_usage_summary", ToolRiskGroup.SENSITIVE_READ),
            Member("recent_apps", "recent_app_activity", ToolRiskGroup.SENSITIVE_READ),
            Member("health", "get_health_summary", ToolRiskGroup.SENSITIVE_READ),
            Member("location", "get_current_location", ToolRiskGroup.SENSITIVE_READ),
            Member("environment", "get_device_environment", ToolRiskGroup.SENSITIVE_READ),
        ),
        propertyMembers = mapOf(
            "max_age_hours" to setOf("app_usage", "recent_apps"),
            "limit" to setOf("app_usage", "recent_apps"),
            "package_name" to setOf("recent_apps"),
            "days" to setOf("health"),
        ),
    )

    val READ_CREDENTIALS = Spec(
        name = "read_credentials",
        discriminator = "kind",
        members = listOf(
            Member("sms_code", "read_sms_code", ToolRiskGroup.SENSITIVE_READ),
            Member("wifi", "wifi_credentials", ToolRiskGroup.SENSITIVE_READ),
        ),
        propertyMembers = mapOf(
            "max_age_minutes" to setOf("sms_code"),
            "ssid" to setOf("wifi"),
            "limit" to setOf("wifi"),
        ),
    )

    val specs: List<Spec> = listOf(
        DEVICE_INFO,
        DEVICE_CONTROL,
        CALENDAR,
        ALARM,
        NOTE,
        PERSONAL_SEARCH,
        PERSONAL_ACTIVITY,
        READ_CREDENTIALS,
    )

    private val specsByName: Map<String, Spec> = specs.associateBy { it.name }

    private val parentByLegacyName: Map<String, Spec> = buildMap {
        specs.forEach { spec ->
            spec.members.forEach { member ->
                check(put(member.legacyName, spec) == null) {
                    "Duplicate consolidated legacy tool: ${member.legacyName}"
                }
            }
        }
    }

    val names: Set<String> get() = specsByName.keys

    val legacyToolNames: Set<String> get() = parentByLegacyName.keys

    fun find(name: String): Spec? = specsByName[name]

    fun parentOf(legacyName: String): Spec? =
        parentByLegacyName[PersonalSearchTools.canonical(legacyName)]

    fun legacyToolNamesFor(name: String): Set<String> =
        specsByName[name]?.legacyNames ?: emptySet()

    fun resolve(toolName: String, arguments: JSONObject): Resolution {
        val spec = specsByName[toolName]
            ?: return Resolution.Matched(
                legacyName = PersonalSearchTools.canonical(toolName),
                legacyArgs = arguments,
            )
        val selector = arguments.optString(spec.discriminator).trim()
        val member = spec.member(selector)
            ?: return Resolution.InvalidSelector(
                consolidatedName = spec.name,
                discriminator = spec.discriminator,
                provided = selector,
                validSelectors = spec.selectors,
            )
        val remapped = JSONObject(arguments.toString())
        remapped.remove(spec.discriminator)
        member.argRenames.forEach { (from, to) ->
            if (remapped.has(from)) {
                val value = remapped.remove(from)
                remapped.put(to, value)
            }
        }
        return Resolution.Matched(
            legacyName = member.legacyName,
            legacyArgs = remapped,
            consolidatedName = spec.name,
            selector = selector,
        )
    }

    fun resolveName(toolName: String, argumentsJson: String): String? {
        val spec = specsByName[toolName] ?: return PersonalSearchTools.canonical(toolName)
        val selector = runCatching {
            JSONObject(argumentsJson.ifBlank { "{}" }).optString(spec.discriminator).trim()
        }.getOrNull().orEmpty()
        return spec.member(selector)?.legacyName
    }

    fun activeSelectors(function: JSONObject): List<String> {
        val spec = find(function.optString("name")) ?: return emptyList()
        val discProp = function.optJSONObject("parameters")
            ?.optJSONObject("properties")
            ?.optJSONObject(spec.discriminator)
            ?: return spec.selectors
        val array = discProp.optJSONArray("enum") ?: return spec.selectors
        return (0 until array.length()).map { array.getString(it) }
    }

    /** 按 [keepMember] 过滤归并工具的判别器 enum 与专属参数；无剩余子动作时返回 null，不修改入参。 */
    fun filterFunction(
        function: JSONObject,
        keepMember: (Member) -> Boolean,
    ): JSONObject? {
        val spec = find(function.optString("name")) ?: return JSONObject(function.toString())
        val currentSelectors = activeSelectors(function)
        val kept = currentSelectors.filter { selector ->
            val member = spec.member(selector)
            member != null && keepMember(member)
        }
        if (kept.isEmpty()) return null
        val copy = JSONObject(function.toString())
        val copyProps = copy.getJSONObject("parameters").getJSONObject("properties")
        copyProps.getJSONObject(spec.discriminator).put("enum", JSONArray(kept))
        val keptSet = kept.toSet()
        spec.propertyMembers.forEach { (prop, owners) ->
            if (owners.none { it in keptSet }) {
                copyProps.remove(prop)
            }
        }
        return copy
    }

    fun filterTool(
        tool: JSONObject,
        keepMember: (Member) -> Boolean,
    ): JSONObject? {
        val function = tool.getJSONObject("function")
        val filtered = filterFunction(function, keepMember) ?: return null
        return JSONObject(tool.toString()).put("function", filtered)
    }
}
