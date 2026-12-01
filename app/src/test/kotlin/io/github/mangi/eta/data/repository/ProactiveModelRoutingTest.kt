package io.github.mangi.eta.data.repository

import org.junit.Assert.assertTrue
import kotlinx.serialization.encodeToString
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.data.model.ModelReasoningCapabilities
import io.github.mangi.eta.data.model.ProactiveSettings
import io.github.mangi.eta.data.model.ProactiveTurnOrigin
import io.github.mangi.eta.data.model.ReasoningEffort
import io.github.mangi.eta.data.model.TaskModelBinding
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class ProactiveModelRoutingTest {
    private val primary = model("primary")
    private val cheap = model("cheap")
    private val override = model("override")
    private val enabled = mapOf("primary" to primary, "cheap" to cheap, "override" to override)

    @Test
    fun taskBindingsRoundTripAndSelectByOrigin() = runBlocking {
        val settings = ProactiveSettings(
            assistantChatModel = TaskModelBinding("chat"), heartbeatCheckModel = TaskModelBinding("cheap", "off"),
            feedDigestModel = TaskModelBinding("digest"), routineDefaultModel = TaskModelBinding("routine"),
        )
        val restored = Json.decodeFromString<ProactiveSettings>(Json.encodeToString(settings))
        assertEquals(settings, restored)
        assertEquals("chat", restored.bindingFor(ProactiveTurnOrigin.HUMAN).modelId)
        assertEquals("cheap", restored.bindingFor(ProactiveTurnOrigin.GOAL_CHECK).modelId)
        assertEquals("cheap", restored.bindingFor(ProactiveTurnOrigin.HEARTBEAT).modelId)
        assertEquals("digest", restored.bindingFor(ProactiveTurnOrigin.FEED).modelId)
        assertEquals("routine", restored.bindingFor(ProactiveTurnOrigin.ROUTINE).modelId)
        assertNull(restored.bindingFor(ProactiveTurnOrigin.BACKGROUND_JOB).modelId)
    }

    @Test
    fun explicitThenBoundThenDefaultUsesAvailableModelsAndNormalizesEffort() = runBlocking {
        val binding = TaskModelBinding("cheap", "off")
        val first = RuntimeConfigRepository.resolveProactiveModel(binding, "override", ReasoningEffort.HIGH,
            enabled::get) { error("fallback should not run") }
        assertEquals("override", first?.model)
        assertEquals(ReasoningEffort.LOW, first?.effectiveReasoningEffort)

        val second = RuntimeConfigRepository.resolveProactiveModel(binding, "disabled", null, enabled::get) { primary }
        assertEquals("cheap", second?.model)
        assertEquals(ReasoningEffort.OFF, second?.effectiveReasoningEffort)
        assertFalse(checkNotNull(second).thinkingEnabled)

        val fallback = RuntimeConfigRepository.resolveProactiveModel(TaskModelBinding("deleted"),
            null, null, enabled::get) { primary }
        assertEquals(primary, fallback)
        assertNull(RuntimeConfigRepository.resolveProactiveModel(TaskModelBinding(), null, null, enabled::get) { null })
    }

    @Test
    fun heartbeatDefaultsAndRoutesToItsBoundModelWithPrimaryFallback() = runBlocking {
        val legacy = Json.decodeFromString<ProactiveSettings>("{}")
        assertTrue(legacy.periodicHeartbeatEnabled)
        assertEquals(30, legacy.heartbeatIntervalMinutes)
        assertTrue(legacy.heartbeatSkipWhenBusy)
        val heartbeat = ProactiveTurnOrigin.HEARTBEAT
        for ((id, expected) in listOf("cheap" to cheap, "disabled" to primary, null to primary)) {
            val binding = legacy.copy(heartbeatCheckModel = TaskModelBinding(id)).bindingFor(heartbeat)
            assertEquals(expected, RuntimeConfigRepository.resolveProactiveModel(binding,
                null, null, enabled::get) { primary })
        }
    }

    private fun model(name: String) = AgentModelClient.ModelConfig(
        baseUrl = "https://example.invalid", apiKey = "fixture", model = name, systemPrompt = "",
        reasoningCapabilities = ModelReasoningCapabilities(supportedEfforts = listOf(ReasoningEffort.LOW), canDisable = true),
    )
}
