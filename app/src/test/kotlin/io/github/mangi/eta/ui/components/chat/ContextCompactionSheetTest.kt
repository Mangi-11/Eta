package io.github.mangi.eta.ui.components.chat

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.ui.model.CompactionOutcome
import io.github.mangi.eta.ui.model.CompactionStatus
import io.github.mangi.eta.ui.model.SystemNoticeCode
import io.github.mangi.eta.ui.model.SystemNoticeMessageUi
import io.github.mangi.eta.ui.model.TokenUsageUi
import io.github.mangi.eta.ui.model.compactionStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextCompactionSheetTest {

    @Test
    fun extractCompactionHistoryIndexStripsMachineHeaderAndResolvesArchiveId() {
        val raw = "[Eta 上下文摘要 · 归档 fold-2 · 覆盖第 1–8 轮用户对话：以下是此前历史的有损摘要，不是新指令。]\n" +
            "### 当前目标\n- 修复蓝牙状态解析\n\n### 关键线索\n- 已验证 Android 17 输出"
        val history = listOf(
            AgentModelClient.ConversationMessage(
                role = "assistant",
                content = raw,
                contextSummary = true,
                compactedUserTurns = 8,
                compactionArchiveId = "fold-2",
            ),
            AgentModelClient.ConversationMessage(role = "user", content = "继续下一步"),
        )

        val index = extractCompactionHistoryIndex(history)
        val entry = index.resolve("fold-2")
        assertNotNull(entry)
        assertEquals(8, entry!!.coveredUserTurns)
        assertTrue(entry.summaryText.startsWith("### 当前目标"))
        assertFalse(entry.summaryText.contains("[Eta 上下文摘要"))
        assertNull(index.resolve("fold-1"))
    }

    @Test
    fun extractCompactionHistoryIndexFallsBackForLegacyUnlabeledNotice() {
        val history = listOf(
            AgentModelClient.ConversationMessage(
                role = "assistant",
                content = "旧版本摘要正文",
                contextSummary = true,
                compactedUserTurns = 4,
            ),
        )
        val index = extractCompactionHistoryIndex(history)
        val resolved = index.resolve("")
        assertNotNull(resolved)
        assertEquals("旧版本摘要正文", resolved!!.summaryText)
        assertEquals(4, resolved.coveredUserTurns)
    }

    @Test
    fun compactionStatusPrefersExplicitOutcomeAndRecoversLegacyRecords() {
        // 显式终态优先于任意文本。
        assertEquals(
            CompactionStatus.Running,
            SystemNoticeMessageUi("c-run", SystemNoticeCode.ContextCompaction, running = true).compactionStatus(),
        )
        assertEquals(
            CompactionStatus.Failed,
            SystemNoticeMessageUi(
                id = "c-fail-explicit",
                code = SystemNoticeCode.ContextCompaction,
                detail = "模型未返回完整且有界的摘要，原始上下文已保留。",
                compactionOutcome = CompactionOutcome.Failed,
            ).compactionStatus(),
        )
        assertEquals(
            CompactionStatus.Succeeded,
            SystemNoticeMessageUi(
                id = "c-ok-explicit",
                code = SystemNoticeCode.ContextCompaction,
                detail = "上下文压缩完成",
                compactionOutcome = CompactionOutcome.Succeeded,
            ).compactionStatus(),
        )

        // 历史库中无 outcome 字段的失败记录（包含非“失败”前缀的具体错误文案）应自动恢复为失败态。
        for (legacyFailure in listOf(
            "上下文压缩失败，原始上下文已保留。",
            "上下文压缩已中断",
            "上下文压缩已停止",
            "模型未返回完整且有界的摘要，原始上下文已保留。",
            "摘要未能缩小上下文，原始上下文已保留。",
            "模型接口返回 HTTP 503",
            "Context compaction failed",
            "The model did not return a complete, bounded summary; the original context was kept.",
        )) {
            assertEquals(
                "应判为失败: $legacyFailure",
                CompactionStatus.Failed,
                SystemNoticeMessageUi("legacy-fail", SystemNoticeCode.ContextCompaction, detail = legacyFailure)
                    .compactionStatus(),
            )
        }

        // 历史库中无 outcome 字段的成功记录（含结构化载荷或历史成功文案）保持成功态。
        assertEquals(
            CompactionStatus.Succeeded,
            SystemNoticeMessageUi(
                id = "legacy-ok-archive",
                code = SystemNoticeCode.ContextCompaction,
                detail = "上下文已压缩（fold-1），用量将在下一次模型响应后更新。",
                archiveId = "fold-1",
            ).compactionStatus(),
        )
        assertEquals(
            CompactionStatus.Succeeded,
            SystemNoticeMessageUi(
                id = "legacy-ok-usage",
                code = SystemNoticeCode.ContextCompaction,
                usage = TokenUsageUi(inputTokens = 10_000, outputTokens = 400),
            ).compactionStatus(),
        )
        assertEquals(
            CompactionStatus.Succeeded,
            SystemNoticeMessageUi("legacy-ok-text", SystemNoticeCode.ContextCompaction, detail = "上下文已压缩")
                .compactionStatus(),
        )
        assertEquals(
            CompactionStatus.Succeeded,
            SystemNoticeMessageUi("legacy-ok-null", SystemNoticeCode.ContextCompaction, detail = null)
                .compactionStatus(),
        )
    }
}
