package io.github.mangi.eta.agent.voice.tts

import io.github.mangi.eta.agent.voice.audio.SpeechErrorCode
import io.github.mangi.eta.agent.voice.audio.SpeechFailure
import io.github.mangi.eta.agent.voice.audio.SpeechHttp
import io.github.mangi.eta.agent.voice.audio.validateSpeechSettings
import io.github.mangi.eta.data.model.DoubaoSpeechConfig
import io.github.mangi.eta.data.model.SpeechCredentials
import io.github.mangi.eta.data.model.SpeechSettings
import io.github.mangi.eta.data.model.TtsProvider
import io.github.mangi.eta.data.provider.SpeechModelCatalog
import java.io.ByteArrayOutputStream
import java.net.ServerSocket
import java.util.concurrent.Executors
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test

class DoubaoV3SpeechSynthesisTest {
    @Test fun v3DecoderConcatenatesAudioIgnoresReadyAlignmentAndRequiresClosedFinal() {
        val out = ByteArrayOutputStream()
        val decoder = DoubaoV3StreamDecoder(out::write)
        decoder.line("""{"event":"ready","session_id":"sid-1"}""")
        decoder.line("""{"event":"audio","audio":"AQI="}""")
        decoder.line("""{"event":"alignment","text":"你好","words":[]}""")
        decoder.line("""{"event":"audio","audio":"AwQ="}""")
        decoder.line("""{"event":"final","is_final":true,"reason":"TTS_STREAM_FINAL_REASON_CLOSED"}""")
        decoder.end()
        assertTrue(decoder.finished)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), out.toByteArray())

        val incomplete = DoubaoV3StreamDecoder {}
        incomplete.line("""{"event":"audio","audio":"AQI="}""")
        assertThrows(SpeechFailure::class.java) { incomplete.end() }

        val empty = DoubaoV3StreamDecoder {}
        empty.line("""{"event":"final","is_final":true,"reason":"TTS_STREAM_FINAL_REASON_CLOSED"}""")
        assertThrows(SpeechFailure::class.java) { empty.end() }
    }

    @Test fun v3InitEventUsesPcmWithoutBitRateOrHardcodedLanguage() {
        val settings = SpeechSettings(
            tts = TtsProvider.DOUBAO,
            doubaoTts = DoubaoSpeechConfig(resourceId = SpeechModelCatalog.DOUBAO_TTS_3_MODEL_ID),
            doubaoVoice = "multi_female_tuanzi_v3_uranus_bigtts",
        )
        val init = doubaoV3InitEvent(settings, "session-42")
        assertEquals("init", init.getString("event"))
        assertEquals("session-42", init.getString("session_id"))
        assertEquals("doubao-seed-tts-3.0", init.getString("model_id"))
        assertFalse(init.has("language_code"))
        assertFalse(init.getBoolean("enable_subtitle"))
        val format = init.getJSONObject("output_format")
        assertEquals("pcm", format.getString("format"))
        assertEquals(24000, format.getInt("sample_rate"))
        assertFalse(format.has("bit_rate"))
    }

    @Test fun v3RequestsMigrateLegacyBrokenVoicesAndEncodePathSegment() {
        val legacyVoiceSettings = SpeechSettings(
            tts = TtsProvider.DOUBAO,
            doubaoTts = DoubaoSpeechConfig(
                baseUrl = "https://proxy.example.invalid/custom/",
                resourceId = SpeechModelCatalog.DOUBAO_TTS_3_LEGACY_RESOURCE_ID,
            ),
            doubaoVoice = "multi_female_xiaohe_v3_uranus_bigtts",
        )
        val request = doubaoV3HttpRequest(legacyVoiceSettings, "key-v3", "你好")
        assertEquals(
            "https://proxy.example.invalid/custom/api/v3/text-to-speech/multi_female_xiaohe_taiwan_v3_uranus_bigtts/streaming",
            request.url.toString(),
        )
        assertNotNull(request.header("X-Request-Id"))

        val slashVoice = legacyVoiceSettings.copy(doubaoVoice = "voice/with?chars")
        val encoded = doubaoV3HttpRequest(slashVoice, "key-v3", "你好")
        assertTrue(encoded.url.encodedPath.endsWith("/api/v3/text-to-speech/voice%2Fwith%3Fchars/streaming"))
    }

    @Test fun v3ErrorsMapStructuredCodesAndNeverLeakServerMessage() {
        val cases = listOf(
            Triple(401, """{"event":"error","error":{"type":"authentication_error","code":"invalid_api_key","message":"secret-token-xyz"}}""", SpeechErrorCode.AUTHENTICATION),
            Triple(403, """{"event":"error","error":{"type":"authorization_error","code":"voice_access_denied","message":"secret-account-info"}}""", SpeechErrorCode.AUTHENTICATION),
            Triple(403, """{"event":"error","error":{"type":"authorization_error","code":"model_access_denied","message":"secret-model-info"}}""", SpeechErrorCode.AUTHENTICATION),
            Triple(402, """{"event":"error","error":{"type":"payment_required","code":"insufficient_credits","message":"secret-balance"}}""", SpeechErrorCode.RATE_LIMITED),
            Triple(404, """{"event":"error","error":{"type":"not_found","code":"voice_not_found","message":"secret-voice"}}""", SpeechErrorCode.CONFIGURATION),
            Triple(400, """{"event":"error","error":{"type":"validation_error","code":"invalid_parameters","message":"secret-param"}}""", SpeechErrorCode.CONFIGURATION),
            Triple(429, """{"event":"error","error":{"type":"rate_limit_error","code":"rate_limit_exceeded","message":"secret-quota"}}""", SpeechErrorCode.RATE_LIMITED),
        )
        for ((status, body, expectedCode) in cases) {
            val failure = parseDoubaoV3HttpError(status, body)
            assertNotNull("Expected failure for status=$status", failure)
            assertEquals(expectedCode, failure!!.code)
            assertFalse(failure.userMessage.contains("secret"))
            assertFalse(failure.toString().contains("secret"))
        }

        val midStream = assertThrows(SpeechFailure::class.java) {
            DoubaoV3StreamDecoder {}.line(
                """{"event":"error","error":{"type":"authorization_error","code":"voice_access_denied","message":"private-detail"}}""",
            )
        }
        assertEquals(SpeechErrorCode.AUTHENTICATION, midStream.code)
        assertTrue(midStream.userMessage.contains("voice_access_denied"))
        assertFalse(midStream.userMessage.contains("private"))
    }

    @Test fun v2HttpErrorParserSurfacesStructuredResourceAndMismatchCodesWithoutLeakingMessage() {
        val body45000030 = """{"header":{"reqid":"r1","code":45000030,"message":"[resource_id=seed-tts-3.0] private-detail"}}"""
        val notGranted = parseDoubaoV2HttpError(403, body45000030)
        assertNotNull(notGranted)
        assertEquals(SpeechErrorCode.AUTHENTICATION, notGranted!!.code)
        assertTrue(notGranted.userMessage.contains("45000030"))
        assertFalse(notGranted.userMessage.contains("private"))

        val mismatch = parseDoubaoV2HttpError(200, """{"code":55000000,"message":"private-mismatch"}""")
        assertNotNull(mismatch)
        assertEquals(SpeechErrorCode.SERVER, mismatch!!.code)
        assertTrue(mismatch.userMessage.contains("55000000"))
        assertFalse(mismatch.userMessage.contains("private"))
    }

    @Test fun speechHttpReadInvokesCustomErrorMapperOn403() = runBlocking<Unit> {
        val executor = Executors.newSingleThreadExecutor()
        ServerSocket(0).use { server ->
            val payload = """{"header":{"code":45000030,"message":"private-secret"}}"""
            val future = executor.submit {
                server.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader()
                    while (!reader.readLine().isNullOrEmpty()) { /* consume request headers */ }
                    val response = "HTTP/1.1 403 Forbidden\r\n" +
                        "Content-Type: application/json\r\n" +
                        "Content-Length: ${payload.toByteArray().size}\r\n\r\n$payload"
                    socket.getOutputStream().write(response.toByteArray())
                    socket.getOutputStream().flush()
                }
            }
            try {
                val error = assertThrows(SpeechFailure::class.java) {
                    runBlocking {
                        SpeechHttp.read(
                            Request.Builder().url("http://127.0.0.1:${server.localPort}/tts").build(),
                            onErrorResponse = ::parseDoubaoV2HttpError,
                        ) { }
                    }
                }
                assertEquals(SpeechErrorCode.AUTHENTICATION, error.code)
                assertTrue(error.userMessage.contains("45000030"))
                assertFalse(error.userMessage.contains("private-secret"))
                future.get()
            } finally {
                executor.shutdownNow()
            }
        }
    }

    @Test fun validationSkipsLegacyAppIdForV3AndRequiresItForV2() {
        val v3WithLegacyFlag = SpeechSettings(
            tts = TtsProvider.DOUBAO,
            doubaoTts = DoubaoSpeechConfig(
                resourceId = SpeechModelCatalog.DOUBAO_TTS_3_MODEL_ID,
                legacyAuth = true,
                appId = "",
            ),
            doubaoVoice = "multi_female_tuanzi_v3_uranus_bigtts",
        )
        validateSpeechSettings(v3WithLegacyFlag, SpeechCredentials(doubaoTts = "api-key"), synthesis = true)

        val v2WithLegacyFlag = v3WithLegacyFlag.copy(
            doubaoTts = v3WithLegacyFlag.doubaoTts.copy(resourceId = SpeechModelCatalog.DEFAULT_DOUBAO_TTS_RESOURCE_ID),
        )
        val error = assertThrows(SpeechFailure::class.java) {
            validateSpeechSettings(v2WithLegacyFlag, SpeechCredentials(doubaoTts = "access-token"), synthesis = true)
        }
        assertEquals(SpeechErrorCode.CONFIGURATION, error.code)
    }
}
