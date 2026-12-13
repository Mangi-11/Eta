package io.github.mangi.eta.agent.voice.tts

import io.github.mangi.eta.agent.voice.audio.SpeechErrorCode
import io.github.mangi.eta.agent.voice.audio.SpeechFailure
import io.github.mangi.eta.data.model.DoubaoSpeechConfig
import io.github.mangi.eta.data.model.MimoTtsConfig
import io.github.mangi.eta.data.model.OpenAiCompatibleTtsConfig
import io.github.mangi.eta.data.model.QwenSpeechConfig
import io.github.mangi.eta.data.model.SpeechSettings
import io.github.mangi.eta.data.model.TtsProvider
import okhttp3.Request
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class OpenAiCompatibleSpeechSynthesisTest {
    @Test fun openAiRequestSendsPcmFormatAndConditionalSpeedAndInstructions() {
        val request = openAiCompatibleTtsRequest(
            OpenAiCompatibleTtsConfig(
                baseUrl = "https://gateway.example.invalid/proxy/v1/",
                model = " gpt-4o-mini-tts ",
                voice = " coral ",
                speed = 1.25f,
                instructions = " 语气温和、吐字清晰 ",
            ),
            " test-key ",
            "你好，Eta。",
        )
        assertEquals("https://gateway.example.invalid/proxy/v1/audio/speech", request.url.toString())
        assertEquals("Bearer test-key", request.header("Authorization"))
        val body = body(request)
        assertEquals("gpt-4o-mini-tts", body.getString("model"))
        assertEquals("你好，Eta。", body.getString("input"))
        assertEquals("coral", body.getString("voice"))
        assertEquals("pcm", body.getString("response_format"))
        assertEquals(1.25, body.getDouble("speed"), 0.0)
        assertEquals("语气温和、吐字清晰", body.getString("instructions"))

        val classic = body(
            openAiCompatibleTtsRequest(
                OpenAiCompatibleTtsConfig(
                    model = "tts-1",
                    voice = "alloy",
                    speed = 1f,
                    instructions = "不应发送",
                ),
                "test-key",
                "正文",
            ),
        )
        assertEquals("tts-1", classic.getString("model"))
        assertFalse(classic.has("speed"))
        assertFalse(classic.has("instructions"))
    }

    @Test fun doubaoRequestsUseSelectedResourceIdAndOptionalSubModel() {
        val v3Settings = SpeechSettings(
            tts = TtsProvider.DOUBAO,
            doubaoTts = DoubaoSpeechConfig(
                resourceId = "seed-tts-3.0",
                model = "seed-tts-3.0-expressive",
            ),
            doubaoVoice = "multi_female_vv_v3_uranus_bigtts",
        )
        val http = doubaoTtsHttpRequest(v3Settings, " key-3 ", "测试豆包 3.0")
        assertEquals("seed-tts-3.0", http.header("X-Api-Resource-Id"))
        assertEquals("key-3", http.header("X-Api-Key"))
        val httpParams = body(http).getJSONObject("req_params")
        assertEquals("multi_female_vv_v3_uranus_bigtts", httpParams.getString("speaker"))
        assertEquals("seed-tts-3.0-expressive", httpParams.getString("model"))

        val ws = doubaoTtsStreamRequest(v3Settings, " key-3 ")
        assertEquals("seed-tts-3.0", ws.header("X-Api-Resource-Id"))
        val wsParams = doubaoTtsStreamParams(v3Settings, "流式正文")
        assertEquals("seed-tts-3.0-expressive", wsParams.getString("model"))
        assertEquals("流式正文", wsParams.getString("text"))

        val v2Plain = SpeechSettings(tts = TtsProvider.DOUBAO)
        assertEquals("seed-tts-2.0", doubaoTtsHttpRequest(v2Plain, "key-2", "正文").header("X-Api-Resource-Id"))
        assertFalse(body(doubaoTtsHttpRequest(v2Plain, "key-2", "正文")).getJSONObject("req_params").has("model"))
    }

    @Test fun qwenAndMimoTtsRespectConfiguredCustomModels() {
        val qwenSettings = SpeechSettings(
            tts = TtsProvider.QWEN,
            qwenTts = QwenSpeechConfig(model = "qwen4-tts-flash", streamModel = "qwen4-tts-flash-realtime"),
            qwenVoice = "Cherry",
        )
        val qwenHttp = qwenTtsHttpRequest(qwenSettings, "qwen-key", "你好")
        assertEquals("qwen4-tts-flash", body(qwenHttp).getString("model"))
        val qwenWs = qwenTtsStreamRequest(qwenSettings, "qwen-key")
        assertEquals("qwen4-tts-flash-realtime", qwenWs.url.queryParameter("model"))

        val mimoRequest = mimoTtsRequest(MimoTtsConfig(model = "mimo-v3-tts"), "mimo-key", "你好")
        assertEquals("mimo-v3-tts", body(mimoRequest).getString("model"))
    }

    @Test fun rejectsJsonOrTextAudioContentTypesToAvoidPlayingErrorPayloadAsNoise() {
        for (bad in listOf("application/json", "application/json; charset=utf-8", "text/plain", "text/html")) {
            val error = assertThrows(SpeechFailure::class.java) {
                validateOpenAiAudioContentType(bad)
            }
            assertEquals(SpeechErrorCode.SERVER, error.code)
        }
        for (good in listOf(null, "", "audio/pcm", "audio/wav", "application/octet-stream")) {
            validateOpenAiAudioContentType(good)
        }
    }

    private fun body(request: Request): JSONObject = JSONObject(
        Buffer().also { request.body!!.writeTo(it) }.readUtf8(),
    )
}
