package io.github.mangi.eta.agent.model.catalog

import org.json.JSONArray
import org.json.JSONObject

/** 个人资料与设备异常的结构化只读查询。 */
internal object AgentPatrolToolCatalog {
    const val OBSIDIAN = "inspect_obsidian_vault"
    const val FOLO = "read_folo_updates"
    const val READING = "get_reading_progress"
    const val BROWSER = "search_browser_history"
    const val BATTERY = "top_battery_apps"
    val localNames = setOf(OBSIDIAN, FOLO, READING, BROWSER)
    val names = localNames + BATTERY

    fun appendTo(tools: JSONArray, localInspection: Boolean) {
        if (localInspection) {
            tools.put(function(OBSIDIAN, "读取共享存储中的 Obsidian 笔记、未完成事项或文本匹配。跳过隐藏目录，不写入资料库。",
                "mode" to choice("recent", "todos", "search"), "query" to text(200),
                "vault_path" to text(512), "limit" to number(20, 1, 50)))
            tools.put(function(FOLO, "读取已登录 Debian 环境中的 Folo 未读条目、时间线或订阅列表，不更改已读状态。",
                "mode" to choice("unread", "timeline", "subscriptions"),
                "view" to JSONObject().put("type", "integer").put("minimum", 0).put("maximum", 5),
                "limit" to number(20, 1, 50)))
            tools.put(function(READING, "读取 Weave EPUB Reader 和可访问的 Moon+ Reader Pro 阅读进度。",
                "vault_path" to text(512), "limit" to number(20, 1, 50)))
            tools.put(function(BROWSER, "查询当前用户的 Chromium 系浏览器历史或书签。结果 URL 移除查询参数、片段和用户凭据。",
                "type" to choice("history", "bookmarks"), "query" to text(200),
                "days" to number(7, 1, 90), "limit" to number(20, 1, 50), "browser" to text(80)))
        }
        tools.put(function(BATTERY, "读取自充电以来的按应用估算耗电，并标记可能异常的后台耗电。",
            "limit" to number(15, 1, 40)))
    }

    private fun function(name: String, description: String, vararg properties: Pair<String, JSONObject>): JSONObject =
        AgentToolSchema.function(name, description, JSONObject()
            .put("type", "object").put("additionalProperties", false)
            .put("properties", JSONObject().apply { properties.forEach { (key, value) -> put(key, value) } }))

    private fun choice(vararg values: String): JSONObject = JSONObject().put("type", "string")
        .put("enum", JSONArray(values.toList())).put("default", values.first())

    private fun text(max: Int) = JSONObject().put("type", "string").put("maxLength", max)
    private fun number(default: Int, min: Int, max: Int) = JSONObject().put("type", "integer")
        .put("default", default).put("minimum", min).put("maximum", max)
}
