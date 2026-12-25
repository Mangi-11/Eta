package io.github.mangi.eta.agent.mind

import android.content.Context
import io.github.mangi.eta.data.mind.MindSettings
import org.json.JSONArray
import org.json.JSONObject

/**
 * 滚动 24 小时后台主动心智探索的输入 Token 预算账本。
 *
 * 仅记录时间戳与整数 Token 消耗（0 提示词、0 标题、0 敏感正文），防止后台静默探索超出单日预算。
 */
internal object MindTokenBudgetTracker {
    private const val PREFS_NAME = "eta_mind_runtime"
    private const val KEY_LEDGER_JSON = "rolling_token_ledger_json"
    private const val KEY_LAST_COLOROS_SCAN_MS = "last_coloros_memory_scan_ms"
    private const val KEY_LAST_AUTO_PULSE_MS = "last_auto_pulse_ms"
    private const val WINDOW_24H_MS = 24L * 60 * 60 * 1_000L
    private const val MAX_LEDGER_ENTRIES = 96

    private val lock = Any()

    fun usedTokensInRolling24h(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
    ): Int = synchronized(lock) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val entries = decodeEntries(prefs.getString(KEY_LEDGER_JSON, null), nowMs)
        entries.sumOf { it.second }
    }

    fun hasRemainingBudget(
        context: Context,
        dailyBudget: Int = MindSettings.DEFAULT_DAILY_TOKEN_BUDGET,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        val effectiveBudget = dailyBudget.coerceIn(
            MindSettings.MIN_DAILY_TOKEN_BUDGET,
            MindSettings.MAX_DAILY_TOKEN_BUDGET,
        )
        return usedTokensInRolling24h(context, nowMs) < effectiveBudget
    }

    fun recordTokens(
        context: Context,
        tokens: Int,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (tokens <= 0) return
        synchronized(lock) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val entries = decodeEntries(prefs.getString(KEY_LEDGER_JSON, null), nowMs).toMutableList()
            entries += (nowMs to tokens)
            val trimmed = if (entries.size > MAX_LEDGER_ENTRIES) {
                entries.takeLast(MAX_LEDGER_ENTRIES)
            } else {
                entries
            }
            val encoded = JSONArray().also { arr ->
                trimmed.forEach { (ts, count) ->
                    arr.put(JSONObject().put("t", ts).put("n", count))
                }
            }.toString()
            prefs.edit().putString(KEY_LEDGER_JSON, encoded).apply()
        }
    }

    fun lastAutoPulseAtMs(context: Context): Long {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getLong(KEY_LAST_AUTO_PULSE_MS, 0L)
    }

    fun markAutoPulseRan(context: Context, nowMs: Long = System.currentTimeMillis()) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putLong(KEY_LAST_AUTO_PULSE_MS, nowMs).apply()
    }

    fun lastColorOsMemoryScanAtMs(context: Context): Long {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getLong(KEY_LAST_COLOROS_SCAN_MS, 0L)
    }

    fun markColorOsMemoryScanned(context: Context, nowMs: Long = System.currentTimeMillis()) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putLong(KEY_LAST_COLOROS_SCAN_MS, nowMs).apply()
    }

    private fun decodeEntries(raw: String?, nowMs: Long): List<Pair<Long, Int>> {
        if (raw.isNullOrBlank()) return emptyList()
        val cutoff = nowMs - WINDOW_24H_MS
        return runCatching {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (index in 0 until arr.length()) {
                    val obj = arr.optJSONObject(index) ?: continue
                    val ts = obj.optLong("t", 0L)
                    val count = obj.optInt("n", 0)
                    if (ts > cutoff && count > 0) {
                        add(ts to count)
                    }
                }
            }
        }.getOrDefault(emptyList())
    }
}
