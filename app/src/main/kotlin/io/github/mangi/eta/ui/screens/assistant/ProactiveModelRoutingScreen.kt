package io.github.mangi.eta.ui.screens.assistant

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.R
import io.github.mangi.eta.data.model.ReasoningEffort
import io.github.mangi.eta.data.model.TaskModelBinding
import io.github.mangi.eta.data.model.enabledModel
import io.github.mangi.eta.data.repository.ProviderRepository
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import io.github.mangi.eta.ui.components.OptionalModelPickerContent
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.model.AgentModelPickerProjector
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.glass.GlassBottomSheet
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.preference.ArrowPreference

@Composable
internal fun ProactiveModelRoutingScreen(onBack: () -> Unit) {
    val settings = assistantSettings()
    val update = rememberAssistantSettingsUpdate()
    ScaffoldPage(title = stringResource(R.string.route_proactive_model_routing), onBack = onBack) {
        item(key = "chat") {
            SmallTitle(stringResource(R.string.assistant_models_chat))
            AssistantCard {
                TaskModelBindingPreferences(settings.assistantChatModel, { binding -> update { it.copy(assistantChatModel = binding) } })
            }
        }
        item(key = "heartbeat") {
            SmallTitle(stringResource(R.string.assistant_models_heartbeat))
            AssistantCard {
                TaskModelBindingPreferences(settings.heartbeatCheckModel, { binding -> update { it.copy(heartbeatCheckModel = binding) } })
                Box(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    AssistantMetadata(stringResource(R.string.assistant_models_heartbeat_hint))
                }
            }
        }
        item(key = "feed") {
            SmallTitle(stringResource(R.string.assistant_models_feed))
            AssistantCard {
                TaskModelBindingPreferences(settings.feedDigestModel, { binding -> update { it.copy(feedDigestModel = binding) } })
                Box(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    AssistantMetadata(stringResource(R.string.assistant_models_feed_hint))
                }
            }
        }
        item(key = "routine") {
            SmallTitle(stringResource(R.string.assistant_models_routine))
            AssistantCard {
                TaskModelBindingPreferences(settings.routineDefaultModel, { binding -> update { it.copy(routineDefaultModel = binding) } })
                Box(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    AssistantMetadata(stringResource(R.string.assistant_models_routine_hint))
                }
            }
        }
    }
}

/** 设置与目标编辑共用模型选择器，思考档位以实际会选中的模型为准。 */
@Composable
internal fun TaskModelBindingPreferences(
    binding: TaskModelBinding, onChange: (TaskModelBinding) -> Unit,
    fallback: TaskModelBinding = TaskModelBinding(),
    followTitle: String = stringResource(R.string.assistant_models_follow_primary),
    enabled: Boolean = true,
) {
    val providers by remember { ProviderRepository.providersFlow() }.collectAsStateWithLifecycle(initialValue = emptyList())
    val primaryProviderId by remember { RuntimeConfigRepository.selectedProviderIdFlow() }.collectAsStateWithLifecycle(initialValue = null)
    val primaryModelId by remember { RuntimeConfigRepository.selectedModelIdFlow() }.collectAsStateWithLifecycle(initialValue = null)
    val picker = remember(providers, primaryProviderId, primaryModelId) {
        AgentModelPickerProjector.project(providers, primaryProviderId, primaryModelId)
    }
    val selected = providers.enabledModel(binding.modelId)
    val inherited = providers.enabledModel(fallback.modelId) ?: providers.enabledModel(picker.selectedModel?.id)
    val effective = selected ?: inherited
    val efforts = listOf<ReasoningEffort?>(null) + effective?.let { (provider, model) ->
        RuntimeConfigRepository.reasoningCapabilities(provider, model)?.selectableEfforts
    }.orEmpty()
    val title = stringResource(R.string.assistant_models_model)
    var show by remember { mutableStateOf(false) }
    val summary = if (selected != null) "${selected.provider.name} / ${selected.model.displayName}" else followTitle
    ArrowPreference(title = title, summary = summary, enabled = enabled, onClick = { show = true })
    val defaultEffort = stringResource(R.string.assistant_models_follow_reasoning)
    val providerDefault = stringResource(R.string.conversation_title_settings_reasoning_provider_default)
    GlassDropdownPreference(title = stringResource(R.string.assistant_models_reasoning),
        items = efforts.map { effort -> when (effort) {
            null -> defaultEffort
            ReasoningEffort.DEFAULT -> providerDefault
            else -> effort.displayName
        } },
        selectedIndex = efforts.indexOf(ReasoningEffort.fromWireValue(binding.reasoningEffort)).coerceAtLeast(0),
        backdrop = currentGlassOverlayBackdrop(), enabled = enabled && efforts.size > 1,
        onSelectedIndexChange = { onChange(binding.copy(reasoningEffort = efforts[it]?.wireValue)) })
    GlassBottomSheet(show = show, backdrop = currentGlassOverlayBackdrop(), progressiveBlur = false,
        title = title, onDismissRequest = { show = false }, insideMargin = DpSize(0.dp, 0.dp)) { _ ->
        OptionalModelPickerContent(pickerState = picker, selectedSecondaryModelId = selected?.model?.id,
            followTitle = followTitle, followSubtitle = inherited?.model?.displayName ?: followTitle,
            onSelectModel = { id ->
                show = false
                val target = providers.enabledModel(id) ?: inherited
                val selectable = target?.let { (provider, model) ->
                    RuntimeConfigRepository.reasoningCapabilities(provider, model)?.selectableEfforts
                }.orEmpty()
                onChange(TaskModelBinding(id, ReasoningEffort.fromWireValue(binding.reasoningEffort)
                    ?.takeIf { it in selectable }?.wireValue))
            })
    }
}
