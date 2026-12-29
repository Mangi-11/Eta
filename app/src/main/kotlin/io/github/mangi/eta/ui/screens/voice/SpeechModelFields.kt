package io.github.mangi.eta.ui.screens.voice

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import io.github.mangi.eta.R
import io.github.mangi.eta.data.model.AsrProvider
import io.github.mangi.eta.data.model.TtsProvider
import io.github.mangi.eta.data.provider.SpeechModelCatalog
import io.github.mangi.eta.ui.components.SettingsTextField
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import top.yukonga.miuix.kmp.basic.DropdownEntry
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference

@Composable
internal fun SpeechAsrModelRow(store: SpeechSettingsStore) {
    val settings = store.settings
    val resolved = SpeechModelCatalog.resolveAsr(settings)
    if (!resolved.capabilities.supportsModelSelection) return
    val presets = SpeechModelCatalog.asrPresets(settings.asr)
    val presetIndex = presets.indexOfFirst { it.id == resolved.modelId }
    val hasCustomSubModel = resolved.capabilities.supportsSubModel &&
        settings.doubaoAsr.model.trim().let { it.isNotEmpty() && it != SpeechModelCatalog.DEFAULT_DOUBAO_ASR_MODEL_NAME }
    var editingCustom by rememberSaveable(settings.asr) { mutableStateOf(false) }
    val custom = editingCustom || presetIndex < 0 || hasCustomSubModel
    val storedPrimary = when (settings.asr) {
        AsrProvider.QWEN_REALTIME -> settings.qwenAsr.model
        AsrProvider.QWEN_FLASH -> settings.qwenAsr.flashModel
        AsrProvider.QWEN_FILE -> settings.qwenAsr.fileModel
        AsrProvider.DOUBAO -> settings.doubaoAsr.resourceId
        AsrProvider.MIMO -> settings.mimoAsr.model
        AsrProvider.OPENAI_COMPATIBLE -> settings.openaiAsr.model
        AsrProvider.DEEPSEEK -> ""
    }
    val entry = DropdownEntry(
        presets.mapIndexed { index, preset ->
            DropdownItem(
                text = stringResource(preset.nameRes),
                summary = preset.summaryRes?.let { stringResource(it) } ?: preset.id,
                selected = !custom && index == presetIndex,
                onClick = {
                    editingCustom = false
                    store.edit(SpeechModelCatalog.applyAsrModel(settings, preset.id, subModelId = ""))
                },
            )
        } + DropdownItem(
            text = stringResource(R.string.speech_model_custom),
            summary = stringResource(R.string.speech_model_custom_summary),
            selected = custom,
            onClick = {
                editingCustom = true
                if (!custom) {
                    // 切到自定义时预填当前生效标识，方便直接微调版本号而不必凭记忆手打。
                    store.edit(SpeechModelCatalog.applyAsrModel(settings, resolved.modelId))
                }
            },
        ),
    )

    GlassDropdownPreference(
        title = stringResource(R.string.speech_asr_model),
        backdrop = currentGlassOverlayBackdrop(),
        entry = entry,
    )

    AnimatedVisibility(visible = custom) {
        SpeechFieldColumn {
            SettingsTextField(
                label = stringResource(
                    if (resolved.capabilities.usesResourceId) {
                        R.string.speech_resource_id_hint
                    } else {
                        R.string.speech_model_id
                    },
                ),
                value = storedPrimary,
                onChange = { value ->
                    store.edit(SpeechModelCatalog.applyAsrModel(settings, value.trim()))
                },
            )
            if (resolved.capabilities.supportsSubModel) {
                SettingsTextField(
                    label = stringResource(R.string.speech_doubao_asr_model_name_hint),
                    value = settings.doubaoAsr.model,
                    onChange = { value ->
                        store.edit(
                            settings.copy(doubaoAsr = settings.doubaoAsr.copy(model = value.trim())),
                        )
                    },
                )
            }
        }
    }
}

@Composable
internal fun SpeechTtsModelRow(store: SpeechSettingsStore) {
    val settings = store.settings
    val resolved = SpeechModelCatalog.resolveTts(settings)
    if (!resolved.capabilities.supportsModelSelection) return
    val presets = SpeechModelCatalog.ttsPresets(settings.tts)
    val presetIndex = presets.indexOfFirst { it.id == resolved.modelId }
    val hasCustomExtra = (resolved.capabilities.supportsSubModel && settings.doubaoTts.model.isNotBlank()) ||
        (resolved.capabilities.supportsStreamModelOverride && settings.qwenTts.streamModel.isNotBlank())
    var editingCustom by rememberSaveable(settings.tts) { mutableStateOf(false) }
    val custom = editingCustom || presetIndex < 0 || hasCustomExtra
    val storedPrimary = when (settings.tts) {
        TtsProvider.QWEN -> settings.qwenTts.model
        TtsProvider.DOUBAO -> {
            val raw = settings.doubaoTts.resourceId
            if (raw.trim().equals(SpeechModelCatalog.DOUBAO_TTS_3_LEGACY_RESOURCE_ID, ignoreCase = true)) {
                SpeechModelCatalog.DOUBAO_TTS_3_MODEL_ID
            } else {
                raw
            }
        }
        TtsProvider.GEMINI -> settings.geminiTts.model
        TtsProvider.MINIMAX -> settings.minimaxTts.model
        TtsProvider.MIMO -> settings.mimoTts.model
        TtsProvider.OPENAI_COMPATIBLE -> settings.openaiTts.model
        TtsProvider.NONE, TtsProvider.DEEPSEEK -> ""
    }
    val entry = DropdownEntry(
        presets.mapIndexed { index, preset ->
            DropdownItem(
                text = stringResource(preset.nameRes),
                summary = preset.summaryRes?.let { stringResource(it) } ?: preset.id,
                selected = !custom && index == presetIndex,
                onClick = {
                    editingCustom = false
                    store.edit(
                        SpeechModelCatalog.applyTtsModel(
                            settings = settings,
                            modelId = preset.id,
                            streamModelId = "",
                            subModelId = "",
                        ),
                    )
                },
            )
        } + DropdownItem(
            text = stringResource(R.string.speech_model_custom),
            summary = stringResource(R.string.speech_model_custom_summary),
            selected = custom,
            onClick = {
                editingCustom = true
                if (!custom) {
                    // 切到自定义时预填主模型 ID，但清空旧的实时/子模型覆写，避免意外沿用旧代配对。
                    store.edit(
                        SpeechModelCatalog.applyTtsModel(
                            settings = settings,
                            modelId = resolved.modelId,
                            streamModelId = "",
                            subModelId = "",
                        ),
                    )
                }
            },
        ),
    )

    GlassDropdownPreference(
        title = stringResource(R.string.speech_tts_model),
        backdrop = currentGlassOverlayBackdrop(),
        entry = entry,
    )

    AnimatedVisibility(visible = custom) {
        SpeechFieldColumn {
            SettingsTextField(
                label = stringResource(
                    if (resolved.capabilities.usesResourceId) {
                        R.string.speech_resource_id_hint
                    } else {
                        R.string.speech_model_id
                    },
                ),
                value = storedPrimary,
                onChange = { value ->
                    store.edit(SpeechModelCatalog.applyTtsModel(settings, value.trim()))
                },
            )
            if (resolved.capabilities.supportsStreamModelOverride) {
                SettingsTextField(
                    label = stringResource(R.string.speech_qwen_stream_model_hint),
                    value = settings.qwenTts.streamModel,
                    onChange = { value ->
                        store.edit(
                            settings.copy(qwenTts = settings.qwenTts.copy(streamModel = value.trim())),
                        )
                    },
                )
            }
            if (resolved.capabilities.supportsSubModel) {
                SettingsTextField(
                    label = stringResource(R.string.speech_doubao_tts_sub_model_hint),
                    value = settings.doubaoTts.model,
                    onChange = { value ->
                        store.edit(
                            settings.copy(doubaoTts = settings.doubaoTts.copy(model = value.trim())),
                        )
                    },
                )
            }
        }
    }
}
