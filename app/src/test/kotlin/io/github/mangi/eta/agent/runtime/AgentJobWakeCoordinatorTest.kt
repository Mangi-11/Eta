package io.github.mangi.eta.agent.runtime

import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeWire
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.runtime.AgentRuntimeService.WakeRejectReason
import io.github.mangi.eta.agent.runtime.AgentRuntimeService.WakeResult
import io.github.mangi.eta.agent.terminal.BackgroundTerminalJobs
import io.github.mangi.eta.agent.terminal.JobCompletionOutcome
import io.github.mangi.eta.agent.terminal.DetachedTask
import io.github.mangi.eta.agent.terminal.JobDelivery
import io.github.mangi.eta.agent.terminal.TerminalEnvironment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentJobWakeCoordinatorTest {
    private class Fixture {
        var exists = true
        var active = false
        var budgetAvailable = true
        var hasBase = true
        var wakeRejection: WakeRejectReason? = null
        var nextRunId = "run"
        var onSleep: (Long) -> Unit = {}
        var mayDeliver = true
        var limit = Int.MAX_VALUE
        var throwOnExists = false
        var injections = 0
        var budgets = 0
        var loads = 0
        var wakes = 0
        var removals = 0
        val calls = mutableListOf<String>()
        val sleeps = mutableListOf<Long>()
        val loadedRunIds = mutableListOf<String>()
        val base = AgentContinuationBaseStore.Base("conversation", "run",
            AgentRuntimeWire.RunRequest("run", "原任务", AgentModelClient.ModelConfig(
                baseUrl = "", apiKey = "", model = "", systemPrompt = ""), emptyList()), null, emptyList(), 1)
        val coordinator = AgentJobWakeCoordinator(
            conversationExists = { calls += "exists"; if (throwOnExists) error("会话读取失败"); exists },
            injectIntoActiveRun = { _, _ -> calls += "inject"; injections++; active },
            wakeDetailed = { base, _ ->
                calls += "wake"
                loadedRunIds += base.runId
                wakes++
                wakeRejection?.let { WakeResult.Rejected(it) } ?: WakeResult.Accepted.also { active = true }
            },
            loadBase = { calls += "load"; loads++; base.copy(runId = nextRunId).takeIf { hasBase } },
            wakeBudget = object : AgentJobWakeCoordinator.WakeBudget {
                override fun tryConsume(conversationId: String): Boolean {
                    calls += "budget"
                    return budgets++ < limit && budgetAvailable
                }
            },
            notice = { "完成：${it.id}" }, removeBase = { removals++ },
            retryDelaysMs = listOf(1L, 3L, 5L),
            sleep = { sleeps += it; onSleep(it) },
            canDeliver = { mayDeliver },
        )
    }

    private fun task() = DetachedTask("job", 1, "随机标记", "printf done", "/tmp", "user",
        TerminalEnvironment.ANDROID, "/tmp/job.log", 1, commandTask = true,
        completedAt = 2, exitCode = 0, conversationId = "conversation", originRunId = "run")

    @Test fun missingOwnershipFallsBackWithoutSideEffects() {
        val f = Fixture()
        assertFalse(f.coordinator.onJobCompleted(task().copy(conversationId = null)))
        assertFalse(f.coordinator.onJobCompleted(task().copy(originRunId = null)))
        assertTrue(f.calls.isEmpty())
    }

    @Test fun inlineCompletionIsSilent() {
        val f = Fixture()
        assertFalse(f.coordinator.onJobCompleted(task().copy(delivery = JobDelivery.INLINE)))
        assertTrue(f.calls.isEmpty())
    }

    @Test fun consumedCompletionIsNotDelivered() {
        val f = Fixture()
        assertFalse(f.coordinator.onJobCompleted(task().copy(consumedAt = 3)))
        assertTrue(f.calls.isEmpty())
    }

    @Test fun alreadyAttemptedCompletionIsNotDelivered() {
        val f = Fixture()
        assertFalse(f.coordinator.onJobCompleted(task().copy(deliveryAttemptedAt = 3)))
        assertTrue(f.calls.isEmpty())
    }

    @Test fun deletedConversationRemovesItsBaseAndFallsBack() {
        val f = Fixture().apply { exists = false }
        assertFalse(f.coordinator.onJobCompleted(task()))
        assertEquals(1, f.removals)
        assertEquals(listOf("exists"), f.calls)
    }

    @Test fun quietCompletionUsesNotificationWithoutBudget() {
        val f = Fixture()
        assertFalse(f.coordinator.onJobCompleted(task().copy(delivery = JobDelivery.QUIET)))
        assertEquals(listOf("exists"), f.calls)
    }

    @Test fun missingRootFallsBackWithoutResumingAnActiveOrIdleConversation() {
        val f = Fixture().apply { active = true }
        assertFalse(f.coordinator.onJobCompleted(task().copy(identity = "root", endReason = "root_unavailable")))
        assertEquals(listOf("exists"), f.calls)
    }

    @Test fun activeInjectionDoesNotConsumeWakeBudgetAndDuplicateDoesNotReinject() {
        val f = Fixture().apply { active = true }
        assertTrue(f.coordinator.onJobCompleted(task()))
        assertTrue(f.coordinator.onJobCompleted(task()))
        assertEquals(1, f.injections)
        assertEquals(0, f.budgets)
        assertEquals(0, f.loads)
        assertEquals(0, f.wakes)
    }

    @Test fun exhaustedBudgetStopsBeforeLoadingBase() {
        val f = Fixture().apply { budgetAvailable = false }
        assertFalse(f.coordinator.onJobCompleted(task()))
        assertEquals(listOf("exists", "inject", "budget"), f.calls)
    }

    @Test fun exhaustedBudgetReportsItsFallbackReasonOnce() {
        val f = Fixture().apply { budgetAvailable = false }
        val first = f.coordinator.onJobCompletedWithReason(task())
        assertTrue(first is JobCompletionOutcome.Fallback)
        assertEquals("已连续唤醒 8 次，本次仅通知",
            (first as JobCompletionOutcome.Fallback).reason)
        val second = f.coordinator.onJobCompletedWithReason(task())
        assertEquals(first, second)
        assertEquals(1, f.budgets)
        assertEquals(0, f.loads)
        assertEquals(0, f.wakes)
    }

    @Test fun wakeRejectionIsReportedAsFallbackReason() {
        val f = Fixture().apply { wakeRejection = WakeRejectReason.INTERNAL_ERROR }
        val outcome = f.coordinator.onJobCompletedWithReason(task())
        assertTrue(outcome is JobCompletionOutcome.Fallback)
        assertEquals("后台唤醒异常，本次仅通知",
            (outcome as JobCompletionOutcome.Fallback).reason)
    }

    @Test fun missingBaseConsumesBudgetOnlyOnce() {
        val f = Fixture().apply { hasBase = false }
        repeat(2) { assertFalse(f.coordinator.onJobCompleted(task())) }
        assertEquals(1, f.budgets)
        assertEquals(4, f.loads)
        assertEquals(listOf(1L, 3L, 5L), f.sleeps)
        assertEquals(0, f.wakes)
    }

    @Test fun missingBaseIsRetriedAndUsesTheNewBase() {
        val f = Fixture().apply {
            hasBase = false
            onSleep = { hasBase = true; nextRunId = "progress-check" }
        }
        assertEquals(JobCompletionOutcome.Handled, f.coordinator.onJobCompletedWithReason(task()))
        assertEquals(listOf("progress-check"), f.loadedRunIds)
        assertEquals(2, f.loads)
        assertEquals(2, f.injections)
        assertEquals(1, f.budgets)
        assertEquals(listOf(1L), f.sleeps)
    }

    @Test fun staleBusyAndDeliveryTimeoutReloadTheLatestBaseWithoutAnotherBudgetCharge() {
        listOf(WakeRejectReason.STALE_BASE, WakeRejectReason.RUNTIME_BUSY, WakeRejectReason.DELIVERY_TIMEOUT)
            .forEach { reason ->
                val f = Fixture().apply {
                    wakeRejection = reason
                    onSleep = { wakeRejection = null; nextRunId = "latest-turn" }
                }
                assertEquals(reason.name, JobCompletionOutcome.Handled, f.coordinator.onJobCompletedWithReason(task()))
                assertEquals(listOf("run", "latest-turn"), f.loadedRunIds)
                assertEquals(1, f.budgets)
                assertEquals(2, f.injections)
                assertEquals(listOf(1L), f.sleeps)
            }
    }

    @Test fun retryInjectsIntoANewActiveTurnBeforeAttemptingAnotherWake() {
        val f = Fixture().apply {
            wakeRejection = WakeRejectReason.RUNTIME_BUSY
            onSleep = { active = true }
        }
        assertTrue(f.coordinator.onJobCompleted(task()))
        assertEquals(2, f.injections)
        assertEquals(1, f.loads)
        assertEquals(1, f.wakes)
        assertEquals(1, f.budgets)
    }

    @Test fun permanentRejectionsDoNotRetry() {
        listOf(WakeRejectReason.POLICY_DISABLED, WakeRejectReason.EXECUTION_SERVICE_REJECTED, WakeRejectReason.INTERNAL_ERROR)
            .forEach { reason ->
                val f = Fixture().apply { wakeRejection = reason }
                assertEquals(JobCompletionOutcome.Fallback(reason.userMessage), f.coordinator.onJobCompletedWithReason(task()))
                assertTrue(f.sleeps.isEmpty())
                assertEquals(1, f.wakes)
                assertEquals(1, f.budgets)
            }
    }

    @Test fun deletionAndConsumptionBothStopRetries() {
        val deleted = Fixture().apply {
            hasBase = false
            onSleep = { exists = false }
        }
        assertEquals(JobCompletionOutcome.Fallback("原会话已删除，本次仅通知"), deleted.coordinator.onJobCompletedWithReason(task()))
        assertEquals(1, deleted.removals)
        assertEquals(1, deleted.loads)
        val consumed = Fixture().apply {
            hasBase = false
            onSleep = { mayDeliver = false }
        }
        assertEquals(JobCompletionOutcome.Fallback(), consumed.coordinator.onJobCompletedWithReason(task()))
        assertEquals(1, consumed.loads)
        assertEquals(1, consumed.injections)
    }

    @Test fun interruptionStopsRetriesAndRestoresTheInterruptFlag() {
        val f = Fixture().apply {
            hasBase = false
            onSleep = { throw InterruptedException() }
        }
        try {
            assertFalse(f.coordinator.onJobCompleted(task()))
            assertTrue(Thread.currentThread().isInterrupted)
            assertEquals(1, f.loads)
            assertEquals(1, f.budgets)
        } finally {
            Thread.interrupted()
        }
    }

    @Test fun consecutiveWakeLimitIsEightAndNinthWakeFallsBack() {
        assertEquals(8, AgentJobWakeCoordinator.MAX_CONSECUTIVE_JOB_WAKES)
        val f = Fixture().apply { limit = AgentJobWakeCoordinator.MAX_CONSECUTIVE_JOB_WAKES }
        repeat(8) {
            f.active = false
            assertTrue(f.coordinator.onJobCompleted(task().copy(id = "job-$it")))
        }
        f.active = false
        assertFalse(f.coordinator.onJobCompleted(task().copy(id = "ninth")))
        assertEquals(8, f.wakes)
        assertTrue(f.sleeps.isEmpty())
    }

    @Test fun wakeSucceedsAfterBudgetAndBaseAndIsNotRepeated() {
        val f = Fixture()
        assertTrue(f.coordinator.onJobCompleted(task()))
        assertTrue(f.coordinator.onJobCompleted(task()))
        assertEquals(listOf("exists", "inject", "budget", "load", "wake", "exists"), f.calls)
        assertEquals(1, f.wakes)
    }

    @Test fun wakeFailureFallsBackWithoutRetryingTheSameTask() {
        val f = Fixture().apply { wakeRejection = WakeRejectReason.INTERNAL_ERROR }
        repeat(2) { assertFalse(f.coordinator.onJobCompleted(task())) }
        assertEquals(1, f.wakes)
        assertEquals(1, f.budgets)
    }

    @Test fun subsequentCompletionJoinsTheNewActiveRunWithoutAnotherWake() {
        val f = Fixture()
        assertTrue(f.coordinator.onJobCompleted(task()))
        assertTrue(f.coordinator.onJobCompleted(task().copy(id = "second")))
        assertEquals(1, f.wakes)
        assertEquals(1, f.budgets)
        assertEquals(2, f.injections)
    }

    @Test fun externalFailuresFallBackToNotification() {
        val f = Fixture().apply { throwOnExists = true }
        assertFalse(f.coordinator.onJobCompleted(task()))
        assertEquals(0, f.wakes)
    }

    @Test fun noticeIsStableBoundedAndKeepsIncrementalReadGuidance() {
        val completedTask = task().copy(
            command = "  printf\n done  " + "x".repeat(300), cwd = "路".repeat(2000), completedAt = 1_234_501L,
        )
        val output = BackgroundTerminalJobs.CompletionOutput("/android/private/job.log", "x".repeat(900) + "FINAL")
        val notice = AgentJobNotice.build(completedTask, output)
        assertEquals(notice, AgentJobNotice.build(completedTask, output))
        assertTrue(notice.startsWith("任务 job 的后台命令已完成\n退出码：0"))
        assertTrue(notice.length <= 1500)
        assertTrue(notice.endsWith("读取增量输出，不要轮询。"))
        assertTrue(notice.contains("`action=\"read\"`"))
        assertTrue(notice.contains("命令：printf done"))
        assertTrue(notice.contains("cwd："))
        assertTrue(notice.contains("delivery：wakeup"))
        assertTrue(notice.contains("耗时：1234500 毫秒"))
        assertTrue(notice.contains("output_path：/android/private/job.log"))
        assertTrue(notice.contains("FINAL"))
        assertFalse(notice.contains("x".repeat(360)))
        assertTrue(notice.contains("…"))
        assertTrue(AgentJobNotice.build(task().copy(endReason = "stopped")).contains("被停止"))
        assertTrue(AgentJobNotice.build(task().copy(exitCode = 7)).contains("已终止"))
        assertTrue(AgentJobNotice.build(task().copy(endReason = "timed_out")).contains("结束原因：timed_out"))
    }
}
