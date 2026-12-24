package io.github.mangi.eta.ui.state

import io.github.mangi.eta.agent.runtime.ipc.AgentEvent
import io.github.mangi.eta.agent.runtime.AgentTokenUsage
import io.github.mangi.eta.ui.model.AgentChatMessageUi
import io.github.mangi.eta.ui.model.AgentMessageUi
import io.github.mangi.eta.ui.model.CompactionOutcome
import io.github.mangi.eta.ui.model.LiveTurnUsageUi
import io.github.mangi.eta.ui.model.SystemNoticeCode
import io.github.mangi.eta.ui.model.SystemNoticeMessageUi
import io.github.mangi.eta.ui.model.ThinkingMessageUi
import io.github.mangi.eta.ui.model.TokenUsageUi
import io.github.mangi.eta.ui.model.ToolActivityMessageUi
import io.github.mangi.eta.ui.model.ToolActivityStatusUi
import io.github.mangi.eta.ui.model.UserMessageUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentRunMessageProjectorTest {
    @Test
    fun textBlockEndAttachesAndDeduplicatesStructuredSources() {
        val projector = AgentRunMessageProjector { 1_000L }
        var messages = projector.appendTextDelta("run", 1, 0, "干净正文", emptyList())
        val first = io.github.mangi.eta.agent.model.format.CitationSource("https://example.com/1", "来源一")
        val second = io.github.mangi.eta.agent.model.format.CitationSource("https://example.com/2", "来源二")
        messages = projector.applyEvent(
            "run",
            AgentEvent.AssistantBlockEnd(1, AgentEvent.AssistantBlockKind.TEXT, 0, contentChars = 4, sources = listOf(first)),
            messages,
        )
        messages = projector.applyEvent(
            "run",
            AgentEvent.AssistantBlockEnd(1, AgentEvent.AssistantBlockKind.TEXT, 0, contentChars = 4, sources = listOf(first, second)),
            messages,
        )
        val answer = messages.single() as AgentMessageUi
        assertEquals("干净正文", answer.content)
        assertEquals(listOf("https://example.com/1", "https://example.com/2"), answer.sources.map { it.url })
    }

    @Test
    fun eventsWithoutVisibleChangeReturnSameListSoCallerSkipsTimestamp() {
        val projector = AgentRunMessageProjector { 1_000L }
        val messages = projector.appendTextDelta("run", 1, 0, "回答", emptyList())
        listOf(
            AgentEvent.RoundStarted(1, 2),
            AgentEvent.ProviderRequestStarted(1),
            AgentEvent.AssistantReceived(1, 2, "", emptyList()),
            AgentEvent.UsageReceived(1, AgentTokenUsage(null, null, null, null, null)),
            AgentEvent.UsageReceived(9, AgentTokenUsage(null, 10, 2, null, null)),
            AgentEvent.UserSupplementReceived(0, "补充"),
        ).forEach { event -> assertSame(event.toString(), messages, projector.applyEvent("run", event, messages)) }
    }

    @Test
    fun usageAttachesToRoundWithoutRestartingStreaming() {
        val projector = AgentRunMessageProjector { 1_000L }
        val streaming = projector.appendTextDelta("run", 1, 0, "回答", emptyList())
        val finished = projector.finalizeTextBlock("run", 1, 0, null, streaming)
        val withUsage = projector.applyEvent("run", AgentEvent.UsageReceived(1, AgentTokenUsage(100, 80, 20, null, null)), finished)
        val message = withUsage.filterIsInstance<AgentMessageUi>().single()
        assertEquals(100, message.usage?.contextTokens)
        assertFalse(message.isStreaming)
    }

    @Test
    fun applyResultFillsSingleBlockKeepsMultiBlockAndReplacesWithNotice() {
        val projector = AgentRunMessageProjector { 1_000L }
        val single = projector.appendTextDelta("run", 1, 0, "流式半截", emptyList())
        assertEquals("完整回答", AgentRunMessageProjector.applyResult("run", single, "完整回答", null)
            .filterIsInstance<AgentMessageUi>().single().content)

        val multi = projector.appendTextDelta("run", 1, 1, "第二段", projector.finalizeTextBlock("run", 1, 0, null, single))
        assertEquals(listOf("流式半截", "第二段"), AgentRunMessageProjector.applyResult("run", multi, "合并全文", null)
            .filterIsInstance<AgentMessageUi>().map { it.content })

        val failed = AgentRunMessageProjector.applyResult("run", single, "", SystemNoticeCode.RuntimeFailed, "错误")
        val notice = failed.single() as SystemNoticeMessageUi
        assertEquals(single.single().id, notice.id)
        assertEquals("错误", notice.detail)

        val empty = AgentRunMessageProjector.applyResult("other", emptyList(), "回答", null)
        assertEquals("assistant-other-1", empty.single().id)
    }

    @Test
    fun retryKeepsFailedAttemptSeparateAndReplayClearsItsNotice() {
        val projector = AgentRunMessageProjector { 1_000L }
        val partial = projector.appendTextDelta("retry-run", 2, 0, "半截", emptyList())
        val event = AgentEvent.ModelRetryScheduled(2, 1, 3, 2_000, "MODEL_TIMEOUT")
        val retrying = projector.scheduleModelRetry("retry-run", event, partial)
        assertEquals(-1, AgentRunMessageProjector.resultTargetIndex("retry-run", retrying))
        assertEquals("assistant-retry-run-3-result", AgentRunMessageProjector.resultFallbackId("retry-run", retrying))
        val repeated = projector.scheduleModelRetry("retry-run", event, retrying)
        assertEquals(retrying, repeated)
        val resumed = projector.appendTextDelta("retry-run", 3, 0, "完整回答", retrying)
        assertEquals(listOf("半截", "完整回答"), resumed.filterIsInstance<AgentMessageUi>().map { it.content })
        assertFalse(resumed.filterIsInstance<AgentMessageUi>().first().isStreaming)
        assertEquals(SystemNoticeCode.ModelRetry, resumed.filterIsInstance<SystemNoticeMessageUi>().single().code)
        assertTrue(projector.resetForReplay("retry-run", resumed).isEmpty())
    }

    @Test
    fun consecutiveRetriesMergeIntoSingleNodeAndRecoverOnResponse() {
        var clock = 10_000L
        val projector = AgentRunMessageProjector(nowElapsedRealtime = { 1_000L }, nowEpochMs = { clock })
        val runId = "merge-run"
        var messages: List<AgentChatMessageUi> = listOf(UserMessageUi("u1", "开始"))

        messages = projector.applyEvent(
            runId,
            AgentEvent.ModelRetryScheduled(2, 1, 8, 2_000, "MODEL_TIMEOUT"),
            messages,
        )
        val first = messages.filterIsInstance<SystemNoticeMessageUi>().single()
        assertTrue(first.running)
        assertEquals(1, first.retryInfo?.attempt)
        assertEquals(8, first.retryInfo?.maxAttempts)
        assertEquals(10_000L, first.retryInfo?.scheduledAtEpochMs)
        assertFalse(first.retryInfo?.recovered ?: true)

        // 中途收到响应头但流再次断开，attempt 递增时仍合并为同一条节点。
        clock = 12_000L
        messages = projector.applyEvent(runId, AgentEvent.ProviderResponseStarted(3, 200), messages)
        assertTrue(messages.filterIsInstance<SystemNoticeMessageUi>().single().retryInfo?.recovered == true)

        clock = 15_000L
        messages = projector.applyEvent(
            runId,
            AgentEvent.ModelRetryScheduled(3, 2, 8, 4_000, "STREAM_INCOMPLETE"),
            messages,
        )
        val merged = messages.filterIsInstance<SystemNoticeMessageUi>()
        assertEquals(1, merged.size)
        assertEquals("assistant-$runId-retry-3", merged.single().id)
        assertTrue(merged.single().running)
        assertEquals(2, merged.single().retryInfo?.attempt)
        assertEquals("STREAM_INCOMPLETE", merged.single().retryInfo?.reasonCode)
        assertEquals(15_000L, merged.single().retryInfo?.scheduledAtEpochMs)

        // 成功收到响应后转为静默已恢复态。
        messages = projector.applyEvent(runId, AgentEvent.ProviderResponseStarted(4, 200), messages)
        val recovered = messages.filterIsInstance<SystemNoticeMessageUi>().single()
        assertFalse(recovered.running)
        assertTrue(recovered.retryInfo?.recovered == true)
        assertEquals(2, recovered.retryInfo?.attempt)

        // 工具调用之后的新一轮重试独立记录，不吞掉之前已恢复的节点。
        messages = messages + ToolActivityMessageUi(
            id = "$runId-tool-4-call-1",
            toolName = "read_file",
            status = ToolActivityStatusUi.Success,
            argumentsSummary = "a.kt",
        )
        messages = projector.applyEvent(
            runId,
            AgentEvent.ModelRetryScheduled(5, 1, 8, 2_000, "HTTP_429"),
            messages,
        )
        val notices = messages.filterIsInstance<SystemNoticeMessageUi>()
        assertEquals(2, notices.size)
        assertTrue(notices[0].retryInfo?.recovered == true)
        assertEquals(2, notices[0].retryInfo?.attempt)
        assertTrue(notices[1].running)
        assertEquals(1, notices[1].retryInfo?.attempt)

        // 运行失败只停止 pulsing，不误标为“已恢复”。
        messages = projector.applyEvent(runId, AgentEvent.RunFailed("boom"), messages)
        val afterFail = messages.filterIsInstance<SystemNoticeMessageUi>()
        assertFalse(afterFail[1].running)
        assertFalse(afterFail[1].retryInfo?.recovered ?: true)
    }

    @Test
    fun runCompletionFinalizesUnclosedBlocksAndUnknownToolWithoutChangingOtherRuns() {
        val projector = AgentRunMessageProjector(nowElapsedRealtime = { 1_000L })
        val runId = "run-final"
        val knownTools = listOf(
            ToolActivityMessageUi(
                id = "$runId-tool-1-call-success",
                toolName = "observe_screen",
                status = ToolActivityStatusUi.Success,
                argumentsSummary = "{}",
                resultSummary = "完成",
            ),
            ToolActivityMessageUi(
                id = "$runId-tool-1-call-failed",
                toolName = "run_command",
                status = ToolActivityStatusUi.Failed,
                argumentsSummary = "{}",
                resultSummary = "执行失败",
            ),
        )
        val otherRunMessages = listOf(
            AgentMessageUi(id = "assistant-run-other-1-0", content = "仍在输出", isStreaming = true),
            ThinkingMessageUi(id = "run-other-thinking-1-0", content = "仍在思考", isStreaming = true),
            ToolActivityMessageUi(
                id = "run-other-tool-1-call-1",
                toolName = "observe_screen",
                status = ToolActivityStatusUi.Running,
                argumentsSummary = "{}",
            ),
        )
        val unfinishedTool = ToolActivityMessageUi(
            id = "$runId-tool-1-call-unknown",
            toolName = "run_command",
            status = ToolActivityStatusUi.Running,
            argumentsSummary = "{}",
        )
        val messages = otherRunMessages + knownTools + listOf(
            AgentMessageUi(id = "assistant-$runId", content = "", isStreaming = true),
            AgentMessageUi(id = "assistant-$runId-1-0", content = "回答\n\n", isStreaming = true),
            ThinkingMessageUi(id = "$runId-thinking-1-0", content = "思考", isStreaming = true),
            unfinishedTool,
        )

        val finalized = projector.finalizeRun(runId, messages)

        assertEquals(otherRunMessages + knownTools, finalized.take(otherRunMessages.size + knownTools.size))
        val assistantMessages = finalized.filterIsInstance<AgentMessageUi>()
            .filter { it.id.startsWith("assistant-$runId") }
        assertTrue(assistantMessages.all { !it.isStreaming && it.renderMarkdown })
        assertEquals("回答", assistantMessages.last().content)
        val thinking = finalized.filterIsInstance<ThinkingMessageUi>().single { it.id.startsWith(runId) }
        assertFalse(thinking.isStreaming)
        assertTrue(thinking.collapsed)
        assertEquals(unfinishedTool.copy(status = ToolActivityStatusUi.Unknown), finalized.last())
    }

    @Test
    fun replayResetRemovesOnlyRebuildableTraceAndExplicitlyReplayedSupplements() {
        val projector = AgentRunMessageProjector(nowElapsedRealtime = { 1_000L })
        val runId = "run-replay"
        val user = UserMessageUi(
            id = "user-$runId",
            content = "分析截图",
            images = listOf("image-preview"),
        )
        val legacySupplement = UserMessageUi(id = "user-$runId-supplement-1", content = "原始补充")
        val replayedSupplement = UserMessageUi(id = "user-$runId-supplement-2", content = "继续检查")
        val otherRunMessages = listOf(
            UserMessageUi(id = "user-other-run", content = "之前的问题"),
            AgentMessageUi(id = "assistant-other-run-1-0", content = "之前的回答"),
            ThinkingMessageUi(id = "other-run-thinking-1-0", content = "之前的思考", isStreaming = false),
            ToolActivityMessageUi(
                id = "other-run-tool-1-call-1",
                toolName = "observe_screen",
                status = ToolActivityStatusUi.Success,
                argumentsSummary = "{}",
            ),
            UserMessageUi(id = "user-other-run-supplement-2", content = "之前的补充"),
        )
        val messages = otherRunMessages + listOf(
            user,
            AgentMessageUi(id = "assistant-$runId", content = "", isStreaming = true),
            AgentMessageUi(id = "assistant-$runId-1-0", content = "半截回答", isStreaming = true),
            ThinkingMessageUi(id = "$runId-thinking-1-fallback", content = "半截思考", isStreaming = true),
            ToolActivityMessageUi(
                id = "$runId-tool-1-call-1",
                toolName = "observe_screen",
                status = ToolActivityStatusUi.Unknown,
                argumentsSummary = "{}",
            ),
            legacySupplement,
            replayedSupplement,
            SystemNoticeMessageUi(id = "assistant-$runId-2", code = SystemNoticeCode.RuntimeFailed),
            SystemNoticeMessageUi(id = "interrupted-$runId", code = SystemNoticeCode.Interrupted),
        )

        val reset = projector.resetForReplay(runId, messages, replaySupplementIndexes = setOf(2))

        assertEquals(otherRunMessages + listOf(user, legacySupplement), reset)
        assertEquals(reset, projector.resetForReplay(runId, reset, replaySupplementIndexes = setOf(2)))
    }

    @Test
    fun repeatedReplayRebuildsTextReasoningAndToolsWithoutAccumulatingContent() {
        val projector = AgentRunMessageProjector(nowElapsedRealtime = { 1_000L })
        val runId = "run-repeat"
        val user = UserMessageUi(id = "user-$runId", content = "看屏幕")
        val toolStart = AgentEvent.ToolStarted(
            round = 1,
            toolCallId = "call-1",
            name = "observe_screen",
            argsPreview = "{}",
        )
        val toolEnd = AgentEvent.ToolFinished(
            round = 1,
            toolCallId = "call-1",
            name = "observe_screen",
            resultSummary = "完成",
            imageCount = 0,
            imageBytes = 0,
            success = true,
        )
        var messages: List<AgentChatMessageUi> = listOf(user)

        repeat(3) {
            messages = projector.resetForReplay(runId, messages)
            messages = projector.appendReasoningDelta(runId, round = 1, index = 0, delta = "先检查", messages)
            messages = projector.finalizeThinking(runId, messages)
            messages = projector.startTool(runId, toolStart, messages)
            messages = projector.finishTool(runId, toolEnd, messages)
            messages = projector.appendTextDelta(runId, round = 2, index = 0, delta = "检查", messages)
            messages = projector.appendTextDelta(runId, round = 2, index = 0, delta = "完成", messages)
            messages = projector.finalizeText(runId, messages)

            assertEquals(4, messages.size)
            assertEquals(user, messages.first())
            assertEquals("先检查", messages.filterIsInstance<ThinkingMessageUi>().single().content)
            assertEquals("检查完成", messages.filterIsInstance<AgentMessageUi>().single().content)
            assertEquals(ToolActivityStatusUi.Success, messages.filterIsInstance<ToolActivityMessageUi>().single().status)
        }
    }

    @Test
    fun replayResetClearsOnlyThatRunsThinkingClockAndKeepsUnreplayedUserInputs() {
        var now = 1_000L
        val projector = AgentRunMessageProjector(nowElapsedRealtime = { now })
        val supplement = UserMessageUi(id = "user-run-reset-supplement-1", content = "保留这条补充")
        var messages: List<AgentChatMessageUi> = listOf(supplement)
        messages = projector.appendReasoningDelta("run-reset", round = 1, index = 0, delta = "先前思考", messages)
        messages = projector.appendReasoningDelta("run-other", round = 1, index = 0, delta = "其他思考", messages)
        now = 9_000L

        messages = projector.resetForReplay("run-reset", messages)
        messages = projector.appendReasoningDelta("run-reset", round = 1, index = 0, delta = "恢复思考", messages)
        now = 11_000L
        messages = projector.finalizeThinking("run-reset", messages)
        messages = projector.finalizeThinking("run-other", messages)

        assertTrue(messages.contains(supplement))
        assertEquals(2, messages.filterIsInstance<ThinkingMessageUi>().single { it.id.startsWith("run-reset-") }.elapsedSeconds)
        assertEquals(10, messages.filterIsInstance<ThinkingMessageUi>().single { it.id.startsWith("run-other-") }.elapsedSeconds)
    }

    @Test
    fun projectsReasoningAndToolsByRoundAndToolCallId() {
        var now = 1_000L
        val projector = AgentRunMessageProjector(nowElapsedRealtime = { now })
        val runId = "run-1"
        var messages: List<AgentChatMessageUi> = listOf(UserMessageUi(id = "user-$runId", content = "看屏幕"))

        messages = projector.appendReasoningDelta(runId, round = 1, index = 0, delta = "先观察", messages)
        now = 4_000L
        messages = projector.startTool(
            runId,
            AgentEvent.ToolStarted(
                round = 1,
                toolCallId = "call_observe_1",
                name = "observe_screen",
                argsPreview = "{}",
            ),
            projector.finalizeThinkingRound(runId, round = 1, messages)
        )
        messages = projector.finishTool(
            runId,
            AgentEvent.ToolFinished(
                round = 1,
                toolCallId = "call_observe_1",
                name = "observe_screen",
                resultSummary = "ok=true, chars=10",
                imageCount = 1,
                imageBytes = 200,
            ),
            messages
        )

        now = 5_000L
        messages = projector.appendReasoningDelta(runId, round = 2, index = 0, delta = "再确认", messages)
        messages = projector.startTool(
            runId,
            AgentEvent.ToolStarted(
                round = 2,
                toolCallId = "call_observe_2",
                name = "run_command",
                argsPreview = "执行命令 · Android · root",
                command = "pm list packages | head",
            ),
            projector.finalizeThinkingRound(runId, round = 2, messages)
        )

        assertEquals(
            listOf(
                "user-$runId",
                "$runId-thinking-1-0",
                "$runId-tool-1-call_observe_1",
                "$runId-thinking-2-0",
                "$runId-tool-2-call_observe_2",
            ),
            messages.map { it.id }
        )

        val firstThinking = messages[1] as ThinkingMessageUi
        assertFalse(firstThinking.isStreaming)
        assertEquals(3, firstThinking.elapsedSeconds)

        val firstTool = messages[2] as ToolActivityMessageUi
        assertEquals(ToolActivityStatusUi.Success, firstTool.status)
        assertEquals(1, firstTool.imageCount)

        val secondTool = messages[4] as ToolActivityMessageUi
        assertEquals(ToolActivityStatusUi.Running, secondTool.status)
        assertEquals("执行命令 · Android · root", secondTool.argumentsSummary)
        assertEquals("pm list packages | head", secondTool.command)
    }

    @Test
    fun keepsAssistantTextSeparatedByRound() {
        val projector = AgentRunMessageProjector(nowElapsedRealtime = { 1_000L })
        val runId = "run-text"
        var messages: List<AgentChatMessageUi> = listOf(
            UserMessageUi(id = "user-$runId", content = "分析一下"),
            AgentMessageUi(id = "assistant-$runId-1", content = "第一轮", isStreaming = false),
        )

        messages = projector.appendReasoningDelta(runId, round = 2, index = 0, delta = "继续推理", messages)
        messages = projector.startTool(
            runId,
            AgentEvent.ToolStarted(
                round = 2,
                toolCallId = "call_2",
                name = "observe_screen",
                argsPreview = "{}",
            ),
            projector.finalizeThinkingRound(runId, round = 2, messages)
        )
        messages = projector.appendTextDelta(runId, round = 2, index = 1, delta = "第二轮", messages)
        messages = projector.appendTextDelta(runId, round = 2, index = 1, delta = "回答", messages)

        assertEquals(
            listOf(
                "user-$runId",
                "assistant-$runId-1",
                "$runId-thinking-2-0",
                "$runId-tool-2-call_2",
                "assistant-$runId-2-1",
            ),
            messages.map { it.id }
        )
        val roundTwoAssistant = messages.last() as AgentMessageUi
        assertEquals("第二轮回答", roundTwoAssistant.content)
        assertTrue(roundTwoAssistant.isStreaming)
    }

    @Test
    fun keepsFallbackToolCallIdsDistinctAcrossRounds() {
        val projector = AgentRunMessageProjector(nowElapsedRealtime = { 1_000L })
        val runId = "run-fallback"
        var messages: List<AgentChatMessageUi> = listOf(UserMessageUi(id = "user-$runId", content = "操作手机"))

        messages = projector.startTool(
            runId,
            AgentEvent.ToolStarted(
                round = 1,
                toolCallId = "tool_call_0",
                name = "search_apps",
                argsPreview = """{"query":"相机"}""",
            ),
            messages
        )
        messages = projector.finishTool(
            runId,
            AgentEvent.ToolFinished(
                round = 1,
                toolCallId = "tool_call_0",
                name = "search_apps",
                resultSummary = "ok=true",
                imageCount = 0,
                imageBytes = 0,
            ),
            messages
        )
        messages = projector.startTool(
            runId,
            AgentEvent.ToolStarted(
                round = 2,
                toolCallId = "tool_call_0",
                name = "observe_screen",
                argsPreview = """{"include_screenshot":true}""",
            ),
            messages
        )

        val tools = messages.filterIsInstance<ToolActivityMessageUi>()
        assertEquals(2, tools.size)
        assertEquals("search_apps", tools[0].toolName)
        assertEquals(ToolActivityStatusUi.Success, tools[0].status)
        assertEquals("observe_screen", tools[1].toolName)
        assertEquals(ToolActivityStatusUi.Running, tools[1].status)
    }

    @Test
    fun toolActivityFollowsAssistantTextStreamedInSameRound() {
        val projector = AgentRunMessageProjector(nowElapsedRealtime = { 1_000L })
        val runId = "run-order"
        var messages: List<AgentChatMessageUi> = listOf(
            UserMessageUi(id = "user-$runId", content = "搜一下")
        )

        messages = projector.appendTextDelta(runId, round = 1, index = 0, delta = "先查找应用", messages)
        messages = projector.startTool(
            runId,
            AgentEvent.ToolStarted(
                round = 1,
                toolCallId = "call_1",
                name = "search_apps",
                argsPreview = "{}",
            ),
            messages
        )

        assertEquals(
            listOf(
                "user-$runId",
                "assistant-$runId-1-0",
                "$runId-tool-1-call_1",
            ),
            messages.map { it.id }
        )
    }

    @Test
    fun finalizingTextTrimsTrailingWhitespace() {
        val projector = AgentRunMessageProjector(nowElapsedRealtime = { 1_000L })
        val runId = "run-trim"
        var messages: List<AgentChatMessageUi> = listOf(
            UserMessageUi(id = "user-$runId", content = "你好")
        )

        messages = projector.appendTextDelta(runId, round = 1, index = 0, delta = "回答。\n\n", messages)
        messages = projector.finalizeTextRound(runId, round = 1, messages)

        val assistant = messages.last() as AgentMessageUi
        assertEquals("回答。", assistant.content)
        assertFalse(assistant.isStreaming)
    }

    @Test
    fun interruptedToolBecomesUnknownInsteadOfFailed() {
        val projector = AgentRunMessageProjector(nowElapsedRealtime = { 1_000L })
        val runId = "run-interrupted"
        val running = projector.startTool(
            runId,
            AgentEvent.ToolStarted(
                round = 1,
                toolCallId = "call-1",
                name = "run_command",
                argsPreview = "执行命令",
            ),
            listOf(UserMessageUi(id = "user-$runId", content = "重启设备")),
        )

        val interrupted = projector.interruptRunningTools("任务中断", running)
        val tool = interrupted.filterIsInstance<ToolActivityMessageUi>().single()

        assertEquals(ToolActivityStatusUi.Unknown, tool.status)
        assertEquals("任务中断", tool.resultSummary)
    }

    @Test
    fun keepsInterleavedReasoningTextAndHostedToolInEventOrder() {
        val projector = AgentRunMessageProjector(nowElapsedRealtime = { 1_000L })
        val runId = "run-interleaved"
        var messages: List<AgentChatMessageUi> = listOf(
            UserMessageUi(id = "user-$runId", content = "搜索最新消息"),
        )

        messages = projector.appendReasoningDelta(
            runId,
            round = 1,
            index = 0,
            delta = "先判断需要搜索",
            messages,
        )
        messages = projector.appendTextDelta(
            runId,
            round = 1,
            index = 1,
            delta = "我先查一下。",
            messages,
        )
        messages = projector.startHostedTool(
            runId,
            AgentEvent.HostedToolStarted(round = 1, toolCallId = "ws_1", name = "网页搜索"),
            projector.finalizeTextRound(runId, round = 1, messages),
        )
        messages = projector.finishHostedTool(
            runId,
            AgentEvent.HostedToolFinished(
                round = 1,
                toolCallId = "ws_1",
                name = "网页搜索",
                success = true,
            ),
            messages,
        )
        messages = projector.appendReasoningDelta(
            runId,
            round = 1,
            index = 2,
            delta = "整理搜索结果",
            messages,
        )
        messages = projector.appendTextDelta(
            runId,
            round = 1,
            index = 3,
            delta = "这是最终答案。",
            messages,
        )

        assertEquals(
            listOf(
                "user-$runId",
                "$runId-thinking-1-0",
                "assistant-$runId-1-1",
                "$runId-tool-1-ws_1",
                "$runId-thinking-1-2",
                "assistant-$runId-1-3",
            ),
            messages.map { it.id },
        )
        assertFalse((messages[1] as ThinkingMessageUi).isStreaming)
        assertFalse((messages[2] as AgentMessageUi).isStreaming)
        assertEquals(ToolActivityStatusUi.Success, (messages[3] as ToolActivityMessageUi).status)
        assertFalse((messages[4] as ThinkingMessageUi).isStreaming)
        assertTrue((messages[5] as AgentMessageUi).isStreaming)
    }

    @Test
    fun compactionResultMergesIntoExistingMarkerInsteadOfAppending() {
        val projector = AgentRunMessageProjector(nowElapsedRealtime = { 1_000L })
        val runId = "run-compact"
        val started = SystemNoticeMessageUi(
            id = "assistant-$runId-compaction-op-1",
            code = SystemNoticeCode.ContextCompaction,
            detail = AgentEvent.ContextCompaction.RUNNING_DETAIL,
            running = true,
        )
        val completed = started.copy(
            detail = "上下文已压缩：约 45,312 → 25,768 tokens",
            contextTokens = 25_768,
            running = false,
        )
        val base = listOf(UserMessageUi(id = "user-$runId", content = "整理上下文"))

        // 成功的结果保留事件标记里的 token 信息，不再追加第二条结果通知。
        val success = AgentRunMessageProjector.mergeCompactionResultNotice(
            runId, base + completed, ok = true, detail = "上下文压缩完成",
        )
        assertEquals(base + completed, success)

        // 失败结果把同一条标记改写为明确失败态，并清除残留的成功载荷。
        val failed = AgentRunMessageProjector.mergeCompactionResultNotice(
            runId, base + completed, ok = false, detail = "模型生成摘要时输出被截断，原始上下文已保留。",
        )
        val failedNotice = failed.filterIsInstance<SystemNoticeMessageUi>().single()
        assertEquals("模型生成摘要时输出被截断，原始上下文已保留。", failedNotice.detail)
        assertEquals(CompactionOutcome.Failed, failedNotice.compactionOutcome)
        assertNull(failedNotice.contextTokens)
        assertEquals("", failedNotice.archiveId)

        // 事件标记缺失时（如断连恢复路径）才补一条结果标记。
        val appended = AgentRunMessageProjector.mergeCompactionResultNotice(
            runId, base, ok = true, detail = "上下文压缩完成",
        )
        val appendedNotice = appended.filterIsInstance<SystemNoticeMessageUi>().single()
        assertEquals("assistant-$runId-compaction-result", appendedNotice.id)
        assertEquals(CompactionOutcome.Succeeded, appendedNotice.compactionOutcome)

        // 仍在进行中的标记被结果收尾，不停留在运行态。
        val finalized = AgentRunMessageProjector.mergeCompactionResultNotice(
            runId, base + started, ok = true, detail = "上下文压缩完成",
        )
        val finishedNotice = finalized.filterIsInstance<SystemNoticeMessageUi>().single()
        assertEquals("上下文压缩完成", finishedNotice.detail)
        assertFalse(finishedNotice.running)
        assertEquals(CompactionOutcome.Succeeded, finishedNotice.compactionOutcome)

        // finishContextCompaction 只收尾仍在运行的标记，已完成标记保持 token 信息。
        val interrupted = projector.finishContextCompaction(runId, base + started, "上下文压缩已中断")
        val interruptedNotice = interrupted.filterIsInstance<SystemNoticeMessageUi>().single()
        assertEquals("上下文压缩已中断", interruptedNotice.detail)
        assertFalse(interruptedNotice.running)
        assertEquals(CompactionOutcome.Failed, interruptedNotice.compactionOutcome)
        assertEquals(base + completed, projector.finishContextCompaction(runId, base + completed, "上下文压缩已中断"))
    }

    @Test
    fun compactionEventsOnlyInvalidateLiveContextTokensOnSuccess() {
        val projector = AgentRunMessageProjector(nowElapsedRealtime = { 1_000L })
        val runId = "run-live-compact"
        val initialLive = LiveTurnUsageUi(usage = TokenUsageUi(contextTokens = 180_000, inputTokens = 175_000))

        val started = projector.projectEvent(
            runId = runId,
            event = AgentEvent.ContextCompaction("op-1", AgentEvent.ContextCompaction.PHASE_STARTED, tokensBefore = 180_000),
            messages = emptyList(),
            liveTurnUsage = initialLive,
        )
        assertEquals(false, started.liveTurnUsage?.contextClearedByCompaction)
        assertNull((started.messages.single() as SystemNoticeMessageUi).compactionOutcome)

        val failed = projector.projectEvent(
            runId = runId,
            event = AgentEvent.ContextCompaction(
                operationId = "op-1",
                phase = AgentEvent.ContextCompaction.PHASE_FAILED,
                tokensBefore = 180_000,
                reasonCode = "CONTEXT_SUMMARY_TRUNCATED",
                errorDetail = "模型生成摘要时输出被截断，原始上下文已保留。",
            ),
            messages = started.messages,
            liveTurnUsage = started.liveTurnUsage,
        )
        assertEquals(false, failed.liveTurnUsage?.contextClearedByCompaction)
        val failedNotice = failed.messages.single() as SystemNoticeMessageUi
        assertEquals(CompactionOutcome.Failed, failedNotice.compactionOutcome)
        assertEquals("模型生成摘要时输出被截断，原始上下文已保留。", failedNotice.detail)

        val completed = projector.projectEvent(
            runId = runId,
            event = AgentEvent.ContextCompaction(
                operationId = "op-2",
                phase = AgentEvent.ContextCompaction.PHASE_COMPLETED,
                tokensBefore = 180_000,
                archiveId = "fold-1",
                summaryText = "摘要正文",
                coveredUserTurns = 5,
            ),
            messages = failed.messages,
            liveTurnUsage = failed.liveTurnUsage,
        )
        assertEquals(true, completed.liveTurnUsage?.contextClearedByCompaction)
        assertEquals(CompactionOutcome.Succeeded, (completed.messages.last() as SystemNoticeMessageUi).compactionOutcome)
    }

    @Test
    fun finalizingRunDoesNotOverwriteCompletedThinkingElapsedSecondsAcrossRounds() {
        var now = 1_000L
        val projector = AgentRunMessageProjector(nowElapsedRealtime = { now })
        val runId = "run-multi-round"
        var messages: List<AgentChatMessageUi> = listOf(UserMessageUi(id = "user-$runId", content = "排查问题"))

        messages = projector.applyEvent(
            runId,
            AgentEvent.AssistantBlockStart(1, AgentEvent.AssistantBlockKind.THINKING, 0),
            messages,
        )
        messages = projector.appendReasoningDelta(runId, round = 1, index = 0, delta = "第一轮思考", messages)
        now = 4_000L
        messages = projector.startTool(
            runId,
            AgentEvent.ToolStarted(round = 1, toolCallId = "call_1", name = "observe_screen", argsPreview = "{}"),
            projector.finalizeThinkingRound(runId, round = 1, messages),
        )
        messages = projector.finishTool(
            runId,
            AgentEvent.ToolFinished(
                round = 1,
                toolCallId = "call_1",
                name = "observe_screen",
                resultSummary = "ok=true",
                imageCount = 0,
                imageBytes = 0,
                success = true,
            ),
            messages,
        )

        now = 64_000L
        messages = projector.applyEvent(
            runId,
            AgentEvent.AssistantBlockStart(2, AgentEvent.AssistantBlockKind.THINKING, 0),
            messages,
        )
        messages = projector.appendReasoningDelta(runId, round = 2, index = 0, delta = "第二轮思考", messages)
        now = 66_000L
        messages = projector.appendTextDelta(runId, round = 2, index = 1, delta = "排查完成", messages)
        messages = projector.finalizeRun(runId, messages)

        val thinkings = messages.filterIsInstance<ThinkingMessageUi>()
        assertEquals(2, thinkings.size)
        assertEquals(3, thinkings[0].elapsedSeconds)
        assertEquals(2, thinkings[1].elapsedSeconds)
    }

    @Test
    fun interleavedThinkingInSameRoundKeepsEarlierBlockElapsedSeconds() {
        var now = 1_000L
        val projector = AgentRunMessageProjector(nowElapsedRealtime = { now })
        val runId = "run-same-round"
        var messages: List<AgentChatMessageUi> = listOf(UserMessageUi(id = "user-$runId", content = "查资料"))

        messages = projector.appendReasoningDelta(runId, round = 1, index = 0, delta = "先判断", messages)
        now = 3_000L
        messages = projector.appendTextDelta(runId, round = 1, index = 1, delta = "我查一下。", messages)
        now = 13_000L
        messages = projector.appendReasoningDelta(runId, round = 1, index = 2, delta = "再总结", messages)
        now = 16_000L
        messages = projector.finalizeThinkingRound(runId, round = 1, messages)

        val thinkings = messages.filterIsInstance<ThinkingMessageUi>()
        assertEquals(2, thinkings.size)
        assertEquals(2, thinkings[0].elapsedSeconds)
        assertEquals(3, thinkings[1].elapsedSeconds)
    }

    @Test
    fun replayRestoresCompletedThinkingDurationAndResumesInProgressClock() {
        var now = 100_000L
        val projector = AgentRunMessageProjector(nowElapsedRealtime = { now })
        val runId = "run-replay-clock"
        val replayEpochMs = 92_000L
        var messages: List<AgentChatMessageUi> = listOf(UserMessageUi(id = "user-$runId", content = "继续任务"))

        val replayEvents = listOf(
            AgentEvent.AssistantBlockStart(
                round = 1,
                kind = AgentEvent.AssistantBlockKind.THINKING,
                index = 0,
                startedAtEpochMs = 10_000L,
            ),
            AgentEvent.AssistantBlockDelta(
                round = 1,
                kind = AgentEvent.AssistantBlockKind.THINKING,
                index = 0,
                deltaChars = 4,
                delta = "第一轮",
            ),
            AgentEvent.AssistantBlockEnd(
                round = 1,
                kind = AgentEvent.AssistantBlockKind.THINKING,
                index = 0,
                contentChars = 4,
                elapsedMs = 4_500L,
            ),
            AgentEvent.AssistantBlockStart(
                round = 2,
                kind = AgentEvent.AssistantBlockKind.THINKING,
                index = 0,
                startedAtEpochMs = 80_000L,
            ),
            AgentEvent.AssistantBlockDelta(
                round = 2,
                kind = AgentEvent.AssistantBlockKind.THINKING,
                index = 0,
                deltaChars = 4,
                delta = "第二轮",
            ),
        )

        messages = projector.resetForReplay(runId, messages)
        replayEvents.forEach { event ->
            messages = projector.applyEvent(runId, event, messages, replayEpochMs = replayEpochMs)
        }

        val replayed = messages.filterIsInstance<ThinkingMessageUi>()
        assertEquals(2, replayed.size)
        assertFalse(replayed[0].isStreaming)
        assertEquals(4, replayed[0].elapsedSeconds)
        assertTrue(replayed[1].isStreaming)
        assertEquals(12, replayed[1].elapsedSeconds)

        now = 103_000L
        messages = projector.finalizeThinking(runId, messages)
        val settled = messages.filterIsInstance<ThinkingMessageUi>()
        assertEquals(4, settled[0].elapsedSeconds)
        assertEquals(15, settled[1].elapsedSeconds)
    }

    @Test
    fun subagentProgressIgnoresCorruptDuplicateAndPostTerminalSnapshots() {
        val projector = AgentRunMessageProjector(nowElapsedRealtime = { 1_000L })
        val runId = "run-subagent"
        val initial = io.github.mangi.eta.agent.subagent.SubagentActivitySnapshot(
            subagentId = "sub_1",
            subagentType = "explore",
            description = "查日志",
            status = io.github.mangi.eta.agent.subagent.SubagentActivitySnapshot.STATUS_RUNNING,
            currentAction = "正在启动…",
        ).encodeForWire()
        val runningStep = io.github.mangi.eta.agent.subagent.SubagentActivitySnapshot(
            subagentId = "sub_1",
            subagentType = "explore",
            description = "查日志",
            status = io.github.mangi.eta.agent.subagent.SubagentActivitySnapshot.STATUS_RUNNING,
            currentAction = "正在读取日志",
            totalToolSteps = 3,
        ).encodeForWire()
        val completed = io.github.mangi.eta.agent.subagent.SubagentActivitySnapshot(
            subagentId = "sub_1",
            subagentType = "explore",
            description = "查日志",
            status = io.github.mangi.eta.agent.subagent.SubagentActivitySnapshot.STATUS_COMPLETED,
            currentAction = "完成 · 3 次工具调用",
            totalToolSteps = 3,
            output = "已定位根因",
        ).encodeForWire()

        var messages: List<AgentChatMessageUi> = projector.startTool(
            runId,
            AgentEvent.ToolStarted(
                round = 1,
                toolCallId = "call_sub",
                name = "subagent",
                argsPreview = "explore · 查日志",
                command = initial,
            ),
            listOf(UserMessageUi(id = "user-$runId", content = "帮我查日志")),
        )

        // 正常进度更新。
        val progressEvent = AgentEvent.SubagentProgress(1, "call_sub", "sub_1", "explore", runningStep)
        messages = projector.applyEvent(runId, progressEvent, messages)
        assertEquals(runningStep, (messages.last() as ToolActivityMessageUi).command)

        // 重复进度返回同一引用。
        assertSame(messages, projector.applyEvent(runId, progressEvent, messages))

        // 损坏快照被忽略，保留此前正常快照。
        val corruptEvent = progressEvent.copy(snapshotJson = "{\"subagentId\":\"sub_1\",\"broken...")
        assertSame(messages, projector.applyEvent(runId, corruptEvent, messages))
        assertEquals(runningStep, (messages.last() as ToolActivityMessageUi).command)

        // 损坏终态 command 不覆盖此前合法快照。
        val finishedWithCorrupt = projector.finishTool(
            runId,
            AgentEvent.ToolFinished(
                round = 1,
                toolCallId = "call_sub",
                name = "subagent",
                resultSummary = "完成",
                imageCount = 0,
                imageBytes = 0,
                success = true,
                command = "{\"truncated",
            ),
            messages,
        )
        assertEquals(runningStep, (finishedWithCorrupt.last() as ToolActivityMessageUi).command)

        // 合法终态更新后，迟到的中间进度不再回写覆盖。
        val finishedValid = projector.finishTool(
            runId,
            AgentEvent.ToolFinished(
                round = 1,
                toolCallId = "call_sub",
                name = "subagent",
                resultSummary = "完成 · 3 次工具调用",
                imageCount = 0,
                imageBytes = 0,
                success = true,
                command = completed,
            ),
            messages,
        )
        assertEquals(completed, (finishedValid.last() as ToolActivityMessageUi).command)
        assertSame(finishedValid, projector.applyEvent(runId, progressEvent, finishedValid))
    }

    @Test
    fun projectEventTracksLiveUsageAcrossToolStepsAndClearsStaleBubbleUsage() {
        val projector = AgentRunMessageProjector { 1_000L }
        val runId = "run-live"
        var messages: List<io.github.mangi.eta.ui.model.AgentChatMessageUi> = listOf(UserMessageUi("u1", "查一下"))
        var live: io.github.mangi.eta.ui.model.LiveTurnUsageUi? = null

        // 第 1 步纯调工具无正文：UsageReceived 直接进入 liveTurnUsage。
        val step1Usage = AgentTokenUsage(contextTokens = 2_000, inputTokens = 1_800, outputTokens = 200, stepCount = 1, llmMs = 1_200L)
        val p1 = projector.projectEvent(runId, AgentEvent.UsageReceived(1, step1Usage), messages, live)
        assertSame(messages, p1.messages)
        assertEquals(2_000, p1.liveTurnUsage?.usage?.contextTokens)
        assertEquals(1, p1.liveTurnUsage?.usage?.stepCount)
        messages = p1.messages
        live = p1.liveTurnUsage

        // 第 2 步有正文气泡：挂到第 2 步气泡上并清空 liveTurnUsage。
        messages = projector.appendTextDelta(runId, 2, 0, "正在核对…", messages)
        messages = projector.finalizeTextBlock(runId, 2, 0, null, messages)
        val step2Usage = AgentTokenUsage(contextTokens = 4_000, inputTokens = 5_000, outputTokens = 500, stepCount = 2, llmMs = 2_400L)
        val p2 = projector.projectEvent(runId, AgentEvent.UsageReceived(2, step2Usage), messages, live)
        assertNull(p2.liveTurnUsage)
        assertEquals(5_000, p2.messages.filterIsInstance<AgentMessageUi>().single().usage?.inputTokens)
        messages = p2.messages
        live = p2.liveTurnUsage

        // 第 3 步再次纯调工具：清除第 2 步气泡上的过期 usage，最新累计进入 liveTurnUsage，避免重复计费。
        val step3Usage = AgentTokenUsage(contextTokens = 6_000, inputTokens = 10_000, outputTokens = 900, stepCount = 3, llmMs = 3_600L, toolMs = 800L)
        val p3 = projector.projectEvent(runId, AgentEvent.UsageReceived(3, step3Usage), messages, live)
        assertNull(p3.messages.filterIsInstance<AgentMessageUi>().single().usage)
        assertEquals(10_000, p3.liveTurnUsage?.usage?.inputTokens)
        assertEquals(800L, p3.liveTurnUsage?.usage?.toolMs)
        messages = p3.messages
        live = p3.liveTurnUsage

        // 最终因停止结束：pendingUsage 落盘到终态提示，且全段仅一份 usage。
        val stopped = AgentRunMessageProjector.applyResult(
            runId = runId,
            messages = messages,
            content = "",
            notice = SystemNoticeCode.Stopped,
            pendingUsage = live?.usage,
        )
        val terminalNotice = stopped.filterIsInstance<SystemNoticeMessageUi>().single()
        assertEquals(SystemNoticeCode.Stopped, terminalNotice.code)
        assertEquals(10_000, terminalNotice.usage?.inputTokens)
        assertEquals(3, terminalNotice.usage?.stepCount)
        assertTrue(stopped.filterIsInstance<AgentMessageUi>().all { it.usage == null })
    }

    @Test
    fun projectEventDoesNotDoubleCountUsageAcrossModelRetry() {
        val projector = AgentRunMessageProjector { 1_000L }
        val runId = "run-retry"
        var messages: List<io.github.mangi.eta.ui.model.AgentChatMessageUi> = listOf(UserMessageUi("u1", "开始"))
        var live: io.github.mangi.eta.ui.model.LiveTurnUsageUi? = null

        messages = projector.appendTextDelta(runId, 1, 0, "第一步说明", messages)
        messages = projector.finalizeTextBlock(runId, 1, 0, null, messages)
        val p1 = projector.projectEvent(
            runId,
            AgentEvent.UsageReceived(1, AgentTokenUsage(contextTokens = 10_000, inputTokens = 10_000, outputTokens = 100, stepCount = 1)),
            messages,
            live,
        )
        messages = p1.messages
        live = p1.liveTurnUsage

        val pRetry = projector.projectEvent(
            runId,
            AgentEvent.ModelRetryScheduled(2, 1, 3, 2_000, "MODEL_TIMEOUT"),
            messages,
            live,
        )
        messages = pRetry.messages
        live = pRetry.liveTurnUsage

        messages = projector.appendTextDelta(runId, 3, 0, "重试后的最终答案", messages)
        messages = projector.finalizeTextBlock(runId, 3, 0, null, messages)
        val p3 = projector.projectEvent(
            runId,
            AgentEvent.UsageReceived(3, AgentTokenUsage(contextTokens = 15_000, inputTokens = 25_000, outputTokens = 300, stepCount = 2)),
            messages,
            live,
        )
        val withUsage = p3.messages.filterIsInstance<AgentMessageUi>().filter { it.usage != null }
        assertEquals(1, withUsage.size)
        assertEquals("重试后的最终答案", withUsage.single().content)
        assertEquals(25_000, withUsage.single().usage?.inputTokens)
    }

    @Test
    fun settleBeforeSupplementSettlesOrCarriesLiveUsageCleanly() {
        val projector = AgentRunMessageProjector { 1_000L }
        val runId = "run-steer"

        // 纯工具段被 Steering 插话时结转到后续，兼容旧 Runtime 重置计数器。
        val toolOnlyMessages: List<io.github.mangi.eta.ui.model.AgentChatMessageUi> = listOf(UserMessageUi("u1", "第一句"))
        val carried = projector.settleBeforeSupplement(
            runId = runId,
            messages = toolOnlyMessages,
            liveTurnUsage = io.github.mangi.eta.ui.model.LiveTurnUsageUi(
                usage = io.github.mangi.eta.ui.model.TokenUsageUi(inputTokens = 10_000, outputTokens = 500, stepCount = 3, llmMs = 3_000L),
            ),
        )
        assertTrue(carried.liveTurnUsage?.carriedAcrossSupplement == true)
        val afterSupplement = carried.messages + UserMessageUi("user-$runId-supplement-0", "改下方向")
        val legacyResetNext = projector.projectEvent(
            runId = runId,
            event = AgentEvent.UsageReceived(4, AgentTokenUsage(contextTokens = 12_000, inputTokens = 12_000, outputTokens = 200, stepCount = 1, llmMs = 1_000L)),
            messages = afterSupplement,
            liveTurnUsage = carried.liveTurnUsage,
        )
        assertEquals(22_000, legacyResetNext.liveTurnUsage?.usage?.inputTokens)
        assertEquals(4, legacyResetNext.liveTurnUsage?.usage?.stepCount)
        assertEquals(4_000L, legacyResetNext.liveTurnUsage?.usage?.llmMs)

        // 若新版 Runtime 未重置（步数继续递增），则直接采用新累计不重复叠加。
        val continuousNext = projector.projectEvent(
            runId = runId,
            event = AgentEvent.UsageReceived(4, AgentTokenUsage(contextTokens = 12_000, inputTokens = 22_000, outputTokens = 700, stepCount = 4, llmMs = 4_000L)),
            messages = afterSupplement,
            liveTurnUsage = carried.liveTurnUsage,
        )
        assertEquals(22_000, continuousNext.liveTurnUsage?.usage?.inputTokens)
        assertEquals(4, continuousNext.liveTurnUsage?.usage?.stepCount)
    }

    @Test
    fun skipsBlankThinkingCreationAndDropsBlankFinalizedThinkingWhilePreservingInternalWhitespace() {
        val projector = AgentRunMessageProjector { 1_000L }
        val streamingAnswer = projector.appendTextDelta("run", 1, 0, "正在回答", emptyList())
        val settledAnswer = projector.finalizeTextBlock("run", 1, 0, null, streamingAnswer)

        // 完整的纯空白思考生命周期（Start → Delta(" \n") → End）不创建思考块、不触发列表变更，且正确清理计时状态。
        var now = 1_000L
        val timedProjector = AgentRunMessageProjector { now }
        val started = timedProjector.applyEvent(
            "run",
            AgentEvent.AssistantBlockStart(1, AgentEvent.AssistantBlockKind.THINKING, 2, startedAtEpochMs = 1_000L),
            settledAnswer,
        )
        assertSame(settledAnswer, started)
        val blankDelta = timedProjector.applyEvent(
            "run",
            AgentEvent.AssistantBlockDelta(1, AgentEvent.AssistantBlockKind.THINKING, 2, deltaChars = 2, delta = " \n"),
            started,
        )
        assertSame(settledAnswer, blankDelta)
        val endedBlank = timedProjector.applyEvent(
            "run",
            AgentEvent.AssistantBlockEnd(1, AgentEvent.AssistantBlockKind.THINKING, 2, contentChars = 2),
            blankDelta,
        )
        assertSame(settledAnswer, endedBlank)
        now = 9_000L
        // 若后续同索引新建块，起始时间已清理，不会沿用早先空白块的旧时间戳。
        val fresh = timedProjector.appendReasoningDelta("run", 1, 2, "真实思考", settledAnswer)
        assertEquals(0, fresh.filterIsInstance<ThinkingMessageUi>().single().elapsedSeconds)

        val afterLeadingBlank = projector.appendReasoningDelta("run", 1, 1, " \n", streamingAnswer)
        assertSame(streamingAnswer, afterLeadingBlank)
        assertTrue((afterLeadingBlank.single() as AgentMessageUi).isStreaming)

        // 兜底补录纯空白思考时不生成空壳思考块。
        val afterBlankFallback = projector.ensureCompletedThinking("run", 1, "   ", streamingAnswer)
        assertSame(streamingAnswer, afterBlankFallback)

        // 一旦建块，内部空格与换行原样保留。
        var messages = projector.appendReasoningDelta("run", 1, 1, "第一行", streamingAnswer)
        messages = projector.appendReasoningDelta("run", 1, 1, " ", messages)
        messages = projector.appendReasoningDelta("run", 1, 1, "\n", messages)
        messages = projector.appendReasoningDelta("run", 1, 1, "第二行", messages)
        val thinking = messages.filterIsInstance<ThinkingMessageUi>().single()
        assertEquals("第一行 \n第二行", thinking.content)

        // 若终态权威内容被替换为空白，则移除该思考块而非保留空壳。
        val cleared = projector.finalizeThinkingBlock("run", 1, 1, "   ", messages)
        assertTrue(cleared.filterIsInstance<ThinkingMessageUi>().isEmpty())
    }
}
