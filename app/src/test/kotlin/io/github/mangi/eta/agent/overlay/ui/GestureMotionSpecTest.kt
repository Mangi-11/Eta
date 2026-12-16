package io.github.mangi.eta.agent.overlay.ui

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GestureMotionSpecTest {

    @After
    fun tearDown() {
        GestureIndicator.clearAll()
    }

    @Test
    fun swipeKinematicsSyncsLinearHeadAndRetractsTailOnLiftOff() {
        val moveMs = 400
        val moveFraction = moveMs.toFloat() / (moveMs + GestureMotionSpec.SWIPE_RELEASE_MS)

        val midMotion = GestureMotionSpec.resolveSwipeKinematics(
            t = moveFraction * 0.5f,
            moveDurationMs = moveMs,
            isScrollAction = false,
        )
        assertEquals(0.5f, midMotion.head, 0.01f)
        assertTrue("彗尾必须始终落后于头部", midMotion.tail < midMotion.head)
        assertEquals(1f, midMotion.liftFade, 0.001f)

        val endOfMotion = GestureMotionSpec.resolveSwipeKinematics(
            t = moveFraction,
            moveDurationMs = moveMs,
            isScrollAction = false,
        )
        assertEquals(1f, endOfMotion.head, 0.01f)
        assertTrue("滑动刚到终点时仍保留可见彗尾", endOfMotion.tail < 0.7f)

        val midLift = GestureMotionSpec.resolveSwipeKinematics(
            t = moveFraction + (1f - moveFraction) * 0.5f,
            moveDurationMs = moveMs,
            isScrollAction = false,
        )
        assertEquals(1f, midLift.head, 0.001f)
        assertTrue("离手期间尾部应向终点收束", midLift.tail > endOfMotion.tail)
        assertTrue("离手期间透明度应自然衰减", midLift.liftFade in 0.05f..0.8f)

        val finished = GestureMotionSpec.resolveSwipeKinematics(
            t = 1f,
            moveDurationMs = moveMs,
            isScrollAction = false,
        )
        assertEquals(1f, finished.head, 0.001f)
        assertEquals(1f, finished.tail, 0.001f)
        assertEquals(0f, finished.liftFade, 0.001f)
    }

    @Test
    fun scrollNodeActionUsesSmoothEaseOutCurve() {
        val moveMs = GestureMotionSpec.NODE_ACTION_SCROLL_MS
        val moveFraction = moveMs.toFloat() / (moveMs + GestureMotionSpec.SWIPE_RELEASE_MS)
        val half = GestureMotionSpec.resolveSwipeKinematics(
            t = moveFraction * 0.5f,
            moveDurationMs = moveMs,
            isScrollAction = true,
        )
        assertTrue("节点滚动采用 easeOutCubic，中点进度应快于线性 0.5", half.head > 0.75f)
    }

    @Test
    fun swipeStartsVisibleOnFirstFrameAndPrunesByMonotonicClock() {
        val frame0 = GestureMotionSpec.resolveSwipeKinematics(
            t = 0f,
            moveDurationMs = 300,
            isScrollAction = false,
        )
        assertTrue("首帧 enter 必须立即可见，避免起笔丢帧", frame0.enter >= 0.5f)
        assertEquals(1f, frame0.liftFade, 0.001f)

        GestureIndicator.clearAll()
        val t0 = 1_000_000_000L
        val tap = OverlayGestureCue.Tap(id = 10L, x = 100f, y = 200f, startedAtNanos = t0)
        val swipe = OverlayGestureCue.Swipe(
            id = 11L, startX = 100f, startY = 800f, endX = 100f, endY = 200f,
            moveDurationMs = 400, startedAtNanos = t0,
        )
        GestureIndicator.enqueueForStage(tap)
        GestureIndicator.enqueueForStage(swipe)

        // 400ms 后短点击已过期被回收，620ms 的滑动仍存活
        GestureIndicator.pruneExpired(t0 + 400_000_000L)
        assertEquals(listOf(11L), GestureIndicator.activeCues.value.map { it.id })

        // 650ms 后全部清理
        GestureIndicator.pruneExpired(t0 + 650_000_000L)
        assertTrue(GestureIndicator.activeCues.value.isEmpty())
    }

    @Test
    fun stageQueueCapsConcurrencyAndRemovesCompletedCuesCleanly() {
        GestureIndicator.clearAll()
        repeat(6) { i ->
            GestureIndicator.enqueueForStage(
                OverlayGestureCue.Tap(id = (i + 1).toLong(), x = i * 10f, y = i * 20f),
            )
        }
        val active = GestureIndicator.activeCues.value
        assertEquals(GestureMotionSpec.MAX_CONCURRENT_CUES, active.size)
        assertEquals(listOf(3L, 4L, 5L, 6L), active.map { it.id })

        GestureIndicator.completeCue(4L)
        assertEquals(listOf(3L, 5L, 6L), GestureIndicator.activeCues.value.map { it.id })
    }
}
