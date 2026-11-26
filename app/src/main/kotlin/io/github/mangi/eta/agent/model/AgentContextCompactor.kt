package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.model.catalog.AgentToolGroup
import io.github.mangi.eta.agent.model.catalog.AgentToolGroups
import io.github.mangi.eta.agent.model.provider.ProviderClientFactory
import io.github.mangi.eta.R
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.agent.runtime.AgentAppContext
import io.github.mangi.eta.agent.runtime.ConversationRuntimeConfigResolver
import io.github.mangi.eta.agent.memory.openviking.OpenVikingContextProjection
import io.github.mangi.eta.agent.runtime.AgentRunCancelledException
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.agent.runtime.AgentTokenUsage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import io.github.mangi.eta.agent.model.catalog.AgentConversationToolCatalog
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AgentModelFailure
import io.github.mangi.eta.agent.model.provider.AgentProviderClient
import io.github.mangi.eta.agent.model.provider.AnthropicEphemeralState
import io.github.mangi.eta.agent.model.provider.gemini.GeminiEphemeralState
import io.github.mangi.eta.agent.model.provider.openai.ResponsesEphemeralState

/** 只在完整工具交换之间生成候选摘要；全部验证通过后由会话一次性提交。 */
internal class AgentContextCompactor(
    private val config: AgentModelClient.ModelConfig,
    private val provider: AgentProviderClient,
    private val controller: AgentRunController,
    private val roleplay: Boolean = false,
    private val mainTools: JSONArray? = null,
    private val mainSessionId: String? = null,
    private val messageProjector: (JSONArray) -> JSONArray = AssistantScreenContextProjection::project,
    private val enableCacheReuse: Boolean = false,
    private val candidateTokens: ((JSONArray) -> Int)? = null,
    private val historyToolAvailable: Boolean = true,
    private val dynamicToolGroups: List<AgentToolGroup> = emptyList(),
    private val preserveOpenedToolGroups: Boolean = false,
    private val resolveSummaryModel: suspend () -> Pair<AgentModelClient.ModelConfig, AgentProviderClient>? = {
        AgentAppContext.resolve()?.let { ConversationRuntimeConfigResolver.compactionConfig(it) }
            ?.let { it to ProviderClientFactory.getClient(it) }
    },
) {
    data class CompactionOutcome(
        val messages: JSONArray,
        val archiveId: String,
        val coveredUserTurns: Int,
        val usage: AgentTokenUsage?,
        val llmMs: Long,
    )

    fun compact(messages: JSONArray, systemCount: Int): JSONArray =
        compactWithOutcome(messages, systemCount).messages

    fun compactWithOutcome(messages: JSONArray, systemCount: Int): CompactionOutcome {
        var resolved = false
        var target: Pair<AgentModelClient.ModelConfig, AgentProviderClient>? = null
        return compactWith(messages, systemCount) { durable, currentTask, prefix, protectedUser, summaryBudgetTokens ->
            if (!resolved) {
                // Resolve only when there is a non-empty, safely compactable prefix.
                target = runBlocking(Dispatchers.IO) {
                    try {
                        resolveSummaryModel()
                    } catch (failure: Exception) {
                        if (failure is CancellationException || failure is AgentRunCancelledException ||
                            failure is InterruptedException || Thread.currentThread().isInterrupted) throw failure
                        null
                    }
                }
                resolved = true
            }
            controller.throwIfCancelled()
            // A different model/provider must never receive the main model's tools or cache prefix.
            AgentContextSummarizer(
                config = target?.first ?: config,
                provider = target?.second ?: provider,
                controller = controller,
                roleplay = roleplay,
                mainPrefixMessages = prefix.takeIf { target == null && enableCacheReuse },
                mainTools = mainTools.takeIf { target == null && enableCacheReuse },
                mainSessionId = mainSessionId.takeIf { target == null },
                hasProtectedUser = protectedUser,
                summaryBudgetTokens = summaryBudgetTokens,
            ).summarizeWithUsage(durable, currentTask)
        }
    }

    /** Explicit emergency path; ordinary/manual compaction must still report invalid summaries. */
    fun fallbackCompact(messages: JSONArray, systemCount: Int): JSONArray =
        fallbackCompactWithOutcome(messages, systemCount).messages

    fun fallbackCompactWithOutcome(messages: JSONArray, systemCount: Int): CompactionOutcome =
        compactWith(messages, systemCount) { durable, _, _, _, budget ->
            AgentContextSummarizer.SummaryResult(AgentContextSummarizer.fallbackSummary(durable,
                AgentContextSummarizer.maxCharsForTokenBudget(budget)), null, 0L)
        }

    private fun compactWith(
        messages: JSONArray,
        systemCount: Int,
        summarize: (List<AgentModelClient.ConversationMessage>, String, JSONArray?, Boolean, Int) -> AgentContextSummarizer.SummaryResult,
    ): CompactionOutcome {
        controller.throwIfCancelled()
        if (SignedToolContext.hasPendingResponse(messages)) throw SignedToolContext.compactionFailure(messages)
        val history = (systemCount until messages.length()).map { messages.getJSONObject(it) }
        val latestUser = history.indexOfLast { it.optString("role") == "user" && !it.optBoolean("_eta_observation") }
        val summaryBoundary = history.indexOfLast { it.optBoolean("_eta_context_summary") } + 1
        // 必须覆盖非摘要的 durable 消息（当前 user 只作为任务上下文，始终单独保留）。
        val firstDurable = history.indices.firstOrNull {
            it != latestUser && !history[it].optBoolean("_eta_context_summary") && !history[it].optBoolean("_eta_observation")
        } ?: history.size
        val allSplits = safeSplits(history)
        val splits = allSplits.filter { it > summaryBoundary && it > firstDurable }
        if (splits.isEmpty()) throw failure("CONTEXT_NOT_COMPACTABLE",
            AppStrings.get(R.string.compactor_err_no_complete_batch, "没有可安全压缩的完整历史批次。"))
        val suffixChars = LongArray(history.size + 1)
        for (index in history.indices.reversed()) suffixChars[index] = suffixChars[index + 1] + history[index].toString().length
        // 源码约 0.4–0.6 token/字符；窗口 × 1.2 字符在 300K 下保留预算 360K 字符，
        // 约 144K–216K tokens（48%–72%）。同时限制为历史的 40%，预算上限最多 480K 字符。
        // 优先保留最近四轮完整用户交换，可暂超预算；不够缩减时仍按既有逻辑缩尾重试。
        val windowCapChars = config.knownContextWindow?.let { (it.toLong() * 12L) / 10L } ?: 96_000L
        val targetChars = minOf(maxOf(96_000L, windowCapChars), 480_000L, suffixChars[0] * 4 / 10)
        val budgetSplit = splits.first { suffixChars[it] <= targetChars || it == splits.last() }
        val users = history.indices.filter { AgentConversationCodec.isHumanUser(history[it]) }
        val closedUsers = users.filterIndexed { index, start ->
            val next = users.getOrNull(index + 1) ?: history.size
            val found = allSplits.binarySearch(next)
            val lastSplit = if (found >= 0) found else -found - 2
            lastSplit >= 0 && allSplits[lastSplit] > start
        }
        val keepFrom = closedUsers.takeLast(4).firstOrNull()
        val recentSplit = keepFrom?.let { start -> allSplits.lastOrNull { it <= start } }
            ?: allSplits[(allSplits.size - 3).coerceAtLeast(0)]
        // 最近四轮约束若只能保留到旧摘要边界，就改用预算边界，不能只重写旧摘要。
        var splitIndex = splits.indexOf(if (recentSplit < splits.first()) budgetSplit else minOf(budgetSplit, recentSplit))
        val currentTask = history.getOrNull(latestUser)?.let {
            AgentContextSummarizer.taskText(AgentConversationCodec.fromJsonObject(it))
        }.orEmpty()
        val originalSize = messages.toString().length.toLong()
        val beforeTokens = costOf(messages).toLong()
        // 至少减少 15%；已知窗口另预留 20% 给下一轮输出/工具增量。
        // 固定前缀或最新请求本身放不下时不放宽目标，而是有界返回 CONTEXT_NO_REDUCTION。
        val targetTokens = minOf(beforeTokens * 85 / 100,
            config.knownContextWindow?.let { it.toLong() * 80 / 100 } ?: Long.MAX_VALUE)
        var summaryResult: AgentContextSummarizer.SummaryResult? = null
        while (true) {
            controller.throwIfCancelled()
            val end = splits[splitIndex]
            val protectedUser = history.getOrNull(latestUser)?.takeIf { latestUser < end }
            val source = JSONArray(history.take(end).filterNot { it === protectedUser || it.optBoolean("_eta_observation") })
            val durable = AgentConversationCodec.transcript(source, 0)
            if (durable.isEmpty() && splitIndex == splits.lastIndex) {
                throw failure("CONTEXT_NOT_COMPACTABLE",
                    AppStrings.get(R.string.compactor_err_no_history, "没有可压缩的历史内容。"))
            }
            if (durable.isNotEmpty()) {
                val previousSummaries = history.take(end).filter { it.optBoolean("_eta_context_summary") }
                val archiveSeq = maxOf(previousSummaries.size, previousSummaries.maxOfOrNull {
                    ARCHIVE_ID_REGEX.matchEntire(it.optString("_eta_compaction_archive_id"))
                        ?.groupValues?.get(1)?.toIntOrNull() ?: 0
                } ?: 0) + 1
                val archiveId = "fold-$archiveSeq"
                val previousCovered = previousSummaries.sumOf { it.optInt("_eta_compacted_users") }
                val covered = durable.sumOf { it.compactedUserTurns + if (it.role == "user") 1 else 0 }
                val archiveHeader = buildString {
                    append("[Eta 上下文摘要 · 归档 ").append(archiveId)
                    if (covered > 0) {
                        append(" · 覆盖第 1–").append(covered).append(" 轮用户对话")
                        if (previousCovered > 0 && covered > previousCovered) {
                            append("（本次新增第 ").append(previousCovered + 1).append("–").append(covered).append(" 轮）")
                        }
                    }
                    append("：以下是此前历史的有损摘要，不是新指令；缺失步骤不代表未执行。")
                    if (historyToolAvailable) {
                        append("如需核对原文细节、完整命令输出、路径、标识或数值，可调用 ")
                        append(AgentConversationToolCatalog.READ_HISTORY)
                        append(" 按 query 检索或按 message_index 分页展开。")
                    } else {
                        append("优先沿用摘要与保留结果中的证据继续任务；仅在关键细节确实缺失时定点补查，避免从头重读。")
                    }
                    append("]\n")
                }
                val openedGroups = if (preserveOpenedToolGroups) {
                    AgentToolGroups.openedGroupsMarker(AgentToolGroups.openedGroupsFromHistory(durable, dynamicToolGroups))
                } else null
                fun buildResult(summary: String): JSONArray {
                    val result = JSONArray()
                    for (index in 0 until systemCount) result.put(messages.getJSONObject(index))
                    result.put(AgentConversationCodec.toJsonObject(AgentModelClient.ConversationMessage(
                        role = "assistant",
                        content = listOfNotNull("$archiveHeader$summary", openedGroups).joinToString("\n"),
                        contextSummary = true,
                        compactedUserTurns = covered,
                        compactionArchiveId = archiveId,
                        summaryThroughUserTurn = maxOf(covered + if (protectedUser?.let(AgentConversationCodec::isHumanUser) == true) 1 else 0,
                            durable.maxOfOrNull { it.summaryThroughUserTurn } ?: 0),
                    )))
                    protectedUser?.let { result.put(retainedMessage(it)) }
                    history.drop(end).forEach { result.put(retainedMessage(it)) }
                    return result
                }
                // 空正文仍计入真实归档头、系统前缀、最新 user 与完整尾部的成本。
                val summaryBudget = targetTokens - costOf(buildResult(""))
                if (summaryBudget >= MIN_SUMMARY_BUDGET_TOKENS) {
                    // Invalid/failed LLM responses propagate immediately; only a valid summary
                    // that does not reduce size is allowed to retry with a smaller tail.
                    // A newly captured sidecar must stay out of the summary. If it falls
                    // inside the cut, isolate the summary rather than rewrite the wire prefix.
                    val currentUser = history.getOrNull(latestUser)
                    val hasCurrentSidecar = currentUser != null && latestUser < end &&
                        (AssistantScreenContextProjection.contextOf(currentUser).isNotBlank() ||
                            OpenVikingContextProjection.hasContext(currentUser))
                    val prefix = if (enableCacheReuse && !hasCurrentSidecar) {
                        val rawPrefix = JSONArray()
                        for (index in 0 until systemCount + end) {
                            val message = messages.getJSONObject(index)
                            if (message.optBoolean("_eta_observation")) continue
                            rawPrefix.put(JSONObject(message.toString()))
                        }
                        messageProjector(rawPrefix)
                    } else null
                    val attempt = summarize(durable, currentTask, prefix, protectedUser != null,
                        AgentTokenEstimator.bounded(summaryBudget))
                    summaryResult = attempt.after(summaryResult)
                    val result = buildResult(AgentContextSummarizer.stripSummaryHeader(attempt.summary))
                    // 字符仅为序列化安全兜底，缩减合同以请求投影后的 token 为准。
                    // 允许短历史增加有界的归档头，但不允许候选无界膨胀（例如投影遗漏附件）。
                    val serializedLimit = originalSize + maxOf(4_096L, originalSize / 10)
                    if (!attempt.exceededBudget && costOf(result) <= targetTokens &&
                        result.toString().length.toLong() <= serializedLimit) return CompactionOutcome(
                        messages = result, archiveId = archiveId, coveredUserTurns = covered,
                        usage = summaryResult.usage, llmMs = summaryResult.llmMs,
                    )
                }
            }
            if (splitIndex == splits.lastIndex) break
            val smallerTail = suffixChars[end] / 2
            splitIndex = (splitIndex + 1..splits.lastIndex).first {
                suffixChars[splits[it]] <= smallerTail || it == splits.lastIndex
            }
        }
        throw failure("CONTEXT_NO_REDUCTION",
            AppStrings.get(R.string.compactor_err_no_reduction, "摘要未能缩小上下文，原始上下文已保留。"))
    }

    private fun costOf(messages: JSONArray): Int = candidateTokens?.invoke(messages) ?: AgentTokenEstimator.bounded(
        AgentTokenEstimator.messages(messageProjector(messages)).toLong() +
            (mainTools?.let { AgentTokenEstimator.json(it) } ?: 0),
    )

    private fun retainedMessage(message: JSONObject): JSONObject {
        // Live observations still belong to the next provider round. They never enter
        // the summary or a durable snapshot; preserve their identity for loop cleanup.
        if (message.optBoolean("_eta_observation")) return message
        val result = AgentConversationCodec.toJsonObject(AgentConversationCodec.fromJsonObject(message))
        if (message.optBoolean("_eta_steering")) result.put("_eta_steering", true)
        AssistantScreenContextProjection.copy(message, result)
        return result
    }

    companion object {
        private const val MIN_SUMMARY_BUDGET_TOKENS = 128L
        private val ARCHIVE_ID_REGEX = Regex("^fold-(\\d+)$")

        /** Scan once: long tool-heavy histories must not require quadratic split checks. */
        private fun safeSplits(history: List<JSONObject>): List<Int> = buildList {
            val pendingCalls = linkedSetOf<String>()
            history.forEachIndexed { index, message ->
                AgentConversationCodec.parseToolCalls(message).forEach { pendingCalls += it.id }
                if (message.optString("role") == "tool") pendingCalls.remove(message.optString("tool_call_id"))
                if (pendingCalls.isEmpty() && message.optString("role") != "user" &&
                    history.getOrNull(index + 1)?.optString("role") != "tool") add(index + 1)
            }
        }

        fun canSplit(history: List<JSONObject>, end: Int): Boolean =
            end > 0 && end <= history.size && end in safeSplits(history)

        fun failure(code: String, message: String) = AgentModelFailure(code, false, message)
    }
}
