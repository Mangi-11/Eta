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
                userPreference = BrowserDockUserPreference.Auto,
                recentlyActive = true,
                isKeyboardVisible = false,
                hasInputDeckConflict = false,
                suppressedByCompanionPane = false,
            ),
        )
        assertEquals(
            BrowserDockMode.Hidden,
            resolveBrowserDockMode(
                snapshot = BrowserSessionSnapshot(available = true, isAgentActive = true),
                userPreference = BrowserDockUserPreference.Auto,
                recentlyActive = true,
                isKeyboardVisible = false,
                hasInputDeckConflict = false,
                suppressedByCompanionPane = true,
            ),
        )
    }

    @Test
    fun expandsAutomaticallyWhileAgentIsBrowsingAndYieldsToKeyboardOrInputDeck() {
        val active = BrowserSessionSnapshot(available = true, isAgentActive = true)
        assertEquals(
            BrowserDockMode.ExpandedStage,
            resolveBrowserDockMode(
                snapshot = active,
                userPreference = BrowserDockUserPreference.Auto,
                recentlyActive = true,
                isKeyboardVisible = false,
                hasInputDeckConflict = false,
                suppressedByCompanionPane = false,
            ),
        )
        assertEquals(
            BrowserDockMode.MicroCapsule,
            resolveBrowserDockMode(
                snapshot = active,
                userPreference = BrowserDockUserPreference.Auto,
                recentlyActive = true,
                isKeyboardVisible = true,
                hasInputDeckConflict = false,
                suppressedByCompanionPane = false,
            ),
        )
        assertEquals(
            BrowserDockMode.MicroCapsule,
            resolveBrowserDockMode(
                snapshot = active,
                userPreference = BrowserDockUserPreference.Auto,
                recentlyActive = true,
                isKeyboardVisible = false,
                hasInputDeckConflict = true,
                suppressedByCompanionPane = false,
            ),
        )
    }

    @Test
    fun collapsesToMicroCapsuleAfterIdleAndRespectsDismissedState() {
        val idle = BrowserSessionSnapshot(available = true, isAgentActive = false)
        assertEquals(
            BrowserDockMode.MicroCapsule,
            resolveBrowserDockMode(
                snapshot = idle,
                userPreference = BrowserDockUserPreference.Auto,
                recentlyActive = false,
                isKeyboardVisible = false,
                hasInputDeckConflict = false,
                suppressedByCompanionPane = false,
            ),
        )
        assertEquals(
            BrowserDockMode.Hidden,
            resolveBrowserDockMode(
                snapshot = idle,
                userPreference = BrowserDockUserPreference.Dismissed,
                recentlyActive = false,
                isKeyboardVisible = false,
                hasInputDeckConflict = false,
                suppressedByCompanionPane = false,
            ),
        )
        assertEquals(
            BrowserDockMode.ExpandedStage,
            resolveBrowserDockMode(
                snapshot = idle.copy(needsUserAttention = true),
                userPreference = BrowserDockUserPreference.Auto,
                recentlyActive = false,
                isKeyboardVisible = false,
                hasInputDeckConflict = false,
                suppressedByCompanionPane = false,
            ),
        )
    }
}
