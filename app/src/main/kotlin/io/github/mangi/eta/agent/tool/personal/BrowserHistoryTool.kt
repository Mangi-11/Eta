package io.github.mangi.eta.agent.tool.personal

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import io.github.mangi.eta.agent.model.catalog.AgentPatrolToolCatalog
import java.net.URI
import org.json.JSONArray
import org.json.JSONObject

/** 只查询当前用户已安装浏览器的 Chromium 固定数据库和书签结构。 */
internal object BrowserHistoryTool {
    private const val WEBKIT_EPOCH_OFFSET_MS = 11_644_473_600_000L
    private const val DAY_MS = 86_400_000L
    private data class Browser(val label: String, val packageName: String, val profiles: List<String> = listOf("app_chrome/Default"))
    private val browsers = listOf(
        Browser("Quetta", "net.quetta.browser"),
        Browser("Chrome", "com.android.chrome"),
        Browser("Edge", "com.microsoft.emmx"),
        Browser("Brave", "com.brave.browser"),
        Browser("Chromium", "org.chromium.chrome"),
        Browser("Via", "mark.via", listOf("app_chrome/Default", "app_webview/Default")),
        Browser("Via", "mark.via.gp", listOf("app_chrome/Default", "app_webview/Default")),
    )

    fun execute(context: Context, snapshots: AgentPrivateDatabaseTools, args: JSONObject): JSONObject {
        val type = args.optString("type", "history")
        if (type != "history" && type != "bookmarks") return patrolError("INVALID_ARGUMENT", "type 必须为 history 或 bookmarks")
        val query = args.optString("query").trim().take(200)
        val limit = args.optInt("limit", 20).coerceIn(1, 50)
        val cutoff = System.currentTimeMillis() - args.optInt("days", 7).coerceIn(1, 90) * DAY_MS
        val browserFilter = args.optString("browser").trim()
        val sources = mutableListOf<String>()
        val items = browsers.filter { browser ->
            browserFilter.isEmpty() || browser.label.equals(browserFilter, true) || browser.packageName == browserFilter
        }.filter { runCatching { context.packageManager.getApplicationInfo(it.packageName, 0) }.isSuccess }
            .flatMap { browser ->
                val matches = browser.profiles.firstNotNullOfOrNull { profile ->
                    val path = "/data/user/{user}/${browser.packageName}/$profile"
                    if (type == "history") {
                        snapshots.readSqlite("$path/History", 128L * 1024 * 1024) {
                            queryHistory(it, query, cutoff, limit)
                        }
                    } else {
                        snapshots.readJson("$path/Bookmarks", 8L * 1024 * 1024)?.let { contents ->
                            runCatching { parseBookmarks(JSONObject(contents), query, limit) }.getOrNull()
                        }
                    }
                } ?: return@flatMap emptyList()
                sources += browser.label
                matches.onEach { it.put("browser", browser.label).put("package_name", browser.packageName) }
            }
        if (sources.isEmpty()) return patrolError("BROWSER_DATA_UNAVAILABLE", "没有可读取的 Chromium 历史或书签文件")
        return patrolResult(AgentPatrolToolCatalog.BROWSER, items.sortedByDescending { it.optLong("time") }.take(limit))
            .put("type", type).put("sources", JSONArray(sources.distinct()))
    }

    internal fun webkitToUnixMillis(webkitUs: Long): Long =
        if (webkitUs > 0) webkitUs / 1_000L - WEBKIT_EPOCH_OFFSET_MS else 0L

    internal fun queryHistory(db: SQLiteDatabase, query: String, cutoff: Long, limit: Int): List<JSONObject> {
        val webkitCutoff = (cutoff + WEBKIT_EPOCH_OFFSET_MS) * 1_000L
        // 仅匹配将返回的 URL 路径，避免用搜索探测原始查询参数中是否存在某个秘密。
        val visibleUrl = "substr(url, 1, min(instr(url || '?', '?'), instr(url || '#', '#')) - 1)"
        val sql = """SELECT substr(title,1,400), substr($visibleUrl,1,4096), visit_count, last_visit_time
            FROM urls WHERE last_visit_time >= ? AND (instr(lower(title),lower(?)) > 0 OR instr(lower($visibleUrl),lower(?)) > 0)
            ORDER BY last_visit_time DESC LIMIT ?""".trimIndent()
        return db.rawQuery(sql, arrayOf(webkitCutoff.toString(), query, query, minOf(limit * 4, 200).toString())).use { cursor ->
            buildList {
                while (size < limit && cursor.moveToNext()) {
                    val title = cursor.getString(0).orEmpty()
                    val url = publicUrl(cursor.getString(1).orEmpty())
                    if (url.isBlank() || !matches(query, title, url)) continue
                    add(JSONObject().put("title", title).put("url", url)
                        .put("visit_count", cursor.getInt(2)).put("time", webkitToUnixMillis(cursor.getLong(3))))
                }
            }
        }
    }

    internal fun parseBookmarks(json: JSONObject, query: String, limit: Int): List<JSONObject> {
        val roots = json.getJSONObject("roots")
        val items = mutableListOf<JSONObject>()
        var remaining = 20_000
        fun visit(node: JSONObject, folders: List<String>, depth: Int) {
            if (depth > 24 || remaining-- <= 0) return
            val title = node.textField("name")
            if (node.optString("type") == "url") {
                val url = publicUrl(node.textField("url", 4_096))
                if (url.isNotBlank() && matches(query, title, url)) {
                    items += JSONObject().put("title", title).put("url", url)
                        .put("time", webkitToUnixMillis(node.optString("date_added").toLongOrNull() ?: 0L))
                        .put("folder", folders.joinToString(" / ").take(400))
                }
            } else {
                val children = node.optJSONArray("children") ?: return
                val path = if (title.isBlank()) folders else folders + title
                for (i in 0 until children.length()) {
                    if (remaining <= 0) break
                    children.optJSONObject(i)?.let { visit(it, path, depth + 1) }
                }
            }
        }
        listOf("bookmark_bar", "other", "synced").forEach { key ->
            roots.optJSONObject(key)?.let { visit(it, emptyList(), 0) }
        }
        return items.sortedByDescending { it.optLong("time") }.take(limit)
    }

    internal fun publicUrl(raw: String): String = runCatching {
        val url = URI(raw.trim().substringBefore('?').substringBefore('#'))
        if ((url.scheme != "https" && url.scheme != "http") || url.rawAuthority.isNullOrBlank()) return ""
        val authority = url.rawAuthority.substringAfterLast('@')
        "${url.scheme}://$authority${url.rawPath.orEmpty()}".take(2_048)
    }.getOrDefault("")

    private fun matches(query: String, title: String, url: String): Boolean =
        title.contains(query, ignoreCase = true) || url.contains(query, ignoreCase = true)
}
