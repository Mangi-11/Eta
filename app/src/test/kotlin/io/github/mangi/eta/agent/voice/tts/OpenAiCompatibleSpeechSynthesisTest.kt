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

    @Test fun doubaoRequestsRouteV2AndV3ToDistinctProtocols() {
        val v2Custom = SpeechSettings(
            tts = TtsProvider.DOUBAO,
            doubaoTts = DoubaoSpeechConfig(
                resourceId = "seed-tts-2.0",
                model = "seed-tts-2.0-expressive",
            ),
            doubaoVoice = "zh_female_vv_uranus_bigtts",
        )
        val httpV2 = doubaoTtsHttpRequest(v2Custom, " key-2 ", "测试豆包 2.0")
        assertEquals("https://openspeech.bytedance.com/api/v3/tts/unidirectional", httpV2.url.toString())
        assertEquals("seed-tts-2.0", httpV2.header("X-Api-Resource-Id"))
        assertEquals("key-2", httpV2.header("X-Api-Key"))
        val httpParams = body(httpV2).getJSONObject("req_params")
        assertEquals("zh_female_vv_uranus_bigtts", httpParams.getString("speaker"))
        assertEquals("seed-tts-2.0-expressive", httpParams.getString("model"))

        val wsV2 = doubaoTtsStreamRequest(v2Custom, " key-2 ")
        assertEquals("https://openspeech.bytedance.com/api/v3/tts/bidirection", wsV2.url.toString())
        assertEquals("seed-tts-2.0", wsV2.header("X-Api-Resource-Id"))
        val wsParams = doubaoTtsStreamParams(v2Custom, "流式正文")
        assertEquals("seed-tts-2.0-expressive", wsParams.getString("model"))
        assertEquals("流式正文", wsParams.getString("text"))

        val v2Plain = SpeechSettings(tts = TtsProvider.DOUBAO)
        assertEquals("seed-tts-2.0", doubaoTtsHttpRequest(v2Plain, "key-2", "正文").header("X-Api-Resource-Id"))
        assertFalse(body(doubaoTtsHttpRequest(v2Plain, "key-2", "正文")).getJSONObject("req_params").has("model"))

        val v3Settings = SpeechSettings(
            tts = TtsProvider.DOUBAO,
            doubaoTts = DoubaoSpeechConfig(
                resourceId = "seed-tts-3.0",
                legacyAuth = true,
                appId = "ignored-app-id",
            ),
            doubaoVoice = "multi_female_tuanzi_v3_uranus_bigtts",
        )
        val httpV3 = doubaoTtsHttpRequest(v3Settings, " key-3 ", "测试豆包 3.0")
        assertEquals(
            "https://voice.cn-beijing.volces.com/api/v3/text-to-speech/multi_female_tuanzi_v3_uranus_bigtts/streaming",
            httpV3.url.toString(),
        )
        assertEquals("key-3", httpV3.header("X-Api-Key"))
        assertNull(httpV3.header("X-Api-Resource-Id"))
        assertNull(httpV3.header("X-Api-App-Key"))
        assertNull(httpV3.header("X-Api-Access-Key"))
        val v3Body = body(httpV3)
        assertEquals("测试豆包 3.0", v3Body.getString("text"))
        assertEquals("doubao-seed-tts-3.0", v3Body.getString("model_id"))
        assertFalse(v3Body.has("language_code"))
        assertFalse(v3Body.getBoolean("enable_subtitle"))
        val outputFormat = v3Body.getJSONObject("output_format")
        assertEquals("pcm", outputFormat.getString("format"))
        assertEquals(24000, outputFormat.getInt("sample_rate"))
        assertFalse(outputFormat.has("bit_rate"))

        val wsV3 = doubaoTtsStreamRequest(v3Settings, " key-3 ")
        assertEquals(
            "https://voice.cn-beijing.volces.com/api/v3/text-to-speech/multi_female_tuanzi_v3_uranus_bigtts/streaming-input",
            wsV3.url.toString(),
        )
        assertEquals("key-3", wsV3.header("X-Api-Key"))
        assertNull(wsV3.header("X-Api-Resource-Id"))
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

    @Test fun localAndLanHttpUrlsWorkForOpenAiTtsAndStreamingWebSockets() {
        val localOpenAi = openAiCompatibleTtsRequest(
            OpenAiCompatibleTtsConfig(baseUrl = "http://127.0.0.1:3425/v1/"),
            "local-key",
            "你好",
        )
        assertEquals("http://127.0.0.1:3425/v1/audio/speech", localOpenAi.url.toString())

        val ipv6Loopback = openAiCompatibleTtsRequest(
            OpenAiCompatibleTtsConfig(baseUrl = "http://[::1]:3425/v1"),
            "local-key",
            "你好",
        )
        assertEquals("http://[::1]:3425/v1/audio/speech", ipv6Loopback.url.toString())

        val qwenSettings = SpeechSettings(
            tts = TtsProvider.QWEN,
            qwenTts = QwenSpeechConfig(baseUrl = "http://localhost:8080/"),
            qwenVoice = "Cherry",
        )
        val qwenWs = qwenTtsStreamRequest(qwenSettings, "qwen-key")
        assertEquals("http", qwenWs.url.scheme)
        assertEquals("localhost", qwenWs.url.host)
        assertEquals(8080, qwenWs.url.port)
        assertEquals("/api-ws/v1/realtime", qwenWs.url.encodedPath)

        val doubaoV2Settings = SpeechSettings(
            tts = TtsProvider.DOUBAO,
            doubaoTts = DoubaoSpeechConfig(
                baseUrl = "http://192.168.1.20:8080/gw/",
                resourceId = "seed-tts-2.0",
            ),
            doubaoVoice = "zh_female_vv_uranus_bigtts",
        )
        val wsV2 = doubaoTtsStreamRequest(doubaoV2Settings, "key-2")
        assertEquals("http://192.168.1.20:8080/gw/api/v3/tts/bidirection", wsV2.url.toString())

        val doubaoV3Settings = SpeechSettings(
            tts = TtsProvider.DOUBAO,
            doubaoTts = DoubaoSpeechConfig(
                baseUrl = "http://[fd00::1]:8080/",
                resourceId = "seed-tts-3.0",
            ),
            doubaoVoice = "multi_female_tuanzi_v3_uranus_bigtts",
        )
        val wsV3 = doubaoTtsStreamRequest(doubaoV3Settings, "key-3")
        assertEquals(
            "http://[fd00::1]:8080/api/v3/text-to-speech/multi_female_tuanzi_v3_uranus_bigtts/streaming-input",
            wsV3.url.toString(),
        )
    }

    private fun body(request: Request): JSONObject = JSONObject(
        Buffer().also { request.body!!.writeTo(it) }.readUtf8(),
    )
}
