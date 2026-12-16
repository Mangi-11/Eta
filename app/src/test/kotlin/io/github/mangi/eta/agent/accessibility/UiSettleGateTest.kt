package io.github.mangi.eta.agent.accessibility

import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertTrue
import org.junit.Test

class UiSettleGateTest {

    @Test
    fun settlesPromptlyAfterFastUiEventAndQuietWindow() {
        val startNanos = System.nanoTime()
        val gate = UiSettleGate { (System.nanoTime() - startNanos) / 1_000_000L }
        val anchor = gate.currentSequence()
        val profile = UiSettleProfile(
            minWaitMs = 30L,
            firstEventWaitMs = 200L,
            quietWindowMs = 60L,
            maxWaitMs = 400L,
        )
        val scheduler = Executors.newSingleThreadScheduledExecutor()
        try {
            scheduler.schedule({ gate.recordActivity() }, 20L, TimeUnit.MILLISECONDS)
            val elapsed = gate.awaitSettled(anchor, profile)
            assertTrue("应在首个事件 + 静默窗口后收敛，实际耗时=${elapsed}ms", elapsed in 70L..250L)
        } finally {
            scheduler.shutdownNow()
        }
    }

    @Test
    fun returnsAtFirstEventDeadlineWhenNoUiEventArrives() {
        val startNanos = System.nanoTime()
        val gate = UiSettleGate { (System.nanoTime() - startNanos) / 1_000_000L }
        val anchor = gate.currentSequence()
        val profile = UiSettleProfile(
            minWaitMs = 30L,
            firstEventWaitMs = 90L,
            quietWindowMs = 60L,
            maxWaitMs = 400L,
        )
        val elapsed = gate.awaitSettled(anchor, profile)
        assertTrue("无事件时应在 firstEventWaitMs 返回而非卡满 maxWaitMs，实际耗时=${elapsed}ms", elapsed in 80L..220L)
    }

    @Test
    fun continuousEventsAreCappedByMaxWaitMs() {
        val startNanos = System.nanoTime()
        val gate = UiSettleGate { (System.nanoTime() - startNanos) / 1_000_000L }
        val anchor = gate.currentSequence()
        val profile = UiSettleProfile(
            minWaitMs = 20L,
            firstEventWaitMs = 100L,
            quietWindowMs = 80L,
            maxWaitMs = 180L,
        )
        val scheduler = Executors.newSingleThreadScheduledExecutor()
        try {
            scheduler.scheduleAtFixedRate({ gate.recordActivity() }, 10L, 25L, TimeUnit.MILLISECONDS)
            val elapsed = gate.awaitSettled(anchor, profile)
            assertTrue("持续动画必须被 maxWaitMs 封顶，实际耗时=${elapsed}ms", elapsed in 170L..320L)
        } finally {
            scheduler.shutdownNow()
        }
    }

    @Test
    fun ignoresStaleEventRecordedLongBeforeAwaitStarted() {
        val realStart = System.nanoTime()
        val gate = UiSettleGate { 1_300L + (System.nanoTime() - realStart) / 1_000_000L }
        val anchor = gate.currentSequence()
        // 模拟长按中段发生的早期无关刷新（早于进入收敛期 250ms），不应绕过首次事件等待
        gate.recordActivity(nowMs = 1_050L)
        val profile = UiSettleProfile(
            minWaitMs = 20L,
            firstEventWaitMs = 100L,
            quietWindowMs = 40L,
            maxWaitMs = 300L,
        )
        val elapsed = gate.awaitSettled(anchor, profile)
        assertTrue("过早的旧事件不应绕过 firstEventWaitMs，实际耗时=${elapsed}ms", elapsed >= 90L)
    }

    @Test
    fun respectsThreadInterruptionImmediately() {
        val startNanos = System.nanoTime()
        val gate = UiSettleGate { (System.nanoTime() - startNanos) / 1_000_000L }
        val anchor = gate.currentSequence()
        val profile = UiSettleProfile(
            minWaitMs = 50L,
            firstEventWaitMs = 250L,
            quietWindowMs = 100L,
            maxWaitMs = 500L,
        )
        Thread.currentThread().interrupt()
        try {
            val elapsed = gate.awaitSettled(anchor, profile)
            assertTrue("中断状态应立即返回，实际耗时=${elapsed}ms", elapsed < 50L)
            assertTrue("中断标记必须保留", Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted()
        }
    }
}
