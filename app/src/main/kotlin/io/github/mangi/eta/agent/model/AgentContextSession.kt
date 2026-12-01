package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.model.catalog.AgentToolGroup
import io.github.mangi.eta.agent.model.catalog.AgentConversationToolCatalog
import io.github.mangi.eta.agent.runtime.ipc.AgentEvent
import io.github.mangi.eta.agent.runtime.AgentRunCancelledException
import io.github.mangi.eta.agent.runtime.AgentRunController
import java.util.concurrent.CancellationException
import org.json.JSONArray
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AgentModelFailure
import io.github.mangi.eta.agent.model.provider.AgentModelRetry
import io.github.mangi.eta.agent.model.provider.AgentProviderClient

/** 管理可替换的模型上下文；持久快照先提交，运行 transcript 始终追加。 */
internal class AgentContextSession(
    private val config: AgentModelClient.ModelConfig,
    private val messages: JSONArray,
    systemCount: Int,
    private val operationId: String,
    private val provider: AgentProviderClient,
    private val runController: AgentRunController,
    private val onEvent: (AgentEvent) -> Unit,
    private val onContextSnapshot: (AgentContextSnapshot) -> Unit,
    private val transcriptSize: () -> Int = { 0 },
    private val roleplay: Boolean = false,
    private val mainToolsProvider: () -> JSONArray = { JSONArray() },
    private val mainSessionId: String = operationId,
    private val enableCacheReuse: Boolean = false,
    private val systemCountProvider: () -> Int = { systemCount },
    initialTokenBaseline: AgentContextTokenBaseline? = null,
    private val dynamicToolGroups: List<AgentToolGroup> = emptyList(),
    private val preserveOpenedToolGroups: Boolean = false,
    private val requestProjection: (JSONArray) -> JSONArray = AssistantScreenContextProjection::project,
    private val modelRetry: AgentModelRetry = AgentModelRetry(),
    private val prefixProjector: ((JSONArray, Int) -> JSONArray)? = null,
) {
    private val systemCount: Int get() = systemCountProvider()
    private val contextWindow = config.knownContextWindow
    private var baseline = initialTokenBaseline
    // 手动压缩可能发生在 prepareRequest 之前；它也必须计入主请求的工具 schema。
    private var tools = mainToolsProvider()
    private var requestBaseline: AgentContextTokenBaseline? = null
    private var requestLocalTokens: Int? = null
    private var noProgressCount = initialTokenBaseline?.compactionNoProgressCount?.coerceIn(0, 8) ?: 0
    private var cooldownRemaining = initialTokenBaseline?.compactionCooldownRemaining?.coerceIn(0, 64) ?: 0
    private var consumedSupplementCount = 0
    private var consumedUserTurns = (systemCount until messages.length()).sumOf {
        val message = messages.getJSONObject(it)
        message.optInt("_eta_compacted_users") + if (AgentConversationCodec.isHumanUser(message)) 1 else 0
    }
    private var committedSnapshot: AgentContextSnapshot? = null
    private var committedEncoding: String? = null

    fun snapshot(): AgentContextSnapshot? = committedSnapshot

    fun prepareRequest(roundTools: JSONArray) {
        tools = roundTools
        requestBaseline = null
        requestLocalTokens = null
    }

    fun captureRequest() {
        val captured = tokenBaseline(messages)
        requestBaseline = captured
        requestLocalTokens = AgentTokenEstimator.bounded(captured.prefixTokens.toLong() +
            AgentTokenEstimator.messages(durableHistory(messages)))
    }

    fun effectiveTokens(): Int = tokenBaseline(messages).lastContextTokens

    /** Called only after a complete, validated provider round, never for failed attempts. */
    fun observeInputTokens(tokens: Int?) {
        if (tokens == null || tokens < 0) return
        val captured = requestBaseline ?: tokenBaseline(messages)
        val local = requestLocalTokens ?: AgentTokenEstimator.bounded(captured.prefixTokens.toLong() +
            AgentTokenEstimator.messages(durableHistory(messages)))
        val ratio = tokens.toDouble() / local.coerceAtLeast(1)
        // 旧版本系数的观测值不可比，直接采用本次真实比例，避免升级后先低估一轮。
        val scale = (if (captured.estimatorVersion >= AgentTokenEstimator.VERSION) {
            (captured.boundedEstimateScale + ratio) / 2
        } else ratio).coerceIn(0.1, 2.0)
        baseline = captured.copy(lastContextTokens = tokens, estimateScale = scale)
    }

    fun supplementAppended(human: Boolean) {
        if (human) consumedUserTurns++
        consumedSupplementCount++
    }

    /** Also used on cancellation/failure: never invoke the provider or check cancellation here. */
    fun checkpoint() {
        val snapshot = createSnapshot(messages)
        val encoded = snapshot.encode()
        // Keep a safe terminal snapshot even if durable I/O fails. Compaction itself remains atomic.
        committedSnapshot = snapshot
        saveContext(snapshot, encoded)
    }

    private fun saveContext(snapshot: AgentContextSnapshot, encoded: String) {
        if (encoded == committedEncoding) return
        onContextSnapshot(snapshot)
        // Failed persistence must remain retryable, even when the in-memory snapshot is current.
        committedEncoding = encoded
    }

    private fun estimateScale(): Double =
        baseline?.takeIf { it.estimatorVersion >= AgentTokenEstimator.VERSION &&
            it.modelKey == AgentTokenEstimator.modelKey(config) }
            ?.boundedEstimateScale ?: 1.0

    private fun tokenBaseline(candidate: JSONArray, reuseUsageAnchor: Boolean = true): AgentContextTokenBaseline {
        val history = durableHistory(candidate)
        val localHistory = AgentTokenEstimator.messages(history)
        val projected = requestProjection(candidate)
        val localRequest = AgentTokenEstimator.messages(projected)
        val prefix = AgentTokenEstimator.bounded((localRequest.toLong() - localHistory).coerceAtLeast(0) +
            AgentTokenEstimator.json(tools))
        val known = baseline?.takeIf { reuseUsageAnchor && it.matches(history, config) }
        // 估算权重、模型或窗口变更后旧校准系数不再适用，从 1.0 重新学习。
        val scale = estimateScale()
        // 老库的 prefixTokens 使用双倍中文权重，不能把估算算法差异误当作提示词删除。
        val comparablePrefix = if (known != null && known.estimatorVersion < AgentTokenEstimator.VERSION) {
            AgentTokenEstimator.bounded((AgentTokenEstimator.messages(projected, legacy = true).toLong() -
                AgentTokenEstimator.messages(history, legacy = true)).coerceAtLeast(0) + AgentTokenEstimator.json(tools, legacy = true))
        } else prefix
        val tokens = if (known == null) ((prefix.toLong() + localHistory) * scale).toLong() else {
            known.lastContextTokens.toLong() + (comparablePrefix - known.prefixTokens) +
                AgentTokenEstimator.messages(history.drop(known.messageCount))
        }
        return AgentContextTokenBaseline(AgentTokenEstimator.bounded(tokens), history.size,
            AgentTokenEstimator.fingerprint(history), prefix, AgentTokenEstimator.modelKey(config),
            scale, noProgressCount, cooldownRemaining, estimatorVersion = AgentTokenEstimator.VERSION)
    }

    /** 与 tokenBaseline 的未校准本地成本相同，候选评估不改变 usage 锚点/会话状态。 */
    private fun candidateTokens(candidate: JSONArray): Int = AgentTokenEstimator.bounded(
        maxOf(AgentTokenEstimator.messages(requestProjection(candidate)),
            AgentTokenEstimator.messages(durableHistory(candidate))).toLong() + AgentTokenEstimator.json(tools),
    )

    private fun createSnapshot(candidate: JSONArray): AgentContextSnapshot {
        val history = AgentToolBatchRecovery.completeInterrupted(durableHistory(candidate))
        val tokens = tokenBaseline(candidate)
        return AgentContextSnapshot(
            operationId = operationId,
            messages = history,
            coveredUserTurns = history.sumOf { it.compactedUserTurns },
            consumedUserTurns = consumedUserTurns,
            consumedSupplementCount = consumedSupplementCount,
            consumedTranscriptMessages = transcriptSize(),
            // Interrupted tool closures are synthetic; include their cost in the saved baseline.
            tokenBaseline = tokens.copy(messageCount = history.size,
                fingerprint = AgentTokenEstimator.fingerprint(history),
                lastContextTokens = AgentTokenEstimator.bounded(tokens.lastContextTokens.toLong() +
                    (AgentTokenEstimator.messages(history) - AgentTokenEstimator.messages(durableHistory(candidate))).coerceAtLeast(0))),
        )
    }

    fun compact(force: Boolean = false, final: Boolean = false, emergency: Boolean = false) {
        val before = effectiveTokens()
        if (SignedToolContext.hasPendingResponse(messages)) {
            if (force) throw SignedToolContext.compactionFailure(messages)
            checkpoint()
            return
        }
        val underPressure = contextWindow != null && before.toLong() * 100 >= contextWindow.toLong() * TRIGGER_PERCENT
        if (!force && (!config.autoCompactionEnabled || !underPressure)) {
            checkpoint()
            return
        }
        if (!force && cooldownRemaining > 0) {
            cooldownRemaining--
            checkpoint()
            return
        }
        val operation = java.util.UUID.randomUUID().toString()
        try {
            val folded = if (emergency || !force && underPressure) pruneToolOutputs() else null
            if (!force && folded != null && contextWindow != null &&
                folded.second.lastContextTokens <= AgentContextCompactor.windowTargetTokens(contextWindow)
            ) {
                commitCandidate(folded.first, folded.second, madeProgress = true)
                return
            }
            onEvent(AgentEvent.ContextCompaction(operation, AgentEvent.ContextCompaction.PHASE_STARTED, before))
            val retained = folded?.first ?: messages
            val mainTools = mainToolsProvider()
            val compactor = AgentContextCompactor(config, provider, runController, roleplay = roleplay,
                mainTools = mainTools, mainSessionId = mainSessionId,
                candidateTokens = ::candidateTokens,
                dynamicToolGroups = dynamicToolGroups,
                preserveOpenedToolGroups = preserveOpenedToolGroups,
                messageProjector = requestProjection, enableCacheReuse = enableCacheReuse,
                modelRetry = modelRetry,
                estimateScale = estimateScale(),
                prefixProjector = prefixProjector,
                historyToolAvailable = toolNames(tools).contains(AgentConversationToolCatalog.READ_HISTORY) ||
                    toolNames(mainTools).contains(AgentConversationToolCatalog.READ_HISTORY))
            val outcome = try {
                compactor.compactWithOutcome(messages, systemCount, retained)
            } catch (failure: Exception) {
                runController.throwIfCancelled()
                if (!emergency || failure is AgentRunCancelledException || failure is CancellationException ||
                    failure is InterruptedException || Thread.currentThread().isInterrupted) throw failure
                compactor.fallbackCompactWithOutcome(messages, systemCount, retained)
            }
            runController.throwIfCancelled()
            val candidate = outcome.messages
            // Persist the successful replacement's unique identity in its summary before saving.
            // fold-N can restart after a history reset; it is not a unique lifecycle identifier.
            for (index in systemCount until candidate.length()) {
                val message = candidate.getJSONObject(index)
                if (message.optBoolean("_eta_context_summary") && message.optString("_eta_compaction_archive_id") == outcome.archiveId) {
                    message.put("_eta_compaction_epoch_id", operation)
                }
            }
            // The summary changes the history prefix, so only its learned scale carries forward.
            val nextBaseline = tokenBaseline(candidate, reuseUsageAnchor = false)
            commitCandidate(candidate, nextBaseline, madeProgress = nextBaseline.lastContextTokens <= before * 0.95)
            onEvent(AgentEvent.ContextCompaction(operation, AgentEvent.ContextCompaction.PHASE_COMPLETED, before,
                usage = outcome.usage, archiveId = outcome.archiveId))
        } catch (failure: Exception) {
            runController.throwIfCancelled()
            onEvent(AgentEvent.ContextCompaction(operation, "failed", before,
                reasonCode = (failure as? AgentModelFailure)?.code ?: "CONTEXT_SUMMARY_FAILED"))
            if (failure is AgentModelFailure && failure.code in setOf("CONTEXT_NO_REDUCTION", "CONTEXT_NOT_COMPACTABLE")) {
                recordNoProgress()
                checkpoint()
                if (!force) return
            }
            if (!final) throw failure
            committedSnapshot = createSnapshot(messages)
        }
    }

    /** Stage the folded tail while leaving the warm summary input and the transcript intact. */
    private fun pruneToolOutputs(): Pair<JSONArray, AgentContextTokenBaseline>? {
        runController.throwIfCancelled()
        val candidate = JSONArray((0 until messages.length()).map(messages::getJSONObject))
        val folded = AgentToolOutputFolder.fold(candidate, systemCount, contextWindow)
        if (folded.changedMessages == 0) return null
        runController.throwIfCancelled()
        val previous = tokenBaseline(messages)
        val history = durableHistory(candidate)
        val candidatePrefix = tokenBaseline(candidate).prefixTokens
        val savedTokens = (AgentTokenEstimator.messages(requestProjection(messages)) -
            AgentTokenEstimator.messages(requestProjection(candidate))).coerceAtLeast(0)
        // Preserve the server usage anchor and subtract only calibrated local savings.
        return candidate to previous.copy(
            lastContextTokens = (previous.lastContextTokens -
                (savedTokens * previous.boundedEstimateScale).toInt()).coerceAtLeast(0),
            prefixTokens = candidatePrefix,
            messageCount = history.size,
            fingerprint = AgentTokenEstimator.fingerprint(history),
        )
    }

    private fun commitCandidate(candidate: JSONArray, nextBaseline: AgentContextTokenBaseline, madeProgress: Boolean) {
        runController.throwIfCancelled()
        val previousBaseline = baseline
        val previousNoProgress = noProgressCount
        val previousCooldown = cooldownRemaining
        baseline = nextBaseline
        if (madeProgress) {
            noProgressCount = 0
            cooldownRemaining = 0
        } else recordNoProgress()
        val snapshot = try {
            createSnapshot(candidate).also { saveContext(it, it.encode()) }
        } catch (failure: Exception) {
            baseline = previousBaseline
            noProgressCount = previousNoProgress
            cooldownRemaining = previousCooldown
            throw failure
        }
        for (index in 0 until candidate.length()) messages.put(index, candidate.getJSONObject(index))
        while (messages.length() > candidate.length()) messages.remove(messages.length() - 1)
        baseline = snapshot.tokenBaseline
        committedSnapshot = snapshot
    }

    private fun recordNoProgress() {
        noProgressCount = (noProgressCount + 1).coerceAtMost(8)
        cooldownRemaining = (noProgressCount * 8).coerceAtMost(64)
    }

    private fun durableHistory(source: JSONArray): List<AgentModelClient.ConversationMessage> {
        val durable = JSONArray()
        for (index in systemCount until source.length()) {
            val message = source.getJSONObject(index)
            if (!message.optBoolean("_eta_observation")) durable.put(message)
        }
        return AgentConversationCodec.transcript(durable, 0)
    }

    private fun toolNames(source: JSONArray): Set<String> = (0 until source.length()).mapNotNullTo(mutableSetOf()) { index ->
        source.optJSONObject(index)?.optJSONObject("function")?.optString("name")
    }

    private companion object {
        // Leave room for a large parallel tool batch plus model output between pressure checks.
        const val TRIGGER_PERCENT = 80
    }
}
