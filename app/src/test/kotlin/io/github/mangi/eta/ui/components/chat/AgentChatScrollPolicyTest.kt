package io.github.mangi.eta.ui.components.chat

import org.junit.Assert.assertFalse
import io.github.mangi.eta.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentChatScrollPolicyTest {
    @Test
    fun networkCompletionKeepsFollowingUntilRenderedTailSettles() {
        assertTrue(
            resolveBottomFollowEnabled(
                isStreaming = false,
                keepBottomAnchored = true,
                isUserDragging = false,
                isBottomSettling = true,
            )
        )
    }

    @Test
    fun draggingInterruptsCompletionFollowing() {
        assertFalse(
            resolveBottomFollowEnabled(
                isStreaming = false,
                keepBottomAnchored = true,
                isUserDragging = true,
                isBottomSettling = true,
            )
        )
    }

    @Test
    fun completionDoesNotPullReaderBackFromHistory() {
        assertFalse(
            resolveBottomFollowEnabled(
                isStreaming = false,
                keepBottomAnchored = false,
                isUserDragging = false,
                isBottomSettling = true,
            )
        )
    }

    @Test
    fun completedContentExpansionDoesNotFollowBottom() {
        assertFalse(
            resolveBottomFollowEnabled(
                isStreaming = false,
                keepBottomAnchored = true,
                isUserDragging = false,
            )
        )
    }

    @Test
    fun streamingTailGrowthFollowsBottom() {
        assertTrue(
            resolveBottomFollowEnabled(
                isStreaming = true,
                keepBottomAnchored = true,
                isUserDragging = false,
            )
        )
    }

    @Test
    fun completedConversationDoesNotJumpToInitialBottom() {
        assertFalse(
            shouldRequestInitialBottom(
                isStreaming = false,
                keepBottomAnchored = true,
                isUserDragging = false,
            )
        )
    }

    @Test
    fun streamingConversationRequestsInitialBottom() {
        assertTrue(
            shouldRequestInitialBottom(
                isStreaming = true,
                keepBottomAnchored = true,
                isUserDragging = false,
            )
        )
    }

    @Test
    fun contentGrowthDoesNotDisableBottomFollowing() {
        assertTrue(
            resolveKeepBottomAnchored(
                current = true,
                isUserDragging = false,
                isAtBottom = false,
            )
        )
    }

    @Test
    fun draggingAwayFromBottomDisablesFollowing() {
        assertFalse(
            resolveKeepBottomAnchored(
                current = true,
                isUserDragging = true,
                isAtBottom = false,
            )
        )
    }

    @Test
    fun reachingBottomEnablesFollowingAgain() {
        assertTrue(
            resolveKeepBottomAnchored(
                current = false,
                isUserDragging = false,
                isAtBottom = true,
            )
        )
    }

    @Test
    fun expandingContentSuppressesImmediateBottomReanchorUntilAnimationSettles() {
        assertFalse(
            resolveKeepBottomAnchored(
                current = false,
                isUserDragging = false,
                isAtBottom = true,
                suppressAutoReanchor = true,
            )
        )
        assertTrue(
            resolveKeepBottomAnchored(
                current = false,
                isUserDragging = true,
                isAtBottom = true,
                suppressAutoReanchor = true,
            )
        )
    }

    @Test
    fun growingTailOnlyScrollsByTheOverflowDistance() {
        assertEquals(
            BottomFollowDecision(scrollByPx = 24),
            resolveBottomFollowDecision(
                enabled = true,
                bottomItemIndex = 8,
                sentinelBottom = 1024,
                viewportEnd = 1000,
                lastVisibleIndex = 8,
            ),
        )
    }

    @Test
    fun largeAppendRequestsBottomOnlyWhenSentinelLeftTheViewport() {
        assertEquals(
            BottomFollowDecision(requestIndex = 8),
            resolveBottomFollowDecision(
                enabled = true,
                bottomItemIndex = 8,
                sentinelBottom = null,
                viewportEnd = 1000,
                lastVisibleIndex = 6,
            ),
        )
    }

    @Test
    fun disabledFollowingNeverMovesTheList() {
        assertEquals(
            BottomFollowDecision(),
            resolveBottomFollowDecision(
                enabled = false,
                bottomItemIndex = 8,
                sentinelBottom = 1100,
                viewportEnd = 1000,
                lastVisibleIndex = 8,
            ),
        )
    }

    @Test
    fun emptyChatGreetingDoesNotJumpWhenDeskContentHidesOrImeRises() {
        val withDeskContent = computeEmptyChatVerticalPlacement(
            viewportHeightPx = 1800,
            verticalPaddingPx = 60,
            headerHeightPx = 90,
            activeDeskContentHeightPx = 420,
        )
        val deskContentHidden = computeEmptyChatVerticalPlacement(
            viewportHeightPx = 1800,
            verticalPaddingPx = 60,
            headerHeightPx = 90,
            activeDeskContentHeightPx = 0,
        )
        assertEquals(withDeskContent.headerTop, deskContentHidden.headerTop)

        val viewportSamples = listOf(1800, 1600, 1300, 1100, 960, 840)
        val headerTops = viewportSamples.map { height ->
            computeEmptyChatVerticalPlacement(
                viewportHeightPx = height,
                verticalPaddingPx = 60,
                headerHeightPx = 90,
                activeDeskContentHeightPx = 0,
            ).headerTop
        }
        assertEquals(headerTops.sortedDescending(), headerTops)
        assertTrue(headerTops.first() > headerTops.last())
    }

    @Test
    fun emptyChatShortViewportClampsAndExtendsScrollableHeight() {
        val tightFit = computeEmptyChatVerticalPlacement(
            viewportHeightPx = 560,
            verticalPaddingPx = 36,
            headerHeightPx = 90,
            activeDeskContentHeightPx = 360,
        )
        assertEquals(560, tightFit.layoutHeight)
        assertTrue(tightFit.headerTop >= 36)
        assertTrue(tightFit.deskContentTop + 360 + 36 <= tightFit.layoutHeight)

        val overflow = computeEmptyChatVerticalPlacement(
            viewportHeightPx = 360,
            verticalPaddingPx = 36,
            headerHeightPx = 90,
            activeDeskContentHeightPx = 360,
        )
        assertEquals(36, overflow.headerTop)
        assertEquals(36 + 90 + 360 + 36, overflow.layoutHeight)
    }

    @Test
    fun homeGreetingCoversAllDayHoursWithoutPunctuationMismatch() {
        assertEquals(R.string.home_greeting_late_night, resolveHomeGreetingRes(2))
        assertEquals(R.string.home_greeting_late_night, resolveHomeGreetingRes(5))
        assertEquals(R.string.home_greeting_early_morning, resolveHomeGreetingRes(6))
        assertEquals(R.string.home_greeting_morning, resolveHomeGreetingRes(10))
        assertEquals(R.string.home_greeting_noon, resolveHomeGreetingRes(12))
        assertEquals(R.string.home_greeting_afternoon, resolveHomeGreetingRes(15))
        assertEquals(R.string.home_greeting_evening, resolveHomeGreetingRes(20))
        assertEquals(R.string.home_greeting_late_night, resolveHomeGreetingRes(23))
    }
}
