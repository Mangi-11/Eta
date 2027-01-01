package io.github.mangi.eta.agent.voice.asr

import io.github.mangi.eta.agent.voice.audio.SpeechErrorCode
import io.github.mangi.eta.agent.voice.audio.SpeechFailure
import io.github.mangi.eta.agent.voice.audio.pcmToWav
import io.github.mangi.eta.data.model.AsrProvider
import io.github.mangi.eta.data.model.DoubaoSpeechConfig
import io.github.mangi.eta.data.model.MimoAsrConfig
import io.github.mangi.eta.data.model.OpenAiCompatibleAsrConfig
import io.github.mangi.eta.data.model.QwenSpeechConfig
import io.github.mangi.eta.data.model.SpeechSettings
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class OpenAiCompatibleSpeechRecognitionTest {
    @Test fun requestSendsMultipartAudioModelAndOptionalLanguage() {
        val wav = pcmToWav(byteArrayOf(0, 1, 2, 3))
        val request = openAiCompatibleAsrRequest(
            OpenAiCompatibleAsrConfig(
                baseUrl = "https://gateway.example.invalid/proxy/v1/",
                model = " whisper-large-v3-turbo ",
                language = " zh ",
            ),
            " test-key ",
            wav,
        )
        assertEquals("https://gateway.example.invalid/proxy/v1/audio/transcriptions", request.url.toString())
        assertEquals("Bearer test-key", request.header("Authorization"))
        val rawBody = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
        assertTrue(rawBody.contains("name=\"file\"; filename=\"speech.wav\""))
        assertTrue(rawBody.contains("name=\"model\"\r\n\r\nwhisper-large-v3-turbo"))
        assertTrue(rawBody.contains("name=\"response_format\"\r\n\r\njson"))
        assertTrue(rawBody.contains("name=\"language\"\r\n\r\nzh"))

        val autoLang = openAiCompatibleAsrRequest(
            OpenAiCompatibleAsrConfig(language = " "),
            "test-key",
            wav,
        )
        val autoBody = Buffer().also { autoLang.body!!.writeTo(it) }.readUtf8()
        assertFalse(autoBody.contains("name=\"language\""))
    }

    @Test fun rejectsOversizedAudioAndClassifiesErrorsWithoutLeakingBody() {
        val error = assertThrows(SpeechFailure::class.java) {
            openAiCompatibleAsrRequest(OpenAiCompatibleAsrConfig(), "test-key", ByteArray(25 * 1024 * 1024 + 1))
        }
        assertEquals(SpeechErrorCode.AUDIO, error.code)

        assertEquals("识别结果", openAiCompatibleAsrTranscript(JSONObject("""{"text":"  识别结果 \n"}""")))
        assertEquals("", openAiCompatibleAsrTranscript(JSONObject("""{"text":"   "}""")))

        val serverError = assertThrows(SpeechFailure::class.java) {
            openAiCompatibleAsrTranscript(JSONObject("""{"error":{"message":"private server body"}}"""))
        }
        assertEquals(SpeechErrorCode.SERVER, serverError.code)
        assertFalse(serverError.userMessage.contains("private"))

        val protocolError = assertThrows(SpeechFailure::class.java) {
            openAiCompatibleAsrTranscript(JSONObject("""{"text":123}"""))
        }
        assertEquals(SpeechErrorCode.PROTOCOL, protocolError.code)
    }

    @Test fun qwenDoubaoAndMimoAsrRequestsRespectCustomModels() {
        val settings = SpeechSettings(
            qwenAsr = QwenSpeechConfig(
                model = "qwen4-asr-flash-realtime",
                flashModel = "qwen4-asr-flash",
                fileModel = "qwen4-asr-flash-filetrans",
            ),
            doubaoAsr = DoubaoSpeechConfig(
                resourceId = "volc.seedasr.sauc.concurrent",
                model = "bigmodel_v3",
            ),
            mimoAsr = MimoAsrConfig(model = "mimo-v3-asr"),
        )
        assertEquals(
            "qwen4-asr-flash-realtime",
            qwenAsrStreamRequest(settings, "qwen-key").url.queryParameter("model"),
        )
        val flashBody = JSONObject(
            Buffer().also {
                qwenShortAudioRequest(settings, "qwen-key", pcmToWav(byteArrayOf(0, 0))).body!!.writeTo(it)
            }.readUtf8(),
        )
        assertEquals("qwen4-asr-flash", flashBody.getString("model"))
        val fileBody = JSONObject(
            Buffer().also {
                qwenFileSubmitRequest(settings, "qwen-key", "https://oss.example.invalid/a.wav").body!!.writeTo(it)
            }.readUtf8(),
        )
        assertEquals("qwen4-asr-flash-filetrans", fileBody.getString("model"))

        val doubaoReq = doubaoAsrStreamRequest(settings, "doubao-key")
        assertEquals("volc.seedasr.sauc.concurrent", doubaoReq.header("X-Api-Resource-Id"))
        assertEquals("bigmodel_v3", doubaoAsrConfigPayload(settings, 1500).getJSONObject("request").getString("model_name"))

        val mimoBody = JSONObject(
            Buffer().also {
                mimoAsrRequest(settings.mimoAsr, "mimo-key", pcmToWav(byteArrayOf(0, 0))).body!!.writeTo(it)
            }.readUtf8(),
        )
        assertEquals("mimo-v3-asr", mimoBody.getString("model"))
    }

    @Test fun localAndLanHttpUrlsPreserveCleartextForAsrRequestsWebSocketsAndLocalFileResults() {
        val wav = pcmToWav(byteArrayOf(0, 1, 2, 3))
        val localOpenAi = openAiCompatibleAsrRequest(
            OpenAiCompatibleAsrConfig(baseUrl = "http://127.0.0.1:3425/v1/"),
            "local-key",
            wav,
        )
        assertEquals("http://127.0.0.1:3425/v1/audio/transcriptions", localOpenAi.url.toString())

        val lanOpenAi = openAiCompatibleAsrRequest(
            OpenAiCompatibleAsrConfig(baseUrl = "http://192.168.1.50:8000/v1"),
            "lan-key",
            wav,
        )
        assertEquals("http://192.168.1.50:8000/v1/audio/transcriptions", lanOpenAi.url.toString())

        val localSettings = SpeechSettings(
            qwenAsr = QwenSpeechConfig(baseUrl = "http://127.0.0.1:3425/"),
            doubaoAsr = DoubaoSpeechConfig(baseUrl = "http://192.168.1.50:8080/proxy/"),
        )
        val qwenWs = qwenAsrStreamRequest(localSettings, "qwen-key")
        assertEquals("http", qwenWs.url.scheme)
        assertEquals("127.0.0.1", qwenWs.url.host)
        assertEquals(3425, qwenWs.url.port)
        assertEquals("/api-ws/v1/realtime", qwenWs.url.encodedPath)

        val doubaoWs = doubaoAsrStreamRequest(localSettings, "doubao-key")
        assertEquals("http://192.168.1.50:8080/proxy/api/v3/sauc/bigmodel_async", doubaoWs.url.toString())

        // 本机/局域网网关返回本机/局域网 HTTP 结果链接时保留 HTTP，不强改 HTTPS
        assertEquals(
            "http://127.0.0.1:3425/results/job-1.json?sig=ok",
            qwenFileTranscriptionUrl(
                rawUrl = "http://127.0.0.1:3425/results/job-1.json?sig=ok",
                baseUrl = "http://127.0.0.1:3425",
            ).toString(),
        )
        // 公网结果链接或公网服务商返回的 HTTP 结果链接一律升级 HTTPS
        assertEquals(
            "https://dashscope-result-bj.oss-cn-beijing.aliyuncs.com/result.json?Expires=1",
            qwenFileTranscriptionUrl(
                rawUrl = "http://dashscope-result-bj.oss-cn-beijing.aliyuncs.com/result.json?Expires=1",
                baseUrl = "https://dashscope.aliyuncs.com",
            ).toString(),
        )
        assertEquals(
            "https://dashscope-result-bj.oss-cn-beijing.aliyuncs.com/result.json?Expires=1",
            qwenFileTranscriptionUrl(
                rawUrl = "http://dashscope-result-bj.oss-cn-beijing.aliyuncs.com/result.json?Expires=1",
                baseUrl = "http://192.168.1.50:8080",
            ).toString(),
        )
        assertEquals(
            "https://127.0.0.1:3425/internal.json",
            qwenFileTranscriptionUrl(
                rawUrl = "http://127.0.0.1:3425/internal.json",
                baseUrl = "https://dashscope.aliyuncs.com",
            ).toString(),
        )
    }
}
