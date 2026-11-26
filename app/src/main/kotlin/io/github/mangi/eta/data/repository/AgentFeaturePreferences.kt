package io.github.mangi.eta.data.repository

import android.content.Context
import org.json.JSONObject

/** Stores a model reference only. Credentials remain owned by the provider repository. */
internal object AgentFeaturePreferences {
    const val FILE_NAME = "eta_agent_features"
    private const val SETTINGS = "settings"

    @Synchronized
    fun load(context: Context): JSONObject {
        val prefs = context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)
        val settings = runCatching { JSONObject(prefs.getString(SETTINGS, "{}").orEmpty()) }
            .getOrDefault(JSONObject())
        if (settings.optBoolean("compaction_custom") &&
            (settings.optString("compaction_custom_provider_id").isBlank() ||
                settings.optString("compaction_custom_model_id").isBlank())
        ) {
            settings.put("compaction_custom", false)
            check(prefs.edit().putString(SETTINGS, settings.toString()).commit())
        }
        return settings
    }

    fun set(key: String, value: Any, context: Context) =
        setAll(context, key to value)

    @Synchronized
    fun setAll(context: Context, vararg entries: Pair<String, Any>) {
        val settings = load(context)
        entries.forEach { (key, value) -> settings.put(key, value) }
        check(context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE).edit()
            .putString(SETTINGS, settings.toString()).commit())
    }

    fun saveSelection(context: Context, selection: ModelFeatureSelection) = setAll(
        context,
        "compaction_custom_provider_id" to selection.providerId,
        "compaction_custom_model_id" to selection.modelId,
        "compaction_custom" to selection.custom,
    )

    fun selection(context: Context): ModelFeatureSelection {
        val settings = load(context)
        return ModelFeatureSelection(
            settings.optBoolean("compaction_custom"),
            settings.optString("compaction_custom_provider_id"),
            settings.optString("compaction_custom_model_id"),
        )
    }

    fun isTextModel(model: io.github.mangi.eta.data.model.Model): Boolean =
        model.outputModalities.all { it.equals("text", true) } && !nonTextModel.containsMatchIn(model.modelId)

    private val nonTextModel = Regex(
        "(?i)(?:^|[-_/])(tts|speech|whisper|dall-e|imagen|image|imagine|imagegen|video|audio|sora|veo|flux|cosyvoice|sensevoice)(?:$|[-_./])",
    )
}

internal data class ModelFeatureSelection(val custom: Boolean, val providerId: String, val modelId: String)
