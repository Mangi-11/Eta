package io.github.mangi.eta.ui.components.chat

import io.github.mangi.eta.ui.model.AgentChatMessageUi
import io.github.mangi.eta.ui.model.AgentMessageUi
import io.github.mangi.eta.ui.model.ModelRetryInfoUi
import io.github.mangi.eta.ui.model.SystemNoticeCode
import io.github.mangi.eta.ui.model.SystemNoticeMessageUi
import io.github.mangi.eta.ui.model.ThinkingMessageUi
import io.github.mangi.eta.ui.model.ToolActivityMessageUi
import io.github.mangi.eta.ui.model.ToolActivityStatusUi
import io.github.mangi.eta.ui.model.UserMessageUi
import org.junit.Assert.assertEquals
import org.junit.Test

class AgentChatFinalResultTest {

    @Test
    fun onlyLastAgentMessageOfEachTurnIsFinalResult() {
        val messages = listOf(
            UserMessageUi(id = "user-1", content = "查一下资料"),
            AgentMessageUi(id = "agent-1", content = "我来帮你搜索。"),
            toolActivity("tool-1"),
            AgentMessageUi(id = "agent-2", content = "从搜索结果可以看到……"),
            toolActivity("tool-2"),
            AgentMessageUi(id = "agent-3", content = "最终答案"),
        )

        assertEquals(setOf("agent-3"), resolveFinalResultMessageIds(messages))
    }

    @Test
    fun multipleTurnsEachHaveTheirOwnFinalResult() {
        val messages = listOf(
            UserMessageUi(id = "user-1", content = "第一问"),
            AgentMessageUi(id = "agent-1", content = "第一答"),
            UserMessageUi(id = "user-2", content = "第二问"),
            AgentMessageUi(id = "agent-2", content = "中间步骤"),
            toolActivity("tool-1"),
            AgentMessageUi(id = "agent-3", content = "第二答"),
        )

        assertEquals(setOf("agent-1", "agent-3"), resolveFinalResultMessageIds(messages))
    }

    @Test
    fun turnInterruptedAfterToolKeepsPreviousAgentMessageAsFinalResult() {
        val messages = listOf(
            UserMessageUi(id = "user-1", content = "任务"),
            AgentMessageUi(id = "agent-1", content = "我先试试。"),
            toolActivity("tool-1"),
        )

        assertEquals(setOf("agent-1"), resolveFinalResultMessageIds(messages))
    }

    @Test
    fun turnWithoutAgentMessageProducesNoFinalResult() {
        val messages = listOf(
            UserMessageUi(id = "user-1", content = "任务"),
            toolActivity("tool-1"),
        )

        assertEquals(emptySet<String>(), resolveFinalResultMessageIds(messages))
    }

    @Test
    fun streamingTurnDoesNotMarkIntermediateMessageAsFinalResult() {
        val messages = listOf(
            UserMessageUi(id = "user-1", content = "任务"),
            AgentMessageUi(id = "agent-1", content = "我来帮你搜索。"),
            toolActivity("tool-1"),
        )

        assertEquals(
            emptySet<String>(),
            resolveFinalResultMessageIds(messages, isStreaming = true),
        )
    }

    @Test
    fun streamingKeepsFinalResultOfCompletedEarlierTurns() {
        val messages = listOf(
            UserMessageUi(id = "user-1", content = "第一问"),
            AgentMessageUi(id = "agent-1", content = "第一答"),
            UserMessageUi(id = "user-2", content = "第二问"),
            AgentMessageUi(id = "agent-2", content = "中间步骤"),
            toolActivity("tool-1"),
        )

        assertEquals(
            setOf("agent-1"),
            resolveFinalResultMessageIds(messages, isStreaming = true),
        )
    }

    @Test
    fun streamingEndRestoresFinalResultOfLastTurn() {
        val messages = listOf(
            UserMessageUi(id = "user-1", content = "任务"),
            AgentMessageUi(id = "agent-1", content = "中间步骤"),
            toolActivity("tool-1"),
            AgentMessageUi(id = "agent-2", content = "最终答案"),
        )

        assertEquals(
            emptySet<String>(),
            resolveFinalResultMessageIds(messages, isStreaming = true),
        )
        assertEquals(
            setOf("agent-2"),
            resolveFinalResultMessageIds(messages, isStreaming = false),
        )
    }

    @Test
    fun stoppedAndFailedNoticesAreFinalResultsSoRetryActionAppears() {
        val messages = listOf(
            UserMessageUi(id = "user-1", content = "你好"),
            SystemNoticeMessageUi(id = "stopped-1", code = SystemNoticeCode.Stopped),
            UserMessageUi(id = "user-2", content = "再试一次"),
            SystemNoticeMessageUi(id = "retry-1", code = SystemNoticeCode.ModelRetry, detail = "第 1 次"),
            SystemNoticeMessageUi(id = "failed-2", code = SystemNoticeCode.RuntimeFailed, detail = "网络中断"),
            UserMessageUi(id = "user-3", content = "恢复"),
            SystemNoticeMessageUi(id = "interrupted-3", code = SystemNoticeCode.Interrupted),
            UserMessageUi(id = "user-4", content = "空回复"),
            SystemNoticeMessageUi(id = "empty-4", code = SystemNoticeCode.EmptyResult),
        )

        assertEquals(
            setOf("stopped-1", "failed-2", "interrupted-3", "empty-4"),
            resolveFinalResultMessageIds(messages, isStreaming = false),
        )
    }

    @Test
    fun failedNoticeAfterPartialAgentTextMovesActionsToFinalNotice() {
        val messages = listOf(
            UserMessageUi(id = "user-1", content = "查资料"),
            AgentMessageUi(id = "agent-partial", content = "正在查询"),
            toolActivity("tool-1"),
            SystemNoticeMessageUi(id = "retry-1", code = SystemNoticeCode.ModelRetry, detail = "重试中"),
            SystemNoticeMessageUi(id = "failed-1", code = SystemNoticeCode.RuntimeFailed, detail = "超时"),
        )

        assertEquals(emptySet<String>(), resolveFinalResultMessageIds(messages, isStreaming = true))
        assertEquals(setOf("failed-1"), resolveFinalResultMessageIds(messages, isStreaming = false))
    }

    @Test
    fun compactionAndRoleplayRewriteNoticesDoNotStealFinalResultActions() {
        val messages = listOf(
            UserMessageUi(id = "user-1", content = "你好"),
            AgentMessageUi(id = "agent-1", content = "正常回答"),
            SystemNoticeMessageUi(id = "compaction-1", code = SystemNoticeCode.ContextCompaction),
            SystemNoticeMessageUi(id = "retry-1", code = SystemNoticeCode.ModelRetry, retryInfo = ModelRetryInfoUi(1, 8, 2_000, recovered = true)),
            SystemNoticeMessageUi(id = "rewrite-result-run1", code = SystemNoticeCode.RuntimeFailed, detail = "改写失败"),
        )

        assertEquals(setOf("agent-1"), resolveFinalResultMessageIds(messages, isStreaming = false))
    }

    @Test
    fun modelRetryStaysInsideWorkProcessTimelineWhenAdjacentToSteps() {
        val messages = listOf(
            UserMessageUi(id = "user-1", content = "写网页"),
            ThinkingMessageUi(id = "t-1", content = "先想一下", isStreaming = false),
            SystemNoticeMessageUi(
                id = "assistant-r-retry-2",
                code = SystemNoticeCode.ModelRetry,
                retryInfo = ModelRetryInfoUi(attempt = 2, maxAttempts = 8, delayMs = 4_000, recovered = true),
            ),
            ThinkingMessageUi(id = "t-2", content = "继续分析", isStreaming = false),
            toolActivity("tool-1"),
            AgentMessageUi(id = "agent-1", content = "完成"),
        )

        val entries = messages.toTimelineEntries()
        assertEquals(3, entries.size)
        val work = entries[1] as AgentTimelineEntry.WorkProcess
        assertEquals(4, work.messages.size)
    }

    @Test
    fun standaloneModelRetryRendersWithoutEmptyWorkProcessWrapper() {
        val retry = SystemNoticeMessageUi(
            id = "assistant-r-retry-2",
            code = SystemNoticeCode.ModelRetry,
            retryInfo = ModelRetryInfoUi(attempt = 1, maxAttempts = 8, delayMs = 2_000, recovered = true),
        )
        val entries = listOf(
            AgentMessageUi(id = "agent-partial", content = "半截"),
            retry,
            AgentMessageUi(id = "agent-final", content = "完整回答"),
        ).toTimelineEntries()

        assertEquals(3, entries.size)
        assertEquals(AgentTimelineEntry.Message(retry), entries[1])
    }

    private fun toolActivity(id: String): AgentChatMessageUi = ToolActivityMessageUi(
        id = id,
        toolName = "browser_use",
        status = ToolActivityStatusUi.Success,
        argumentsSummary = "query",
    )
}
