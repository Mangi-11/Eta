package io.github.mangi.eta.ui.state

import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.config.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

@Composable
internal fun <T> rememberLocalAgentSetting(
    key: String,
    read: (SharedPreferences) -> T,
): State<T?> {
    val context = LocalContext.current.applicationContext
    val changes = remember(context, key) {
        callbackFlow {
            Prefs.initLocal(context)
            val prefs = Prefs.localAgentPreferences()
            if (prefs == null) {
                close()
                return@callbackFlow
            }
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, changedKey ->
                if (changedKey == key || changedKey == null) trySend(prefs)
            }
            prefs.registerOnSharedPreferenceChangeListener(listener)
            trySend(prefs)
            awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
        }.map<SharedPreferences, T?> { read(it) }
            .distinctUntilChanged()
            .flowOn(Dispatchers.IO)
    }
    return changes.collectAsStateWithLifecycle(initialValue = null)
}
