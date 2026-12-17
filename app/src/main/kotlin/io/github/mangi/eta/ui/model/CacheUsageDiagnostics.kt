package io.github.mangi.eta.ui.model

import androidx.compose.runtime.Immutable
import kotlin.math.ceil
import kotlin.math.max

internal data class PromptTokenBreakdown(
    val promptTokens: Long,
    val uncachedInputTokens: Long,
    val cacheWriteTokens: Long,
    val cacheReadTokens: Long,
    val hasWriteTokens: Boolean,
)

internal data class CacheAttributionSummary(
    val totalInputTokens: Long = 0L,
    val cachedTokens: Long = 0L,
    val newContentTokens: Long = 0L,
    val compactionRepayTokens: Long = 0L,
    val ttlOrPrefixMissTokens: Long = 0L,
    val identityValid: Boolean = true,
)

internal data class CompactionPaybackSummary(
    val archiveId: String = "",
    val tokensBefore: Long? = null,
    val compactionInputTokens: Long = 0L,
    val compactionCachedTokens: Long = 0L,
    val compactionCacheWriteTokens: Long = 0L,
    val compactionOutputTokens: Long = 0L,
    val postCompactionContextTokens: Long? = null,
    val turnsAfter: Int = 0,
    val paybackTurns: Int? = null,
    val paidBack: Boolean = false,
)

internal data class CacheDiagnosticsReport(
    val attribution: CacheAttributionSummary = CacheAttributionSummary(),
    val lastCompactionPayback: CompactionPaybackSummary? = null,
)

@Immutable
internal data class ActiveCompactionCursor(
    val archiveId: String,
    val tokensBefore: Long?,
    val compactionInput: Long,
    val compactionCached: Long,
    val compactionCacheWrite: Long,
    val compactionOutput: Long,
    val awaitingRebuild: Boolean = true,
    val postRebuildMiss: Long = 0L,
    val postContextTokens: Long? = null,
    val turnsAfter: Int = 0,
)

/**
 * 缓存归因状态机的可序列化前缀快照。
 * 保存窗口外已扫描历史的累加结果与最近一次上下文/压缩边界，使分页窗口内折叠可无缝续接。
 */
@Immutable
internal data class CacheDiagnosticsCursor(
    val totalInput: Long = 0L,
    val totalCached: Long = 0L,
    val totalNewContent: Long = 0L,
    val totalCompRepay: Long = 0L,
    val totalTtlMiss: Long = 0L,
    val identityValid: Boolean = true,
    val prevEndInput: Long? = null,
    val currentCompaction: ActiveCompactionCursor? = null,
)

internal object CacheUsageDiagnostics {
    private const val MIN_CACHEABLE_BASELINE = 1_024L
    private const val READ_PRICE_RATIO = 0.1
    private const val OUTPUT_PRICE_RATIO = 4.0

    fun resolvePromptBreakdown(usage: TokenUsageUi): PromptTokenBreakdown {
        val rawInput = (usage.inputTokens ?: 0).coerceAtLeast(0).toLong()
        val rawCacheRead = (usage.cachedTokens ?: 0).coerceAtLeast(0).toLong()
        val rawCacheWrite = (usage.cacheWriteTokens ?: 0).coerceAtLeast(0).toLong()
        val rawOut = (usage.outputTokens ?: 0).coerceAtLeast(0).toLong()
        val rawNonMiss = rawCacheRead + rawCacheWrite
        val prompt = when {
            rawInput >= rawNonMiss && rawInput > 0L -> rawInput
            rawInput > 0L && rawNonMiss > 0L -> rawInput + rawNonMiss
            else -> maxOf(rawInput, rawNonMiss, ((usage.contextTokens ?: 0).toLong() - rawOut).coerceAtLeast(0L))
        }
        val cacheRead = rawCacheRead.coerceAtMost(prompt)
        val cacheWrite = rawCacheWrite.coerceAtMost((prompt - cacheRead).coerceAtLeast(0L))
        val uncached = (prompt - cacheRead - cacheWrite).coerceAtLeast(0L)
        return PromptTokenBreakdown(
            promptTokens = prompt,
            uncachedInputTokens = uncached,
            cacheWriteTokens = cacheWrite,
            cacheReadTokens = cacheRead,
            hasWriteTokens = usage.cacheWriteTokens != null,
        )
    }

    internal class Analyzer(initial: CacheDiagnosticsCursor = CacheDiagnosticsCursor()) {
        private var totalInput = initial.totalInput
        private var totalCached = initial.totalCached
        private var totalNewContent = initial.totalNewContent
        private var totalCompRepay = initial.totalCompRepay
        private var totalTtlMiss = initial.totalTtlMiss
        private var identityValid = initial.identityValid
        private var prevEndInput: Long? = initial.prevEndInput
        private var currentCompaction: MutableCompaction? = initial.currentCompaction?.let {
            MutableCompaction(
                archiveId = it.archiveId,
                tokensBefore = it.tokensBefore,
                compactionInput = it.compactionInput,
                compactionCached = it.compactionCached,
                compactionCacheWrite = it.compactionCacheWrite,
                compactionOutput = it.compactionOutput,
                awaitingRebuild = it.awaitingRebuild,
                postRebuildMiss = it.postRebuildMiss,
                postContextTokens = it.postContextTokens,
                turnsAfter = it.turnsAfter,
            )
        }

        private class MutableCompaction(
            val archiveId: String,
            val tokensBefore: Long?,
            val compactionInput: Long,
            val compactionCached: Long,
            val compactionCacheWrite: Long,
            val compactionOutput: Long,
            var awaitingRebuild: Boolean = true,
            var postRebuildMiss: Long = 0L,
            var postContextTokens: Long? = null,
            var turnsAfter: Int = 0,
        )

        fun acceptCompaction(
            archiveId: String,
            detail: String?,
            tokensBefore: Int?,
            usage: TokenUsageUi?,
            outcome: CompactionOutcome? = null,
            summaryText: String? = null,
            coveredUserTurns: Int? = null,
            contextTokens: Int? = null,
        ) {
            val status = resolveCompactionStatus(
                running = false,
                outcome = outcome,
                archiveId = archiveId,
                usage = usage,
                summaryText = summaryText,
                coveredUserTurns = coveredUserTurns,
                contextTokens = contextTokens,
                detail = detail,
            )
            if (status != CompactionStatus.Succeeded) return
            if (usage == null && archiveId.isBlank()) return
            val breakdown = usage?.let(::resolvePromptBreakdown)
            currentCompaction = MutableCompaction(
                archiveId = archiveId,
                tokensBefore = tokensBefore?.toLong() ?: prevEndInput,
                compactionInput = breakdown?.promptTokens ?: 0L,
                compactionCached = breakdown?.cacheReadTokens ?: 0L,
                compactionCacheWrite = breakdown?.cacheWriteTokens ?: 0L,
                compactionOutput = (usage?.outputTokens ?: 0).coerceAtLeast(0).toLong(),
            )
        }

        fun acceptTurnUsage(
            usage: TokenUsageUi,
            countTowardCompactionPayback: Boolean = true,
        ) {
            if (usage.inputTokens == null && usage.cachedTokens == null &&
                usage.cacheWriteTokens == null && usage.contextTokens == null
            ) {
                return
            }
            val breakdown = resolvePromptBreakdown(usage)
            val steps = (usage.stepCount ?: 1).coerceAtLeast(1)
            val missed = (breakdown.promptTokens - breakdown.cacheReadTokens).coerceAtLeast(0L)
            val stepEndInput = if (steps <= 1) {
                breakdown.promptTokens
            } else {
                val ctx = usage.contextTokens?.toLong() ?: (breakdown.promptTokens / steps)
                val avgOut = (usage.outputTokens ?: 0).toLong() / steps
                (ctx - avgOut).coerceAtLeast(0L)
            }

            val active = if (countTowardCompactionPayback) currentCompaction else null
            val newContent: Long
            val compRepay: Long
            val ttlRepay: Long
            val baseline = prevEndInput
            when {
                baseline == null -> {
                    newContent = missed
                    compRepay = 0L
                    ttlRepay = 0L
                }
                active != null && active.awaitingRebuild -> {
                    val preCompactionBaseline = maxOf(baseline, active.tokensBefore ?: 0L)
                    val growth = if (steps <= 1) {
                        (breakdown.promptTokens - preCompactionBaseline).coerceAtLeast(0L)
                    } else {
                        0L
                    }
                    newContent = minOf(missed, growth)
                    compRepay = (missed - newContent).coerceAtLeast(0L)
                    ttlRepay = 0L
                    active.awaitingRebuild = false
                    active.postRebuildMiss = compRepay
                    active.postContextTokens = stepEndInput.takeIf { it > 0L }
                }
                steps <= 1 -> {
                    val growth = (breakdown.promptTokens - baseline).coerceAtLeast(0L)
                    newContent = minOf(missed, growth)
                    compRepay = 0L
                    ttlRepay = (missed - newContent).coerceAtLeast(0L)
                }
                else -> {
                    if (breakdown.cacheReadTokens == 0L && baseline >= MIN_CACHEABLE_BASELINE) {
                        ttlRepay = minOf(missed, baseline)
                        newContent = (missed - ttlRepay).coerceAtLeast(0L)
                    } else {
                        newContent = missed
                        ttlRepay = 0L
                    }
                    compRepay = 0L
                }
            }

            if (breakdown.cacheReadTokens + newContent + compRepay + ttlRepay != breakdown.promptTokens) {
                identityValid = false
            }
            totalInput += breakdown.promptTokens
            totalCached += breakdown.cacheReadTokens
            totalNewContent += newContent
            totalCompRepay += compRepay
            totalTtlMiss += ttlRepay
            if (countTowardCompactionPayback) {
                prevEndInput = stepEndInput
                active?.let { it.turnsAfter += 1 }
            }
        }

        fun toCursor(): CacheDiagnosticsCursor = CacheDiagnosticsCursor(
            totalInput = totalInput,
            totalCached = totalCached,
            totalNewContent = totalNewContent,
            totalCompRepay = totalCompRepay,
            totalTtlMiss = totalTtlMiss,
            identityValid = identityValid,
            prevEndInput = prevEndInput,
            currentCompaction = currentCompaction?.let {
                ActiveCompactionCursor(
                    archiveId = it.archiveId,
                    tokensBefore = it.tokensBefore,
                    compactionInput = it.compactionInput,
                    compactionCached = it.compactionCached,
                    compactionCacheWrite = it.compactionCacheWrite,
                    compactionOutput = it.compactionOutput,
                    awaitingRebuild = it.awaitingRebuild,
                    postRebuildMiss = it.postRebuildMiss,
                    postContextTokens = it.postContextTokens,
                    turnsAfter = it.turnsAfter,
                )
            },
        )

        fun report(): CacheDiagnosticsReport {
            val lastPayback = currentCompaction?.let { compact ->
                val beforeSize = compact.tokensBefore ?: compact.compactionInput
                val postSize = compact.postContextTokens ?: compact.compactionOutput
                val compactionMiss = (compact.compactionInput - compact.compactionCached).coerceAtLeast(0L)
                val totalRepay = compactionMiss + compact.postRebuildMiss
                val writeRatio = if (compact.compactionCacheWrite > 0L) 1.25 else 1.0
                val oneTimeCost = max(
                    0.0,
                    (writeRatio - READ_PRICE_RATIO) * totalRepay +
                        OUTPUT_PRICE_RATIO * compact.compactionOutput -
                        READ_PRICE_RATIO * beforeSize,
                )
                val savedPerTurn = max(0.0, (beforeSize - postSize) * READ_PRICE_RATIO)
                val paybackTurns = if (savedPerTurn > 0.0 && beforeSize > postSize) {
                    ceil(oneTimeCost / savedPerTurn).toInt()
                } else {
                    null
                }
                CompactionPaybackSummary(
                    archiveId = compact.archiveId,
                    tokensBefore = compact.tokensBefore,
                    compactionInputTokens = compact.compactionInput,
                    compactionCachedTokens = compact.compactionCached,
                    compactionCacheWriteTokens = compact.compactionCacheWrite,
                    compactionOutputTokens = compact.compactionOutput,
                    postCompactionContextTokens = compact.postContextTokens,
                    turnsAfter = compact.turnsAfter,
                    paybackTurns = paybackTurns,
                    paidBack = paybackTurns != null && compact.turnsAfter >= paybackTurns,
                )
            }

            return CacheDiagnosticsReport(
                attribution = CacheAttributionSummary(
                    totalInputTokens = totalInput,
                    cachedTokens = totalCached,
                    newContentTokens = totalNewContent,
                    compactionRepayTokens = totalCompRepay,
                    ttlOrPrefixMissTokens = totalTtlMiss,
                    identityValid = identityValid &&
                        (totalInput == totalCached + totalNewContent + totalCompRepay + totalTtlMiss),
                ),
                lastCompactionPayback = lastPayback,
            )
        }
    }

    fun analyze(messages: List<AgentChatMessageUi>): CacheDiagnosticsReport {
        val analyzer = Analyzer()
        messages.forEach { message ->
            when (message) {
                is SystemNoticeMessageUi -> {
                    if (message.code == SystemNoticeCode.ContextCompaction && !message.running) {
                        analyzer.acceptCompaction(
                            archiveId = message.archiveId,
                            detail = message.detail,
                            tokensBefore = message.tokensBefore,
                            usage = message.usage,
                            outcome = message.compactionOutcome,
                            summaryText = message.summaryText,
                            coveredUserTurns = message.coveredUserTurns,
                            contextTokens = message.contextTokens,
                        )
                    } else if (message.code != SystemNoticeCode.ContextCompaction) {
                        message.usage?.let { analyzer.acceptTurnUsage(it) }
                    }
                }
                is AgentMessageUi -> message.usage?.let { analyzer.acceptTurnUsage(it) }
                else -> Unit
            }
        }
        return analyzer.report()
    }
}
