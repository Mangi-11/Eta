package io.github.mangi.eta.ui.screens.prompts

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.prompt.PromptCustomization
import io.github.mangi.eta.agent.prompt.PromptCustomizationStore
import io.github.mangi.eta.ui.components.ScaffoldPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun rememberSavedPromptCustomization(): PromptCustomization? {
    val updates by PromptCustomizationStore.updates.collectAsStateWithLifecycle()
    return rememberPromptFileData(null, refreshKey = updates, load = PromptCustomizationStore::load)
}

@Composable
internal fun PromptResumeEffect(vararg keys: Any?, refresh: suspend () -> Unit) {
    val owner = LocalLifecycleOwner.current
    val latestRefresh by rememberUpdatedState(refresh)
    LaunchedEffect(owner, *keys) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { latestRefresh() }
    }
}

@Composable
internal fun <T> rememberPromptFileData(
    initial: T,
    vararg keys: Any?,
    refreshKey: Any? = null,
    load: () -> T,
): T {
    var data by remember(*keys) { mutableStateOf(initial) }
    PromptResumeEffect(*keys, refreshKey) { data = withContext(Dispatchers.IO) { load() } }
    return data
}

@Composable
internal fun <T> rememberPromptAnalysis(
    initial: T,
    vararg keys: Any?,
    debounceMillis: Long = 0,
    analyze: () -> T,
): T = produceState(initial, *keys) {
    if (debounceMillis > 0) delay(debounceMillis)
    value = withContext(Dispatchers.Default) { analyze() }
}.value

internal const val PROMPT_EDIT_DEBOUNCE_MILLIS = 250L

@Composable
internal fun PromptLoadingPage(title: String, onBack: () -> Unit) {
    ScaffoldPage(title, onBack) {
        item(key = "loading") {
            Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                Text(
                    stringResource(R.string.prompt_profile_loading),
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
    }
}
