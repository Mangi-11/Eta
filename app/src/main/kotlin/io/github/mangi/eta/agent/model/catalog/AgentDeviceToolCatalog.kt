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
        description = "读取设备状态、网络、应用详情、硬件开关、显示/声音、进程排行、系统设置或系统日志。" +
            "按 target 选择查询项并只传对应参数：app 传 package_name；switch 传 switch_target；" +
            "setting 传 namespace+key；top_memory/top_storage 可传 limit；logcat 可传过滤与采样参数。",
        properties = properties(
            "target" to enumString(
                "查询项：status 电池/内存/存储/系统；network 联网与当前 Wi‑Fi（不含密码）；app 指定应用版本/权限；" +
                    "flashlight 手电筒；display 亮度/旋转/息屏；sound 音量/响铃/勿扰；switch 系统开关；" +
                    "hotspot 个人热点；top_memory 内存排行；top_storage 存储排行；setting 读 Android Settings；logcat 读系统日志。",
                *AgentConsolidatedTools.DEVICE_INFO.selectors.toTypedArray(),
            ),
            "package_name" to string("target=app 时的精确 Android 包名", 255),
            "permission_offset" to integer("target=app 时请求权限列表起始索引，默认 0", 0, Int.MAX_VALUE),
            "permission_limit" to integer("target=app 时最多返回权限数量，默认 100", 1, 200),
            "switch_target" to JSONObject()
                .put("type", "string")
                .put("enum", JSONArray(SystemStateControls.targets))
                .put("description", "target=switch 时要查询的系统开关"),
            "limit" to integer("target=top_memory/top_storage 时最多返回数量，默认 10", 1, 30),
            "namespace" to enumString("target=setting 时的设置命名空间", "system", "secure", "global"),
            "key" to string("target=setting 时的精确设置键", 200),
            "user_id" to userId(),
            "query" to string("target=logcat 时的可选过滤文本", 200),
            "max_lines" to integer("target=logcat 时最多返回匹配行数，默认 200；另有总字符上限", 1, 500),
            "scan_lines" to integer("target=logcat 时最多采集的最近日志行数，默认 2000", 1, 10_000),
            "pid" to integer("target=logcat 时仅采集此进程 PID", 1, Int.MAX_VALUE),
            "tag" to string("target=logcat 时的精确日志 tag", 100)
                .put("pattern", "^[A-Za-z0-9_.-]{1,100}$"),
            "level" to enumString("target=logcat 时的最低日志级别，默认 V", "V", "D", "I", "W", "E", "F"),
            "buffer" to enumString("target=logcat 时的日志缓冲区，默认 default", "main", "system", "crash", "events", "radio", "all", "default"),
            "since" to string("target=logcat 时的起始时间，带时区 ISO 8601 格式", 64),
        ),
        "target",
    )

    private fun deviceControlSchema(): JSONObject = strictFunction(
        name = AgentConsolidatedTools.DEVICE_CONTROL.name,
        description = "直接控制设备音量、媒体、手电筒、亮度、息屏、响铃、勿扰、热点、系统开关、系统设置或应用状态（停止/冻结/解冻），无需 GUI。" +
            "多数修改会读回验证；返回 verified=false 或 unconfirmed 时先查状态，不要直接重放。",
        properties = properties(
            "action" to enumString(
                "控制动作：volume 音量(stream+percent)；media 媒体(media_action)；flashlight 手电筒(enabled)；" +
                    "brightness 亮度(percent)；screen_timeout 息屏秒数(seconds)；sound_mode 响铃(mode)；" +
                    "dnd 勿扰(mode)；hotspot 个人热点(enabled)；switch 系统开关(target+enabled)；" +
                    "setting 改 Android Settings(namespace+key+value)；app_state 停/冻/解冻应用(package_name+app_action)。",
                *AgentConsolidatedTools.DEVICE_CONTROL.selectors.toTypedArray(),
            ),
            "stream" to enumString("action=volume 时的音量通道", "media", "alarm", "ring", "notification", "voice_call", "system"),
            "percent" to integer("action=volume/brightness 时的 0 到 100 百分比", 0, 100),
            "media_action" to enumString("action=media 时的媒体动作", "play", "pause", "play_pause", "next", "previous", "stop"),
            "enabled" to boolean("action=flashlight/hotspot/switch 时 true 开启、false 关闭"),
            "seconds" to integer("action=screen_timeout 时的自动息屏秒数", 15, 1800),
            "mode" to string("action=sound_mode 为 normal/silent/vibrate；action=dnd 为 off/priority/alarms/silent", 32),
            "target" to JSONObject()
                .put("type", "string")
                .put("enum", JSONArray(SystemStateControls.targets))
                .put("description", "action=switch 时的系统开关目标"),
            "namespace" to enumString("action=setting 时的设置命名空间", "system", "secure", "global"),
            "key" to string("action=setting 时的精确设置键", 200),
            "value" to string("action=setting 时的新值", 2_000),
            "package_name" to string("action=app_state 时的精确 Android 包名", 255),
            "app_action" to enumString("action=app_state 时的应用状态动作", "force_stop", "freeze", "unfreeze"),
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
                    "title" to string("日程标题", 200),
                    "start_time" to string("带偏移 ISO 8601 起始时间", 64),
                    "end_time" to string("带偏移 ISO 8601 结束时间", 64),
                    "timezone" to string("IANA 时区，如 Asia/Shanghai", 80),
                    "all_day" to boolean("是否全天事件"),
                    "location" to string("地点", 500),
                    "description" to string("说明", 8_000),
                    "reminder_minutes" to JSONObject()
                        .put("type", "array")
                        .put("items", integer("提前提醒分钟数", 0, 40_320))
                        .put("maxItems", 5)
                        .put("description", "提前提醒分钟数列表"),
                ),
            )
            .put("required", JSONArray(listOf("title", "start_time", "end_time")))
            .put("additionalProperties", false)
        return strictFunction(
            name = AgentConsolidatedTools.CALENDAR.name,
            description = "直接管理本机实时日历，不用 GUI。创建/修改/删除须使用实时接口返回的真实 calendar_id/event_id，" +
                "不得使用历史索引 ref；结果未确认或超时时先查询，不要重复创建。",
            properties = properties(
                "action" to enumString(
                    "动作：list_calendars 列出可写日历；search 检索日程（时间窗口须同时传 start_time/end_time，最多 366 天）；" +
                        "read 按 event_id 读详情；create 创建单条（全天事件用 UTC 零点与排他结束零点）；" +
                        "batch_create 批量创建（最多 30 条）；update 修改单条（改时间须同时传起止时间，不修改重复事件）；" +
                        "delete 删除（重复事件须传 scope=series）。",
                    *AgentConsolidatedTools.CALENDAR.selectors.toTypedArray(),
                ),
                "calendar_id" to string("create/batch_create 可写日历 ID；仅一个日历时可省略", 19),
                "event_id" to string("read/update/delete 时的原始日程 ID", 36),
                "title" to string("create(必填)/update 时的日程标题", 200),
                "start_time" to string("带偏移 ISO 8601 起始时间（search 窗口或 create/update）", 64),
                "end_time" to string("带偏移 ISO 8601 结束时间（search 窗口或 create/update）", 64),
                "timezone" to string("IANA 时区，如 Asia/Shanghai", 80),
                "all_day" to boolean("是否全天事件"),
                "location" to string("地点", 500),
                "description" to string("说明", 8_000),
                "reminder_minutes" to JSONObject()
                    .put("type", "array")
                    .put("items", integer("提前提醒分钟数", 0, 40_320))
                    .put("maxItems", 5)
                    .put("description", "create/update 提前提醒分钟数列表"),
                "events" to JSONObject()
                    .put("type", "array")
                    .put("minItems", 1)
                    .put("maxItems", 30)
                    .put("items", batchItemSchema)
                    .put("description", "batch_create 时的日程列表（最多 30 条）"),
                "scope" to enumString("delete 时的删除范围；重复事件须为 series", "event", "series"),
                "query" to string("search 时的可选关键词", 200),
                "limit" to integer("search 最多返回条数", 1, 30),
                "offset" to integer("search 分页起点", 0, 10_000),
                "sort" to enumString("search 排序方式", "newest", "oldest"),
            ),
            "action",
        )
    }

    private fun alarmSchema(): JSONObject = strictFunction(
        name = AgentConsolidatedTools.ALARM.name,
        description = "直接管理时钟闹钟与计时器，不用 GUI。涉及相对时间时先调 get_current_context 换算本地时间；" +
            "修改/开关/删除须先通过 list_alarms 获取精确 alarm_id，不按模糊时间匹配；系统不接受直达创建时可能只打开时钟页面。",
        properties = properties(
            "action" to enumString(
                "动作：list_alarms 查看闹钟列表；list_timers 查看运行/暂停中的计时器；" +
                    "create_alarm 新建闹钟(hour+minute)；create_timer 新建计时器(duration_seconds)；" +
                    "update_time 改时(alarm_id+hour+minute)；set_enabled 开关(alarm_id+enabled)；delete 删除(alarm_id)。",
                *AgentConsolidatedTools.ALARM.selectors.toTypedArray(),
            ),
            "alarm_id" to string("update_time/set_enabled/delete 时的原始闹钟 ID", 36),
            "hour" to integer("本地小时 0–23（create_alarm/update_time 必填，list_alarms 可选筛选）", 0, 23),
            "minute" to integer("分钟 0–59（create_alarm/update_time 必填，list_alarms 可选筛选）", 0, 59),
            "label" to string("create_alarm/create_timer 时的标签，最多 100 字", 100),
            "repeat_days" to stringArray(
                "create_alarm 重复星期；省略表示仅下一次",
                "mon", "tue", "wed", "thu", "fri", "sat", "sun",
            ),
            "vibrate" to boolean("create_alarm 是否振动，默认 true"),
            "duration_seconds" to integer("create_timer 计时秒数，1 到 86400", 1, 86_400),
            "enabled" to boolean("set_enabled 目标开关状态"),
            "enabled_only" to boolean("list_alarms 是否只返回已启用闹钟，默认 true"),
            "query" to string("list_alarms 可选标签关键词", 200),
            "offset" to integer("list_alarms 分页起点", 0, 10_000),
            "limit" to integer("list_alarms/list_timers 最多返回数量，默认 20", 1, 50),
        ),
        "action",
    )

    private fun noteSchema(): JSONObject = strictFunction(
        name = AgentConsolidatedTools.NOTE.name,
        description = "管理 ColorOS 系统便签。search 优先原始来源，不可读时回退历史索引（需最新状态传 current_only=true）；" +
            "read/delete 须使用原始 note_id UUID，不得使用历史索引 ref；create 未确认时勿重复创建；delete 为移入回收站。",
        properties = properties(
            "action" to enumString(
                "动作：search 检索便签；read 按 note_id 读正文；create 创建便签(content)；delete 按 note_id 移入回收站。",
                *AgentConsolidatedTools.NOTE.selectors.toTypedArray(),
            ),
            "note_id" to string("read/delete 时的原始便签 UUID", 36),
            "title" to string("create 时的可选标题", 200),
            "content" to string("create 时的便签正文", 20_000),
            "query" to string("search 时的可选关键词", 200),
            "start_time" to string("search 包含的起始时间，带偏移 ISO 8601", 64),
            "end_time" to string("search 不包含的结束时间，带偏移 ISO 8601", 64),
            "limit" to integer("search 最多返回条数", 1, 30),
            "offset" to integer("search 分页起点", 0, 10_000),
            "sort" to enumString("search 排序方式", "newest", "oldest"),
            "current_only" to boolean("search 时仅使用当前原始便签来源，不回退历史索引"),
        ),
        "action",
    )

    private fun personalSearchSchema(): JSONObject = strictFunction(
        name = AgentConsolidatedTools.PERSONAL_SEARCH.name,
        description = "检索手机多源个人数据（按 source 选择数据源）。通知类：notification_history 查近 7 天全部通知历史" +
            "（含已划掉，了解近期消息优先），active_notifications 仅查此刻状态栏残留。" +
            "历史索引源返回 ref 可传给 read_personal_item 读详情；不读取 Agent 的 MEMORY.md（用 memory_get），日程和便签请用 calendar/note。",
        properties = properties(
            "source" to enumString(
                "数据源：notification_history 近7天通知历史；active_notifications 当前状态栏通知；messages 短信；contacts 联系人；" +
                    "call_history 通话；media 相册图片（match=content 按图意查历史，不读图片本身）；audio 音频；recordings 媒体库录音；" +
                    "files 共享文件（match=content 查内容索引）；downloads 下载；clipboard_history 剪贴板；" +
                    "qq_chat_images/wechat_chat_images 聊天图片缓存；coloros_recordings/recording_summaries ColorOS 录音与转写摘要；" +
                    "system_memories 小布记忆；saved_places 收藏地点；personal_orders 订单（外卖/快递/票券）；" +
                    "bills 账单；todos/calendar_todos 待办；memory_collections 记忆合集；daily_events 生活事件；flights/hotels/trains 行程预订。",
                *AgentConsolidatedTools.PERSONAL_SEARCH.selectors.toTypedArray(),
            ),
            "query" to string("可选关键词", 200),
            "package_name" to string("notification_history/active_notifications 时的可选精确包名过滤", 255),
            "max_age_hours" to integer("notification_history 回溯小时数，默认 24", 1, 168),
            "start_time" to string("包含的起始时间，带偏移 ISO 8601（适用于支持时间筛选的数据源）", 64),
            "end_time" to string("不包含的结束时间，带偏移 ISO 8601", 64),
            "limit" to integer("最多返回条数", 1, 50),
            "offset" to integer("分页起点（支持分页的索引源）", 0, 10_000),
            "sort" to enumString("排序方式（支持排序的索引源）", "newest", "oldest"),
            "match" to enumString("media/files 时 name 查当前文件名，content 查历史内容索引", "name", "content"),
        ),
        "source",
    )

    private fun personalActivitySchema(): JSONObject = strictFunction(
        name = AgentConsolidatedTools.PERSONAL_ACTIVITY.name,
        description = "读取手机个人活动统计、健康汇总、最近位置或当前设备环境状态。",
        properties = properties(
            "kind" to enumString(
                "类型：app_usage 按前台时长汇总应用使用；recent_apps 最近打开应用时间顺序；" +
                    "health 步数/睡眠/运动/心率/体重/血氧汇总；location 系统已有最近位置（不主动唤醒 GPS）；" +
                    "environment 锁屏/勿扰/铃声/音频输出与外接显示器。",
                *AgentConsolidatedTools.PERSONAL_ACTIVITY.selectors.toTypedArray(),
            ),
            "max_age_hours" to integer("app_usage/recent_apps 回溯小时数，默认 24", 1, 168),
            "package_name" to string("recent_apps 可选精确包名过滤", 255),
            "days" to integer("health 汇总最近天数，默认 7", 1, 30),
            "limit" to integer("app_usage/recent_apps 最多返回数量，默认 20", 1, 50),
        ),
        "kind",
    )

    private fun readCredentialsSchema(): JSONObject = strictFunction(
        name = AgentConsolidatedTools.READ_CREDENTIALS.name,
        description = "读取设备敏感凭据：最近短信中的 4–8 位验证码（不含完整正文），或手机已保存的 Wi‑Fi 名称与密码。",
        properties = properties(
            "kind" to enumString(
                "类型：sms_code 提取最近短信验证码；wifi 读取已保存 Wi‑Fi 密码。",
                *AgentConsolidatedTools.READ_CREDENTIALS.selectors.toTypedArray(),
            ),
            "max_age_minutes" to integer("kind=sms_code 时检查多少分钟内的短信，默认 10", 1, 1_440),
            "ssid" to string("kind=wifi 时可选精确 Wi‑Fi 名称", 128),
            "limit" to integer("kind=wifi 时最多返回数量，默认 20", 1, 50),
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
        integer("Android 用户编号，默认 Eta 所属用户；其他用户或工作资料返回 USER_SCOPE_UNSUPPORTED", 0, Int.MAX_VALUE)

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
