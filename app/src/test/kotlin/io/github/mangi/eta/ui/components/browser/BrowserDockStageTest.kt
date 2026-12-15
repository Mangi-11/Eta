package io.github.mangi.eta.ui.components.browser

import io.github.mangi.eta.agent.browser.BrowserSessionSnapshot
import org.junit.Assert.assertEquals
import org.junit.Test

class BrowserDockStageTest {

    @Test
    fun hiddenWhenNoPageOrCompanionPaneActive() {
        assertEquals(
            BrowserDockMode.Hidden,
            resolveBrowserDockMode(
                snapshot = BrowserSessionSnapshot(available = false),
                isStreaming = true,
                userPreference = BrowserDockUserPreference.Auto,
                yieldedToReply = false,
                postTurnSettling = false,
                isKeyboardVisible = false,
                hasInputDeckConflict = false,
                suppressedByCompanionPane = false,
            ),
        )
        assertEquals(
            BrowserDockMode.Hidden,
            resolveBrowserDockMode(
                snapshot = BrowserSessionSnapshot(available = true, isAgentActive = true),
                isStreaming = true,
                userPreference = BrowserDockUserPreference.Auto,
                yieldedToReply = false,
                postTurnSettling = false,
                isKeyboardVisible = false,
                hasInputDeckConflict = false,
                suppressedByCompanionPane = true,
            ),
        )
    }

    @Test
    fun staysSteadilyExpandedAcrossThinkingGapsAndYieldsToKeyboardOrInputDeck() {
        val thinkingGap = BrowserSessionSnapshot(available = true, isAgentActive = false)
        assertEquals(
            BrowserDockMode.ExpandedStage,
            resolveBrowserDockMode(
                snapshot = thinkingGap,
                isStreaming = true,
                userPreference = BrowserDockUserPreference.Auto,
                yieldedToReply = false,
                postTurnSettling = false,
                isKeyboardVisible = false,
                hasInputDeckConflict = false,
                suppressedByCompanionPane = false,
            ),
        )
        assertEquals(
            BrowserDockMode.MicroCapsule,
            resolveBrowserDockMode(
                snapshot = thinkingGap.copy(isAgentActive = true),
                isStreaming = true,
                userPreference = BrowserDockUserPreference.Auto,
                yieldedToReply = false,
                postTurnSettling = false,
                isKeyboardVisible = true,
                hasInputDeckConflict = false,
                suppressedByCompanionPane = false,
            ),
        )
        assertEquals(
            BrowserDockMode.MicroCapsule,
            resolveBrowserDockMode(
                snapshot = thinkingGap.copy(isAgentActive = true),
                isStreaming = true,
                userPreference = BrowserDockUserPreference.Auto,
                yieldedToReply = false,
                postTurnSettling = false,
                isKeyboardVisible = false,
                hasInputDeckConflict = true,
                suppressedByCompanionPane = false,
            ),
        )
    }

    @Test
    fun collapsesOnceWhenStreamingReplyTextAndAutoHidesAfterTurnEnds() {
        val idle = BrowserSessionSnapshot(available = true, isAgentActive = false)
        assertEquals(
            BrowserDockMode.MicroCapsule,
            resolveBrowserDockMode(
                snapshot = idle,
                isStreaming = true,
                userPreference = BrowserDockUserPreference.Auto,
                yieldedToReply = true,
                postTurnSettling = false,
                isKeyboardVisible = false,
                hasInputDeckConflict = false,
                suppressedByCompanionPane = false,
            ),
        )
        assertEquals(
            BrowserDockMode.MicroCapsule,
            resolveBrowserDockMode(
                snapshot = idle,
                isStreaming = false,
                userPreference = BrowserDockUserPreference.Auto,
                yieldedToReply = true,
                postTurnSettling = true,
                isKeyboardVisible = false,
                hasInputDeckConflict = false,
                suppressedByCompanionPane = false,
            ),
        )
        assertEquals(
            BrowserDockMode.Hidden,
            resolveBrowserDockMode(
                snapshot = idle,
                isStreaming = false,
                userPreference = BrowserDockUserPreference.Auto,
                yieldedToReply = false,
                postTurnSettling = false,
                isKeyboardVisible = false,
                hasInputDeckConflict = false,
                suppressedByCompanionPane = false,
            ),
        )
    }

    @Test
    fun staysVisibleForPendingDialogOrPinnedExpansionEvenAfterTurnEnds() {
        val idle = BrowserSessionSnapshot(available = true, isAgentActive = false)
        assertEquals(
            BrowserDockMode.ExpandedStage,
            resolveBrowserDockMode(
                snapshot = idle.copy(needsUserAttention = true),
                isStreaming = false,
                userPreference = BrowserDockUserPreference.Auto,
                yieldedToReply = true,
                postTurnSettling = false,
                isKeyboardVisible = false,
                hasInputDeckConflict = false,
                suppressedByCompanionPane = false,
            ),
        )
        assertEquals(
            BrowserDockMode.ExpandedStage,
            resolveBrowserDockMode(
                snapshot = idle,
                isStreaming = false,
                userPreference = BrowserDockUserPreference.Expanded,
                yieldedToReply = true,
                postTurnSettling = false,
                isKeyboardVisible = false,
                hasInputDeckConflict = false,
                suppressedByCompanionPane = false,
            ),
        )
        assertEquals(
            BrowserDockMode.Hidden,
            resolveBrowserDockMode(
                snapshot = idle,
                isStreaming = true,
                userPreference = BrowserDockUserPreference.Dismissed,
                yieldedToReply = false,
                postTurnSettling = false,
                isKeyboardVisible = false,
                hasInputDeckConflict = false,
                suppressedByCompanionPane = false,
            ),
        )
    }
}
