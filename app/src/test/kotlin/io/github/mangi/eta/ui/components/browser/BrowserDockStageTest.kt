package io.github.mangi.eta.ui.components.browser

import io.github.mangi.eta.agent.browser.BrowserSessionSnapshot
import org.junit.Assert.assertEquals
import org.junit.Test

class BrowserDockStageTest {

    @Test
    fun hiddenWhenNoPageOrCompanionPaneOrUnusedInNewTurn() {
        assertEquals(
            BrowserDockMode.Hidden,
            resolveBrowserDockMode(
                snapshot = BrowserSessionSnapshot(available = false),
                isStreaming = true,
                activeInCurrentTurn = true,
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
                activeInCurrentTurn = true,
                userPreference = BrowserDockUserPreference.Auto,
                yieldedToReply = false,
                postTurnSettling = false,
                isKeyboardVisible = false,
                hasInputDeckConflict = false,
                suppressedByCompanionPane = true,
            ),
        )
        // 多轮热保留期间，若新一轮纯文字对话没有触发浏览器工具，不得误弹出上一轮网页。
        assertEquals(
            BrowserDockMode.Hidden,
            resolveBrowserDockMode(
                snapshot = BrowserSessionSnapshot(available = true, isAgentActive = false),
                isStreaming = true,
                activeInCurrentTurn = false,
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
    fun staysSteadilyExpandedAcrossThinkingGapsAndYieldsToKeyboardOrInputDeck() {
        val thinkingGap = BrowserSessionSnapshot(available = true, isAgentActive = false)
        assertEquals(
            BrowserDockMode.ExpandedStage,
            resolveBrowserDockMode(
                snapshot = thinkingGap,
                isStreaming = true,
                activeInCurrentTurn = true,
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
                activeInCurrentTurn = true,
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
                activeInCurrentTurn = true,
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
                activeInCurrentTurn = true,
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
                activeInCurrentTurn = true,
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
                activeInCurrentTurn = true,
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
                activeInCurrentTurn = false,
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
                activeInCurrentTurn = false,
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
                activeInCurrentTurn = true,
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
