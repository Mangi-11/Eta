package io.github.mangi.eta.ui.screens.voice

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.github.mangi.eta.R
import io.github.mangi.eta.data.model.SpeechCredentialField
import io.github.mangi.eta.data.model.TtsProvider
import io.github.mangi.eta.data.provider.ResolvedTtsModel
import io.github.mangi.eta.ui.components.SettingsTextField
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference

@Composable
internal fun GeminiConnectionSection(store: SpeechSettingsStore) {
    val config = store.settings.geminiTts
    SpeechApiKeyConnectionSection(
        baseUrl = config.baseUrl,
        apiKey = store.credentials.geminiTts,
        onBaseUrl = { store.edit(store.settings.copy(geminiTts = config.copy(baseUrl = it))) },
        onApiKey = { store.credential(SpeechCredentialField.GEMINI_TTS, it) },
        note = stringResource(R.string.speech_gemini_connection_note),
    )
}

@Composable
internal fun MiniMaxConnectionSection(store: SpeechSettingsStore) {
    val config = store.settings.minimaxTts
    SpeechApiKeyConnectionSection(
        baseUrl = config.baseUrl,
        apiKey = store.credentials.minimaxTts,
        onBaseUrl = { store.edit(store.settings.copy(minimaxTts = config.copy(baseUrl = it))) },
        onApiKey = { store.credential(SpeechCredentialField.MINIMAX_TTS, it) },
        note = stringResource(R.string.speech_minimax_connection_note),
    )
}

@Composable
internal fun MimoTtsConnectionSection(store: SpeechSettingsStore) {
    val config = store.settings.mimoTts
    SpeechApiKeyConnectionSection(
        baseUrl = config.baseUrl,
        apiKey = store.credentials.mimoTts,
        onBaseUrl = { store.edit(store.settings.copy(mimoTts = config.copy(baseUrl = it))) },
        onApiKey = { store.credential(SpeechCredentialField.MIMO_TTS, it) },
        note = stringResource(R.string.speech_mimo_tts_connection_note),
    )
}

@Composable
internal fun DeepSeekTtsConnectionSection(store: SpeechSettingsStore) {
    val config = store.settings.deepseekTts
    SpeechApiKeyConnectionSection(
        baseUrl = config.baseUrl,
        apiKey = store.credentials.deepseekTts,
        onBaseUrl = { store.edit(store.settings.copy(deepseekTts = config.copy(baseUrl = it))) },
        onApiKey = { store.credential(SpeechCredentialField.DEEPSEEK_TTS, it) },
        note = stringResource(
            if (store.hasProviderDeepSeekKey) {
                R.string.speech_deepseek_tts_connection_note_with_provider
            } else {
                R.string.speech_deepseek_tts_connection_note
            },
        ),
    )
}

@Composable
internal fun OpenAiTtsConnectionSection(store: SpeechSettingsStore) {
    val config = store.settings.openaiTts
    SpeechApiKeyConnectionSection(
        baseUrl = config.baseUrl,
        apiKey = store.credentials.openaiTts,
        onBaseUrl = { store.edit(store.settings.copy(openaiTts = config.copy(baseUrl = it))) },
        onApiKey = { store.credential(SpeechCredentialField.OPENAI_TTS, it) },
        note = stringResource(R.string.speech_openai_tts_connection_note),
    )
}

@Composable
internal fun SpeechDeliveryFields(store: SpeechSettingsStore, resolved: ResolvedTtsModel) {
    val settings = store.settings
    val capabilities = resolved.capabilities
    if (capabilities.supportsSpeed) {
        val currentSpeed = when (settings.tts) {
            TtsProvider.MINIMAX -> settings.minimaxTts.speed
            TtsProvider.OPENAI_COMPATIBLE -> settings.openaiTts.speed
            else -> 1f
        }
        val speeds = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)
            .plus(currentSpeed).distinct().sorted()
        val items = speeds.map { "$it×" }
        GlassDropdownPreference(
            title = stringResource(R.string.speech_speed),
            items = items,
            selectedIndex = speeds.indexOf(currentSpeed),
            backdrop = currentGlassOverlayBackdrop(),
            onSelectedIndexChange = { index ->
                speeds.getOrNull(index)?.let { speed ->
                    when (settings.tts) {
                        TtsProvider.MINIMAX ->
                            store.edit(settings.copy(minimaxTts = settings.minimaxTts.copy(speed = speed)))
                        TtsProvider.OPENAI_COMPATIBLE ->
                            store.edit(settings.copy(openaiTts = settings.openaiTts.copy(speed = speed)))
                        else -> Unit
                    }
                }
            },
        )
    }
    if (capabilities.supportsStyle) {
        val styleValue = when (settings.tts) {
            TtsProvider.GEMINI -> settings.geminiTts.style
            TtsProvider.MIMO -> settings.mimoTts.style
            TtsProvider.OPENAI_COMPATIBLE -> settings.openaiTts.instructions
            else -> ""
        }
        SpeechFieldColumn {
            SettingsTextField(
                label = stringResource(R.string.speech_style),
                value = styleValue,
                singleLine = false,
                onChange = { value ->
                    when (settings.tts) {
                        TtsProvider.GEMINI ->
                            store.edit(settings.copy(geminiTts = settings.geminiTts.copy(style = value)))
                        TtsProvider.MIMO ->
                            store.edit(settings.copy(mimoTts = settings.mimoTts.copy(style = value)))
                        TtsProvider.OPENAI_COMPATIBLE ->
                            store.edit(settings.copy(openaiTts = settings.openaiTts.copy(instructions = value)))
                        else -> Unit
                    }
                },
            )
        }
    }
    if (capabilities.supportsFilterMarkdown && settings.tts == TtsProvider.DEEPSEEK) {
        val config = settings.deepseekTts
        val onToggle: (Boolean) -> Unit = { checked ->
            store.edit(settings.copy(deepseekTts = config.copy(filterMarkdown = checked)))
        }
        SwitchPreference(
            title = stringResource(R.string.speech_filter_markdown),
            checked = config.filterMarkdown,
            onCheckedChange = onToggle,
        )
    }
}
