package io.github.mangi.eta.data.repository

import android.content.SharedPreferences
import io.github.mangi.eta.config.Prefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Stores the portable prompt profile in the app's private agent preferences. */
internal object PromptCustomizationRepository {
    private const val KEY = "agent_prompt_customization_json"
    private val changes = MutableStateFlow(0L)
    val updates = changes.asStateFlow()

    @Synchronized
    fun read(): String? = runCatching {
        Prefs.localAgentPreferences()?.getString(KEY, null)
    }.getOrNull()

    @Synchronized
    fun write(raw: String?, editPreferences: SharedPreferences.Editor.() -> Unit = {}): Boolean {
        val preferences = Prefs.localAgentPreferences() ?: return false
        val written = runCatching {
            preferences.edit().putString(KEY, raw).apply(editPreferences).commit()
        }.getOrDefault(false)
        if (written) changes.value++
        return written
    }

    /** Revert a failed backup transaction if the imported value is still current. */
    @Synchronized
    fun rollback(imported: String, previous: String?): Boolean =
        read() != imported || write(previous)
}
