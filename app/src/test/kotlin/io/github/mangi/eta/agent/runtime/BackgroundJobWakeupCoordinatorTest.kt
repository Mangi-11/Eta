package io.github.mangi.eta.agent.runtime

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeWire
import io.github.mangi.eta.agent.runtime.ipc.AgentUiHandoffPayload
import io.github.mangi.eta.agent.terminal.DetachedTask
import io.github.mangi.eta.agent.terminal.TerminalEnvironment
import io.github.mangi.eta.ui.model.AgentChatHomeUiState
import io.github.mangi.eta.ui.model.UserMessageUi
import io.github.mangi.eta.ui.state.AgentPendingResultRecovery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundJobWakeupCoordinatorTest {

    @Test
    fun activeConversationReceivesNoticeViaSteerWithoutConsumingWakeBudget() {
        val steered = mutableListOf<Pair<String, String>>()
        val launched = mutableListOf<AgentRuntimeWire.RunRequest>()
        val coordinator = BackgroundJobWakeupCoordinator(
            deliverToActiveRun = { convId, notice ->
                steered += convId to notice
                BackgroundJobWakeupCoordinator.ActiveRunDelivery.DELIVERED
            },
            launchContinuation = { launched += it },
            maxConsecutiveWakes = 2,
        )
        coordinator.recordCompletedTurn("conv-1", chatRequest("run-1", "conv-1"), textResponse("已启动后台编译"))

        repeat(4) { idx ->
            assertTrue(
                coordinator.onTaskCompleted(
                    task = completedTask(id = "job_$idx", conversationId = "conv-1", exitCode = 0),
                    outputPath = "/tmp/job_$idx.log",
                    tailOutput = "BUILD SUCCESSFUL\n",
                    outputTruncated = false,
                ),
            )
        }

        assertEquals(4, steered.size)
        assertTrue(steered.first().second.contains("job_id: job_0"))
        assertTrue(steered.first().second.contains("BUILD SUCCESSFUL"))
        assertTrue(launched.isEmpty())
    }

    @Test
    fun idleConversationWakesWithSilentPromptSupplementAndInlineTailOutput() {
        val launched = mutableListOf<AgentRuntimeWire.RunRequest>()
        val coordinator = BackgroundJobWakeupCoordinator(
            deliverToActiveRun = { _, _ -> BackgroundJobWakeupCoordinator.ActiveRunDelivery.NO_ACTIVE_RUN },
            launchContinuation = { launched += it },
        )
        coordinator.recordCompletedTurn("conv-1", chatRequest("run-1", "conv-1"), textResponse("已在后台编译"))

        val triggered = coordinator.onTaskCompleted(
            task = completedTask(
                id = "job_build",
                conversationId = "conv-1",
                description = "Compile debug",
                exitCode = 1,
                startedAt = 1_000L,
                completedAt = 16_000L,
            ),
            outputPath = "/data/local/tmp/eta/daemon/job_build.log",
            tailOutput = "e: Foo.kt:12 Unresolved reference\n",
            outputTruncated = true,
        )

        assertTrue(triggered)
        assertEquals(1, launched.size)
        val req = launched.single()
        assertTrue(coordinator.consumeWakeupRunId(req.runId))
        assertTrue(req.prompt.contains("[Background terminal job finished]"))
        assertTrue(req.prompt.contains("job_id: job_build"))
        assertTrue(req.prompt.contains("description: Compile debug"))
        assertTrue(req.prompt.contains("status: failed"))
        assertTrue(req.prompt.contains("exit_code: 1"))
        assertTrue(req.prompt.contains("duration: 15s"))
        assertTrue(req.prompt.contains("output_path: /data/local/tmp/eta/daemon/job_build.log"))
        assertTrue(req.prompt.contains("output (tail, truncated; read output_path for full log):"))
        assertTrue(req.prompt.contains("Unresolved reference"))

        val payload = AgentUiHandoffPayload.from(req.handoff?.payload.orEmpty())
        assertEquals("conv-1", payload.conversationId)
        val supplement = payload.promptSupplement
        assertNotNull(supplement)
        assertFalse(supplement!!.displayInUi)

        // 确认隐藏标记经 JSON 往返后不会在 UI 渲染成伪造的用户气泡，但仍保留在模型历史里。
        val roundTripped = AgentUiHandoffPayload.from(payload.toJson()).promptSupplement!!
        assertFalse(roundTripped.displayInUi)
        val recovered = AgentPendingResultRecovery.apply(
            state = AgentChatHomeUiState(
                messages = emptyList(),
                input = "",
                isStreaming = false,
                thinkingEnabled = false,
            ),
            runId = req.runId,
            result = AgentRuntimeWire.RunResult(
                runId = req.runId,
                ok = true,
                content = "编译失败了，Foo.kt 第 12 行有未解析引用。",
                transcript = listOf(AgentModelClient.ConversationMessage(role = "assistant", content = "编译失败了")),
            ),
            promptSupplement = roundTripped,
            supplements = emptyList(),
        )
        assertTrue(recovered.state.messages.none { it is UserMessageUi })
        assertTrue(recovered.state.history.any { it.role == "user" && it.content.contains("job_build") })
    }

    @Test
    fun manualStopDoesNotWakeConversationButTimeoutDoes() {
        val launched = mutableListOf<AgentRuntimeWire.RunRequest>()
        val coordinator = BackgroundJobWakeupCoordinator(
            deliverToActiveRun = { _, _ -> BackgroundJobWakeupCoordinator.ActiveRunDelivery.NO_ACTIVE_RUN },
            launchContinuation = { launched += it },
        )
        coordinator.recordCompletedTurn("conv-1", chatRequest("run-1", "conv-1"), textResponse("ok"))

        assertFalse(
            coordinator.onTaskCompleted(
                task = completedTask(id = "job_stopped", conversationId = "conv-1", exitCode = null, endReason = "stopped"),
                outputPath = "/tmp/job_stopped.log",
                tailOutput = "",
                outputTruncated = false,
            ),
        )
        assertTrue(launched.isEmpty())

        assertTrue(
            coordinator.onTaskCompleted(
                task = completedTask(id = "job_timeout", conversationId = "conv-1", exitCode = null, endReason = "timed_out"),
                outputPath = "/tmp/job_timeout.log",
                tailOutput = "still running...",
                outputTruncated = false,
            ),
        )
        assertEquals(1, launched.size)
        assertTrue(launched.single().prompt.contains("status: timed_out"))
    }

    @Test
    fun completionDuringRunEndingQueuesAndWakesOnceTurnCommits() {
        val launched = mutableListOf<AgentRuntimeWire.RunRequest>()
        var delivery = BackgroundJobWakeupCoordinator.ActiveRunDelivery.RUN_ENDING
        val coordinator = BackgroundJobWakeupCoordinator(
            deliverToActiveRun = { _, _ -> delivery },
            launchContinuation = { launched += it },
        )

        // 活跃回合正在提交终态，尚未来得及调用 recordCompletedTurn。
        assertTrue(
            coordinator.onTaskCompleted(
                task = completedTask(id = "job_fast", conversationId = "conv-1", exitCode = 0),
                outputPath = "/tmp/job_fast.log",
                tailOutput = "fast done",
                outputTruncated = false,
            ),
        )
        assertTrue(launched.isEmpty())

        delivery = BackgroundJobWakeupCoordinator.ActiveRunDelivery.NO_ACTIVE_RUN
        coordinator.recordCompletedTurn("conv-1", chatRequest("run-1", "conv-1"), textResponse("已放到后台"))

        assertEquals(1, launched.size)
        assertTrue(launched.single().prompt.contains("job_id: job_fast"))
        assertTrue(launched.single().prompt.contains("fast done"))
    }

    @Test
    fun concurrentCompletionDuringWakeupLaunchDrainsOnAdmission() {
        val launched = mutableListOf<AgentRuntimeWire.RunRequest>()
        val coordinator = BackgroundJobWakeupCoordinator(
            deliverToActiveRun = { _, _ -> BackgroundJobWakeupCoordinator.ActiveRunDelivery.NO_ACTIVE_RUN },
            launchContinuation = { launched += it },
        )
        coordinator.recordCompletedTurn("conv-1", chatRequest("run-1", "conv-1"), textResponse("已启动两个任务"))

        assertTrue(
            coordinator.onTaskCompleted(
                task = completedTask(id = "job_1", conversationId = "conv-1", exitCode = 0),
                outputPath = "/tmp/job_1.log",
                tailOutput = "one",
                outputTruncated = false,
            ),
        )
        // job_1 的唤醒请求仍在启动中，此时 job_2 也完成。
        assertTrue(
            coordinator.onTaskCompleted(
                task = completedTask(id = "job_2", conversationId = "conv-1", exitCode = 0),
                outputPath = "/tmp/job_2.log",
                tailOutput = "two",
                outputTruncated = false,
            ),
        )

        assertEquals(1, launched.size)
        val drained = coordinator.markWakeupAdmitted("conv-1")
        assertEquals(1, drained.size)
        assertTrue(drained.single().contains("job_id: job_2"))
    }

    @Test
    fun consecutiveWakeCapStopsRunawayLoopsAndResetsOnUserTurn() {
        val launched = mutableListOf<AgentRuntimeWire.RunRequest>()
        val coordinator = BackgroundJobWakeupCoordinator(
            deliverToActiveRun = { _, _ -> BackgroundJobWakeupCoordinator.ActiveRunDelivery.NO_ACTIVE_RUN },
            launchContinuation = { launched += it },
            maxConsecutiveWakes = 3,
        )
        coordinator.recordCompletedTurn("conv-1", chatRequest("run-0", "conv-1"), textResponse("start"))

        repeat(3) { idx ->
            assertTrue(
                coordinator.onTaskCompleted(
                    task = completedTask(id = "job_$idx", conversationId = "conv-1", exitCode = 0),
                    outputPath = "/tmp/job_$idx.log",
                    tailOutput = "ok-$idx",
                    outputTruncated = false,
                ),
            )
            coordinator.markWakeupAdmitted("conv-1")
            coordinator.recordCompletedTurn("conv-1", launched.last(), textResponse("reply-$idx"))
        }
        assertEquals(3, launched.size)

        // 第 4 次连续自动唤醒应被上限拦住。
        assertFalse(
            coordinator.onTaskCompleted(
                task = completedTask(id = "job_overflow", conversationId = "conv-1", exitCode = 0),
                outputPath = "/tmp/job_overflow.log",
                tailOutput = "ignored",
                outputTruncated = false,
            ),
        )
        assertEquals(3, launched.size)

        // 用户发来新消息后，计数清零，可再次自动唤醒。
        coordinator.recordUserTurn("conv-1")
        assertTrue(
            coordinator.onTaskCompleted(
                task = completedTask(id = "job_after_user", conversationId = "conv-1", exitCode = 0),
                outputPath = "/tmp/job_after_user.log",
                tailOutput = "resumed",
                outputTruncated = false,
            ),
        )
        assertEquals(4, launched.size)
    }

    private fun completedTask(
        id: String,
        conversationId: String?,
        description: String = "",
        exitCode: Int? = 0,
        endReason: String? = null,
        startedAt: Long = 1_000L,
        completedAt: Long = 4_000L,
    ) = DetachedTask(
        id = id,
        pid = 1234L,
        token = "tok-$id",
        command = "echo ok",
        cwd = "/workspace/Eta",
        identity = "user",
        environment = TerminalEnvironment.ANDROID,
        logPath = "/tmp/$id.log",
        startedAt = startedAt,
        commandTask = true,
        description = description,
        completedAt = completedAt,
        exitCode = exitCode,
        endReason = endReason,
        conversationId = conversationId,
    )

    private fun chatRequest(runId: String, conversationId: String) = AgentRuntimeWire.RunRequest(
        runId = runId,
        prompt = "帮我编译",
        config = AgentModelClient.ModelConfig(
            baseUrl = "https://example.invalid/v1",
            apiKey = "test-key",
            model = "test-model",
            systemPrompt = "test",
        ),
        images = emptyList(),
        operation = AgentRuntimeWire.OP_CHAT,
        handoff = AgentRuntimeWire.EntryHandoff(
            id = runId,
            source = AgentRuntimeWire.AGENT_UI_HANDOFF_SOURCE,
            payload = AgentUiHandoffPayload(conversationId = conversationId).toJson(),
        ),
    )

    private fun textResponse(content: String) = AgentModelClient.ModelResponse.Text(
        content = content,
        transcript = listOf(AgentModelClient.ConversationMessage(role = "assistant", content = content)),
    )
}
