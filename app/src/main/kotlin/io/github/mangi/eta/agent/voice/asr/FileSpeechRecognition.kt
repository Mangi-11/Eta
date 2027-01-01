package io.github.mangi.eta.agent.voice.asr

import android.content.Context
import io.github.mangi.eta.R
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.data.model.AsrProvider
import io.github.mangi.eta.data.model.SpeechCredentials
import io.github.mangi.eta.data.model.SpeechSettings
import io.github.mangi.eta.data.provider.SpeechModelCatalog
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import io.github.mangi.eta.agent.voice.audio.SpeechErrorCode
import io.github.mangi.eta.agent.voice.audio.SpeechFailure
import io.github.mangi.eta.agent.voice.audio.SpeechHttp
import io.github.mangi.eta.agent.voice.audio.isLocalOrPrivateSpeechHost
import io.github.mangi.eta.agent.voice.audio.speechBaseUrl

internal suspend fun recognizeSpeechFile(
    context: Context,
    settings: SpeechSettings,
    credentials: SpeechCredentials,
    wav: ByteArray,
    onProgress: (String) -> Unit,
): String = withContext(Dispatchers.IO) {
    withTimeout(300_000) {
        when (settings.asr) {
            AsrProvider.MIMO -> {
                onProgress(AppStrings.get(R.string.voice_i18n_progress_recognizing, "正在识别"))
                recognizeMimoSpeech(settings.mimoAsr, credentials.mimoAsr, wav)
            }
            AsrProvider.DEEPSEEK -> {
                onProgress(AppStrings.get(R.string.voice_i18n_progress_recognizing, "正在识别"))
                recognizeDeepSeekSpeech(settings.deepseekAsr, credentials.deepseekAsr, wav)
            }
            AsrProvider.OPENAI_COMPATIBLE -> {
                onProgress(AppStrings.get(R.string.voice_i18n_progress_recognizing, "正在识别"))
                recognizeOpenAiCompatibleSpeech(settings.openaiAsr, credentials.openaiAsr, wav)
            }
            AsrProvider.QWEN_FLASH -> {
                onProgress(AppStrings.get(R.string.voice_i18n_progress_recognizing, "正在识别"))
                recognizeQwenShortAudio(settings, credentials, wav)
            }
            AsrProvider.QWEN_FILE -> recognizeQwenFile(context, settings, credentials, wav, onProgress)
            AsrProvider.QWEN_REALTIME, AsrProvider.DOUBAO ->
                throw SpeechFailure(
                    SpeechErrorCode.CONFIGURATION,
                    AppStrings.get(R.string.voice_i18n_asr_requires_streaming, "当前语音服务需要流式识别"),
                )
        }
    }
}

internal fun qwenShortAudioRequest(
    settings: SpeechSettings,
    key: String,
    wav: ByteArray,
): Request {
    val base = speechBaseUrl(settings.qwenAsr.endpoint())
    val resolved = SpeechModelCatalog.resolveAsr(settings.copy(asr = AsrProvider.QWEN_FLASH))
    val options = JSONObject().put("enable_itn", true)
    settings.language.takeIf(String::isNotBlank)?.let { options.put("language", it) }
    val audio = JSONObject().put("type", "input_audio").put("input_audio", JSONObject()
        .put("data", "data:audio/wav;base64," + Base64.getEncoder().encodeToString(wav)))
    val body = JSONObject().put("model", resolved.modelId).put("stream", false)
        .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", JSONArray().put(audio))))
        .put("asr_options", options)
    return SpeechHttp.jsonRequest(
        "$base/compatible-mode/v1/chat/completions", key, body,
    ).build()
}

private suspend fun recognizeQwenShortAudio(
    settings: SpeechSettings,
    credentials: SpeechCredentials,
    wav: ByteArray,
): String {
    val response = SpeechHttp.json(qwenShortAudioRequest(settings, credentials.qwenAsr, wav))
    return response.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content").trim()
}

internal fun qwenFileSubmitRequest(
    settings: SpeechSettings,
    key: String,
    audioUrl: String,
): Request {
    val base = speechBaseUrl(settings.qwenAsr.endpoint())
    val resolved = SpeechModelCatalog.resolveAsr(settings.copy(asr = AsrProvider.QWEN_FILE))
    val parameters = JSONObject().put("channel_id", JSONArray().put(0)).put("enable_itn", true)
    settings.language.takeIf(String::isNotBlank)?.let { parameters.put("language", it) }
    val body = JSONObject().put("model", resolved.modelId)
        .put("input", JSONObject().put("file_url", audioUrl)).put("parameters", parameters)
    return SpeechHttp.jsonRequest(
        "$base/api/v1/services/audio/asr/transcription", key, body,
    ).header("X-DashScope-Async", "enable").build()
}

private suspend fun recognizeQwenFile(
    context: Context,
    settings: SpeechSettings,
    credentials: SpeechCredentials,
    wav: ByteArray,
    onProgress: (String) -> Unit,
): String {
    val base = speechBaseUrl(settings.qwenAsr.endpoint())
    onProgress(AppStrings.get(R.string.voice_i18n_progress_uploading_audio, "正在上传录音"))
    return SpeechOssUpload(context).withAudio(settings.oss, credentials, wav) { audioUrl ->
        val submitted = SpeechHttp.json(qwenFileSubmitRequest(settings, credentials.qwenAsr, audioUrl))
        val task = submitted.getJSONObject("output").getString("task_id")
        if (!Regex("[A-Za-z0-9_-]+").matches(task)) {
            throw SpeechFailure(
                SpeechErrorCode.PROTOCOL,
                AppStrings.get(R.string.voice_i18n_file_transcription_invalid_task_id, "文件转写任务编号无效"),
            )
        }
        onProgress(
            AppStrings.get(
                R.string.voice_i18n_progress_waiting_file_transcription,
                "正在等待文件转写，可随时取消",
            ),
        )
        awaitQwenFileTranscript(base, credentials.qwenAsr, task)
    }
}

private suspend fun awaitQwenFileTranscript(base: String, key: String, task: String): String {
    while (true) {
        delay(1500)
        val result = SpeechHttp.json(Request.Builder().url("$base/api/v1/tasks/$task")
            .header("Authorization", "Bearer ${key.trim()}").build()).getJSONObject("output")
        when (result.getString("task_status")) {
            "PENDING", "RUNNING" -> Unit
            "SUCCEEDED" -> {
                val url = qwenFileTranscriptionUrl(
                    rawUrl = result.getJSONObject("result").getString("transcription_url"),
                    baseUrl = base,
                )
                // 下载签名结果链接时不附带百炼认证，避免凭据随跨域请求外传。
                val transcription = SpeechHttp.json(Request.Builder().url(url).build())
                return fileTranscript(transcription)
            }
            "FAILED", "CANCELED", "UNKNOWN" ->
                throw SpeechFailure(
                    SpeechErrorCode.SERVER,
                    AppStrings.get(R.string.voice_i18n_qwen_file_transcription_failed, "千问文件转写失败，请检查服务权限"),
                )
            else -> throw SpeechFailure(
                SpeechErrorCode.PROTOCOL,
                AppStrings.get(R.string.voice_i18n_file_transcription_unknown_status, "文件转写返回未知任务状态"),
            )
        }
    }
}

internal fun qwenFileTranscriptionUrl(rawUrl: String, baseUrl: String): HttpUrl {
    val parsed = rawUrl.trim().toHttpUrlOrNull()
        ?: throw SpeechFailure(
            SpeechErrorCode.PROTOCOL,
            AppStrings.get(R.string.voice_i18n_service_unreadable_data, "语音服务返回了无法处理的数据"),
        )
    if (parsed.isHttps) return parsed
    val baseHost = baseUrl.trim().toHttpUrlOrNull()?.host
    if (baseHost != null && isLocalOrPrivateSpeechHost(baseHost) && isLocalOrPrivateSpeechHost(parsed.host)) {
        return parsed
    }
    return parsed.newBuilder().scheme("https").build()
}

internal fun fileTranscript(result: JSONObject): String {
    val transcripts = result.getJSONArray("transcripts")
    return (0 until transcripts.length()).map { transcripts.getJSONObject(it).getString("text") }.joinToString("\n").trim()
}
