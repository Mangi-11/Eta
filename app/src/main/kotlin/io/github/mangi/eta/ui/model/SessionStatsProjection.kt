package io.github.mangi.eta.ui.model

import androidx.compose.runtime.Immutable
import io.github.mangi.eta.agent.subagent.SubagentActivitySnapshot

/**
 * 活跃 run 当前段尚未落盘到消息气泡的在途累计统计。
 * 运行期间解耦于正文气泡独立推进，使纯工具步也可实时刷新统计卡与上下文占用；
 * 若在途统计产生后又触发了上下文压缩，需抑制旧的 contextTokens，直至压缩后的下一模型响应返回。
 */
@Immutable
internal data class LiveTurnUsageUi(
    val usage: TokenUsageUi,
    val contextClearedByCompaction: Boolean = false,
    val carriedAcrossSupplement: Boolean = false,
)

/**
 * 当前展示窗口之前（sort_index < messageStartIndex）的全量统计前缀状态。
 * 保存数值累加器、最近上下文水位以及缓存归因游标，使窗口内增量折叠与全量顺序折叠严格等价。
 */
@Immutable
internal data class SessionStatsPrefixState(
    val turns: Int = 0,
    val steps: Int = 0,
    val llmMs: Long = 0L,
    val toolMs: Long = 0L,
    val ttftMs: Long = 0L,
    val ttftSteps: Int = 0,
    val decodeMs: Long = 0L,
    val decodeTokens: Long = 0L,
    val promptTokens: Long = 0L,
    val uncachedInputTokens: Long = 0L,
    val cacheWriteTokens: Long = 0L,
    val hasCacheWriteTokens: Boolean = false,
    val cachedTokens: Long = 0L,
    val outputTokens: Long = 0L,
    val reasoningTokens: Long = 0L,
    val compactionCount: Int = 0,
    val compactionPromptTokens: Long = 0L,
    val compactionUncachedTokens: Long = 0L,
    val compactionCacheWriteTokens: Long = 0L,
    val compactionCachedTokens: Long = 0L,
    val compactionOutputTokens: Long = 0L,
    val lastCompactionPromptTokens: Long? = null,
    val lastCompactionCachedTokens: Long? = null,
    val lastCompactionCacheWriteTokens: Long? = null,
    val lastCompactionOutputTokens: Long? = null,
    val lastCompactionArchiveId: String = "",
    val subagentCount: Int = 0,
    val subagentPromptTokens: Long = 0L,
    val subagentCachedTokens: Long = 0L,
    val subagentOutputTokens: Long = 0L,
    val hasTokenUsage: Boolean = false,
    val latestContextTokens: Int? = null,
    val diagnosticsCursor: CacheDiagnosticsCursor = CacheDiagnosticsCursor(),
) {
    companion object {
        val Empty = SessionStatsPrefixState()
    }
}

/**
 * 全会话统计与上下文占用的单遍折叠器。
 * 同一套折叠逻辑同时服务于数据库窗口外前缀投影和内存消息窗口投影，保证跨分页严格一致。
 */
internal class SessionStatsFold(
    prefix: SessionStatsPrefixState = SessionStatsPrefixState.Empty,
) {
    private var turns = prefix.turns
    private var steps = prefix.steps
    private var llmMs = prefix.llmMs
    private var toolMs = prefix.toolMs
    private var ttftMs = prefix.ttftMs
    private var ttftSteps = prefix.ttftSteps
    private var decodeMs = prefix.decodeMs
    private var decodeTokens = prefix.decodeTokens
    private var promptTokens = prefix.promptTokens
    private var uncachedInputTokens = prefix.uncachedInputTokens
    private var cacheWriteTokens = prefix.cacheWriteTokens
    private var hasCacheWriteTokens = prefix.hasCacheWriteTokens
    private var cachedTokens = prefix.cachedTokens
    private var outputTokens = prefix.outputTokens
    private var reasoningTokens = prefix.reasoningTokens
    private var compactionCount = prefix.compactionCount
    private var compactionPromptTokens = prefix.compactionPromptTokens
    private var compactionUncachedTokens = prefix.compactionUncachedTokens
    private var compactionCacheWriteTokens = prefix.compactionCacheWriteTokens
    private var compactionCachedTokens = prefix.compactionCachedTokens
    private var compactionOutputTokens = prefix.compactionOutputTokens
    private var lastCompactionPromptTokens = prefix.lastCompactionPromptTokens
    private var lastCompactionCachedTokens = prefix.lastCompactionCachedTokens
    private var lastCompactionCacheWriteTokens = prefix.lastCompactionCacheWriteTokens
    private var lastCompactionOutputTokens = prefix.lastCompactionOutputTokens
    private var lastCompactionArchiveId = prefix.lastCompactionArchiveId
    private var subagentCount = prefix.subagentCount
    private var subagentPromptTokens = prefix.subagentPromptTokens
    private var subagentCachedTokens = prefix.subagentCachedTokens
    private var subagentOutputTokens = prefix.subagentOutputTokens
    private var hasTokenUsage = prefix.hasTokenUsage
    private var latestContextTokens: Int? = prefix.latestContextTokens
    private val diagnostics = CacheUsageDiagnostics.Analyzer(prefix.diagnosticsCursor)

    fun acceptMainUsage(
        usage: TokenUsageUi,
        updateContextTokens: Boolean = true,
        countTowardCompactionPayback: Boolean = true,
    ) {
        val turnSteps = (usage.stepCount ?: 1).coerceAtLeast(1)
        turns += 1
        steps += turnSteps
        usage.llmMs?.takeIf { it > 0L }?.let { llmMs += it }
        usage.toolMs?.takeIf { it > 0L }?.let { toolMs += it }
        val recordedTtftSteps = usage.ttftSteps ?: if (usage.ttftMs != null) 1 else 0
        if (recordedTtftSteps > 0 && usage.ttftMs != null && usage.ttftMs > 0L) {
            ttftMs += usage.ttftMs
            ttftSteps += recordedTtftSteps
        }
        val turnDecodeTokens = usage.decodeTokens ?: usage.outputTokens
        if (usage.decodeMs != null && usage.decodeMs > 0L && turnDecodeTokens != null && turnDecodeTokens > 0) {
            decodeMs += usage.decodeMs
            decodeTokens += turnDecodeTokens.toLong()
        }
        if (updateContextTokens) {
            usage.contextTokens?.let { latestContextTokens = it }
        }
        val rawOut = (usage.outputTokens ?: 0).coerceAtLeast(0).toLong()
        val rawReasoning = (usage.reasoningTokens ?: 0).coerceAtLeast(0).toLong()
        if (usage.inputTokens != null ||
            usage.cachedTokens != null ||
            usage.cacheWriteTokens != null ||
            usage.outputTokens != null ||
            usage.contextTokens != null
        ) {
            hasTokenUsage = true
            val breakdown = CacheUsageDiagnostics.resolvePromptBreakdown(usage)
            if (breakdown.hasWriteTokens) hasCacheWriteTokens = true
            promptTokens += breakdown.promptTokens
            uncachedInputTokens += breakdown.uncachedInputTokens
            cacheWriteTokens += breakdown.cacheWriteTokens
            cachedTokens += breakdown.cacheReadTokens
            outputTokens += rawOut
            reasoningTokens += rawReasoning
            diagnostics.acceptTurnUsage(
                usage = usage,
                countTowardCompactionPayback = countTowardCompactionPayback,
            )
        }
    }

    fun acceptCompaction(
        archiveId: String,
        detail: String?,
        tokensBefore: Int?,
        usage: TokenUsageUi?,
        running: Boolean = false,
        outcome: CompactionOutcome? = null,
        summaryText: String? = null,
        coveredUserTurns: Int? = null,
        contextTokens: Int? = null,
    ) {
        val status = resolveCompactionStatus(
            running = running,
            outcome = outcome,
            archiveId = archiveId,
            usage = usage,
            summaryText = summaryText,
            coveredUserTurns = coveredUserTurns,
            contextTokens = contextTokens,
            detail = detail,
        )
        // 仅在压缩真正提交成功后才使旧水位失效；进行中、失败或停止时原始上下文仍在，保留原水位。
        if (status != CompactionStatus.Succeeded) return
        latestContextTokens = null
        diagnostics.acceptCompaction(
            archiveId = archiveId,
            detail = detail,
            tokensBefore = tokensBefore,
            usage = usage,
            outcome = outcome,
            summaryText = summaryText,
            coveredUserTurns = coveredUserTurns,
            contextTokens = contextTokens,
        )
        if (usage == null) return
        val breakdown = CacheUsageDiagnostics.resolvePromptBreakdown(usage)
        val out = (usage.outputTokens ?: 0).coerceAtLeast(0).toLong()
        if (breakdown.promptTokens > 0L || out > 0L || breakdown.cacheReadTokens > 0L) {
            hasTokenUsage = true
            compactionCount += 1
            compactionPromptTokens += breakdown.promptTokens
            compactionUncachedTokens += breakdown.uncachedInputTokens
            compactionCacheWriteTokens += breakdown.cacheWriteTokens
            compactionCachedTokens += breakdown.cacheReadTokens
            compactionOutputTokens += out
            lastCompactionPromptTokens = breakdown.promptTokens
            lastCompactionCachedTokens = breakdown.cacheReadTokens
            lastCompactionCacheWriteTokens = breakdown.cacheWriteTokens
            lastCompactionOutputTokens = out
            lastCompactionArchiveId = archiveId
            usage.llmMs?.takeIf { it > 0L }?.let { llmMs += it }
        }
    }

    fun acceptSubagent(
        inputTokens: Int,
        cachedTokens: Int,
        outputTokens: Int,
    ) {
        val safeIn = inputTokens.coerceAtLeast(0).toLong()
        val safeCached = cachedTokens.coerceAtLeast(0).toLong()
        val safeOut = outputTokens.coerceAtLeast(0).toLong()
        if (safeIn > 0L || safeOut > 0L || safeCached > 0L) {
            hasTokenUsage = true
            subagentCount += 1
            subagentPromptTokens += safeIn
            subagentCachedTokens += safeCached
            subagentOutputTokens += safeOut
        }
    }

    fun acceptMessages(messages: List<AgentChatMessageUi>): SessionStatsFold {
        messages.forEach { message ->
            when (message) {
                is AgentMessageUi -> message.usage?.let { acceptMainUsage(it) }
                is SystemNoticeMessageUi -> {
                    if (message.code == SystemNoticeCode.ContextCompaction) {
                        acceptCompaction(
                            archiveId = message.archiveId,
                            detail = message.detail,
                            tokensBefore = message.tokensBefore,
                            usage = message.usage,
                            running = message.running,
                            outcome = message.compactionOutcome,
                            summaryText = message.summaryText,
                            coveredUserTurns = message.coveredUserTurns,
                            contextTokens = message.contextTokens,
                        )
                    } else {
                        message.usage?.let { acceptMainUsage(it) }
                    }
                }
                is ToolActivityMessageUi -> {
                    if (message.toolName == "subagent" && !message.command.isNullOrBlank()) {
                        SubagentActivitySnapshot.decode(message.command)?.usage?.let { subUsage ->
                            acceptSubagent(
                                inputTokens = subUsage.inputTokens,
                                cachedTokens = subUsage.cachedTokens,
                                outputTokens = subUsage.outputTokens,
                            )
                        }
                    }
                }
                else -> Unit
            }
        }
        return this
    }

    fun acceptLiveTurnUsage(live: LiveTurnUsageUi?): SessionStatsFold {
        if (live == null || live.usage.isEmpty) return this
        acceptMainUsage(
            usage = live.usage,
            updateContextTokens = !live.contextClearedByCompaction,
            countTowardCompactionPayback = !live.contextClearedByCompaction,
        )
        return this
    }

    fun toPrefixState(): SessionStatsPrefixState = SessionStatsPrefixState(
        turns = turns,
        steps = steps,
        llmMs = llmMs,
        toolMs = toolMs,
        ttftMs = ttftMs,
        ttftSteps = ttftSteps,
        decodeMs = decodeMs,
        decodeTokens = decodeTokens,
        promptTokens = promptTokens,
        uncachedInputTokens = uncachedInputTokens,
        cacheWriteTokens = cacheWriteTokens,
        hasCacheWriteTokens = hasCacheWriteTokens,
        cachedTokens = cachedTokens,
        outputTokens = outputTokens,
        reasoningTokens = reasoningTokens,
        compactionCount = compactionCount,
        compactionPromptTokens = compactionPromptTokens,
        compactionUncachedTokens = compactionUncachedTokens,
        compactionCacheWriteTokens = compactionCacheWriteTokens,
        compactionCachedTokens = compactionCachedTokens,
        compactionOutputTokens = compactionOutputTokens,
        lastCompactionPromptTokens = lastCompactionPromptTokens,
        lastCompactionCachedTokens = lastCompactionCachedTokens,
        lastCompactionCacheWriteTokens = lastCompactionCacheWriteTokens,
        lastCompactionOutputTokens = lastCompactionOutputTokens,
        lastCompactionArchiveId = lastCompactionArchiveId,
        subagentCount = subagentCount,
        subagentPromptTokens = subagentPromptTokens,
        subagentCachedTokens = subagentCachedTokens,
        subagentOutputTokens = subagentOutputTokens,
        hasTokenUsage = hasTokenUsage,
        latestContextTokens = latestContextTokens,
        diagnosticsCursor = diagnostics.toCursor(),
    )

    fun toSummary(): SessionStatsSummaryUi {
        val report = diagnostics.report()
        val payback = report.lastCompactionPayback
        return SessionStatsSummaryUi(
            turns = turns,
            steps = steps,
            llmMs = llmMs,
            toolMs = toolMs,
            ttftMs = ttftMs,
            ttftSteps = ttftSteps,
            decodeMs = decodeMs,
            decodeTokens = decodeTokens,
            promptTokens = promptTokens,
            uncachedInputTokens = uncachedInputTokens,
            cacheWriteTokens = cacheWriteTokens,
            hasCacheWriteTokens = hasCacheWriteTokens,
            cachedTokens = cachedTokens,
            outputTokens = outputTokens,
            reasoningTokens = reasoningTokens,
            compactionCount = compactionCount,
            compactionPromptTokens = compactionPromptTokens,
            compactionUncachedTokens = compactionUncachedTokens,
            compactionCacheWriteTokens = compactionCacheWriteTokens,
            compactionCachedTokens = compactionCachedTokens,
            compactionOutputTokens = compactionOutputTokens,
            lastCompactionPromptTokens = lastCompactionPromptTokens,
            lastCompactionCachedTokens = lastCompactionCachedTokens,
            lastCompactionCacheWriteTokens = lastCompactionCacheWriteTokens,
            lastCompactionOutputTokens = lastCompactionOutputTokens,
            lastCompactionArchiveId = lastCompactionArchiveId,
            lastCompactionPaybackTurns = payback?.paybackTurns,
            lastCompactionTurnsAfter = payback?.turnsAfter ?: 0,
            lastCompactionPaidBack = payback?.paidBack ?: false,
            subagentCount = subagentCount,
            subagentPromptTokens = subagentPromptTokens,
            subagentCachedTokens = subagentCachedTokens,
            subagentOutputTokens = subagentOutputTokens,
            ttlOrPrefixMissTokens = report.attribution.ttlOrPrefixMissTokens,
            compactionRepayTokens = report.attribution.compactionRepayTokens,
            hasTokenUsage = hasTokenUsage,
        )
    }

    fun toContextUsage(contextWindow: Int?): AgentContextUsageUi =
        AgentContextUsageUi(
            contextTokens = latestContextTokens,
            contextWindow = contextWindow,
            sessionStats = toSummary(),
        )
}
