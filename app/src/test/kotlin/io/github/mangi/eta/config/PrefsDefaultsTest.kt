package io.github.mangi.eta.config

import android.content.SharedPreferences
import io.github.mangi.eta.data.model.ReasoningEffort
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrefsDefaultsTest {
    @Test
    fun defaultsMatchRecommendedInitialSettings() {
        assertEquals(
            mapOf(
                Prefs.Keys.POWER_KEY_TAKEOVER to false,
                Prefs.Keys.ASSISTANT_AUTO_CONFIG to false,
                Prefs.Keys.GESTURE_BAR_CIRCLE_TO_SEARCH to true,
                Prefs.Keys.DOUBLE_FINGER_CIRCLE_TO_SEARCH to false,
                Prefs.Keys.AGENT_TERMINAL_TOOLS to true,
                Prefs.Keys.AGENT_BROWSER_TOOLS to true,
                Prefs.Keys.AGENT_DEVICE_DIRECT_TOOLS to true,
                Prefs.Keys.AGENT_DEVICE_SENSITIVE_READ_TOOLS to true,
                Prefs.Keys.AGENT_DEVICE_SENSITIVE_ACTION_TOOLS to true,
                Prefs.Keys.AGENT_AUTO_COMPACTION_ENABLED to true,
                Prefs.Keys.AGENT_SUBAGENT_ENABLED to true,
                Prefs.Keys.AGENT_VIRTUAL_DISPLAY_ENABLED to true,
                Prefs.Keys.AGENT_KEEP_SCREEN_ON_ENABLED to true,
                Prefs.Keys.AGENT_MIND_ENABLED to true,
                Prefs.Keys.AGENT_MIND_MULTI_SOURCE_ENABLED to true,
                Prefs.Keys.AGENT_MIND_PROACTIVE_NOTIFICATIONS_ENABLED to true,
            ),
            Prefs.Keys.BOOLEAN_DEFAULTS,
        )
        assertFalse(
            Prefs.Keys.BOOLEAN_DEFAULTS.containsKey(Prefs.Keys.POWER_KEY_ASSISTANT_TARGET),
        )
    }

    @Test
    fun localAgentKeysMatchRuntimeOwnedSettings() {
        assertEquals(
            setOf(
                Prefs.Keys.AGENT_TERMINAL_TOOLS,
                Prefs.Keys.AGENT_BROWSER_TOOLS,
                Prefs.Keys.AGENT_DEVICE_DIRECT_TOOLS,
                Prefs.Keys.AGENT_DEVICE_SENSITIVE_READ_TOOLS,
                Prefs.Keys.AGENT_DEVICE_SENSITIVE_ACTION_TOOLS,
                Prefs.Keys.AGENT_AUTO_COMPACTION_ENABLED,
                Prefs.Keys.AGENT_SUBAGENT_ENABLED,
                Prefs.Keys.AGENT_VIRTUAL_DISPLAY_ENABLED,
                Prefs.Keys.AGENT_KEEP_SCREEN_ON_ENABLED,
                Prefs.Keys.AGENT_MIND_ENABLED,
                Prefs.Keys.AGENT_MIND_MULTI_SOURCE_ENABLED,
                Prefs.Keys.AGENT_MIND_PROACTIVE_NOTIFICATIONS_ENABLED,
            ),
            Prefs.Keys.LOCAL_AGENT_KEYS,
        )
    }

    @Test
    fun defaultReasoningEffortParsesOffAndFallsBackFromMissingOrUnknownValues() {
        assertEquals(ReasoningEffort.DEFAULT, Prefs.defaultReasoningEffort(null))
        assertEquals(ReasoningEffort.DEFAULT, Prefs.defaultReasoningEffort(stringPreferences(null)))
        assertEquals(ReasoningEffort.OFF, Prefs.defaultReasoningEffort(stringPreferences("off")))
        assertEquals(ReasoningEffort.OFF, Prefs.defaultReasoningEffort(stringPreferences("none")))
        assertEquals(ReasoningEffort.DEFAULT, Prefs.defaultReasoningEffort(stringPreferences("unknown")))
        assertEquals(ReasoningEffort.LOW, Prefs.defaultReasoningEffort(stringPreferences("low")))
        assertEquals(ReasoningEffort.HIGH, Prefs.defaultReasoningEffort(stringPreferences("HIGH")))
        assertEquals(ReasoningEffort.MAX, Prefs.defaultReasoningEffort(stringPreferences("max")))
    }

    @Test
    fun liveAssistantSelectionOverridesStaleRemotePreferencesAndRespectsGraceWindow() {
        val staleRemote = mapPreferences(
            mapOf(
                Prefs.Keys.POWER_KEY_ASSISTANT_TARGET to PowerAssistantTarget.ETA.persistedValue,
                Prefs.Keys.ASSISTANT_AUTO_CONFIG to false,
            ),
        )
        try {
            Prefs.attachRemote(staleRemote)
            assertEquals(PowerAssistantTarget.ETA, Prefs.powerAssistantTarget())
            assertFalse(Prefs.isEnabled(Prefs.Keys.ASSISTANT_AUTO_CONFIG))

            Prefs.applyLiveAssistantSelection(
                target = PowerAssistantTarget.GEMINI,
                autoConfig = true,
                nowUptimeMs = 10_000L,
            )
            assertEquals(PowerAssistantTarget.GEMINI, Prefs.powerAssistantTarget())
            assertTrue(Prefs.isEnabled(Prefs.Keys.ASSISTANT_AUTO_CONFIG))

            // 防乱序窗口内到达的延迟 RemotePreferences 回调不能把最新直连切换顶回旧值。
            assertFalse(
                Prefs.onRemoteAssistantPreferenceChanged(
                    key = Prefs.Keys.POWER_KEY_ASSISTANT_TARGET,
                    nowUptimeMs = 10_500L,
                ),
            )
            assertEquals(PowerAssistantTarget.GEMINI, Prefs.powerAssistantTarget())

            // 窗口之后若框架推送恢复，则正常放开覆写回归 RemotePreferences 事实源。
            assertTrue(
                Prefs.onRemoteAssistantPreferenceChanged(
                    key = Prefs.Keys.POWER_KEY_ASSISTANT_TARGET,
                    nowUptimeMs = 13_000L,
                ),
            )
            assertEquals(PowerAssistantTarget.ETA, Prefs.powerAssistantTarget())
            assertTrue(Prefs.isEnabled(Prefs.Keys.ASSISTANT_AUTO_CONFIG))

            assertTrue(
                Prefs.onRemoteAssistantPreferenceChanged(
                    key = Prefs.Keys.ASSISTANT_AUTO_CONFIG,
                    nowUptimeMs = 13_000L,
                ),
            )
            assertFalse(Prefs.isEnabled(Prefs.Keys.ASSISTANT_AUTO_CONFIG))
        } finally {
            Prefs.attachRemote(null)
        }
    }

    private fun mapPreferences(values: Map<String, Any?>): SharedPreferences =
        Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(SharedPreferences::class.java),
        ) { proxy, method, arguments ->
            when (method.name) {
                "getString" -> values[arguments?.get(0) as String] as? String ?: arguments[1]
                "getBoolean" -> values[arguments?.get(0) as String] as? Boolean ?: arguments[1]
                "equals" -> proxy === arguments?.firstOrNull()
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "MapSharedPreferences"
                else -> error("Unexpected SharedPreferences method: ${method.name}")
            }
        } as SharedPreferences

    private fun stringPreferences(value: String?): SharedPreferences =
        Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(SharedPreferences::class.java),
        ) { proxy, method, arguments ->
            when (method.name) {
                "getString" -> {
                    val key = arguments?.get(0) as String
                    if (key == Prefs.Keys.AGENT_DEFAULT_REASONING_EFFORT) value else arguments[1]
                }
                "equals" -> proxy === arguments?.firstOrNull()
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "StringSharedPreferences"
                else -> error("Unexpected SharedPreferences method: ${method.name}")
            }
        } as SharedPreferences
}
