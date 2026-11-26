package io.github.mangi.eta.ui.screens.settings

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.EtaApp
import io.github.mangi.eta.R
import io.github.mangi.eta.data.model.withModels
import io.github.mangi.eta.data.repository.AgentFeaturePreferences
import io.github.mangi.eta.data.repository.ModelFeatureSelection
import io.github.mangi.eta.data.repository.ProviderRepository
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import io.github.mangi.eta.ui.components.FooterHint
import io.github.mangi.eta.ui.components.OptionalModelPickerContent
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.model.AgentModelPickerProjector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.glass.GlassBottomSheet
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference

@Composable
internal fun CompactionModelSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var selection by remember(context) { mutableStateOf<ModelFeatureSelection?>(null) }
    var showPicker by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }

    val providers by remember {
        flow { emitAll(ProviderRepository.providersFlow()) }
            .map { providers ->
                providers.filter { it.isEnabled }.map { provider ->
                    provider.withModels(provider.models.filter { it.isEnabled && AgentFeaturePreferences.isTextModel(it) })
                }.filter { it.models.isNotEmpty() }
            }.flowOn(Dispatchers.IO)
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    LaunchedEffect(context) {
        try {
            selection = withContext(Dispatchers.IO) {
                RuntimeConfigRepository.ensureDefaults(EtaApp.serviceInstance)
                AgentFeaturePreferences.selection(context)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = true
        }
    }

    fun save(next: ModelFeatureSelection) {
        if (saving) return
        saving = true
        error = false
        scope.launch {
            try {
                withContext(Dispatchers.IO) { AgentFeaturePreferences.saveSelection(context, next) }
                selection = next
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = true
            } finally {
                saving = false
            }
        }
    }

    val current = selection
    val provider = providers.firstOrNull { it.id == current?.providerId }
    val selected = provider?.models?.firstOrNull { it.id == current?.modelId }
    val pickerState = remember(providers, current) {
        AgentModelPickerProjector.project(providers, current?.providerId, current?.modelId)
    }
    val title = stringResource(R.string.compaction_model_title)
    val followTitle = stringResource(R.string.compaction_model_follow_current)
    val explanation = stringResource(R.string.compaction_model_description)
    val custom = current?.custom == true
    val enabled = current != null && !saving

    ScaffoldPage(
        title = title,
        onBack = onBack,
        overlay = {
            GlassBottomSheet(
                show = showPicker,
                backdrop = currentGlassOverlayBackdrop(),
                progressiveBlur = false,
                title = title,
                onDismissRequest = { showPicker = false },
                insideMargin = DpSize(0.dp, 0.dp),
            ) { _ ->
                OptionalModelPickerContent(
                    pickerState = pickerState,
                    selectedSecondaryModelId = selected?.id?.takeIf { custom },
                    followTitle = followTitle,
                    followSubtitle = explanation,
                    onSelectModel = { id ->
                        showPicker = false
                        if (id == null) {
                            selection?.let { save(it.copy(custom = false)) }
                        } else {
                            providers.firstOrNull { candidate -> candidate.models.any { it.id == id } }
                                ?.let { save(ModelFeatureSelection(custom = true, providerId = it.id, modelId = id)) }
                        }
                    },
                )
            }
        },
    ) {
        item(key = "compaction_model_preferences") {
            SmallTitle(title)
            Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                SwitchPreference(
                    title = stringResource(R.string.compaction_model_custom),
                    summary = stringResource(R.string.compaction_model_custom_summary),
                    checked = custom,
                    enabled = enabled,
                    onCheckedChange = { checked ->
                        if (checked && selected == null) showPicker = true
                        else current?.let { save(it.copy(custom = checked)) }
                    },
                )
                ArrowPreference(
                    title = title,
                    summary = if (custom && selected != null) "${provider.name} / ${selected.displayName}" else followTitle,
                    enabled = enabled,
                    onClick = { showPicker = true },
                )
            }
            FooterHint(text = explanation)
            if (error) FooterHint(text = stringResource(R.string.compaction_model_settings_error))
        }
    }
}
