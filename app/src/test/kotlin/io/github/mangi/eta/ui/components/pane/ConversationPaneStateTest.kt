package io.github.mangi.eta.ui.components.pane

import androidx.compose.foundation.MutatePriority
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationPaneStateTest {
    @Test
    fun closingMidOpeningAnimationPreemptsAndSettlesClosed() = runBlocking {
        withTimeout(5_000) {
            val paneState = ConversationPaneState(initialOpen = false)
            paneState.updatePaneWidth(320f)
            val clock = TestFrameClock()

            // 模拟手势滑开或按钮打开动画尚未落稳，抽屉位于中途且仍在运行打开弹簧。
            val openJob = launch(clock, start = CoroutineStart.UNDISPATCHED) {
                paneState.open()
            }
            try {
                clock.send(0L)
                yield()
                clock.send(80_000_000L)
                yield()
                flushSnapshots()

                assertTrue(paneState.isOpen)
                assertTrue(paneState.isRevealed)
                assertTrue(paneState.offset in 1f..319f)

                // 动画中途点击对话调用 close()：立刻抢占并平滑收起，绝不被旧动画拉回 Open。
                val closeJob = launch(clock, start = CoroutineStart.UNDISPATCHED) {
                    paneState.close()
                }
                openJob.join()
                assertTrue(openJob.isCancelled)
                assertFalse(paneState.isOpen)

                var timeNanos = 96_000_000L
                repeat(120) {
                    if (closeJob.isCompleted) return@repeat
                    clock.send(timeNanos)
                    timeNanos += 16_000_000L
                    yield()
                }
                closeJob.join()
                flushSnapshots()

                assertFalse(paneState.isOpen)
                assertFalse(paneState.isRevealed)
                assertEquals(0f, paneState.offset, 0.5f)
            } finally {
                openJob.cancelAndJoin()
            }
        }
    }

    @Test
    fun interruptedOpeningResynchronizesClosedAndCanOpenAgain() = verifyInterruptedTransition(
        initialOpen = false,
        targetOpen = true,
    )

    @Test
    fun interruptedClosingResynchronizesOpenAndCanCloseAgain() = verifyInterruptedTransition(
        initialOpen = true,
        targetOpen = false,
    )

    @Test
    fun commandsBeforeFirstMeasurementApplyWhenWidthArrives() = runBlocking {
        val paneState = ConversationPaneState(initialOpen = false)
        assertFalse(paneState.isOpen)
        assertFalse(paneState.isRevealed)

        paneState.open()
        assertTrue(paneState.isOpen)
        assertTrue(paneState.isRevealed)

        paneState.updatePaneWidth(300f)
        assertTrue(paneState.isOpen)
        assertTrue(paneState.isRevealed)
        assertEquals(300f, paneState.offset, 0.5f)

        paneState.snapTo(false)
        assertFalse(paneState.isOpen)
        assertFalse(paneState.isRevealed)
        assertEquals(0f, paneState.offset, 0.5f)
    }

    @Test
    fun rowBackgroundHighlightInterpolatesPureAlphaWithoutDarkGrayFlash() {
        val midWhite = resolvePaneRowBackground(
            activeColor = Color.White,
            highlightAlpha = 0.5f,
            pressColor = Color.Black,
            pressAlpha = 0f,
        )
        assertEquals(1f, midWhite.red, 0.005f)
        assertEquals(1f, midWhite.green, 0.005f)
        assertEquals(1f, midWhite.blue, 0.005f)
        assertEquals(0.5f, midWhite.alpha, 0.005f)

        val transparentWhite = resolvePaneRowBackground(
            activeColor = Color.White,
            highlightAlpha = 0f,
            pressColor = Color.Black,
            pressAlpha = 0f,
        )
        assertEquals(0f, transparentWhite.alpha, 0.005f)

        val pressedIdle = resolvePaneRowBackground(
            activeColor = Color.White,
            highlightAlpha = 0f,
            pressColor = Color.Black,
            pressAlpha = 0.045f,
        )
        assertEquals(0f, pressedIdle.red, 0.005f)
        assertEquals(0.045f, pressedIdle.alpha, 0.005f)
    }

    private fun verifyInterruptedTransition(initialOpen: Boolean, targetOpen: Boolean) = runBlocking {
        withTimeout(5_000) {
            val paneState = ConversationPaneState(initialOpen = initialOpen)
            paneState.updatePaneWidth(320f)
            val initialAnchor = if (initialOpen) ConversationPaneAnchor.Open else ConversationPaneAnchor.Closed
            val clock = TestFrameClock()

            val animation = launch(clock, start = CoroutineStart.UNDISPATCHED) {
                if (targetOpen) paneState.open() else paneState.close()
            }
            try {
                clock.send(0L)
                yield()
                clock.send(50_000_000L)
                yield()
                flushSnapshots()
                assertTrue(paneState.offset in 1f..319f)

                paneState.dragState.anchoredDrag(dragPriority = MutatePriority.UserInput) {
                    dragTo(paneState.dragState.anchors.positionOf(initialAnchor))
                }
                animation.join()
                flushSnapshots()

                assertTrue(animation.isCancelled)
                assertEquals(initialOpen, paneState.isOpen)
                assertEquals(initialOpen, paneState.isRevealed)

                paneState.snapTo(targetOpen)
                flushSnapshots()
                assertEquals(targetOpen, paneState.isOpen)
                assertEquals(targetOpen, paneState.isRevealed)
            } finally {
                animation.cancelAndJoin()
            }
        }
    }

    private suspend fun flushSnapshots() {
        Snapshot.sendApplyNotifications()
        yield()
    }

    private class TestFrameClock : MonotonicFrameClock {
        private val frames = Channel<Long>(Channel.UNLIMITED)
        fun send(time: Long) { check(frames.trySend(time).isSuccess) }
        override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R = onFrame(frames.receive())
    }
}
