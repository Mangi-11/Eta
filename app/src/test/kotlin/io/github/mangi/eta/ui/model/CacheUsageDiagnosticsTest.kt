package io.github.mangi.eta.ui.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CacheUsageDiagnosticsTest {
    @Test
    fun attributionSatisfiesExactTokenIdentityAcrossGrowthCompactionAndTtlExpiry() {
        val messages = listOf(
            // 第 1 轮：冷启动 10,000（全部归入增量新内容）
            AgentMessageUi(
                id = "a1",
                content = "r1",
                usage = TokenUsageUi(
                    contextTokens = 10_200,
                    inputTokens = 10_000,
                    cachedTokens = 0,
                    outputTokens = 200,
                    stepCount = 1,
                ),
            ),
            // 第 2 轮：增长到 12,000，命中 10,000，增量 2,000
            AgentMessageUi(
                id = "a2",
                content = "r2",
                usage = TokenUsageUi(
                    contextTokens = 12_300,
                    inputTokens = 12_000,
                    cachedTokens = 10_000,
                    outputTokens = 300,
                    stepCount = 1,
                ),
            ),
            // 发生压缩（前文 80,000，摘要输出 1,000，压缩请求 98% 缓存命中）
            SystemNoticeMessageUi(
                id = "c1",
                code = SystemNoticeCode.ContextCompaction,
                archiveId = "fold-1",
                tokensBefore = 80_000,
                usage = TokenUsageUi(
                    inputTokens = 80_500,
                    cachedTokens = 79_000,
                    outputTokens = 1_000,
                ),
            ),
            // 压缩后首轮：重建上下文到 15,000（4,000 命中，11,000 计为压缩重付）
            AgentMessageUi(
                id = "a3",
                content = "r3",
                usage = TokenUsageUi(
                    contextTokens = 15_200,
                    inputTokens = 15_000,
                    cachedTokens = 4_000,
                    outputTokens = 200,
                    stepCount = 1,
                ),
            ),
            // 随后 TTL 过期：输入 16,000，cached = 0 -> 1,000 为增量，15,000 为非增量未命中
            AgentMessageUi(
                id = "a4",
                content = "r4",
                usage = TokenUsageUi(
                    contextTokens = 16_200,
                    inputTokens = 16_000,
                    cachedTokens = 0,
                    outputTokens = 200,
                    stepCount = 1,
                ),
            ),
        )

        val report = CacheUsageDiagnostics.analyze(messages)
        val attr = report.attribution
        assertTrue(attr.identityValid)
        assertEquals(53_000L, attr.totalInputTokens)
        assertEquals(14_000L, attr.cachedTokens)
        assertEquals(13_000L, attr.newContentTokens)
        assertEquals(11_000L, attr.compactionRepayTokens)
        assertEquals(15_000L, attr.ttlOrPrefixMissTokens)
        assertEquals(
            attr.totalInputTokens,
            attr.cachedTokens + attr.newContentTokens + attr.compactionRepayTokens + attr.ttlOrPrefixMissTokens,
        )

        val payback = checkNotNull(report.lastCompactionPayback)
        assertEquals("fold-1", payback.archiveId)
        assertEquals(2, payback.turnsAfter)
        assertNotNull(payback.paybackTurns)
        assertTrue(payback.paidBack)
    }

    @Test
    fun incrementalAnalyzerFromPrefixCursorMatchesFullPassAtEverySplit() {
        val messages = listOf(
            AgentMessageUi(
                id = "a1",
                content = "r1",
                usage = TokenUsageUi(contextTokens = 10_200, inputTokens = 10_000, cachedTokens = 0, outputTokens = 200, stepCount = 1),
            ),
            AgentMessageUi(
                id = "a2",
                content = "r2",
                usage = TokenUsageUi(contextTokens = 12_300, inputTokens = 12_000, cachedTokens = 10_000, outputTokens = 300, stepCount = 1),
            ),
            SystemNoticeMessageUi(
                id = "c1",
                code = SystemNoticeCode.ContextCompaction,
                archiveId = "fold-1",
                tokensBefore = 80_000,
                usage = TokenUsageUi(inputTokens = 80_500, cachedTokens = 79_000, outputTokens = 1_000),
            ),
            SystemNoticeMessageUi(
                id = "stop-1",
                code = SystemNoticeCode.Stopped,
                usage = TokenUsageUi(contextTokens = 15_200, inputTokens = 15_000, cachedTokens = 4_000, outputTokens = 200, stepCount = 1),
            ),
            AgentMessageUi(
                id = "a4",
                content = "r4",
                usage = TokenUsageUi(contextTokens = 16_200, inputTokens = 16_000, cachedTokens = 0, outputTokens = 200, stepCount = 1),
            ),
        )

        val fullReport = CacheUsageDiagnostics.analyze(messages)
        for (split in 0..messages.size) {
            val prefix = SessionStatsFold().acceptMessages(messages.subList(0, split)).toPrefixState()
            val combined = SessionStatsFold(prefix).acceptMessages(messages.subList(split, messages.size)).toSummary()
            assertEquals("split=$split ttlOrPrefixMissTokens", fullReport.attribution.ttlOrPrefixMissTokens, combined.ttlOrPrefixMissTokens)
            assertEquals("split=$split compactionRepayTokens", fullReport.attribution.compactionRepayTokens, combined.compactionRepayTokens)
            assertEquals("split=$split paybackTurns", fullReport.lastCompactionPayback?.paybackTurns, combined.lastCompactionPaybackTurns)
            assertEquals("split=$split turnsAfter", fullReport.lastCompactionPayback?.turnsAfter ?: 0, combined.lastCompactionTurnsAfter)
            assertEquals("split=$split paidBack", fullReport.lastCompactionPayback?.paidBack ?: false, combined.lastCompactionPaidBack)
        }
    }

    @Test
    fun paybackMarksNotPaidBackWhenTooFewTurnsFollowExpensiveCompaction() {
        val messages = listOf(
            AgentMessageUi(
                id = "a1",
                content = "r1",
                usage = TokenUsageUi(inputTokens = 40_000, cachedTokens = 35_000, outputTokens = 200, stepCount = 1),
            ),
            SystemNoticeMessageUi(
                id = "c1",
                code = SystemNoticeCode.ContextCompaction,
                archiveId = "fold-1",
                tokensBefore = 40_000,
                usage = TokenUsageUi(
                    inputTokens = 40_000,
                    cachedTokens = 0,
                    cacheWriteTokens = 38_000,
                    outputTokens = 3_000,
                ),
            ),
            AgentMessageUi(
                id = "a2",
                content = "r2",
                usage = TokenUsageUi(inputTokens = 12_000, cachedTokens = 2_000, outputTokens = 200, stepCount = 1),
            ),
        )

        val payback = checkNotNull(CacheUsageDiagnostics.analyze(messages).lastCompactionPayback)
        assertEquals(1, payback.turnsAfter)
        assertTrue((payback.paybackTurns ?: 0) > 1)
        assertFalse(payback.paidBack)
    }

    @Test
    fun failedCompactionDoesNotStartPaybackTrackingOrResetCacheBaseline() {
        val messages = listOf(
            AgentMessageUi(
                id = "a1",
                content = "r1",
                usage = TokenUsageUi(contextTokens = 100_000, inputTokens = 98_000, cachedTokens = 80_000, outputTokens = 2_000, stepCount = 1),
            ),
            SystemNoticeMessageUi(
                id = "c-fail",
                code = SystemNoticeCode.ContextCompaction,
                detail = "模型未返回完整且有界的摘要，原始上下文已保留。",
                compactionOutcome = CompactionOutcome.Failed,
            ),
            AgentMessageUi(
                id = "a2",
                content = "r2",
                usage = TokenUsageUi(contextTokens = 102_000, inputTokens = 100_000, cachedTokens = 96_000, outputTokens = 2_000, stepCount = 1),
            ),
        )
        val report = CacheUsageDiagnostics.analyze(messages)
        assertEquals(null, report.lastCompactionPayback)
        assertEquals(0L, report.attribution.compactionRepayTokens)
        assertTrue(report.attribution.identityValid)
    }
}
