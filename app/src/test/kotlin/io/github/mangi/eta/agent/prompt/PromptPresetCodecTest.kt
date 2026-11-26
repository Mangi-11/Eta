package io.github.mangi.eta.agent.prompt

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PromptPresetCodecTest {
    @Test
    fun zipAndRawJsonRoundTripContentAndEnabledState() {
        val preset = PromptPreset(
            name = "测试",
            description = "配置",
            enabled = false,
            segmentOverrides = mapOf(
                "base" to "  first\nsecond\n", "core" to "", "memory" to "inactive",
                "terminal_env" to "  pinned workspace\n", "openviking_soul" to "",
            ),
            author = "作者",
            createdAt = 2L,
        )
        val expected = PromptPresetCodec.Result.Ok(preset)
        assertEquals(expected, PromptPresetCodec.decode(PromptPresetCodec.encode(preset)))
        assertEquals(expected, PromptPresetCodec.decode(preset.toJson().toString().toByteArray()))
        assertEquals(3, preset.toJson().getInt("schema"))
        assertFalse(preset.toJson().has("tool_mode"))
    }

    @Test
    fun legacyPresetKeepsBaseAndIgnoresDeprecatedFields() {
        val json = JSONObject("""{"schema":2,"name":"legacy","base_system_prompt":"old","mode":[],"tool_mode":true,"allowed_tools":{}}""")
        assertEquals(PromptPreset("legacy", segmentOverrides = mapOf("base" to "old")), PromptPreset.fromJson(json))
        assertEquals(PromptPreset("legacy", enabled = false), PromptPreset.fromJson(json.put("base_system_prompt", " ")))
    }
}
