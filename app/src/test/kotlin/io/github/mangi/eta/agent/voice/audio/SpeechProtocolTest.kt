package io.github.mangi.eta.agent.voice.audio

import io.github.mangi.eta.data.model.AsrProvider
import io.github.mangi.eta.data.model.DeepSeekAsrConfig
import io.github.mangi.eta.data.model.DeepSeekTtsConfig
import io.github.mangi.eta.data.model.DoubaoSpeechConfig
import io.github.mangi.eta.data.model.GeminiTtsConfig
import io.github.mangi.eta.data.model.MimoAsrConfig
import io.github.mangi.eta.data.model.MimoTtsConfig
import io.github.mangi.eta.data.model.MiniMaxTtsConfig
import io.github.mangi.eta.data.model.OpenAiCompatibleAsrConfig
import io.github.mangi.eta.data.model.OpenAiCompatibleTtsConfig
import io.github.mangi.eta.data.model.QwenSpeechConfig
import io.github.mangi.eta.data.model.SpeechCredentials
import io.github.mangi.eta.data.model.SpeechOssConfig
import io.github.mangi.eta.data.model.SpeechSettings
import io.github.mangi.eta.data.model.TtsProvider
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import io.github.mangi.eta.agent.voice.asr.DoubaoAsrCodec
import io.github.mangi.eta.agent.voice.asr.QwenTranscript
import io.github.mangi.eta.agent.voice.asr.fileTranscript
import io.github.mangi.eta.agent.voice.tts.SpeechAudioStreamDecoder

class SpeechProtocolTest {
    @Test fun qwenRevisionsReplaceDraftAndLatePreviewCannotReplaceFinal() {
        val transcript = QwenTranscript()
        fun event(id: String, suffix: String, text: String, stash: String = "") = JSONObject()
            .put("type", "conversation.item.input_audio_transcription.$suffix")
            .put("item_id", id).put("text", text).put("stash", stash).put("transcript", text)
        assertEquals("北京的", transcript.accept(event("a", "text", "", "北京的")))
        assertEquals("北京天气", transcript.accept(event("a", "text", "北京", "天气")))
        assertEquals("北京天气。", transcript.accept(event("a", "completed", "北京天气。")))
        assertEquals("北京天气。", transcript.accept(event("a", "text", "旧草稿")))
        transcript.accept(event("b", "completed", "请查一下。"))
        transcript.accept(event("c", "text", "未确认的内容"))
        assertEquals("北京天气。请查一下。", transcript.result())
    }

    @Test fun doubaoFramesHandleCompressionHeaderExtensionsAndFinalSequence() {
        val json = """{"result":{"text":"你好"}}""".toByteArray()
        for (gzip in listOf(false, true)) {
            val payload = if (gzip) ByteArrayOutputStream().apply { GZIPOutputStream(this).use { it.write(json) } }.toByteArray() else json
            val frame = ByteBuffer.allocate(16 + payload.size)
                .put(0x12).put(0x93.toByte()).put(if (gzip) 0x11 else 0x10).put(0)
                .putInt(0).putInt(-2).putInt(payload.size).put(payload).array()
            val result = DoubaoAsrCodec.decode(frame)
            assertTrue(result.final)
            assertEquals("你好", result.body.getJSONObject("result").getString("text"))
            assertThrows(SpeechFailure::class.java) { DoubaoAsrCodec.decode(frame.copyOf(frame.size - 1)) }
        }
    }

    @Test fun doubaoServerErrorDoesNotExposeServerBody() {
        val frame = ByteBuffer.allocate(12).put(0x11).put(0xf0.toByte()).put(0x10).put(0)
            .putInt(45000001).putInt(0).array()
        val error = assertThrows(SpeechFailure::class.java) { DoubaoAsrCodec.decode(frame) }
        assertEquals(SpeechErrorCode.SERVER, error.code)
        assertTrue(error.userMessage.contains("45000001"))
    }

    @Test fun qwenSseUsesEventBoundariesAndDoesNotReplayFinalUrl() {
        val chunks = mutableListOf<ByteArray>()
        val decoder = SpeechAudioStreamDecoder(true, chunks::add)
        decoder.line(": ping")
        decoder.line("data: {\"output\":")
        decoder.line("data: {\"audio\":{\"data\":\"AQI=\"}}}")
        assertTrue(chunks.isEmpty())
        decoder.line("")
        decoder.line("data: {\"output\":{\"finish_reason\":\"stop\",\"audio\":{\"data\":\"\",\"url\":\"https://example.invalid/audio\"}}}")
        decoder.end()
        assertTrue(decoder.finished)
        assertEquals(1, chunks.size)
        assertArrayEquals(byteArrayOf(1, 2), chunks.single())
    }

    @Test fun synthesisRequiresTerminalSuccessAndNonEmptyAudio() {
        for (qwen in listOf(true, false)) {
            val decoder = SpeechAudioStreamDecoder(qwen) {}
            decoder.line(if (qwen) "data: {\"output\":{\"audio\":{\"data\":\"AQI=\"}}}" else "{\"code\":0,\"data\":\"AQI=\"}")
            assertThrows(SpeechFailure::class.java) { decoder.end() }
        }
        val empty = SpeechAudioStreamDecoder(false) {}
        empty.line("{\"code\":20000000}")
        assertThrows(SpeechFailure::class.java) { empty.end() }
        val failed = SpeechAudioStreamDecoder(false) {}
        assertThrows(SpeechFailure::class.java) { failed.line("{\"code\":45000001,\"message\":\"private content\"}") }
    }

    @Test fun doubaoAudioChunksPreserveOrder() {
        val out = ByteArrayOutputStream()
        val decoder = SpeechAudioStreamDecoder(false, out::write)
        decoder.line("{\"code\":0,\"data\":\"AQI=\"}")
        decoder.line("{\"code\":0,\"data\":\"AwQ=\"}")
        decoder.line("{\"code\":20000000}")
        decoder.end()
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), out.toByteArray())
    }

    @Test fun fileTranscriptReadsChannelText() {
        assertEquals("完整转写", fileTranscript(JSONObject("""{"transcripts":[{"channel_id":0,"text":"完整转写","sentences":[]}]}""")))
    }

    @Test fun wavHeaderDescribesRecordedPcm() {
        val wav = pcmToWav(byteArrayOf(0, 1, 2, 3))
        val header = ByteBuffer.wrap(wav).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", wav.take(4).toByteArray().toString(Charsets.US_ASCII))
        assertEquals(40, header.getInt(4))
        assertEquals(16000, header.getInt(24))
        assertEquals(4, header.getInt(40))
        assertArrayEquals(byteArrayOf(0, 1, 2, 3), wav.copyOfRange(44, 48))
    }

    @Test fun recordingCollectionRejectsEmptyAudio() {
        val frames = Channel<ByteArray>(1).apply { close() }
        val error = assertThrows(SpeechFailure::class.java) {
            runBlocking { collectSpeechAudio(frames) }
        }
        assertEquals(SpeechErrorCode.NO_SPEECH, error.code)
    }

    @Test fun recordingCollectionAcceptsItsLimitButRejectsAdditionalFrames() {
        val pcm = ByteArray(SpeechRecorder.MAX_BYTES)
        val complete = Channel<ByteArray>(1).apply { trySend(pcm); close() }
        val wav = runBlocking { collectSpeechAudio(complete) }
        assertEquals(pcm.size + 44, wav.size)

        val oversized = Channel<ByteArray>(2).apply {
            trySend(pcm)
            trySend(byteArrayOf(0, 0))
            close()
        }
        val error = assertThrows(SpeechFailure::class.java) {
            runBlocking { collectSpeechAudio(oversized) }
        }
        assertEquals(SpeechErrorCode.AUDIO, error.code)
    }

    @Test fun speechBaseUrlAllowsHttpsAndLocalOrPrivateHttp() {
        val allowed = listOf(
            "https://api.openai.com/v1/" to "https://api.openai.com/v1",
            "https://gateway.example.invalid:8443/proxy/v1/" to "https://gateway.example.invalid:8443/proxy/v1",
            "http://localhost:3425/v1/" to "http://localhost:3425/v1",
            "HTTP://LOCALHOST:3425/v1" to "http://localhost:3425/v1",
            "http://localhost./v1" to "http://localhost./v1",
            "http://tts.localhost:8080/v1" to "http://tts.localhost:8080/v1",
            "http://127.0.0.1:3425/v1/" to "http://127.0.0.1:3425/v1",
            "http://127.0.0.2:8080" to "http://127.0.0.2:8080",
            "http://[::1]:3425/v1/" to "http://[::1]:3425/v1",
            "http://[::ffff:127.0.0.1]:3425/v1" to "http://127.0.0.1:3425/v1",
            "http://10.0.0.12:8000/v1" to "http://10.0.0.12:8000/v1",
            "http://172.16.0.1:8000/v1" to "http://172.16.0.1:8000/v1",
            "http://172.31.255.254:8000/v1" to "http://172.31.255.254:8000/v1",
            "http://192.168.1.100:8000/v1" to "http://192.168.1.100:8000/v1",
            "http://[::ffff:192.168.1.10]:8000/v1" to "http://192.168.1.10:8000/v1",
            "http://169.254.1.2:8000/v1" to "http://169.254.1.2:8000/v1",
            "http://100.64.0.1:8000/v1" to "http://100.64.0.1:8000/v1",
            "http://100.127.255.254:8000/v1" to "http://100.127.255.254:8000/v1",
            "http://[fc00::1]:8000/v1" to "http://[fc00::1]:8000/v1",
            "http://[fd12:3456:789a::1]:8000/v1" to "http://[fd12:3456:789a::1]:8000/v1",
            "http://[fe80::1]:8000/v1" to "http://[fe80::1]:8000/v1",
            "http://mac-mini.local:8000/v1" to "http://mac-mini.local:8000/v1",
            "http://nas.local.:8000/v1" to "http://nas.local.:8000/v1",
            "http://whisper.home.arpa:8000/v1" to "http://whisper.home.arpa:8000/v1",
        )
        for ((input, expected) in allowed) {
            assertEquals("Expected allowed URL: $input", expected, speechBaseUrl(input))
        }
    }

    @Test fun speechBaseUrlRejectsPublicHttpNonCanonicalHostsAndUnsafeUrlParts() {
        val rejected = listOf(
            "",
            "   ",
            "not-a-url",
            "ws://127.0.0.1:3425/v1",
            "wss://api.openai.com/v1",
            "ftp://127.0.0.1/v1",
            // 公网域名与公网 IPv4 / IPv6 仍须 HTTPS
            "http://api.openai.com/v1",
            "http://example.invalid/v1",
            "http://localhost.example.com/v1",
            "http://foo.local.example.com/v1",
            "http://local:8000/v1",
            "http://mylocal:8000/v1",
            "http://.local:8000/v1",
            "http://8.8.8.8/v1",
            "http://1.1.1.1:8000/v1",
            "http://172.15.255.255:8000/v1",
            "http://172.32.0.1:8000/v1",
            "http://192.167.1.1:8000/v1",
            "http://192.169.1.1:8000/v1",
            "http://100.63.255.255:8000/v1",
            "http://100.128.0.1:8000/v1",
            "http://[2001:4860:4860::8888]:8000/v1",
            "http://[::ffff:8.8.8.8]:8000/v1",
            "http://[fbff::1]:8000/v1",
            "http://[fe00::1]:8000/v1",
            "http://[fec0::1]:8000/v1",
            // 未指定地址、组播、广播地址不允许作为 HTTP 服务端点
            "http://0.0.0.0:8000/v1",
            "http://[::]:8000/v1",
            "http://224.0.0.1:8000/v1",
            "http://255.255.255.255:8000/v1",
            "http://[ff02::1]:8000/v1",
            // 非标准压缩/整数/八进制 IPv4 不予放行
            "http://127.1:3425/v1",
            "http://2130706433:3425/v1",
            // 即使本机地址也严禁包含认证信息、查询参数与片段
            "http://user@127.0.0.1:3425/v1",
            "http://user:pass@127.0.0.1:3425/v1",
            "http://:pass@127.0.0.1:3425/v1",
            "http://127.0.0.1:3425/v1?api_key=secret",
            "http://127.0.0.1:3425/v1#section",
            "https://user@api.openai.com/v1",
            "https://api.openai.com/v1?key=secret",
            "https://api.openai.com/v1#frag",
        )
        for (input in rejected) {
            val error = assertThrows("Expected rejection for: $input", SpeechFailure::class.java) {
                speechBaseUrl(input)
            }
            assertEquals(SpeechErrorCode.CONFIGURATION, error.code)
        }
        assertFalse(isLocalOrPrivateSpeechHost("..local"))
        assertFalse(isLocalOrPrivateSpeechHost("127.0.0.1."))
        assertFalse(isLocalOrPrivateSpeechHost("0127.0.0.1"))
        assertFalse(isLocalOrPrivateSpeechHost(":::"))
        assertFalse(isLocalOrPrivateSpeechHost("::+1"))
        assertFalse(isLocalOrPrivateSpeechHost("-1::1"))
        assertFalse(isLocalOrPrivateSpeechHost("1:2:3::4::5"))
        assertFalse(isLocalOrPrivateSpeechHost("1:2:3:4:5:6:7:8::"))
        assertTrue(isLocalOrPrivateSpeechHost("0:0:0:0:0:0:0:1"))
        assertTrue(isLocalOrPrivateSpeechHost("::ffff:c0a8:101"))
        assertFalse(isLocalOrPrivateSpeechHost("::ffff:808:808"))
    }

    @Test fun speechWebSocketUrlConvertsSchemeConsistently() {
        assertEquals(
            "wss://dashscope.aliyuncs.com/api-ws/v1/realtime?model=qwen",
            speechWebSocketUrl("https://dashscope.aliyuncs.com/api-ws/v1/realtime?model=qwen"),
        )
        assertEquals(
            "ws://127.0.0.1:3425/api-ws/v1/realtime?model=qwen",
            speechWebSocketUrl("http://127.0.0.1:3425/api-ws/v1/realtime?model=qwen"),
        )
        assertEquals(
            "ws://[::1]:3425/api/v3/sauc/bigmodel_async",
            speechWebSocketUrl("http://[::1]:3425/api/v3/sauc/bigmodel_async"),
        )
        assertEquals(
            "ws://192.168.1.10:8080/proxy/https://literal",
            speechWebSocketUrl("http://192.168.1.10:8080/proxy/https://literal"),
        )
        assertEquals(
            SpeechErrorCode.CONFIGURATION,
            assertThrows(SpeechFailure::class.java) {
                speechWebSocketUrl("ftp://127.0.0.1:3425/ws")
            }.code,
        )
    }

    @Test fun validateSpeechSettingsAllowsLocalHttpForProvidersButRequiresHttpsForOss() {
        val localUrl = "http://127.0.0.1:3425/v1"
        val lanUrl = "http://192.168.1.20:8000/v1"
        val secrets = SpeechCredentials(
            qwenAsr = "k",
            qwenTts = "k",
            doubaoAsr = "k",
            doubaoTts = "k",
            geminiTts = "k",
            minimaxTts = "k",
            mimoAsr = "k",
            mimoTts = "k",
            deepseekAsr = "k",
            deepseekTts = "k",
            openaiAsr = "k",
            openaiTts = "k",
            ossAccessKeyId = "ak",
            ossAccessKeySecret = "sk",
        )
        val settings = SpeechSettings(
            qwenAsr = QwenSpeechConfig(baseUrl = localUrl),
            qwenTts = QwenSpeechConfig(baseUrl = localUrl),
            doubaoAsr = DoubaoSpeechConfig(baseUrl = lanUrl),
            doubaoTts = DoubaoSpeechConfig(baseUrl = lanUrl),
            geminiTts = GeminiTtsConfig(baseUrl = localUrl),
            minimaxTts = MiniMaxTtsConfig(baseUrl = lanUrl),
            mimoAsr = MimoAsrConfig(baseUrl = localUrl),
            mimoTts = MimoTtsConfig(baseUrl = lanUrl),
            deepseekAsr = DeepSeekAsrConfig(baseUrl = localUrl),
            deepseekTts = DeepSeekTtsConfig(baseUrl = lanUrl),
            openaiAsr = OpenAiCompatibleAsrConfig(baseUrl = localUrl),
            openaiTts = OpenAiCompatibleTtsConfig(baseUrl = lanUrl),
            oss = SpeechOssConfig(bucket = "eta-test"),
        )
        for (asr in AsrProvider.entries) {
            validateSpeechSettings(settings.copy(asr = asr), secrets, synthesis = false)
        }
        for (tts in TtsProvider.entries.filter { it != TtsProvider.NONE }) {
            validateSpeechSettings(settings.copy(tts = tts), secrets, synthesis = true)
        }

        // OpenAI 兼容端点仍拒绝公网明文 HTTP
        assertEquals(
            SpeechErrorCode.CONFIGURATION,
            assertThrows(SpeechFailure::class.java) {
                validateSpeechSettings(
                    settings.copy(
                        asr = AsrProvider.OPENAI_COMPATIBLE,
                        openaiAsr = OpenAiCompatibleAsrConfig(baseUrl = "http://api.openai.com/v1"),
                    ),
                    secrets,
                    synthesis = false,
                )
            }.code,
        )
        assertEquals(
            SpeechErrorCode.CONFIGURATION,
            assertThrows(SpeechFailure::class.java) {
                validateSpeechSettings(
                    settings.copy(
                        tts = TtsProvider.OPENAI_COMPATIBLE,
                        openaiTts = OpenAiCompatibleTtsConfig(baseUrl = "http://api.openai.com/v1"),
                    ),
                    secrets,
                    synthesis = true,
                )
            }.code,
        )

        // OSS Endpoint 必须保持标准 443 HTTPS，不允许本机 HTTP、端口或路径
        for (badOss in listOf(
            "http://127.0.0.1",
            "http://127.0.0.1:443",
            "http://oss-cn-beijing.aliyuncs.com",
            "https://oss-cn-beijing.aliyuncs.com:8443",
            "https://oss-cn-beijing.aliyuncs.com/path",
        )) {
            assertEquals(
                SpeechErrorCode.CONFIGURATION,
                assertThrows("Expected OSS rejection for: $badOss", SpeechFailure::class.java) {
                    validateSpeechSettings(
                        settings.copy(
                            asr = AsrProvider.QWEN_FILE,
                            oss = SpeechOssConfig(bucket = "eta-test", endpoint = badOss),
                        ),
                        secrets,
                        synthesis = false,
                    )
                }.code,
            )
        }
    }
}
