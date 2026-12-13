package io.github.mangi.eta.ui.components.chat

import io.github.mangi.eta.agent.model.provider.AgentModelClient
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
    fun isCompactionFailureDetailMatchesFailureAndIgnoresSuccess() {
        assertTrue(isCompactionFailureDetail("上下文压缩失败，原始上下文已保留。"))
        assertTrue(isCompactionFailureDetail("上下文压缩已中断"))
        assertTrue(isCompactionFailureDetail("上下文压缩已停止"))
        assertFalse(isCompactionFailureDetail("上下文已压缩（fold-1），用量将在下一次模型响应后更新。"))
        assertFalse(isCompactionFailureDetail(null))
    }
}
