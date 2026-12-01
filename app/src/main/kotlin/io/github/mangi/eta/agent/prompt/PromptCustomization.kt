package io.github.mangi.eta.agent.prompt

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

internal data class PromptCustomization(
    val enabled: Boolean = false,
    val segmentOverrides: Map<String, String> = emptyMap(),
    val version: Int = 0,
    val updatedAt: Long = 0L,
    val history: List<PromptVersionRecord> = emptyList(),
) {
    val revision: String get() {
        val text = JSONObject(segmentOverrides.toSortedMap()).toString()
        return MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte) }
            .take(12)
    }

    val active: Boolean get() = enabled && segmentOverrides.isNotEmpty()

    /** 状态文件仍按文件是否存在及当前会话类型决定是否装配。 */
    fun overrideFor(segment: SystemPromptSegment): String? =
        if (enabled) segmentOverrides[segment.id] else null

    /** Only changes to segment text create a new version. */
    fun edit(
        enabled: Boolean = this.enabled,
        segmentOverrides: Map<String, String> = this.segmentOverrides,
        now: Long = System.currentTimeMillis(),
    ): PromptCustomization {
        val next = copy(enabled = enabled, segmentOverrides = segmentOverrides)
        return if (segmentOverrides == this.segmentOverrides) next else next.recordChange(snapshot(), now)
    }

    fun restore(record: PromptVersionRecord, now: Long = System.currentTimeMillis()): PromptCustomization =
        if (matches(record)) this else copy(
            enabled = record.enabled,
            segmentOverrides = record.segmentOverrides,
        ).recordChange(snapshot(), now)

    fun resetToDefault(now: Long = System.currentTimeMillis()): PromptCustomization =
        if (!enabled && segmentOverrides.isEmpty() && version == 0 && history.isEmpty()) this
        else PromptCustomization(updatedAt = now)

    fun matches(record: PromptVersionRecord): Boolean =
        record.enabled == enabled && record.segmentOverrides == segmentOverrides

    fun removeHistory(version: Int): PromptCustomization =
        copy(history = history.filterNot { it.version == version })

    fun clearHistory(): PromptCustomization = copy(history = emptyList(), version = 0)

    private fun recordChange(previous: PromptVersionRecord, now: Long): PromptCustomization =
        copy(version = version + 1, updatedAt = now, history = (listOf(previous) + history).take(HISTORY_LIMIT))

    private fun snapshot() = PromptVersionRecord(version, revision, updatedAt, enabled, segmentOverrides)

    fun toJson(): JSONObject = JSONObject()
        .put("enabled", enabled)
        .put("segment_overrides", JSONObject(segmentOverrides))
        .put("version", version)
        .put("updated_at", updatedAt)
        .put("history", JSONArray().also { array -> history.forEach { array.put(it.toJson()) } })

    companion object {
        const val HISTORY_LIMIT = 5

        fun decode(raw: String?): PromptCustomization =
            if (raw.isNullOrBlank()) PromptCustomization()
            else runCatching { fromJson(JSONObject(raw)) }.getOrElse { PromptCustomization() }

        fun fromJson(json: JSONObject): PromptCustomization = PromptCustomization(
            enabled = json.optBoolean("enabled", false),
            segmentOverrides = readSegmentOverrides(json),
            version = json.optInt("version", 0),
            updatedAt = json.optLong("updated_at", 0L),
            history = json.optJSONArray("history")?.let { array ->
                (0 until array.length()).mapNotNull { index ->
                    array.optJSONObject(index)?.let(PromptVersionRecord::fromJson)
                }
            }.orEmpty(),
        )
    }
}

internal data class PromptVersionRecord(
    val version: Int,
    val revision: String,
    val updatedAt: Long,
    val enabled: Boolean,
    val segmentOverrides: Map<String, String>,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("version", version)
        .put("revision", revision)
        .put("updated_at", updatedAt)
        .put("enabled", enabled)
        .put("segment_overrides", JSONObject(segmentOverrides))

    companion object {
        fun fromJson(json: JSONObject): PromptVersionRecord = PromptVersionRecord(
            version = json.optInt("version", 0),
            revision = json.optString("revision"),
            updatedAt = json.optLong("updated_at", 0L),
            enabled = json.optBoolean("enabled", false),
            segmentOverrides = readSegmentOverrides(json),
        )
    }
}

internal fun readSegmentOverrides(json: JSONObject): Map<String, String> {
    val overrides = json.optJSONObject("segment_overrides")
    if (overrides != null) {
        return overrides.keys().asSequence().mapNotNull { key ->
            (overrides.opt(key) as? String)?.let { key to it }
        }.toMap()
    }
    val base = sequenceOf("base", "base_system_prompt")
        .mapNotNull { json.opt(it) as? String }
        .firstOrNull(String::isNotBlank)
    return if (base == null) emptyMap() else mapOf(SystemPromptSegment.BASE.id to base)
}
