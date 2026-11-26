package io.github.mangi.eta.agent.runtime

import android.content.Context
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.runtime.AgentRuntimeService.WakeRejectReason
import io.github.mangi.eta.agent.runtime.AgentRuntimeService.WakeResult
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.agent.terminal.DetachedTask
import io.github.mangi.eta.agent.terminal.JobCompletionOutcome
import io.github.mangi.eta.agent.terminal.JobCompletionSink
import io.github.mangi.eta.agent.terminal.JobDelivery
import io.github.mangi.eta.data.db.EtaDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/** 终端宿主与 Runtime 间的串行决策边界；失败统一交给通知兜底。 */
internal class AgentJobWakeCoordinator(
    private val context: Context? = null,
    private val conversationExists: (String) -> Boolean = { id ->
        runBlocking(Dispatchers.IO) { EtaDatabase.get(requireNotNull(context)).conversationDao().conversationCount(id) > 0 }
    },
    private val injectIntoActiveRun: ((conversationId: String, notice: String) -> Boolean)? = null,
    private val wakeDetailed: ((AgentContinuationBaseStore.Base, notice: String) -> WakeResult)? = null,
    private val loadBase: (String) -> AgentContinuationBaseStore.Base? = { id ->
        AgentContinuationBaseStore.default(requireNotNull(context)).load(id)
    },
    private val wakeBudget: WakeBudget = PersistentWakeBudget(context),
    private val notice: (DetachedTask) -> String = { AgentJobNotice.build(it) },
    private val removeBase: (String) -> Unit = { id ->
        AgentContinuationBaseStore.default(requireNotNull(context)).remove(id)
    },
    private val retryDelaysMs: List<Long> = DEFAULT_RETRY_DELAYS_MS,
    private val sleep: (Long) -> Unit = Thread::sleep,
    private val canDeliver: (DetachedTask) -> Boolean = { true },
) : JobCompletionSink {
    interface WakeBudget {
        fun tryConsume(conversationId: String): Boolean
    }

    // 宿主落盘前的同一快照也可能重入；成功结果返回 true，避免重复降级通知。
    private val settlements = linkedMapOf<String, JobCompletionOutcome>()

    @Synchronized
    override fun onJobCompleted(task: DetachedTask): Boolean =
        onJobCompletedWithReason(task) == JobCompletionOutcome.Handled

    @Synchronized
    override fun onJobCompletedWithReason(task: DetachedTask): JobCompletionOutcome = runCatching {
        val conversationId = task.conversationId
        if (task.originRunId.isNullOrBlank() || conversationId.isNullOrBlank()) return JobCompletionOutcome.Fallback()
        if (task.delivery == JobDelivery.INLINE) return JobCompletionOutcome.Fallback()
        if (task.consumedAt != null || task.deliveryAttemptedAt != null) return JobCompletionOutcome.Fallback()
        if (!conversationExists(conversationId)) return deleted(conversationId)
        if (task.delivery == JobDelivery.QUIET || task.endReason == "root_unavailable") {
            return JobCompletionOutcome.Fallback()
        }
        settlements[task.id]?.let { return it }
        settlements[task.id] = JobCompletionOutcome.Fallback()
        if (settlements.size > MAX_SETTLEMENTS) settlements.remove(settlements.keys.first())
        val outcome = try {
            dispatch(task, conversationId)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            JobCompletionOutcome.Fallback()
        } catch (_: Exception) {
            failure()
        }
        settlements[task.id] = outcome
        outcome
    }.getOrElse {
        if (it is InterruptedException) {
            Thread.currentThread().interrupt()
            JobCompletionOutcome.Fallback()
        } else failure()
    }

    private fun dispatch(task: DetachedTask, conversationId: String): JobCompletionOutcome {
        if (!canDeliver(task)) return JobCompletionOutcome.Fallback()
        val text = notice(task)
        for (attempt in 0..retryDelaysMs.size) {
            if (Thread.currentThread().isInterrupted) return JobCompletionOutcome.Fallback()
            if (attempt > 0) {
                if (!conversationExists(conversationId)) return deleted(conversationId)
                if (!canDeliver(task)) return JobCompletionOutcome.Fallback()
            }
            val injected = injectIntoActiveRun?.invoke(conversationId, text)
                ?: AgentRuntimeService.deliverToActiveRun(conversationId, text, task.id)
            if (injected) return JobCompletionOutcome.Handled
            if (attempt == 0 && !wakeBudget.tryConsume(conversationId)) {
                return JobCompletionOutcome.Fallback(AppStrings.get(
                    R.string.job_wake_rejected_budget, "已连续唤醒 %1\$d 次，本次仅通知", MAX_CONSECUTIVE_JOB_WAKES,
                ))
            }
            val base = loadBase(conversationId)
            val reason = if (base == null) {
                AppStrings.get(R.string.job_wake_rejected_missing_base, "会话基座不可用，本次仅通知")
            } else {
                val result = wakeDetailed?.invoke(base, text)
                    ?: AgentRuntimeService.wakeForJobCompletionDetailed(requireNotNull(context), base, text, task.id)
                when (result) {
                    WakeResult.Accepted -> return JobCompletionOutcome.Handled
                    is WakeResult.Rejected -> {
                        if (result.reason !in RETRYABLE_REJECTIONS) return JobCompletionOutcome.Fallback(result.reason.userMessage)
                        result.reason.userMessage
                    }
                }
            }
            val delay = retryDelaysMs.getOrNull(attempt) ?: return JobCompletionOutcome.Fallback(reason)
            sleep(delay)
        }
        return JobCompletionOutcome.Fallback()
    }

    private fun deleted(conversationId: String): JobCompletionOutcome.Fallback {
        removeBase(conversationId)
        return JobCompletionOutcome.Fallback(AppStrings.get(R.string.job_wake_rejected_deleted, "原会话已删除，本次仅通知"))
    }

    private fun failure() = JobCompletionOutcome.Fallback(
        AppStrings.get(R.string.job_wake_rejected_error, "唤醒判定异常，本次仅通知"),
    )

    private class PersistentWakeBudget(private val context: Context?) : WakeBudget {
        override fun tryConsume(conversationId: String): Boolean =
            AgentConversationRuntimeStore.tryConsumeJobWake(requireNotNull(context), conversationId, MAX_CONSECUTIVE_JOB_WAKES)
    }

    companion object {
        const val MAX_CONSECUTIVE_JOB_WAKES = 8
        val DEFAULT_RETRY_DELAYS_MS = listOf(1_000L, 3_000L, 5_000L)
        private const val MAX_SETTLEMENTS = 256
        private val RETRYABLE_REJECTIONS = setOf(
            WakeRejectReason.STALE_BASE, WakeRejectReason.RUNTIME_BUSY, WakeRejectReason.DELIVERY_TIMEOUT,
        )
    }
}
