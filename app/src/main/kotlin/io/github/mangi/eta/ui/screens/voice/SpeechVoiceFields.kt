package io.github.mangi.eta.ui.screens.voice

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import io.github.mangi.eta.R
import io.github.mangi.eta.data.model.TtsProvider
import io.github.mangi.eta.data.provider.SpeechModelCatalog
import io.github.mangi.eta.data.provider.SpeechVoiceCatalog
import io.github.mangi.eta.ui.components.SettingsTextField
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import top.yukonga.miuix.kmp.basic.DropdownEntry
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.preference.ArrowPreference

@Composable
internal fun SpeechVoiceSection(store: SpeechSettingsStore) {
    val settings = store.settings
    if (settings.tts == TtsProvider.NONE) return
    val resolved = SpeechModelCatalog.resolveTts(settings)
    val voice = SpeechModelCatalog.voiceFor(settings, settings.tts)
    val presets = SpeechVoiceCatalog.presetsForGroup(resolved.voiceGroup)
    val presetIndex = presets.indexOfFirst { it.id == voice }
    var editingCustom by rememberSaveable(settings.tts, resolved.voiceGroup) { mutableStateOf(false) }
    LaunchedEffect(store.accountVoicePickCount) {
        if (store.accountVoicePickCount > 0 && presetIndex >= 0) {
            editingCustom = false
        }
    }
    val custom = presets.isEmpty() || editingCustom || presetIndex < 0
    val change: (String) -> Unit = { next ->
        store.edit(SpeechModelCatalog.withVoice(settings, settings.tts, next))
    }
    val customLabel = stringResource(
        if (settings.tts == TtsProvider.MIMO) R.string.speech_voice_manual else R.string.speech_voice_custom,
    )

    Column {
        SpeechGroupCard(title = stringResource(R.string.speech_group_voice)) {
            if (presets.isNotEmpty()) {
                GlassDropdownPreference(
                    title = stringResource(R.string.speech_voice),
                    backdrop = currentGlassOverlayBackdrop(),
                    entry = DropdownEntry(
                        presets.mapIndexed { index, preset ->
                            DropdownItem(
                                text = stringResource(preset.name),
                                summary = preset.summary?.let { stringResource(it) },
                                selected = !custom && index == presetIndex,
                                onClick = {
                                    editingCustom = false
                                    change(preset.id)
                                },
                            )
                        } + DropdownItem(
                            text = customLabel,
                            selected = custom,
                            onClick = {
                                editingCustom = true
                                if (!custom) change("")
                            },
                        ),
                    ),
                )
            }
            AnimatedVisibility(visible = custom) {
                SpeechFieldColumn {
                    SettingsTextField(
                        label = stringResource(R.string.speech_voice_id),
                        value = voice,
                        onChange = { change(it.trim()) },
                    )
                }
            }
            if (resolved.capabilities.supportsAccountVoices) {
                ArrowPreference(
                    title = stringResource(R.string.speech_account_voices_action),
                    summary = stringResource(R.string.speech_account_voices_summary),
                    onClick = { store.openAccountVoices() },
                )
            }
            SpeechDeliveryFields(store, resolved)
        }
        SpeechNote(voiceNoteText(settings.tts, resolved.modelId, resolved.voiceGroup))
    }
}

@Composable
private fun voiceNoteText(provider: TtsProvider, modelId: String, voiceGroup: String): String = when (provider) {
    TtsProvider.QWEN -> stringResource(
        R.string.speech_qwen_voice_note_dynamic,
        modelId.ifBlank { SpeechModelCatalog.DEFAULT_QWEN_TTS_MODEL },
    )
    TtsProvider.DOUBAO -> when (voiceGroup) {
        SpeechVoiceCatalog.GROUP_DOUBAO_V3 -> stringResource(
            R.string.speech_doubao_v3_voice_note,
            modelId.ifBlank { SpeechModelCatalog.DOUBAO_TTS_3_MODEL_ID },
        )
        SpeechVoiceCatalog.GROUP_DOUBAO_ICL -> stringResource(
            R.string.speech_doubao_icl_voice_note,
            modelId.ifBlank { SpeechModelCatalog.DOUBAO_TTS_ICL_2_RESOURCE_ID },
        )
        else -> stringResource(
            R.string.speech_doubao_voice_note_dynamic,
            modelId.ifBlank { SpeechModelCatalog.DEFAULT_DOUBAO_TTS_RESOURCE_ID },
        )
    }
    TtsProvider.GEMINI -> stringResource(R.string.speech_gemini_voice_note)
    TtsProvider.MINIMAX -> stringResource(R.string.speech_minimax_voice_note)
    TtsProvider.MIMO -> stringResource(R.string.speech_mimo_voice_note)
    TtsProvider.DEEPSEEK -> stringResource(R.string.speech_deepseek_voice_note)
    TtsProvider.OPENAI_COMPATIBLE -> stringResource(R.string.speech_openai_voice_note)
    TtsProvider.NONE -> ""
}
