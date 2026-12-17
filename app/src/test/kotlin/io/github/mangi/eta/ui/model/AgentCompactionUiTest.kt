package io.github.mangi.eta.ui.model

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import org.junit.Assert.*
import org.junit.Test

class AgentCompactionUiTest {
    @Test
    fun manualActionRequiresIdleCompletedHistory() {
        val empty = AgentChatUiState(emptyList(), input = "草稿", isStreaming = false, thinkingEnabled = false)
        assertFalse(empty.canCompactContext)
        val ready = empty.copy(history = listOf(AgentModelClient.ConversationMessage("assistant", "已完成")))
        assertTrue(ready.canCompactContext)
        assertFalse(ready.copy(isStreaming = true).canCompactContext)
        assertFalse(empty.copy(history = listOf(AgentModelClient.ConversationMessage("assistant", "仅摘要", contextSummary = true))).canCompactContext)
    }

    @Test
    fun compactionInvalidatesPreviousUsageUntilNextModelResponse() {
        val response = AgentMessageUi("answer", "答案", usage = TokenUsageUi(contextTokens = 30_000))
        val compaction = SystemNoticeMessageUi("compact", SystemNoticeCode.ContextCompaction,
            "已压缩", contextTokens = 3_000)
        val usage = latestContextUsage(listOf(response, compaction), null)
        assertNull(usage.contextTokens)
        val next = latestContextUsage(listOf(response, compaction, response.copy(id = "next", usage = TokenUsageUi(contextTokens = 4_000))), null)
        assertEquals(4_000, next.contextTokens)
    }

    @Test
    fun failedOrRunningCompactionPreservesPreviousContextUsage() {
        val response = AgentMessageUi("answer", "答案", usage = TokenUsageUi(contextTokens = 266_794))
        val runningCompaction = SystemNoticeMessageUi(
            id = "compact-running",
            code = SystemNoticeCode.ContextCompaction,
            detail = "正在压缩上下文…",
            running = true,
        )
        assertEquals(266_794, latestContextUsage(listOf(response, runningCompaction), null).contextTokens)

        val explicitFailed = SystemNoticeMessageUi(
            id = "compact-failed",
            code = SystemNoticeCode.ContextCompaction,
            detail = "模型生成摘要时输出被截断，原始上下文已保留。",
            compactionOutcome = CompactionOutcome.Failed,
        )
        assertEquals(266_794, latestContextUsage(listOf(response, explicitFailed), null).contextTokens)

        val legacyFailed = SystemNoticeMessageUi(
            id = "compact-legacy-failed",
            code = SystemNoticeCode.ContextCompaction,
            detail = "模型未返回完整且有界的摘要，原始上下文已保留。",
        )
        assertEquals(266_794, latestContextUsage(listOf(response, legacyFailed), null).contextTokens)
    }
}
