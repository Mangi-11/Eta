package io.github.mangi.eta.agent.prompt

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptCustomizationTest {
    @Test
    fun editsKeepEmptyOverridesAndRestoringDefaultRemovesOnlyThatSegment() {
        val segment = SystemPromptDefault(SystemPromptSegment.CORE, "core")
        val overrides = mapOf("terminal" to "inactive edit")
        val cleared = segment.updateOverride(overrides, "")
        assertEquals(mapOf("terminal" to "inactive edit", "core" to ""), cleared)
        assertEquals("core", segment.updateOverride(cleared, segment.text)["core"])
        assertEquals(overrides, segment.updateOverride(cleared, null))
        val blankBase = SystemPromptDefault(SystemPromptSegment.BASE, "")
        assertEquals("", blankBase.updateOverride(overrides, "")["base"])
    }

    @Test
    fun onlyChangedTextCreatesAnEditVersion() {
        val empty = PromptCustomization()
        val overrides = linkedMapOf("base" to "identity", "terminal" to "")
        val first = empty.edit(segmentOverrides = overrides, now = 1L)
        assertEquals(1, first.version)
        assertEquals(empty.segmentOverrides, first.history.single().segmentOverrides)
        val reordered = first.edit(enabled = true, segmentOverrides = overrides.toList().reversed().toMap(), now = 2L)
        assertEquals(first.revision, reordered.revision)
        assertEquals(first.version, reordered.version)
        assertEquals(first.history, reordered.history)
        assertEquals("", reordered.overrideFor(SystemPromptSegment.TERMINAL))
        assertEquals(null, first.overrideFor(SystemPromptSegment.TERMINAL))
        assertNotEquals(first.revision, reordered.edit(segmentOverrides = emptyMap()).revision)
    }

    @Test
    fun historyRoundTripsAndRestorePreservesDisabledAndEmptyStates() {
        val first = PromptCustomization().edit(segmentOverrides = mapOf("base" to "A", "core" to ""), now = 10L)
        val second = first.edit(enabled = true, segmentOverrides = mapOf("base" to "B"), now = 20L)
        val persisted = PromptCustomization.decode(second.toJson().toString())
        assertEquals(second, persisted)
        val restored = persisted.restore(persisted.history.first(), now = 30L)
        assertEquals(3, restored.version)
        assertEquals(first.segmentOverrides, restored.segmentOverrides)
        assertFalse(restored.enabled)
        assertTrue(restored.matches(persisted.history.first()))
        assertEquals(restored, restored.restore(persisted.history.first()))
        val reset = restored.resetToDefault(now = 40L)
        assertEquals(PromptCustomization(updatedAt = 40L), reset)
    }

    @Test
    fun retainsOnlyRecentHistoryAndClearingHistoryKeepsCurrentOverrides() {
        var profile = PromptCustomization()
        repeat(7) { index -> profile = profile.edit(segmentOverrides = mapOf("base" to "v$index")) }
        assertEquals(listOf(6, 5, 4, 3, 2), profile.history.map { it.version })
        val cleared = profile.clearHistory()
        assertEquals(0, cleared.version)
        assertTrue(cleared.history.isEmpty())
        assertEquals(profile.segmentOverrides, cleared.segmentOverrides)
    }

    @Test
    fun legacyBaseMigratesInCurrentProfileAndHistory() {
        val legacy = """{"enabled":true,"mode":"unknown","base":"旧身份","tool_mode":{},"allowed_tools":0,"history":[{"base_system_prompt":"old"}]}"""
        val profile = PromptCustomization.decode(legacy)
        assertEquals(mapOf("base" to "旧身份"), profile.segmentOverrides)
        assertEquals(mapOf("base" to "old"), profile.history.single().segmentOverrides)
        val explicit = PromptCustomization.fromJson(JSONObject(legacy).put("segment_overrides", JSONObject().put("base", "")))
        assertEquals(mapOf("base" to ""), explicit.segmentOverrides)
        assertTrue(PromptCustomization.decode("""{"base":" "}""").segmentOverrides.isEmpty())
        assertFalse(profile.toJson().has("mode"))
    }
}
