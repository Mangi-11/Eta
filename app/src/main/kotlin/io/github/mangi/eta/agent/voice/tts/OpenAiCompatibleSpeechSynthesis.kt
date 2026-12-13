package io.github.mangi.eta.agent.voice.tts

import io.github.mangi.eta.R
import io.github.mangi.eta.agent.voice.audio.SpeechErrorCode
import io.github.mangi.eta.agent.voice.audio.SpeechFailure
import io.github.mangi.eta.agent.voice.audio.SpeechHttp
import io.github.mangi.eta.agent.voice.audio.SpeechSegmentAudio
import io.github.mangi.eta.agent.voice.audio.speechBaseUrl
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.data.model.OpenAiCompatibleTtsConfig
import io.github.mangi.eta.data.model.SpeechSettings
import io.github.mangi.eta.data.model.TtsProvider
import io.github.mangi.eta.data.provider.SpeechModelCatalog
import okhttp3.Request
import org.json.JSONObject

internal suspend fun synthesizeOpenAiCompatible(
    config: OpenAiCompatibleTtsConfig,
    key: String,
    text: String,
    onAudio: (ByteArray) -> Unit,
) {
    SpeechHttp.read(openAiCompatibleTtsRequest(config, key, text)) { response ->
        validateOpenAiAudioContentType(response.header("Content-Type"))
        val audio = SpeechSegmentAudio(onAudio)
        val source = response.body.source()
        val buffer = ByteArray(8192)
        while (true) {
            val read = source.read(buffer)
            if (read < 0) break
            if (read > 0) {
                audio.write(buffer.copyOf(read))
            }
        }
        audio.end(completed = true)
    }
}

internal fun validateOpenAiAudioContentType(contentType: String?) {
    val normalized = contentType?.trim().orEmpty()
    if (normalized.startsWith("application/json", ignoreCase = true) ||
        normalized.startsWith("text/", ignoreCase = true)
    ) {
        throw SpeechFailure(
            SpeechErrorCode.SERVER,
            AppStrings.get(R.string.voice_i18n_openai_tts_failed, "语音合成服务返回了错误响应，请检查模型和音色配置"),
        )
    }
}

internal fun openAiCompatibleTtsRequest(
    config: OpenAiCompatibleTtsConfig,
    key: String,
    text: String,
): Request {
    val resolved = SpeechModelCatalog.resolveTts(
        SpeechSettings(tts = TtsProvider.OPENAI_COMPATIBLE, openaiTts = config),
    )
    val body = JSONObject()
        .put("model", resolved.modelId)
        .put("input", text)
        .put("voice", config.voice.trim())
        .put("response_format", "pcm")
    if (config.speed != 1f) {
        body.put("speed", config.speed.toDouble())
    }
    if (resolved.capabilities.supportsStyle && config.instructions.isNotBlank()) {
        body.put("instructions", config.instructions.trim())
    }
    return SpeechHttp.jsonRequest(
        speechBaseUrl(config.baseUrl) + "/audio/speech",
        key,
        body,
    ).build()
}
