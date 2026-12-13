package io.github.mangi.eta.ui.app

import android.os.Bundle
import io.github.mangi.eta.EtaApp
import io.github.mangi.eta.data.datastore.SettingsDataStore
import io.github.mangi.eta.data.model.StartupConversationMode
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import io.github.mangi.eta.ui.state.AgentConversationStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = EtaApp::class, sdk = [36])
class StartupConversationPolicyTest {

    @Test
    fun freshLaunchFollowsConfiguredStartupConversationMode() {
        assertEquals(
            AgentConversationStore.InitialSelection.Blank,
            resolveStartupConversationSelection(
                savedSession = null,
                startupMode = StartupConversationMode.NEW_CONVERSATION,
            ),
        )
        assertEquals(
            AgentConversationStore.InitialSelection.Persisted,
            resolveStartupConversationSelection(
                savedSession = null,
                startupMode = StartupConversationMode.RESUME_LAST,
            ),
        )
    }

    @Test
    fun processDeathRestorationPreservesActiveConversationOrBlankDraft() {
        val activeSession = Bundle().apply {
            putString(AgentAppViewModel.KEY_SELECTED_CONVERSATION_ID, "conv-active")
        }
        assertEquals(
            AgentConversationStore.InitialSelection.Specific("conv-active"),
            resolveStartupConversationSelection(
                savedSession = activeSession,
                startupMode = StartupConversationMode.NEW_CONVERSATION,
            ),
        )
        assertEquals(
            AgentConversationStore.InitialSelection.Specific("conv-active"),
            resolveStartupConversationSelection(
                savedSession = activeSession,
                startupMode = StartupConversationMode.RESUME_LAST,
            ),
        )

        val blankSession = Bundle().apply {
            putString(AgentAppViewModel.KEY_SELECTED_CONVERSATION_ID, null)
        }
        assertEquals(
            AgentConversationStore.InitialSelection.Blank,
            resolveStartupConversationSelection(
                savedSession = blankSession,
                startupMode = StartupConversationMode.RESUME_LAST,
            ),
        )
    }

    @Test
    fun startupConversationModeRoundTripsThroughRepositoryWithoutClobberingOtherSettings() = runBlocking {
        val before = SettingsDataStore.settings()
        try {
            SettingsDataStore.updateSettings {
                it.copy(
                    selectedProviderId = "provider-keep",
                    selectedModelId = "model-keep",
                    memoryEnabled = false,
                )
            }
            RuntimeConfigRepository.setStartupConversationMode(StartupConversationMode.RESUME_LAST)

            assertEquals(
                StartupConversationMode.RESUME_LAST,
                RuntimeConfigRepository.startupConversationModeFlow().first(),
            )
            assertEquals(
                StartupConversationMode.RESUME_LAST,
                RuntimeConfigRepository.cachedStartupConversationMode(),
            )
            val after = SettingsDataStore.settings()
            assertEquals("provider-keep", after.selectedProviderId)
            assertEquals("model-keep", after.selectedModelId)
            assertEquals(false, after.memoryEnabled)
        } finally {
            SettingsDataStore.updateSettings { before }
        }
    }
}
