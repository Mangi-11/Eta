package io.github.mangi.eta.agent.prompt

import android.content.Context
import io.github.mangi.eta.config.Prefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray

internal object PromptPresetRepository {
    private const val KEY_IMPORTED = "agent_prompt_presets_json"
    private const val MAX_IMPORTED = 20
    private val builtinFiles = listOf(
        "default", "concise", "rigorous", "technical", "coding", "research", "life",
    )
    private val changes = MutableStateFlow(0L)
    val updates = changes.asStateFlow()
    private var builtinCache: List<PromptPreset>? = null

    @Synchronized
    fun builtins(context: Context): List<PromptPreset> =
        builtinCache ?: builtinFiles.mapNotNull { file ->
            PromptPresetCodec.readAsset(context, "prompt_presets/$file.json")
        }.also { builtinCache = it }

    fun imported(): List<PromptPreset> {
        val raw = Prefs.localAgentPreferences()?.getString(KEY_IMPORTED, null) ?: return emptyList()
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            array.optJSONObject(index)?.let(PromptPreset::fromJson)
        }
    }

    @Synchronized
    fun upsert(preset: PromptPreset, previousName: String? = null): Boolean {
        return persist(withPreset(preset, previousName))
    }

    @Synchronized
    fun importAndApply(preset: PromptPreset): PromptCustomization? {
        val next = applyPreset(PromptCustomizationStore.load(), preset)
        val presets = encode(withPreset(preset))
        if (!PromptCustomizationStore.save(next) { putString(KEY_IMPORTED, presets) }) return null
        changes.value++
        return next
    }

    private fun withPreset(preset: PromptPreset, previousName: String? = null): List<PromptPreset> {
        val existing = imported().filterNot { it.name == preset.name || it.name == previousName }
        return (listOf(preset) + existing).take(MAX_IMPORTED)
    }

    fun find(context: Context, name: String, builtin: Boolean): PromptPreset? =
        (if (builtin) builtins(context) else imported()).firstOrNull { it.name == name }

    @Synchronized
    fun removeImported(name: String): Boolean = persist(imported().filterNot { it.name == name })

    fun applyPreset(
        current: PromptCustomization,
        preset: PromptPreset,
        now: Long = System.currentTimeMillis(),
    ): PromptCustomization = current.edit(
        enabled = preset.enabled,
        segmentOverrides = preset.segmentOverrides,
        now = now,
    )

    private fun persist(presets: List<PromptPreset>): Boolean {
        val preferences = Prefs.localAgentPreferences() ?: return false
        val written = preferences.edit().putString(KEY_IMPORTED, encode(presets)).commit()
        if (written) changes.value++
        return written
    }

    private fun encode(presets: List<PromptPreset>): String =
        JSONArray().also { array -> presets.forEach { array.put(it.toJson()) } }.toString()
}
