package io.github.mangi.eta.ui.screens.voice

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.voice.asr.SpeechInputController
import io.github.mangi.eta.agent.voice.audio.SpeechFailure
import io.github.mangi.eta.agent.voice.audio.speechFailure
import io.github.mangi.eta.agent.voice.tts.SpeechPlaybackController
import io.github.mangi.eta.agent.voice.tts.fetchAccountVoices
import io.github.mangi.eta.data.model.SpeechCredentialField
import io.github.mangi.eta.data.model.SpeechCredentials
import io.github.mangi.eta.data.model.SpeechSettings
import io.github.mangi.eta.data.model.TtsProvider
import io.github.mangi.eta.data.provider.AccountVoice
import io.github.mangi.eta.data.provider.SpeechModelCatalog
import io.github.mangi.eta.data.repository.SpeechCredentialsUnavailable
import io.github.mangi.eta.data.repository.SpeechSettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 单个子页面的语音配置草稿：进入页面时加载，编辑只改内存，点击保存先执行页面自己的
 * 校验再整体落盘。跨页面不共享草稿，未保存的修改离开页面即丢弃。
 */
internal class SpeechSettingsStore(
    private val context: Context,
    private val scope: CoroutineScope,
) {
    var settings by mutableStateOf(SpeechSettings())
        private set
    var credentials by mutableStateOf(SpeechCredentials())
        private set
    var loaded by mutableStateOf(false)
        private set
    var hasProviderDeepSeekKey by mutableStateOf(false)
        private set
    var saving by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var messageIsError by mutableStateOf(false)
        private set

    var showAccountVoiceSheet by mutableStateOf(false)
        private set
    var accountVoices by mutableStateOf<List<AccountVoice>>(emptyList())
        private set
    var accountVoicesLoading by mutableStateOf(false)
        private set
    var accountVoicesError by mutableStateOf<String?>(null)
        private set
    var accountVoicePickCount by mutableIntStateOf(0)
        private set

    private var accountVoicesJob: Job? = null
    private var accountVoicesGeneration = 0L
    private var accountVoicesProvider: TtsProvider? = null

    val recognition = SpeechInputController(context, scope, onResult = {
        message = context.getString(R.string.speech_test_result, it)
        messageIsError = false
    })
    val playback = SpeechPlaybackController(context, scope)

    init {
        scope.launch {
            try {
                settings = SpeechSettingsRepository.settings()
                hasProviderDeepSeekKey = SpeechSettingsRepository.deepSeekProviderCredentials() != null
                try {
                    credentials = SpeechSettingsRepository.credentials(context)
                } catch (_: SpeechCredentialsUnavailable) {
                    message = context.getString(R.string.speech_credentials_lost)
                    messageIsError = true
                }
                loaded = true
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                message = context.getString(R.string.speech_load_failed)
                messageIsError = true
            }
        }
    }

    fun edit(value: SpeechSettings) {
        val providerChanged = value.tts != settings.tts
        val connectionChanged = value.minimaxTts.baseUrl != settings.minimaxTts.baseUrl ||
            value.geminiTts.baseUrl != settings.geminiTts.baseUrl
        stop()
        if (providerChanged || connectionChanged) {
            clearAccountVoices()
        }
        settings = value
        message = null
    }

    fun credential(field: SpeechCredentialField, value: String) {
        stop()
        if (field == SpeechCredentialField.MINIMAX_TTS || field == SpeechCredentialField.GEMINI_TTS) {
            clearAccountVoices()
        }
        credentials = credentials.withValue(field, value)
        message = null
    }

    fun openAccountVoices() {
        showAccountVoiceSheet = true
        if (accountVoicesProvider == settings.tts && accountVoices.isNotEmpty() && accountVoicesError == null) {
            return
        }
        refreshAccountVoices()
    }

    fun refreshAccountVoices() {
        accountVoicesJob?.cancel()
        val generation = ++accountVoicesGeneration
        val snapshotSettings = settings
        val snapshotCredentials = credentials
        accountVoicesLoading = true
        accountVoicesError = null
        accountVoicesJob = scope.launch {
            try {
                val voices = fetchAccountVoices(snapshotSettings, snapshotCredentials)
                if (generation != accountVoicesGeneration) return@launch
                accountVoices = voices
                accountVoicesProvider = snapshotSettings.tts
                accountVoicesError = null
            } catch (error: Exception) {
                if (error is CancellationException && error !is kotlinx.coroutines.TimeoutCancellationException) {
                    throw error
                }
                if (generation != accountVoicesGeneration) return@launch
                accountVoicesError = error.speechFailure().userMessage
            } finally {
                if (generation == accountVoicesGeneration) {
                    accountVoicesLoading = false
                }
            }
        }
    }

    fun dismissAccountVoices() {
        accountVoicesJob?.cancel()
        accountVoicesJob = null
        accountVoicesGeneration++
        accountVoicesLoading = false
        showAccountVoiceSheet = false
    }

    fun selectAccountVoice(voiceId: String) {
        edit(SpeechModelCatalog.withVoice(settings, settings.tts, voiceId.trim()))
        accountVoicePickCount++
        dismissAccountVoices()
    }

    private fun clearAccountVoices() {
        accountVoicesJob?.cancel()
        accountVoicesJob = null
        accountVoicesGeneration++
        accountVoices = emptyList()
        accountVoicesProvider = null
        accountVoicesLoading = false
        accountVoicesError = null
    }

    fun stop() {
        recognition.cancel()
        playback.stop()
        accountVoicesJob?.cancel()
        accountVoicesJob = null
        accountVoicesLoading = false
    }

    /** [validate] 由页面按自己的方向提供（识别 / 播报 / 不校验），校验失败即中断保存。 */
    fun save(validate: () -> Unit) {
        if (!loaded || saving) return
        val config = settings
        val secrets = credentials
        stop()
        try {
            validate()
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            val reason = (error as? SpeechFailure)?.userMessage
                ?: context.getString(R.string.speech_save_retry)
            message = context.getString(R.string.speech_save_failed, reason)
            messageIsError = true
            return
        }
        saving = true
        scope.launch {
            try {
                SpeechSettingsRepository.saveCredentials(context, secrets)
                SpeechSettingsRepository.save(config)
                message = context.getString(
                    if (settings === config && credentials === secrets) {
                        R.string.speech_saved
                    } else {
                        R.string.speech_saved_with_pending
                    },
                )
                messageIsError = false
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                val reason = (error as? SpeechFailure)?.userMessage
                    ?: context.getString(R.string.speech_save_retry)
                message = context.getString(R.string.speech_save_failed, reason)
                messageIsError = true
            } finally {
                saving = false
            }
        }
    }
}
