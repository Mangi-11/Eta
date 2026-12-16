package io.github.mangi.eta.agent.accessibility

import android.os.SystemClock
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * 基于无障碍界面事件静默期的自适应收敛参数。
 *
 * 相比固定 `Thread.sleep`，简单切换在界面静默后更快返回，
 * 而复杂页面转场会自动等到变更停止（受 [maxWaitMs] 封顶，避免视频/计时器等常驻刷新拖慢节奏）。
 */
internal data class UiSettleProfile(
    val minWaitMs: Long,
    val firstEventWaitMs: Long,
    val quietWindowMs: Long,
    val maxWaitMs: Long,
) {
    companion object {
        val TAP = UiSettleProfile(
            minWaitMs = 60L,
            firstEventWaitMs = 180L,
            quietWindowMs = 110L,
            maxWaitMs = 480L,
        )
        val SWIPE = UiSettleProfile(
            minWaitMs = 140L,
            firstEventWaitMs = 260L,
            quietWindowMs = 140L,
            maxWaitMs = 650L,
        )
        val INPUT = UiSettleProfile(
            minWaitMs = 60L,
            firstEventWaitMs = 200L,
            quietWindowMs = 100L,
            maxWaitMs = 420L,
        )
        val DEFAULT = UiSettleProfile(
            minWaitMs = 60L,
            firstEventWaitMs = 160L,
            quietWindowMs = 90L,
            maxWaitMs = 300L,
        )

        fun forTool(tool: String): UiSettleProfile = when (tool) {
            "tap", "long_press", "press_key" -> TAP
            "swipe" -> SWIPE
            "input_text", "replace_text" -> INPUT
            else -> DEFAULT
        }
    }
}

/**
 * 追踪界面变更事件序列并在动作后等待界面收敛。
 */
internal class UiSettleGate(
    private val clockMs: () -> Long = SystemClock::elapsedRealtime,
) {
    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private var sequence = 0L
    private var lastEventAtMs = 0L

    fun currentSequence(): Long = lock.withLock { sequence }

    fun recordActivity(nowMs: Long = clockMs()) {
        lock.withLock {
            sequence++
            lastEventAtMs = nowMs
            changed.signalAll()
        }
    }

    /**
     * 等待界面在 [sinceSequence] 之后完成变更并进入静默期。
     *
     * 为避免长按等耗时手势中段出现的无关刷新（如倒计时）提前满足静默条件，
     * 仅将早于进入收敛期 [RECENT_EVENT_WINDOW_MS] 以内的事件视为本次动作触发的新变更。
     */
    fun awaitSettled(
        sinceSequence: Long,
        profile: UiSettleProfile,
    ): Long {
        val startedAt = clockMs()
        val recentThreshold = startedAt - RECENT_EVENT_WINDOW_MS
        val minDeadline = startedAt + profile.minWaitMs
        val firstEventDeadline = startedAt + profile.firstEventWaitMs
        val maxDeadline = startedAt + profile.maxWaitMs

        lock.withLock {
            while (true) {
                if (Thread.currentThread().isInterrupted) {
                    return (clockMs() - startedAt).coerceAtLeast(0L)
                }
                val now = clockMs()
                if (now >= maxDeadline) {
                    return (now - startedAt).coerceAtLeast(0L)
                }
                val hasFreshActivity = sequence > sinceSequence && lastEventAtMs >= recentThreshold
                val waitMs = if (!hasFreshActivity) {
                    val target = maxOf(minDeadline, firstEventDeadline)
                    if (now >= target) {
                        return (now - startedAt).coerceAtLeast(0L)
                    }
                    minOf(target - now, maxDeadline - now)
                } else {
                    val quietDeadline = lastEventAtMs + profile.quietWindowMs
                    val target = maxOf(minDeadline, quietDeadline)
                    if (now >= target) {
                        return (now - startedAt).coerceAtLeast(0L)
                    }
                    minOf(target - now, maxDeadline - now)
                }
                if (waitMs <= 0L) {
                    return (clockMs() - startedAt).coerceAtLeast(0L)
                }
                try {
                    changed.await(waitMs, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return (clockMs() - startedAt).coerceAtLeast(0L)
                }
            }
        }
    }

    companion object {
        private const val RECENT_EVENT_WINDOW_MS = 80L
    }
}
