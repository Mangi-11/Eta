package io.github.mangi.eta.agent.model.catalog

import io.github.mangi.eta.agent.tool.AgentConsolidatedTools
import io.github.mangi.eta.agent.tool.ToolRiskGroup
import io.github.mangi.eta.agent.tool.device.SystemStateControls
import org.json.JSONArray
import org.json.JSONObject

/** 常用设备能力的结构化 schema；按风险组决定是否向模型公开。 */
internal object AgentDeviceToolCatalog {
    fun appendTo(
        tools: JSONArray,
        directTools: Boolean,
        sensitiveReadTools: Boolean,
        sensitiveActionTools: Boolean,
    ) {
        appendConsolidatedTools(
            tools = tools,
            directTools = directTools,
            sensitiveReadTools = sensitiveReadTools,
            sensitiveActionTools = sensitiveActionTools,
        )
        if (sensitiveReadTools) {
            AgentPersonalSearchToolCatalog.appendTo(tools)
        }
    }

    private fun appendConsolidatedTools(
        tools: JSONArray,
        directTools: Boolean,
        sensitiveReadTools: Boolean,
        sensitiveActionTools: Boolean,
    ) {
        fun isRiskAllowed(group: ToolRiskGroup): Boolean = when (group) {
            ToolRiskGroup.DIRECT -> directTools
            ToolRiskGroup.SENSITIVE_READ -> sensitiveReadTools
            ToolRiskGroup.SENSITIVE_ACTION -> sensitiveActionTools
        }
        listOf(
            deviceInfoSchema(),
            deviceControlSchema(),
            calendarSchema(),
            alarmSchema(),
            noteSchema(),
            personalSearchSchema(),
            personalActivitySchema(),
            readCredentialsSchema(),
        ).forEach { schema ->
            AgentConsolidatedTools.filterTool(schema) { member ->
                isRiskAllowed(member.riskGroup)
            }?.let(tools::put)
        }
    }

    private fun deviceInfoSchema(): JSONObject = strictFunction(
        name = AgentConsolidatedTools.DEVICE_INFO.name,
        description = "Read device status, network, app details, hardware toggles, display/sound state, top memory/storage apps, Android Settings, or logcat. Select by target and pass only its parameters.",
        properties = properties(
            "target" to enumString(
                "Query target: status (battery/RAM/storage/OS); network (connectivity & Wi-Fi, no passwords); app (package version/permissions); " +
                    "flashlight; display (brightness/rotation/timeout); sound (volume/ringer/DND); switch (system toggle); " +
                    "hotspot; top_memory; top_storage; setting (Android Settings); logcat (system logs).",
                *AgentConsolidatedTools.DEVICE_INFO.selectors.toTypedArray(),
            ),
            "package_name" to string("Exact Android package name for target=app", 255),
            "permission_offset" to integer("Starting index of requested permissions for target=app (default 0)", 0, Int.MAX_VALUE),
            "permission_limit" to integer("Max permissions returned for target=app (default 100)", 1, 200),
            "switch_target" to JSONObject()
                .put("type", "string")
                .put("enum", JSONArray(SystemStateControls.targets))
                .put("description", "System toggle to query for target=switch"),
            "limit" to integer("Max entries for target=top_memory/top_storage (default 10)", 1, 30),
            "namespace" to enumString("Settings namespace for target=setting", "system", "secure", "global"),
            "key" to string("Exact Settings key for target=setting", 200),
            "user_id" to userId(),
            "query" to string("Optional text filter for target=logcat", 200),
            "max_lines" to integer("Max matching lines for target=logcat (default 200; also char-capped)", 1, 500),
            "scan_lines" to integer("Max recent lines to scan for target=logcat (default 2000)", 1, 10_000),
            "pid" to integer("Filter by process PID for target=logcat", 1, Int.MAX_VALUE),
            "tag" to string("Exact logcat tag for target=logcat", 100)
                .put("pattern", "^[A-Za-z0-9_.-]{1,100}$"),
            "level" to enumString("Minimum log level for target=logcat (default V)", "V", "D", "I", "W", "E", "F"),
            "buffer" to enumString("Log buffer for target=logcat (default default)", "main", "system", "crash", "events", "radio", "all", "default"),
            "since" to string("Start time (ISO 8601 with offset) for target=logcat", 64),
        ),
        "target",
    )

    private fun deviceControlSchema(): JSONObject = strictFunction(
        name = AgentConsolidatedTools.DEVICE_CONTROL.name,
        description = "Control device volume, media, flashlight, brightness, screen timeout, ringer, DND, hotspot, system toggles, Android Settings, or app state (force_stop/freeze/unfreeze) directly without GUI. Check state before retrying on verified=false or unconfirmed.",
        properties = properties(
            "action" to enumString(
                "Control action: volume (stream+percent); media (media_action); flashlight (enabled); brightness (percent); " +
                    "screen_timeout (seconds); sound_mode (mode); dnd (mode); hotspot (enabled); switch (target+enabled); " +
                    "setting (namespace+key+value); app_state (package_name+app_action).",
                *AgentConsolidatedTools.DEVICE_CONTROL.selectors.toTypedArray(),
            ),
            "stream" to enumString("Volume stream for action=volume", "media", "alarm", "ring", "notification", "voice_call", "system"),
            "percent" to integer("Percentage 0–100 for action=volume/brightness", 0, 100),
            "media_action" to enumString("Media key action for action=media", "play", "pause", "play_pause", "next", "previous", "stop"),
            "enabled" to boolean("true to enable, false to disable for flashlight/hotspot/switch"),
            "seconds" to integer("Screen timeout in seconds for action=screen_timeout", 15, 1800),
            "mode" to string("sound_mode: normal/silent/vibrate; dnd: off/priority/alarms/silent", 32),
            "target" to JSONObject()
                .put("type", "string")
                .put("enum", JSONArray(SystemStateControls.targets))
                .put("description", "System toggle target for action=switch"),
            "namespace" to enumString("Settings namespace for action=setting", "system", "secure", "global"),
            "key" to string("Exact Settings key for action=setting", 200),
            "value" to string("New value for action=setting", 2_000),
            "package_name" to string("Exact Android package name for action=app_state", 255),
            "app_action" to enumString("App state action for action=app_state", "force_stop", "freeze", "unfreeze"),
            "user_id" to userId(),
        ),
        "action",
    )

    private fun calendarSchema(): JSONObject {
        val batchItemSchema = JSONObject()
            .put("type", "object")
            .put(
                "properties",
                properties(
                    "title" to string("Event title", 200),
                    "start_time" to string("Start time (ISO 8601 with offset)", 64),
                    "end_time" to string("End time (ISO 8601 with offset)", 64),
                    "timezone" to string("IANA timezone, e.g. Asia/Shanghai", 80),
                    "all_day" to boolean("All-day event flag"),
                    "location" to string("Event location", 500),
                    "description" to string("Event notes", 8_000),
                    "reminder_minutes" to JSONObject()
                        .put("type", "array")
                        .put("items", integer("Reminder minutes before start", 0, 40_320))
                        .put("maxItems", 5)
                        .put("description", "Reminder lead times in minutes"),
                ),
            )
            .put("required", JSONArray(listOf("title", "start_time", "end_time")))
            .put("additionalProperties", false)
        return strictFunction(
            name = AgentConsolidatedTools.CALENDAR.name,
            description = "Manage local device calendar directly without GUI. Use real calendar_id/event_id returned by live calls (never index refs); query before retrying unconfirmed creates.",
            properties = properties(
                "action" to enumString(
                    "Action: list_calendars; search (requires both start_time and end_time, max 366 days); read (by event_id); " +
                        "create (all-day events use UTC midnight start and exclusive UTC midnight end); batch_create (up to 30); " +
                        "update (pass both start_time and end_time when changing time; non-recurring only); delete (pass scope=series for recurring).",
                    *AgentConsolidatedTools.CALENDAR.selectors.toTypedArray(),
                ),
                "calendar_id" to string("Writable calendar ID for create/batch_create (optional when only one exists)", 19),
                "event_id" to string("Live event ID for read/update/delete", 36),
                "title" to string("Event title (required for create)", 200),
                "start_time" to string("Start time (ISO 8601 with offset) for search/create/update", 64),
                "end_time" to string("End time (ISO 8601 with offset) for search/create/update", 64),
                "timezone" to string("IANA timezone, e.g. Asia/Shanghai", 80),
                "all_day" to boolean("All-day event flag"),
                "location" to string("Event location", 500),
                "description" to string("Event notes", 8_000),
                "reminder_minutes" to JSONObject()
                    .put("type", "array")
                    .put("items", integer("Reminder minutes before start", 0, 40_320))
                    .put("maxItems", 5)
                    .put("description", "Reminder lead times for create/update"),
                "events" to JSONObject()
                    .put("type", "array")
                    .put("minItems", 1)
                    .put("maxItems", 30)
                    .put("items", batchItemSchema)
                    .put("description", "Events list for batch_create (up to 30)"),
                "scope" to enumString("Deletion scope for delete (series required for recurring events)", "event", "series"),
                "query" to string("Optional keyword for search", 200),
                "limit" to integer("Max results for search", 1, 30),
                "offset" to integer("Pagination offset for search", 0, 10_000),
                "sort" to enumString("Sort order for search", "newest", "oldest"),
            ),
            "action",
        )
    }

    private fun alarmSchema(): JSONObject = strictFunction(
        name = AgentConsolidatedTools.ALARM.name,
        description = "Manage device alarms and timers directly without GUI. Call get_current_context first for relative times; fetch exact alarm_id via list_alarms before modifying or deleting.",
        properties = properties(
            "action" to enumString(
                "Action: list_alarms; list_timers; create_alarm (hour+minute); create_timer (duration_seconds); " +
                    "update_time (alarm_id+hour+minute); set_enabled (alarm_id+enabled); delete (alarm_id).",
                *AgentConsolidatedTools.ALARM.selectors.toTypedArray(),
            ),
            "alarm_id" to string("Live alarm ID for update_time/set_enabled/delete", 36),
            "hour" to integer("Local hour 0–23 (required for create_alarm/update_time; optional filter for list_alarms)", 0, 23),
            "minute" to integer("Minute 0–59 (required for create_alarm/update_time; optional filter for list_alarms)", 0, 59),
            "label" to string("Label for create_alarm/create_timer (max 100 chars)", 100),
            "repeat_days" to stringArray(
                "Repeat weekdays for create_alarm; omit for one-shot",
                "mon", "tue", "wed", "thu", "fri", "sat", "sun",
            ),
            "vibrate" to boolean("Vibrate for create_alarm (default true)"),
            "duration_seconds" to integer("Timer duration in seconds for create_timer (1–86400)", 1, 86_400),
            "enabled" to boolean("Target enabled state for set_enabled"),
            "enabled_only" to boolean("Return only enabled alarms for list_alarms (default true)"),
            "query" to string("Optional label filter for list_alarms", 200),
            "offset" to integer("Pagination offset for list_alarms", 0, 10_000),
            "limit" to integer("Max items for list_alarms/list_timers (default 20)", 1, 50),
        ),
        "action",
    )

    private fun noteSchema(): JSONObject = strictFunction(
        name = AgentConsolidatedTools.NOTE.name,
        description = "Manage ColorOS system notes. search prefers live storage and falls back to history index (pass current_only=true for live only). read/delete require raw note_id UUID (never index refs); delete moves to trash.",
        properties = properties(
            "action" to enumString(
                "Action: search; read (by note_id); create (content); delete (move to trash by note_id).",
                *AgentConsolidatedTools.NOTE.selectors.toTypedArray(),
            ),
            "note_id" to string("Raw note UUID for read/delete", 36),
            "title" to string("Optional note title for create", 200),
            "content" to string("Note body for create", 20_000),
            "query" to string("Optional keyword for search", 200),
            "start_time" to string("Inclusive start time (ISO 8601 with offset) for search", 64),
            "end_time" to string("Exclusive end time (ISO 8601 with offset) for search", 64),
            "limit" to integer("Max results for search", 1, 30),
            "offset" to integer("Pagination offset for search", 0, 10_000),
            "sort" to enumString("Sort order for search", "newest", "oldest"),
            "current_only" to boolean("Use live notes source only without index fallback"),
        ),
        "action",
    )

    private fun personalSearchSchema(): JSONObject = strictFunction(
        name = AgentConsolidatedTools.PERSONAL_SEARCH.name,
        description = "Search personal data on the phone by source. For notifications, prefer notification_history (last 7 days including dismissed) over active_notifications (current status bar only). Index sources return refs readable via read_personal_item. Use memory_get for MEMORY.md, calendar/note for calendar and notes.",
        properties = properties(
            "source" to enumString(
                "Data source: notification_history (7d notifications); active_notifications (status bar); messages (SMS); contacts; call_history; " +
                    "media (gallery photos; match=content searches semantic index); audio; recordings; files (match=content searches content index); " +
                    "downloads; clipboard_history; qq_chat_images/wechat_chat_images; coloros_recordings/recording_summaries; " +
                    "system_memories (Breeno/system memories); saved_places; personal_orders (deliveries/tickets); bills; " +
                    "todos/calendar_todos; memory_collections; daily_events; flights/hotels/trains.",
                *AgentConsolidatedTools.PERSONAL_SEARCH.selectors.toTypedArray(),
            ),
            "query" to string("Optional keyword", 200),
            "package_name" to string("Optional exact package filter for notification_history/active_notifications", 255),
            "max_age_hours" to integer("Lookback window in hours for notification_history (default 24)", 1, 168),
            "start_time" to string("Inclusive start time (ISO 8601 with offset)", 64),
            "end_time" to string("Exclusive end time (ISO 8601 with offset)", 64),
            "limit" to integer("Max results", 1, 50),
            "offset" to integer("Pagination offset for indexed sources", 0, 10_000),
            "sort" to enumString("Sort order for indexed sources", "newest", "oldest"),
            "match" to enumString("For media/files: name matches current filenames; content searches indexed content", "name", "content"),
        ),
        "source",
    )

    private fun personalActivitySchema(): JSONObject = strictFunction(
        name = AgentConsolidatedTools.PERSONAL_ACTIVITY.name,
        description = "Read phone activity stats, health summary, last known location, or current device environment.",
        properties = properties(
            "kind" to enumString(
                "Kind: app_usage (foreground duration by app); recent_apps (chronological recent launches); " +
                    "health (steps/sleep/workouts/heart rate/weight/SpO2); location (last known system location, no GPS wake); " +
                    "environment (lock/DND/ringer/audio route/external display).",
                *AgentConsolidatedTools.PERSONAL_ACTIVITY.selectors.toTypedArray(),
            ),
            "max_age_hours" to integer("Lookback hours for app_usage/recent_apps (default 24)", 1, 168),
            "package_name" to string("Optional exact package filter for recent_apps", 255),
            "days" to integer("Recent days for health summary (default 7)", 1, 30),
            "limit" to integer("Max items for app_usage/recent_apps (default 20)", 1, 50),
        ),
        "kind",
    )

    private fun readCredentialsSchema(): JSONObject = strictFunction(
        name = AgentConsolidatedTools.READ_CREDENTIALS.name,
        description = "Read sensitive device credentials: recent 4–8 digit SMS verification codes (without full SMS body) or saved Wi-Fi SSIDs and passwords.",
        properties = properties(
            "kind" to enumString(
                "Kind: sms_code (recent SMS verification code); wifi (saved Wi-Fi credentials).",
                *AgentConsolidatedTools.READ_CREDENTIALS.selectors.toTypedArray(),
            ),
            "max_age_minutes" to integer("Lookback minutes for kind=sms_code (default 10)", 1, 1_440),
            "ssid" to string("Optional exact Wi-Fi SSID filter for kind=wifi", 128),
            "limit" to integer("Max entries for kind=wifi (default 20)", 1, 50),
        ),
        "kind",
    )

    private fun strictFunction(
        name: String,
        description: String,
        properties: JSONObject,
        vararg required: String,
    ): JSONObject =
        AgentToolSchema.function(
            name = name,
            description = description,
            parameters = JSONObject()
                .put("type", "object")
                .put("properties", properties)
                .put("required", JSONArray(required.toList()))
                .put("additionalProperties", false),
        )

    private fun properties(vararg entries: Pair<String, JSONObject>): JSONObject =
        JSONObject().also { target -> entries.forEach { (name, schema) -> target.put(name, schema) } }

    private fun string(description: String, maxLength: Int? = null): JSONObject =
        JSONObject()
            .put("type", "string")
            .put("description", description)
            .also { schema -> maxLength?.let { schema.put("maxLength", it) } }

    private fun boolean(description: String): JSONObject =
        JSONObject().put("type", "boolean").put("description", description)

    private fun userId(): JSONObject =
        integer("Android user ID (default Eta's user; other users/work profiles return USER_SCOPE_UNSUPPORTED)", 0, Int.MAX_VALUE)

    private fun integer(description: String, minimum: Int, maximum: Int): JSONObject =
        JSONObject()
            .put("type", "integer")
            .put("minimum", minimum)
            .put("maximum", maximum)
            .put("description", description)

    private fun enumString(description: String, vararg values: String): JSONObject =
        string(description).put("enum", JSONArray(values.toList()))

    private fun stringArray(description: String, vararg values: String): JSONObject =
        JSONObject()
            .put("type", "array")
            .put("items", enumString(description, *values))
            .put("uniqueItems", true)
            .put("maxItems", 7)
            .put("description", description)
}
