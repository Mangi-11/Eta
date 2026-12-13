package io.github.mangi.eta.agent.voice.tts

import io.github.mangi.eta.agent.voice.audio.SpeechErrorCode
import io.github.mangi.eta.agent.voice.audio.SpeechFailure
import io.github.mangi.eta.data.model.GeminiTtsConfig
import io.github.mangi.eta.data.model.MiniMaxTtsConfig
import io.github.mangi.eta.data.provider.AccountVoiceCategory
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SpeechAccountVoicesTest {
    @Test fun minimaxVoicesRequestAndParserPrioritizeClonedAndDesignedVoices() {
        val request = minimaxAccountVoicesRequest(
            MiniMaxTtsConfig(baseUrl = "https://api.minimax.io/"),
            " mm-key ",
        )
        assertEquals("https://api.minimax.io/v1/get_voice", request.url.toString())
        assertEquals("Bearer mm-key", request.header("Authorization"))
        val reqBody = JSONObject(Buffer().also { request.body!!.writeTo(it) }.readUtf8())
        assertEquals("all", reqBody.getString("voice_type"))

        val voices = parseMiniMaxAccountVoices(
            JSONObject(
                """
                {
                  "base_resp": {"status_code": 0, "status_msg": "success"},
                  "system_voice": [
                    {"voice_id": "dup-id", "voice_name": "System Duplicate"},
                    {"voice_id": "female-chengshu", "voice_name": "成熟女声", "description": ["普通话", "温和"]}
                  ],
                  "voice_cloning": [
                    {"voice_id": "dup-id", "voice_name": "我的复刻音色", "description": ["个人录音"]}
                  ],
                  "voice_generation": [
                    {"voice_id": "ttv-001", "description": ["磁性播音腔"]}
                  ]
                }
                """.trimIndent(),
            ),
        )
        assertEquals(3, voices.size)
        assertEquals("dup-id", voices[0].id)
        assertEquals(AccountVoiceCategory.CLONED, voices[0].category)
        assertEquals("我的复刻音色", voices[0].name)
        assertEquals("ttv-001", voices[1].id)
        assertEquals("ttv-001", voices[1].name)
        assertEquals(AccountVoiceCategory.DESIGNED, voices[1].category)
        assertEquals("female-chengshu", voices[2].id)
        assertEquals(AccountVoiceCategory.SYSTEM, voices[2].category)
        assertEquals("普通话；温和", voices[2].description)

        val authError = assertThrows(SpeechFailure::class.java) {
            parseMiniMaxAccountVoices(
                JSONObject("""{"base_resp":{"status_code":1004,"status_msg":"private secret"}}"""),
            )
        }
        assertEquals(SpeechErrorCode.AUTHENTICATION, authError.code)
        assertFalse(authError.userMessage.contains("private"))
    }

    @Test fun geminiVoicesRequestAndParserSupportSnakeAndCamelCaseAndErrors() {
        val request = geminiAccountVoicesRequest(
            GeminiTtsConfig(baseUrl = "https://example.invalid/proxy/"),
            " g-key ",
            pageToken = "page-2",
        )
        assertEquals("https://example.invalid/proxy/v1beta/voices?pageToken=page-2", request.url.toString())
        assertEquals("g-key", request.header("x-goog-api-key"))
        assertNull(request.header("Authorization"))

        val (voices, nextToken) = parseGeminiAccountVoicesPage(
            JSONObject(
                """
                {
                  "voices": [
                    {
                      "voice_id": "voice_custom_1",
                      "display_name": "Warm Narrator",
                      "type": "PROMPTED",
                      "language_code": "zh-CN",
                      "description": "温暖平稳"
                    },
                    {
                      "voiceId": "voice_clone_2",
                      "displayName": "My Clone",
                      "type": "REPLICATED",
                      "languageCode": "en-US",
                      "gender": "female",
                      "accent": "British"
                    },
                    {
                      "id": "Kore",
                      "displayName": "Kore",
                      "type": "PREBUILT"
                    }
                  ],
                  "next_page_token": "tok_next"
                }
                """.trimIndent(),
            ),
        )
        assertEquals("tok_next", nextToken)
        assertEquals(3, voices.size)
        assertEquals("voice_custom_1", voices[0].id)
        assertEquals(AccountVoiceCategory.DESIGNED, voices[0].category)
        assertEquals("zh-CN", voices[0].language)
        assertEquals("voice_clone_2", voices[1].id)
        assertEquals(AccountVoiceCategory.CLONED, voices[1].category)
        assertEquals("female · British", voices[1].description)
        assertEquals("Kore", voices[2].id)
        assertEquals(AccountVoiceCategory.SYSTEM, voices[2].category)

        val rateLimit = assertThrows(SpeechFailure::class.java) {
            parseGeminiAccountVoicesPage(
                JSONObject("""{"error":{"status":"RESOURCE_EXHAUSTED","message":"private secret"}}"""),
            )
        }
        assertEquals(SpeechErrorCode.RATE_LIMITED, rateLimit.code)
        assertFalse(rateLimit.userMessage.contains("private"))
    }
}
