package io.github.mangi.eta.agent.voice.tts

import io.github.mangi.eta.R
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.data.model.SpeechCredentials
import io.github.mangi.eta.data.model.SpeechSettings
import io.github.mangi.eta.data.model.TtsProvider
import io.github.mangi.eta.data.provider.SpeechModelCatalog
import java.util.Base64
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import io.github.mangi.eta.agent.voice.audio.SpeechErrorCode
import io.github.mangi.eta.agent.voice.audio.SpeechFailure
import io.github.mangi.eta.agent.voice.audio.SpeechHttp
import io.github.mangi.eta.agent.voice.audio.SpeechSegmentAudio
import io.github.mangi.eta.agent.voice.audio.SpeechSseDecoder
import io.github.mangi.eta.agent.voice.audio.doubaoHeaders
import io.github.mangi.eta.agent.voice.audio.speechBaseUrl

internal suspend fun synthesizeSpeech(settings: SpeechSettings, credentials: SpeechCredentials,
    text: String, onAudio: (ByteArray) -> Unit) = withTimeout(90_000) {
    when (settings.tts) {
        TtsProvider.GEMINI -> return@withTimeout synthesizeGemini(settings.geminiTts, credentials.geminiTts, text, onAudio)
        TtsProvider.MINIMAX -> return@withTimeout synthesizeMiniMax(settings.minimaxTts, credentials.minimaxTts, text, onAudio)
        TtsProvider.MIMO -> return@withTimeout synthesizeMimo(settings.mimoTts, credentials.mimoTts, text, onAudio)
        TtsProvider.DEEPSEEK -> return@withTimeout synthesizeDeepSeek(settings.deepseekTts, credentials.deepseekTts, text, onAudio)
        TtsProvider.OPENAI_COMPATIBLE ->
            return@withTimeout synthesizeOpenAiCompatible(settings.openaiTts, credentials.openaiTts, text, onAudio)
        TtsProvider.NONE -> throw SpeechFailure(
            SpeechErrorCode.CONFIGURATION,
            AppStrings.get(R.string.voice_i18n_tts_provider_not_selected, "请先选择语音播报服务"),
        )
        TtsProvider.QWEN, TtsProvider.DOUBAO -> Unit
    }
    val qwen = settings.tts == TtsProvider.QWEN
    if (!qwen) {
        val resolved = SpeechModelCatalog.resolveTts(settings.copy(tts = TtsProvider.DOUBAO))
        if (SpeechModelCatalog.isDoubaoTtsV3(resolved.modelId)) {
            return@withTimeout synthesizeDoubaoV3(settings, credentials, text, onAudio)
        }
    }
    val request = if (qwen) {
        qwenTtsHttpRequest(settings, credentials.qwenTts, text)
    } else {
        doubaoTtsHttpRequest(settings, credentials.doubaoTts, text)
    }
    SpeechHttp.read(request, onErrorResponse = if (qwen) null else ::parseDoubaoV2HttpError) { response ->
        val decoder = SpeechAudioStreamDecoder(qwen, onAudio)
        val source = response.body.source()
        while (!source.exhausted() && !decoder.finished) {
            val line = try { source.readUtf8LineStrict(SpeechHttp.MAX_JSON_BYTES) } catch (error: java.io.EOFException) {
                if (source.buffer.size > SpeechHttp.MAX_JSON_BYTES) {
                    throw SpeechFailure(
                        SpeechErrorCode.PROTOCOL,
                        AppStrings.get(R.string.voice_i18n_audio_chunk_too_large, "语音音频块过大"),
                    )
                }
                source.readUtf8()
            }
            decoder.line(line)
        }
        decoder.end()
    }
}

internal fun qwenTtsHttpRequest(settings: SpeechSettings, key: String, text: String): Request {
    val resolved = SpeechModelCatalog.resolveTts(settings.copy(tts = TtsProvider.QWEN))
    return SpeechHttp.jsonRequest(
        speechBaseUrl(settings.qwenTts.endpoint()) + "/api/v1/services/aigc/multimodal-generation/generation",
        key,
        JSONObject()
            .put("model", resolved.modelId)
            .put(
                "input",
                JSONObject()
                    .put("text", text)
                    .put("voice", settings.qwenVoice.trim())
                    .put("language_type", "Auto"),
            ),
    ).header("X-DashScope-SSE", "enable").build()
}

internal fun doubaoTtsHttpRequest(settings: SpeechSettings, key: String, text: String): Request {
    val resolved = SpeechModelCatalog.resolveTts(settings.copy(tts = TtsProvider.DOUBAO))
    if (SpeechModelCatalog.isDoubaoTtsV3(resolved.modelId)) {
        return doubaoV3HttpRequest(settings, key, text)
    }
    val reqParams = JSONObject()
        .put("text", text)
        .put("speaker", settings.doubaoVoice.trim())
        .put("audio_params", JSONObject().put("format", "pcm").put("sample_rate", 24000))
    resolved.subModelId?.let { reqParams.put("model", it) }
    return Request.Builder()
        .url(speechBaseUrl(settings.doubaoTts.resolvedTtsBaseUrl(isV3 = false)) + "/api/v3/tts/unidirectional")
        .doubaoHeaders(settings.doubaoTts, key, resolved.modelId)
        .post(
            JSONObject()
                .put("req_params", reqParams)
                .toString()
                .toRequestBody("application/json; charset=utf-8".toMediaType()),
        )
        .build()
}

/** SSE 事件边界与 HTTP chunk 边界无关；豆包则每行一个 JSON 对象。 */
internal class SpeechAudioStreamDecoder(private val qwen: Boolean, onAudio: (ByteArray) -> Unit) {
    private val sse = SpeechSseDecoder { _, value -> payload(value) }
    private val audio = SpeechSegmentAudio(onAudio)
    var finished = false
        private set

    fun line(line: String) {
        if (finished) return
        if (!qwen) {
            if (line.isNotBlank()) payload(line)
        } else {
            sse.line(line)
        }
    }

    private fun payload(value: String) {
        val message = JSONObject(value)
        val encoded: String
        if (qwen) {
            if (message.optString("code").isNotBlank() || message.optInt("status_code", 200) != 200) {
                throw SpeechFailure(
                    SpeechErrorCode.SERVER,
                    AppStrings.get(R.string.voice_i18n_qwen_tts_failed, "千问语音合成失败，请检查配置"),
                )
            }
            val output = message.getJSONObject("output")
            encoded = output.optJSONObject("audio")?.optString("data").orEmpty()
            finished = output.optString("finish_reason") == "stop"
        } else {
            when (val code = message.getInt("code")) {
                0 -> Unit
                20000000 -> finished = true
                else -> throw doubaoV2CodeFailure(code)
            }
            encoded = message.optString("data")
        }
        if (encoded.isNotEmpty()) {
            audio.write(Base64.getDecoder().decode(encoded))
        }
    }

    fun end() {
        if (qwen && !finished) sse.end()
        audio.end(finished)
    }
}
