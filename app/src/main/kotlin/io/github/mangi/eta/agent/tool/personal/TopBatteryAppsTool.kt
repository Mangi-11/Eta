package io.github.mangi.eta.agent.tool.personal

import android.content.Context
import io.github.mangi.eta.agent.device.BoundedRootCommandExecutor
import io.github.mangi.eta.agent.model.catalog.AgentPatrolToolCatalog
import org.json.JSONArray
import org.json.JSONObject

/** 读取系统估算的耗电，不改变系统统计状态。 */
internal object TopBatteryAppsTool {
    fun execute(context: Context, root: BoundedRootCommandExecutor, args: JSONObject): JSONObject {
        val result = root.execute(BATTERY_QUERY, timeoutMillis = 15_000, maxOutputBytes = 512 * 1024)
        if (!result.ok) return patrolError("BATTERY_STATS_UNAVAILABLE", "无法读取系统耗电统计")
        val report = TopBatteryAppsParser.parse(result.stdout, args.optInt("limit", 15)) { uid ->
            val pm = context.packageManager
            pm.getPackagesForUid(uid).orEmpty().distinct()
                .sortedWith(compareBy<String> { it != "android" }.thenBy { it }).map { name ->
                    val label = runCatching { pm.getApplicationInfo(name, 0).loadLabel(pm).toString() }.getOrDefault(name)
                    TopBatteryAppsParser.App(name, label.take(200))
                }
        } ?: return patrolError("BATTERY_STATS_UNAVAILABLE", "当前系统未提供估算耗电分组")
        return patrolResult(AgentPatrolToolCatalog.BATTERY, report.items)
            .put("summary", report.summary).put("partial", result.truncated)
    }

    // batterystats 的事件历史可能很长。只转发估算分组和电池屏幕关闭时间。
    private val BATTERY_QUERY = """
        dumpsys batterystats --charged | awk '
        /Estimated power use \(mAh\):/ { power=1; print; next }
        /\(on battery, screen off\/doze\)/ { print; next }
        power && /^[[:space:]]*$/ { print; power=0; next }
        power { print }
        '
    """.trimIndent()
}

internal object TopBatteryAppsParser {
    data class App(val packageName: String, val label: String)
    data class Report(val summary: JSONObject, val items: List<JSONObject>)
    private data class Usage(val uid: Int, val totalMah: Double, val fields: Map<String, Component>)
    private data class Component(val mah: Double, val duration: String?)

    private const val number = """[-+]?(?:\d+(?:\.\d*)?|\.\d+)(?:[eE][-+]?\d+)?"""
    private val capacity = Regex("Capacity:\\s*($number)", RegexOption.IGNORE_CASE)
    private val computed = Regex("Computed drain:\\s*($number)", RegexOption.IGNORE_CASE)
    private val actual = Regex("actual drain:\\s*($number)(?:\\s*-\\s*($number))?", RegexOption.IGNORE_CASE)
    private val component = Regex("""([A-Za-z][A-Za-z0-9_ -]*?):\s*($number)(?:\s*\(([^)]{1,60})\))?""")
    private val uidLine = Regex("""^UID\s+(\w+):\s*($number)(.*)$""", RegexOption.IGNORE_CASE)
    private val compressedUid = Regex("""u(\d+)([ais])(\d+)""")
    private val globalDuration = Regex("""\bduration:\s*(.{1,60})$""")
    private val uidWakelock = Regex("""(?:^|\s)wakelock(:bg)?=($number)(?:\s*\(([^)]{1,60})\))?""")
    private const val screenOff = "(on battery, screen off/doze)"

    fun parse(text: String, limit: Int, appsForUid: (Int) -> List<App>): Report? {
        val summary = JSONObject()
        val usages = mutableMapOf<Int, Usage>()
        var section = false
        var found = false
        var globalBucket = "Global"
        var activeUid: Int? = null
        for (line in text.lineSequence()) {
            val value = line.trim()
            if (activeUid == null && value.endsWith(screenOff) && !summary.has("screen_off_on_battery")) {
                summary.put("screen_off_on_battery", value.take(300))
            }
            if (value.startsWith("Estimated power use (mAh):", ignoreCase = true)) {
                section = true
                found = true
                continue
            }
            if (value.isEmpty()) {
                section = false
                activeUid = null
                globalBucket = "Global"
            }
            if (!section) continue
            capacity.find(value)?.groupValues?.get(1)?.toDoubleOrNull()?.takeIf(Double::isFinite)
                ?.let { summary.put("capacity_mah", it) }
            computed.find(value)?.groupValues?.get(1)?.toDoubleOrNull()?.takeIf(Double::isFinite)
                ?.let { summary.put("computed_drain_mah", it) }
            actual.find(value)?.groupValues?.let { match ->
                match[1].toDoubleOrNull()?.takeIf(Double::isFinite)?.let { summary.put("actual_drain_min_mah", it) }
                match[2].ifBlank { match[1] }.toDoubleOrNull()?.takeIf(Double::isFinite)
                    ?.let { summary.put("actual_drain_max_mah", it) }
            }
            val row = uidLine.matchEntire(value)
            if (row != null) {
                val uid = androidUid(row.groupValues[1]) ?: continue
                val drain = row.groupValues[2].toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 } ?: continue
                activeUid = uid
                usages[uid] = Usage(uid, drain, fields(row.groupValues[3]))
                continue
            }

            val uid = activeUid
            if (uid != null) {
                val usage = usages.getValue(uid)
                if (value.startsWith(screenOff)) {
                    val entries = uidWakelock.findAll(value).toList()
                    val selected = entries.firstOrNull { it.groupValues[1].isNotEmpty() } ?: entries.firstOrNull()
                    val mah = selected?.groupValues?.get(2)?.toDoubleOrNull()?.takeIf(Double::isFinite)
                    if (selected != null && mah != null) {
                        val reading = Component(mah, selected.groupValues[3].ifBlank { null })
                        usages[uid] = usage.copy(fields = usage.fields + ("screen_off_wakelock" to reading))
                    }
                }
                continue
            }

            if (value.startsWith('(') && value.endsWith(')')) globalBucket = value
            val values = fields(value)
            fun putSummary(field: String, reading: Component?) {
                if (reading == null) return
                summary.put("${field}_mah", reading.mah)
                val duration = reading.duration ?: globalDuration.find(value)?.groupValues?.get(1)
                duration?.let { summary.put("${field}_duration", it) }
            }
            if (globalBucket == "Global") {
                putSummary("screen", values["screen"])
                putSummary("wakelock", values["wakelock"])
                putSummary("screen_off_wakelock", values["screen_off_wakelock"])
            } else if (globalBucket == screenOff) {
                putSummary("screen_off_wakelock", values["wakelock"])
            }
        }
        if (!found) return null
        val items = usages.values.sortedWith(compareByDescending<Usage> { it.totalMah }.thenBy { it.uid })
            .take(limit.coerceIn(1, 40)).map { usage ->
                val apps = runCatching { appsForUid(usage.uid) }.getOrDefault(emptyList())
                val fg = usage.fields["fg"]?.mah ?: 0.0
                val bg = usage.fields["bg"]?.mah ?: 0.0
                val backgroundWakelock = usage.fields["screen_off_wakelock"]?.mah ?: 0.0
                val fgs = usage.fields["fgs"]?.mah ?: 0.0
                JSONObject().put("uid", usage.uid).put("total_mah", usage.totalMah)
                    .put("potential_background_drain", bg >= 10.0 && bg >= 2 * (fg + fgs) ||
                        backgroundWakelock >= 5.0 && backgroundWakelock >= fg + fgs)
                    .put("package_name", apps.firstOrNull()?.packageName)
                    .put("app_label", apps.firstOrNull()?.label)
                    .put("apps", JSONArray(apps.map { JSONObject().put("package_name", it.packageName).put("label", it.label) }))
                    .apply { usage.fields.forEach { (name, reading) ->
                        put("${name}_mah", reading.mah)
                        reading.duration?.let { put("${name}_duration", it) }
                    } }
            }
        return Report(summary, items)
    }

    private fun fields(summary: String): Map<String, Component> =
        component.findAll(summary).mapNotNull { match ->
            val key = match.groupValues[1].trim().lowercase().replace(' ', '_').replace('-', '_')
            val value = match.groupValues[2].toDoubleOrNull()?.takeIf(Double::isFinite) ?: return@mapNotNull null
            key to Component(value, match.groupValues[3].takeIf(String::isNotBlank))
        }.toMap()

    internal fun androidUid(value: String): Int? {
        value.toIntOrNull()?.let { return it.takeIf { uid -> uid >= 0 } }
        val parts = compressedUid.matchEntire(value)?.groupValues ?: return null
        val user = parts[1].toIntOrNull() ?: return null
        val app = parts[3].toIntOrNull() ?: return null
        val offset = when (parts[2]) { "a" -> 10_000; "i" -> 99_000; else -> 0 }
        return (user * 100_000L + offset + app).takeIf { it <= Int.MAX_VALUE }?.toInt()
    }
}
