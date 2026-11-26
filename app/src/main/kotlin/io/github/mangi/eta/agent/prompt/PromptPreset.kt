package io.github.mangi.eta.agent.prompt

import org.json.JSONObject

/** A portable system prompt configuration without version history. */
internal data class PromptPreset(
    val name: String,
    val description: String = "",
    val enabled: Boolean = true,
    val segmentOverrides: Map<String, String> = emptyMap(),
    val author: String = "",
    val createdAt: Long = 0L,
    val builtin: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("schema", SCHEMA)
        .put("name", name)
        .put("description", description)
        .put("enabled", enabled)
        .put("segment_overrides", JSONObject(segmentOverrides))
        .put("author", author)
        .put("created_at", createdAt)

    companion object {
        const val SCHEMA = 3
        const val MAX_BUNDLE_BYTES = 256 * 1024

        fun fromCustomization(
            customization: PromptCustomization,
            name: String,
            description: String = "",
            now: Long = System.currentTimeMillis(),
        ): PromptPreset = PromptPreset(
            name = name,
            description = description,
            enabled = customization.enabled,
            segmentOverrides = customization.segmentOverrides,
            createdAt = now,
        )

        fun fromJson(json: JSONObject): PromptPreset? {
            if (json.optInt("schema", SCHEMA) > SCHEMA) return null
            val name = json.optString("name")
            if (name.isBlank()) return null
            val overrides = readSegmentOverrides(json)
            if (json.has("segment_overrides") && json.optJSONObject("segment_overrides")?.length() != overrides.size) return null
            return PromptPreset(
                name = name,
                description = json.optString("description"),
                enabled = json.optBoolean("enabled", overrides.isNotEmpty()),
                segmentOverrides = overrides,
                author = json.optString("author"),
                createdAt = json.optLong("created_at", 0L),
            )
        }
    }
}
