package io.github.mangi.eta.agent.model.provider

import io.github.mangi.eta.data.model.CustomBody
import io.github.mangi.eta.data.model.CustomHeader
import kotlinx.serialization.json.Json
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomHeaderAndBodyTest {
    @Test
    fun forbiddenHeadersCannotOverrideTransportOrAuthHeaders() {
        val sanitized = CustomHeaderFilter.sanitize(
            listOf(
                CustomHeader("Authorization", "Bearer bad"),
                CustomHeader("x-api-key", "bad"),
                CustomHeader("X-Goog-Api-Key", "bad"),
                CustomHeader("host", "example.com"),
                CustomHeader("x-extra", "ok")
            )
        )

        assertEquals(listOf(CustomHeader("x-extra", "ok")), sanitized)
        assertTrue(CustomHeaderFilter.isForbidden("authorization"))
        assertTrue(CustomHeaderFilter.isForbidden(" X-GOOG-API-KEY "))
        assertFalse(CustomHeaderFilter.redactForLog(listOf(CustomHeader("x-goog-api-key", "private-key")))
            .toString().contains("private-key"))
        assertFalse(CustomHeaderFilter.isForbidden("x-extra"))
        assertFalse(CustomHeaderFilter.isForbidden("anthropic-version"))

        val merged = okhttp3.Headers.Builder()
            .add("anthropic-version", "2023-06-01")
            .also { CustomHeaderFilter.mergeInto(it, listOf(CustomHeader("anthropic-version", "2026-10-21"))) }
            .build()
        assertEquals(listOf("2026-10-21"), merged.values("anthropic-version"))
    }

    @Test
    fun customBodyRecursivelyMergesObjectsAndOverridesLeaves() {
        val target = JSONObject("""{"model":"x","metadata":{"a":1,"b":2},"temperature":1}""")
        val body = listOf(
            CustomBody(
                key = "metadata",
                value = Json.parseToJsonElement("""{"b":3,"c":4}""")
            ),
            CustomBody(
                key = "temperature",
                value = Json.parseToJsonElement("0.2")
            )
        )

        RequestBodyMerge.mergeCustomBody(target, body)

        assertEquals(1, target.getJSONObject("metadata").getInt("a"))
        assertEquals(3, target.getJSONObject("metadata").getInt("b"))
        assertEquals(4, target.getJSONObject("metadata").getInt("c"))
        assertEquals(0.2, target.getDouble("temperature"), 0.0001)
    }

    @Test
    fun customBodyFilterValidatesFormatsAndProtectsCoreProtocolKeys() {
        val empty = CustomBodyFilter.parseJsonObject("   ")
        assertTrue(empty is CustomBodyFilter.ParseResult.Valid)
        assertTrue((empty as CustomBodyFilter.ParseResult.Valid).entries.isEmpty())
        assertFalse(empty.hasThinkingKeys)
        assertEquals("", CustomBodyFilter.formatJsonObject(empty.entries))

        val valid = CustomBodyFilter.parseJsonObject(
            """{"temperature":0.6,"thinking":{"type":"enabled"},"provider":{"order":["DeepSeek"]}}""",
        ) as CustomBodyFilter.ParseResult.Valid
        assertEquals(listOf("temperature", "thinking", "provider"), valid.entries.map { it.key })
        assertTrue(valid.hasThinkingKeys)
        val roundTripped = CustomBodyFilter.parseJsonObject(
            CustomBodyFilter.formatJsonObject(valid.entries),
        ) as CustomBodyFilter.ParseResult.Valid
        assertEquals(valid.entries, roundTripped.entries)

        val nestedThinking = CustomBodyFilter.parseJsonObject(
            """{"extra_body":{"enable_thinking":true}}""",
        ) as CustomBodyFilter.ParseResult.Valid
        assertTrue(nestedThinking.hasThinkingKeys)

        val plain = CustomBodyFilter.parseJsonObject("""{"temperature":0.2,"top_p":0.9}""")
            as CustomBodyFilter.ParseResult.Valid
        assertFalse(plain.hasThinkingKeys)

        assertEquals(
            CustomBodyFilter.ParseResult.Invalid(CustomBodyFilter.CustomBodyValidationError.InvalidJson),
            CustomBodyFilter.parseJsonObject("""{"temperature":}"""),
        )
        assertEquals(
            CustomBodyFilter.ParseResult.Invalid(CustomBodyFilter.CustomBodyValidationError.NotJsonObject),
            CustomBodyFilter.parseJsonObject("""[1,2,3]"""),
        )
        assertEquals(
            CustomBodyFilter.ParseResult.Invalid(CustomBodyFilter.CustomBodyValidationError.BlankKey),
            CustomBodyFilter.parseJsonObject("""{"  ":1}"""),
        )
        assertEquals(
            CustomBodyFilter.ParseResult.Invalid(CustomBodyFilter.CustomBodyValidationError.ProtectedKey("stream")),
            CustomBodyFilter.parseJsonObject("""{"stream":false}"""),
        )
        val oversized = """{"note":"${"a".repeat(CustomBodyFilter.MAX_JSON_BYTES)}"}"""
        assertEquals(
            CustomBodyFilter.ParseResult.Invalid(CustomBodyFilter.CustomBodyValidationError.TooLarge),
            CustomBodyFilter.parseJsonObject(oversized),
        )

        val sanitized = CustomBodyFilter.sanitize(
            listOf(
                CustomBody("model", Json.parseToJsonElement("\"bad\"")),
                CustomBody("stream", Json.parseToJsonElement("false")),
                CustomBody("messages", Json.parseToJsonElement("[]")),
                CustomBody("tools", Json.parseToJsonElement("[]")),
                CustomBody("temperature", Json.parseToJsonElement("0.4")),
            ),
        )
        assertEquals(listOf("temperature"), sanitized.map { it.key })
    }
}
