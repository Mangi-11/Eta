package io.github.mangi.eta.hook.system

import io.github.mangi.eta.config.AssistantControlProtocol
import io.github.mangi.eta.config.PowerAssistantTarget
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.core.ModuleConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantBindingTest {
    @Test
    fun `OEM target has no managed assistant binding`() {
        assertNull(assistantBindingFor(PowerAssistantTarget.OEM))
        assertFalse(
            shouldConfigureAssistant(
                autoConfigEnabled = true,
                target = PowerAssistantTarget.OEM,
            ),
        )
    }

    @Test
    fun `Gemini and Eta use their own packages and components`() {
        val gemini = requireNotNull(assistantBindingFor(PowerAssistantTarget.GEMINI))
        val eta = requireNotNull(assistantBindingFor(PowerAssistantTarget.ETA))

        assertEquals(ModuleConfig.GOOGLE_PACKAGE, gemini.packageName)
        assertEquals(ModuleConfig.GOOGLE_ASSISTANT_COMPONENT, gemini.componentName)
        assertEquals(ModuleConfig.ETA_PACKAGE, eta.packageName)
        assertEquals(ModuleConfig.ETA_VOICE_INTERACTION_COMPONENT, eta.componentName)
        assertEquals(
            flattenToShortComponentName(ModuleConfig.ETA_VOICE_INTERACTION_COMPONENT),
            eta.shortComponentName,
        )
        assertEquals(ModuleConfig.GOOGLE_ASSISTANT_COMPONENT, gemini.shortComponentName)
        assertEquals(
            "io.github.mangi.eta/.agent.voice.EtaVoiceInteractionService",
            flattenToShortComponentName(
                "io.github.mangi.eta/io.github.mangi.eta.agent.voice.EtaVoiceInteractionService",
            ),
        )
        assertEquals(
            "io.github.mangi.eta.debug/io.github.mangi.eta.agent.voice.EtaVoiceInteractionService",
            flattenToShortComponentName(
                "io.github.mangi.eta.debug/io.github.mangi.eta.agent.voice.EtaVoiceInteractionService",
            ),
        )
        assertTrue(
            isSameComponentName(
                "io.github.mangi.eta/io.github.mangi.eta.agent.voice.EtaVoiceInteractionService",
                "io.github.mangi.eta/.agent.voice.EtaVoiceInteractionService",
            ),
        )
        assertTrue(
            isSameComponentName(
                eta.componentName,
                eta.shortComponentName,
            ),
        )
        assertFalse(
            isSameComponentName(
                eta.componentName,
                gemini.componentName,
            ),
        )
    }

    @Test
    fun `automatic configuration requires enabled switch and unchanged target`() {
        assertTrue(
            isAssistantConfigurationCurrent(
                autoConfigEnabled = true,
                expectedTarget = PowerAssistantTarget.GEMINI,
                currentTarget = PowerAssistantTarget.GEMINI,
            ),
        )
        assertFalse(
            isAssistantConfigurationCurrent(
                autoConfigEnabled = false,
                expectedTarget = PowerAssistantTarget.GEMINI,
                currentTarget = PowerAssistantTarget.GEMINI,
            ),
        )
        assertFalse(
            isAssistantConfigurationCurrent(
                autoConfigEnabled = true,
                expectedTarget = PowerAssistantTarget.GEMINI,
                currentTarget = PowerAssistantTarget.ETA,
            ),
        )
    }

    @Test
    fun `selection action requires auto config before configuring managed targets or restoring OEM`() {
        assertEquals(
            AssistantSelectionAction.CONFIGURE_MANAGED,
            assistantSelectionAction(true, PowerAssistantTarget.GEMINI),
        )
        assertEquals(
            AssistantSelectionAction.CONFIGURE_MANAGED,
            assistantSelectionAction(true, PowerAssistantTarget.ETA),
        )
        assertEquals(
            AssistantSelectionAction.RESTORE_OEM,
            assistantSelectionAction(true, PowerAssistantTarget.OEM),
        )
        assertEquals(
            AssistantSelectionAction.NONE,
            assistantSelectionAction(false, PowerAssistantTarget.GEMINI),
        )
        assertEquals(
            AssistantSelectionAction.NONE,
            assistantSelectionAction(false, PowerAssistantTarget.ETA),
        )
        // 关闭自动设置默认助理时，即便目标为系统默认也不得清空用户手动配置的助理（如 Google）。
        assertEquals(
            AssistantSelectionAction.NONE,
            assistantSelectionAction(false, PowerAssistantTarget.OEM),
        )
    }

    @Test
    fun `default assistant preferences do not mutate system default assistant`() {
        val defaultAutoConfig = Prefs.Keys.BOOLEAN_DEFAULTS.getValue(Prefs.Keys.ASSISTANT_AUTO_CONFIG)
        val defaultTarget = PowerAssistantTarget.resolve(
            persistedValue = null,
            legacyPowerKeyTakeover = Prefs.Keys.BOOLEAN_DEFAULTS.getValue(Prefs.Keys.POWER_KEY_TAKEOVER),
        )
        assertFalse(defaultAutoConfig)
        assertEquals(PowerAssistantTarget.OEM, defaultTarget)
        assertEquals(
            AssistantSelectionAction.NONE,
            assistantSelectionAction(defaultAutoConfig, defaultTarget),
        )
    }

    @Test
    fun `configuration coordinator coalesces overlapping switches into a trailing resync`() {
        val coordinator = AssistantConfigurationCoordinator()

        assertTrue(coordinator.tryBegin(0))
        // 并发请求同一用户不会并行执行，但会标记结束后需要追平最新选择
        assertFalse(coordinator.tryBegin(0))
        assertFalse(coordinator.tryBegin(0))
        // 其他用户互不阻塞
        assertTrue(coordinator.tryBegin(10))
        assertFalse(coordinator.finish(10))

        assertTrue(coordinator.finish(0))
        assertTrue(coordinator.tryBegin(0))
        assertFalse(coordinator.finish(0))
    }

    @Test
    fun `assistant setting guard rewrites only xiaoai overwrites while auto config is enabled`() {
        val etaShortComponent = requireNotNull(assistantBindingFor(PowerAssistantTarget.ETA)).shortComponentName
        assertEquals(
            etaShortComponent,
            rewriteManagedAssistantSettingIfOverwritten(
                autoConfigEnabled = true,
                target = PowerAssistantTarget.ETA,
                key = ModuleConfig.SECURE_VOICE_INTERACTION_SERVICE,
                value = "com.miui.voiceassist/com.xiaomi.voiceassistant.AssistInteractionService",
            ),
        )
        assertNull(
            rewriteManagedAssistantSettingIfOverwritten(
                autoConfigEnabled = false,
                target = PowerAssistantTarget.ETA,
                key = ModuleConfig.SECURE_VOICE_INTERACTION_SERVICE,
                value = "com.miui.voiceassist/com.xiaomi.voiceassistant.AssistInteractionService",
            ),
        )
        assertNull(
            rewriteManagedAssistantSettingIfOverwritten(
                autoConfigEnabled = true,
                target = PowerAssistantTarget.OEM,
                key = ModuleConfig.SECURE_VOICE_INTERACTION_SERVICE,
                value = "com.miui.voiceassist/com.xiaomi.voiceassistant.AssistInteractionService",
            ),
        )
        assertNull(
            rewriteManagedAssistantSettingIfOverwritten(
                autoConfigEnabled = true,
                target = PowerAssistantTarget.ETA,
                key = ModuleConfig.SECURE_VOICE_INTERACTION_SERVICE,
                value = "com.google.android.googlequicksearchbox/com.google.android.voiceinteraction.GsaVoiceInteractionService",
            ),
        )
        assertNull(
            rewriteManagedAssistantSettingIfOverwritten(
                autoConfigEnabled = true,
                target = PowerAssistantTarget.ETA,
                key = ModuleConfig.SECURE_VOICE_INTERACTION_SERVICE,
                value = etaShortComponent,
            ),
        )
    }

    @Test
    fun `assistant control protocol validates sender uid, order, version, and target`() {
        assertEquals(PowerAssistantTarget.ETA, AssistantControlProtocol.parseTarget("eta"))
        assertEquals(PowerAssistantTarget.GEMINI, AssistantControlProtocol.parseTarget("gemini"))
        assertEquals(PowerAssistantTarget.OEM, AssistantControlProtocol.parseTarget("oem"))
        assertNull(AssistantControlProtocol.parseTarget("unknown"))
        assertNull(AssistantControlProtocol.parseTarget(null))

        assertTrue(
            AssistantControlProtocol.isRequestValid(
                action = AssistantControlProtocol.ACTION_SYNC_SELECTION,
                ordered = true,
                protocolVersion = AssistantControlProtocol.VERSION,
                senderUid = 10444,
                appUid = 10444,
                target = PowerAssistantTarget.GEMINI,
            ),
        )
        assertFalse(
            AssistantControlProtocol.isRequestValid(
                action = "wrong.action",
                ordered = true,
                protocolVersion = AssistantControlProtocol.VERSION,
                senderUid = 10444,
                appUid = 10444,
                target = PowerAssistantTarget.GEMINI,
            ),
        )
        assertFalse(
            AssistantControlProtocol.isRequestValid(
                action = AssistantControlProtocol.ACTION_SYNC_SELECTION,
                ordered = false,
                protocolVersion = AssistantControlProtocol.VERSION,
                senderUid = 10444,
                appUid = 10444,
                target = PowerAssistantTarget.GEMINI,
            ),
        )
        assertFalse(
            AssistantControlProtocol.isRequestValid(
                action = AssistantControlProtocol.ACTION_SYNC_SELECTION,
                ordered = true,
                protocolVersion = AssistantControlProtocol.VERSION + 1,
                senderUid = 10444,
                appUid = 10444,
                target = PowerAssistantTarget.GEMINI,
            ),
        )
        assertFalse(
            AssistantControlProtocol.isRequestValid(
                action = AssistantControlProtocol.ACTION_SYNC_SELECTION,
                ordered = true,
                protocolVersion = AssistantControlProtocol.VERSION,
                senderUid = 10001,
                appUid = 10444,
                target = PowerAssistantTarget.GEMINI,
            ),
        )
        assertFalse(
            AssistantControlProtocol.isRequestValid(
                action = AssistantControlProtocol.ACTION_SYNC_SELECTION,
                ordered = true,
                protocolVersion = AssistantControlProtocol.VERSION,
                senderUid = -1,
                appUid = -1,
                target = PowerAssistantTarget.GEMINI,
            ),
        )
        assertFalse(
            AssistantControlProtocol.isRequestValid(
                action = AssistantControlProtocol.ACTION_SYNC_SELECTION,
                ordered = true,
                protocolVersion = AssistantControlProtocol.VERSION,
                senderUid = 10444,
                appUid = 10444,
                target = null,
            ),
        )
    }
}
