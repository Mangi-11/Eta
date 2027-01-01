package io.github.mangi.eta.agent.model

import io.github.mangi.eta.R
import io.github.mangi.eta.agent.runtime.ipc.AgentEvent
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.agent.runtime.AgentTokenUsage
import io.github.mangi.eta.agent.roleplay.RoleplayRunContext
import io.github.mangi.eta.agent.subagent.AgentSubagentToolCatalog
import io.github.mangi.eta.agent.subagent.SubagentActivitySnapshot
import io.github.mangi.eta.core.AppStrings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import org.json.JSONObject
import io.github.mangi.eta.agent.model.format.AgentTraceFormatter
import io.github.mangi.eta.agent.model.format.CitationFormatter
import io.github.mangi.eta.agent.model.format.CitationSource
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AgentModelFailure
import io.github.mangi.eta.agent.model.provider.AgentModelRetry
import io.github.mangi.eta.agent.model.provider.AgentProviderClient
import io.github.mangi.eta.agent.model.provider.AssistantBlockKind
import io.github.mangi.eta.agent.model.provider.AssistantStopReason
import io.github.mangi.eta.agent.model.provider.ProviderEvent
import io.github.mangi.eta.agent.model.provider.ProviderRequest
import io.github.mangi.eta.agent.model.provider.ProviderRequestPurpose
import io.github.mangi.eta.agent.model.provider.ProviderResponse

/**
 * 单次 Agent run 的纯编排循环。
 *
 * 一次 assistant 响应及其完整工具批次构成一个 turn；
 * steering 只在 turn 结束后注入，不能用取消网络或关闭工具资源来模拟。循环不设置本地轮次上限，
 * 由模型自然结束、取消或错误终止。
 */
internal class AgentLoop(
    private val config: AgentModelClient.ModelConfig,
    private val messages: MutableList<AgentMessage>,
    private val tools: List<AgentToolDefinition>,
    private val provider: AgentProviderClient,
    private val toolExecutor: AgentModelClient.ToolExecutor,
    private val runController: AgentRunController,
    private val traceFormatter: AgentTraceFormatter,
    private val onEvent: (AgentEvent) -> Unit,
    private val toolsForRound: (() -> List<AgentToolDefinition>)? = null,
    private val missingToolHint: ((String) -> String?)? = null,
    private val modelRetry: AgentModelRetry = AgentModelRetry(),
    private val sessionId: String = java.util.UUID.randomUUID().toString(),
    private val transcript: MutableList<AgentMessage> = mutableListOf(),
    private val systemCount: Int = 0,
    private val operationId: String = sessionId,
    private val onContextSnapshot: (AgentContextSnapshot) -> Unit = {},
    private val onTranscript: (List<AgentModelClient.ConversationMessage>) -> Unit = {},
    private val purpose: ProviderRequestPurpose = ProviderRequestPurpose.CHAT,
    private val roleplayContext: RoleplayRunContext? = null,
    initialSupplementIndex: Int = 0,
    private val maxRounds: Int? = null,
    private val repeatToolBreakerEnabled: Boolean = false,
    subagentsDigestProvider: (() -> String)? = null,
    initialToolResultImages: Map<String, List<AgentModelClient.ModelImage>> = emptyMap(),
    private val sessionCache: AgentSessionContextCache? = null,
) {
    data class Result(
        val content: String,
        val reasoningContent: String,
        val stopReason: String = SubagentActivitySnapshot.STOP_COMPLETED,
        val sources: List<CitationSource> = emptyList(),
    )

    private data class ToolOutcome(
        val call: AgentModelClient.ToolCall,
        val result: AgentModelClient.ToolResult,
        val messageId: String = "",
    )

    private var availableToolNames = emptySet<String>()
    private val accumulatedReasoning = StringBuilder()
    private val thinkingBlockStartMs = mutableMapOf<Pair<Int, Int>, Long>()
    private val toolBatchLock = Any()
    private val retainedToolResultImages = linkedMapOf<String, List<AgentModelClient.ModelImage>>().apply {
        putAll(initialToolResultImages)
    }
    private val turnMetrics = TurnMetricsAccumulator()
    private var hasAssistantTextInSegment = false
    private val fetchedWebSources = mutableListOf<CitationSource>()
    private val searchedWebSources = mutableListOf<CitationSource>()
    private val retainedTurnSources = mutableListOf<CitationSource>()
    private var precedingTools: List<AgentToolDefinition>? = null
    @Volatile
    private var lastBalancedMessageEnd: Int = messages.size
    private val context = AgentContextSession(
        config, messages, systemCount, operationId, provider, runController,
        onEvent, onContextSnapshot, { transcript.size },
        roleplay = roleplayContext != null,
        mainToolsProvider = { precedingTools ?: tools },
        mainSessionId = sessionId,
        toolResultImagesProvider = { retainedToolResultImages.toMap() },
        messageProjector = { source -> roleplayContext?.projectMessages(source) ?: source },
        enableCacheReuse = true,
        subagentsDigestProvider = subagentsDigestProvider,
        onCompacted = ::pruneOrphanedSessionState,
    )
    private var supplementIndex = initialSupplementIndex

    fun contextSnapshot(): AgentContextSnapshot? = context.snapshot()

    /**
     * 供当前轮次内的 `fork=true` 子分身截取截至本轮 assistant 调用前的完整闭合历史，
     * 严格剔除瞬态观察截图与未闭合工具调用，保持与主请求一致的前缀缓存序列。
     */
    fun completedHistoryForFork(): List<AgentModelClient.ConversationMessage> = synchronized(toolBatchLock) {
        val safeEnd = lastBalancedMessageEnd.coerceIn(systemCount, messages.size)
        if (safeEnd <= systemCount) return emptyList()
        val slice = messages.subList(systemCount, safeEnd)
            .filterNot { it is AgentMessage.User && it.isTransientObservation }
        AgentConversationCodec.transcript(slice, 0)
    }

    private fun appendMessage(message: AgentMessage) {
        messages.add(message)
        transcript.add(message)
    }

    /** 上下文压缩后清理已从消息列表折叠出去的孤儿工具截图与会话缓存条目，仍在窗口内的前缀全部保留。 */
    private fun pruneOrphanedSessionState() {
        val activeToolKeys = hashSetOf<String>()
        messages.asSequence()
            .filterIsInstance<AgentMessage.ToolResult>()
            .forEach { msg ->
                if (msg.toolCallId.isNotBlank()) activeToolKeys += msg.toolCallId
                if (msg.messageId.isNotBlank()) activeToolKeys += msg.messageId
            }
        retainedToolResultImages.keys.retainAll(activeToolKeys)
        if (sessionCache != null) {
            val activeUserIds = messages.asSequence()
                .filterIsInstance<AgentMessage.User>()
                .mapNotNullTo(hashSetOf()) { it.messageId.takeIf(String::isNotBlank) }
            val activeAssistantIds = messages.asSequence()
                .filterIsInstance<AgentMessage.Assistant>()
                .mapNotNullTo(hashSetOf()) { it.messageId.takeIf(String::isNotBlank) }
            sessionCache.pruneSession(
                sessionId = sessionId,
                activeToolCallIds = activeToolKeys,
                activeUserMessageIds = activeUserIds,
                activeAssistantMessageIds = activeAssistantIds,
            )
        }
    }

    private var publishedTranscriptSize = 0

    private fun publishTranscript() {
        if (publishedTranscriptSize == transcript.size) return
        onTranscript(AgentConversationCodec.transcript(transcript, 0))
        publishedTranscriptSize = transcript.size
    }

    fun compactOnly(): Result {
        context.compact(force = true)
        return Result("", "")
    }

    fun reasoningSnapshot(): String = accumulatedReasoning.toString().trim()

    fun run(): Result {
        var round = 1
        var forcedWrapUpReason: String? = null
        var lastToolBatchSignature: String? = null
        var consecutiveIdenticalBatches = 0

        while (true) {
            runController.throwIfCancelled()
            if (purpose.allowsTools && forcedWrapUpReason == null) appendPendingSteeringMessage()

            // 带签名的工具链沿用发出调用时的请求前缀，工具链完成后再刷新目录。
            val roundTools = if (SignedToolContext.hasPendingResponse(messages)) {
                precedingTools ?: tools
            } else if (purpose.allowsTools) {
                toolsForRound?.invoke() ?: tools
            } else {
                emptyList()
            }
            precedingTools = roundTools
            availableToolNames = roundTools.mapTo(mutableSetOf()) { it.name }
            publishTranscript()
            if (purpose.allowsTools) {
                context.compact()
            }
            var roundInputTokens: Int? = null
            var roundUsage: AgentTokenUsage? = null
            var stepStartedAtMs = monotonicNowMs()
            var firstTokenAtMs: Long? = null
            var lastTextBlockIndex: Int? = null
            var lastTextBlockChars = 0
            val reasoningLengthBeforeRound = accumulatedReasoning.length
            var overflowRecoveredThisRound = false
            val completedRound = try {
                var resolvedRound: AgentModelRetry.Result? = null
                while (resolvedRound == null) {
                    synchronized(toolBatchLock) {
                        lastBalancedMessageEnd = messages.size
                    }
                    val requestMessages = AssistantScreenContextProjection.project(
                        roleplayContext?.projectMessages(messages) ?: messages.toList(),
                    )
                    var hostedToolStartedInAttempt = false
                    var emittedBlockInAttempt = false
                    try {
                        resolvedRound = modelRetry.complete(
                            initialRound = round,
                            request = ProviderRequest(config, requestMessages, roundTools, sessionId, purpose, retainedToolResultImages.toMap()),
                            provider = provider,
                            controller = runController,
                            onEvent = { event ->
                                if (event is AgentEvent.ModelRetryScheduled) {
                                    val failedUsage = roundUsage
                                    if (failedUsage != null && !failedUsage.isEmpty) {
                                        val failedLlmMs = (monotonicNowMs() - stepStartedAtMs).coerceAtLeast(0L)
                                        val accumulated = turnMetrics.recordFailedAttempt(
                                            stepLlmMs = failedLlmMs,
                                            stepUsage = failedUsage,
                                            stepPromptTokens = roundInputTokens,
                                        )
                                        if (!accumulated.isEmpty) {
                                            onEvent(AgentEvent.UsageReceived(round = event.round, usage = accumulated))
                                        }
                                        roundUsage = null
                                        roundInputTokens = null
                                    }
                                }
                                if (event is AgentEvent.RoundStarted) {
                                    roundInputTokens = null
                                    roundUsage = null
                                    stepStartedAtMs = monotonicNowMs()
                                    firstTokenAtMs = null
                                    lastTextBlockIndex = null
                                    lastTextBlockChars = 0
                                }
                                onEvent(event)
                            },
                            onProviderEvent = { attemptRound, providerEvent ->
                                if (providerEvent is ProviderEvent.HostedToolStarted) {
                                    hostedToolStartedInAttempt = true
                                }
                                if (providerEvent is ProviderEvent.BlockStart ||
                                    (providerEvent is ProviderEvent.BlockDelta && providerEvent.delta.isNotEmpty())
                                ) {
                                    emittedBlockInAttempt = true
                                }
                                if (!purpose.allowsTools && (providerEvent is ProviderEvent.HostedToolStarted ||
                                        providerEvent is ProviderEvent.BlockStart && providerEvent.kind == AssistantBlockKind.TOOL_CALL)) {
                                    throw AgentModelFailure(
                                        "REPLY_REWRITE_TOOL_CALL",
                                        false,
                                        AppStrings.get(
                                            R.string.loop_err_reply_rewrite_tool_call,
                                            "改写回复时模型请求了工具，已停止；原回复未改变。",
                                        ),
                                    )
                                }
                                if (providerEvent is ProviderEvent.RequestStarted) {
                                    stepStartedAtMs = monotonicNowMs()
                                    firstTokenAtMs = null
                                }
                                if (firstTokenAtMs == null &&
                                    providerEvent is ProviderEvent.BlockDelta &&
                                    providerEvent.delta.isNotEmpty()
                                ) {
                                    firstTokenAtMs = monotonicNowMs()
                                }
                                if (providerEvent is ProviderEvent.Usage) {
                                    roundUsage = providerEvent.usage
                                    roundInputTokens = providerEvent.contextInputTokens ?: roundInputTokens
                                }
                                if (providerEvent is ProviderEvent.BlockStart &&
                                    providerEvent.kind == AssistantBlockKind.THINKING
                                ) {
                                    thinkingBlockStartMs[attemptRound to providerEvent.index] = monotonicNowMs()
                                }
                                if (providerEvent is ProviderEvent.BlockDelta &&
                                    providerEvent.kind == AssistantBlockKind.THINKING
                                ) {
                                    thinkingBlockStartMs.putIfAbsent(attemptRound to providerEvent.index, monotonicNowMs())
                                    accumulatedReasoning.append(providerEvent.delta)
                                }
                                if (providerEvent is ProviderEvent.BlockDelta &&
                                    providerEvent.kind == AssistantBlockKind.TEXT
                                ) {
                                    if (lastTextBlockIndex != providerEvent.index) {
                                        lastTextBlockIndex = providerEvent.index
                                        lastTextBlockChars = 0
                                    }
                                    lastTextBlockChars += providerEvent.delta.length
                                }
                                if (providerEvent is ProviderEvent.BlockEnd &&
                                    providerEvent.kind == AssistantBlockKind.TEXT
                                ) {
                                    lastTextBlockIndex = providerEvent.index
                                    lastTextBlockChars = providerEvent.content.length
                                }
                                if (providerEvent !is ProviderEvent.Usage) {
                                    providerEvent.toAgentEvent(attemptRound)?.let(onEvent)
                                }
                            },
                            discardAttemptReasoning = { accumulatedReasoning.setLength(reasoningLengthBeforeRound) },
                        ).also { response ->
                            rejectContentFilter(response.response)
                            if (purpose == ProviderRequestPurpose.CHAT) validateChatResponse(response.response)
                        }
                    } catch (failure: AgentModelFailure) {
                        val canRecoverOverflow = failure.code == "CONTEXT_OVERFLOW" &&
                            purpose.allowsTools &&
                            config.autoCompactionEnabled &&
                            !overflowRecoveredThisRound &&
                            !hostedToolStartedInAttempt &&
                            !emittedBlockInAttempt &&
                            !SignedToolContext.hasPendingResponse(messages)
                        if (!canRecoverOverflow) throw failure
                        overflowRecoveredThisRound = true
                        accumulatedReasoning.setLength(reasoningLengthBeforeRound)
                        // 上下文溢出前尚未产生任何可见输出或远端托管工具副作用：允许做一次全力压缩自救，失败时透传原始溢出错误。
                        try {
                            context.compact(force = true, retainRecentTail = false)
                        } catch (_: Exception) {
                            runController.throwIfCancelled()
                            throw failure
                        }
                        round += 1
                    }
                }
                resolvedRound
            } finally {
                // 工具截图在当前运行期按 append-only 保留，保护跨轮 Prompt Cache 前缀并保留视觉上下文。
            }
            val completedAtMs = monotonicNowMs()
            val stepLlmMs = (completedAtMs - stepStartedAtMs).coerceAtLeast(0L)
            val stepTtftMs = firstTokenAtMs?.let { (it - stepStartedAtMs).coerceAtLeast(0L) }
            val stepDecodeMs = firstTokenAtMs?.let { (completedAtMs - it).coerceAtLeast(0L) }
            context.observeInputTokens(roundInputTokens)
            round = completedRound.round
            val providerResponse = completedRound.response

            runController.throwIfCancelled()
            val assistantMessage = providerResponse.assistantMessage.withNormalizedToolCalls()
            val toolCalls = assistantMessage.toolCalls
            if (!purpose.allowsTools && toolCalls.isNotEmpty()) {
                throw AgentModelFailure(
                    "REPLY_REWRITE_TOOL_CALL",
                    false,
                    AppStrings.get(
                        R.string.loop_err_reply_rewrite_tool_call,
                        "改写回复时模型请求了工具，已停止；原回复未改变。",
                    ),
                )
            }
            if (purpose == ProviderRequestPurpose.REPLY_REWRITE && providerResponse.stopReason != AssistantStopReason.END_TURN) {
                throw AgentModelFailure(
                    "REPLY_REWRITE_INCOMPLETE",
                    false,
                    AppStrings.get(
                        R.string.loop_err_reply_rewrite_incomplete,
                        "模型未返回完整的改写回复；原回复未改变。",
                    ),
                )
            }
            val assistantReasoning = assistantMessage.reasoningContent
            if (
                assistantReasoning.isNotBlank() &&
                accumulatedReasoning.length == reasoningLengthBeforeRound
            ) {
                accumulatedReasoning.append(assistantReasoning)
            }

            synchronized(toolBatchLock) {
                lastBalancedMessageEnd = messages.size
            }
            val recordedAssistant = assistantMessage.copy(messageId = "assistant-$operationId-$round")
            appendMessage(recordedAssistant)
            if (purpose.allowsTools) {
                sessionCache?.recordAssistantReplay(sessionId, recordedAssistant)
            }
            if (assistantMessage.textContent.isNotBlank() || lastTextBlockChars > 0) {
                hasAssistantTextInSegment = true
            }
            onEvent(
                AgentEvent.AssistantReceived(
                    round = round,
                    contentChars = assistantMessage.textContent.length,
                    reasoningContent = assistantReasoning,
                    toolNames = toolCalls.map { it.name },
                )
            )
            val accumulatedUsage = turnMetrics.recordStep(
                stepLlmMs = stepLlmMs,
                stepTtftMs = stepTtftMs,
                stepDecodeMs = stepDecodeMs,
                stepUsage = roundUsage,
                stepPromptTokens = roundInputTokens,
            )
            if (!accumulatedUsage.isEmpty) {
                onEvent(AgentEvent.UsageReceived(round = round, usage = accumulatedUsage))
            }

            if (toolCalls.isNotEmpty()) {
                if (forcedWrapUpReason != null) {
                    // 收尾回合保持工具 Schema 不变以保护缓存前缀；若模型仍请求工具，补齐拒绝配对并直接收束。
                    toolCalls.forEach { call ->
                        val rejected = rejectedToolOutcome(
                            round = round,
                            toolCall = call,
                            code = "STEP_BUDGET_EXHAUSTED",
                            message = "已进入收尾阶段，本次工具未执行",
                        )
                        appendMessage(AgentMessage.toolResult(rejected.call, rejected.result))
                    }
                    publishTranscript()
                    val fallbackText = assistantMessage.textContent.trim().takeIf { it.isNotBlank() && it != "null" }
                        ?: "已达到单次执行预算（$forcedWrapUpReason），请结合已完成的工具步骤或通过 resume 继续推进。"
                    val mergedSources = CitationFormatter.merge(retainedTurnSources + fetchedWebSources, searchedWebSources)
                    onEvent(AgentEvent.RunFinished(round = round, contentChars = fallbackText.length))
                    return Result(
                        content = fallbackText,
                        reasoningContent = reasoningSnapshot(),
                        stopReason = forcedWrapUpReason,
                        sources = mergedSources,
                    )
                }

                val outcomes = executeToolBatch(round, toolCalls, providerResponse.stopReason)
                    .mapIndexed { index, outcome ->
                        outcome.copy(messageId = "tool-$operationId-$round-$index")
                    }
                outcomes.forEach { outcome ->
                    collectLocalWebSources(outcome)
                    appendMessage(AgentMessage.toolResult(outcome.call, outcome.result, messageId = outcome.messageId))
                }
                publishTranscript()
                appendToolImages(round, outcomes)

                if (repeatToolBreakerEnabled) {
                    val signature = toolBatchSignature(toolCalls)
                    if (signature == lastToolBatchSignature) {
                        consecutiveIdenticalBatches += 1
                    } else {
                        lastToolBatchSignature = signature
                        consecutiveIdenticalBatches = 1
                    }
                    if (consecutiveIdenticalBatches >= REPEAT_BREAKER_FORCE_WRAP_UP) {
                        forcedWrapUpReason = SubagentActivitySnapshot.STOP_REPEAT_BREAKER
                        appendMessage(
                            wrapUpReminderMessage(
                                round = round,
                                text = "系统提醒：检测到连续 $consecutiveIdenticalBatches 轮发起完全相同的工具调用仍未推进任务，已触发防空转熔断。" +
                                    "下一轮严禁再调用任何工具，请立即用纯文本总结目前已确认的事实、阻塞原因与需要主 Agent 补充的条件。",
                            ),
                        )
                    } else if (consecutiveIdenticalBatches == REPEAT_BREAKER_WARN_AT) {
                        appendMessage(
                            wrapUpReminderMessage(
                                round = round,
                                text = "系统提醒：你已连续 $consecutiveIdenticalBatches 轮使用相同的工具与参数。请勿原样重试；请检查错误原因、调整查询参数、换用其他可用工具，或直接总结已知结论。",
                            ),
                        )
                    }
                }

                val effectiveCap = maxRounds?.takeIf { it > 0 }
                if (forcedWrapUpReason == null && effectiveCap != null && round + 1 >= effectiveCap) {
                    forcedWrapUpReason = SubagentActivitySnapshot.STOP_MAX_STEPS
                    appendMessage(
                        wrapUpReminderMessage(
                            round = round,
                            text = "系统提醒：即将到达当前子任务的单次步数预算上限（$effectiveCap 步）。" +
                                "下一轮严禁再调用任何工具，请立即基于目前已取得的全部证据输出完整的阶段性交接报告：1. 已核实结论与关键数据；2. 未完成部分；3. 建议主 Agent 后续采取的动作。",
                        ),
                    )
                }

                publishTranscript()
                round += 1
                continue
            }

            val turnSources = CitationFormatter.merge(fetchedWebSources, searchedWebSources)
            if (turnSources.isNotEmpty()) {
                retainedTurnSources += turnSources
            }
            if (lastTextBlockIndex != null && (fetchedWebSources.isNotEmpty() || searchedWebSources.isNotEmpty())) {
                if (turnSources.isNotEmpty()) {
                    onEvent(
                        AgentEvent.AssistantBlockEnd(
                            round = round,
                            kind = AgentEvent.AssistantBlockKind.TEXT,
                            index = lastTextBlockIndex!!,
                            contentChars = lastTextBlockChars,
                            sources = turnSources,
                        ),
                    )
                }
                fetchedWebSources.clear()
                searchedWebSources.clear()
            }

            publishTranscript()

            // assistant 已自然结束时再检查 steering。这样补充消息不会丢掉刚完成的回答。
            if (purpose.allowsTools && forcedWrapUpReason == null && appendPendingSteeringOrSeal()) {
                round += 1
                continue
            }

            val content = assistantMessage.textContent.trim()
            if (content.isBlank() || content == "null") {
                val finishReason = assistantMessage.rawStopReason
                val message = if (finishReason.isNotBlank()) {
                    AppStrings.get(
                        R.string.loop_err_empty_response_reason,
                        "模型接口第 %1\$d 轮返回为空：%2\$s",
                        round,
                        finishReason,
                    )
                } else {
                    AppStrings.get(
                        R.string.loop_err_empty_response,
                        "模型接口第 %1\$d 轮返回为空",
                        round,
                        )
                }
                error(message)
            }

            publishTranscript()
            if (purpose.allowsTools) context.compact(final = true)
            val allSources = CitationFormatter.merge(retainedTurnSources + fetchedWebSources, searchedWebSources)
            onEvent(AgentEvent.RunFinished(round = round, contentChars = content.length))
            return Result(
                content = content,
                reasoningContent = reasoningSnapshot(),
                stopReason = forcedWrapUpReason ?: SubagentActivitySnapshot.STOP_COMPLETED,
                sources = allSources,
            )
        }
    }

    /**
     * 拒答或过滤会在流中途截断回复，半截正文、思考块和工具调用都不能进入上下文：
     * 带着被截断的签名块继续请求会被上游判定为改动了 thinking 块，同一会话随后每轮都会 400。
     * 因此不写入 history、不执行工具，直接结束本次运行，由用户改写请求或换模型。
     */
    private fun rejectContentFilter(response: ProviderResponse) {
        if (response.stopReason != AssistantStopReason.CONTENT_FILTER) return
        val explanation = response.assistantMessage.refusalExplanation
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        throw AgentModelFailure(
            "MODEL_CONTENT_FILTER",
            false,
            if (explanation != null) {
                AppStrings.get(
                    R.string.loop_err_content_filter_detail,
                    "模型服务商拦截了本次回复，未完成的内容已丢弃。服务商说明：%1\$s请修改或删除触发拦截的请求后重试，或换用其他模型。",
                    explanation,
                )
            } else {
                AppStrings.get(
                    R.string.loop_err_content_filter,
                    "模型服务商拦截了本次回复，未完成的内容已丢弃。请修改或删除触发拦截的请求后重试，或换用其他模型。",
                )
            },
        )
    }

    private fun validateChatResponse(response: ProviderResponse) {
        val message = response.assistantMessage
        if (message.toolCalls.isNotEmpty()) return
        val content = message.textContent.trim()
        if (content.isNotBlank() && content != "null") return
        throw when (response.stopReason) {
            AssistantStopReason.OUTPUT_LIMIT ->
                AgentModelFailure(
                    "MODEL_OUTPUT_LIMIT",
                    false,
                    AppStrings.get(
                        R.string.loop_err_output_limit,
                        "模型输出额度已耗尽但未生成正文，请检查输出上限或降低思考强度。",
                    ),
                )
            else -> AgentModelFailure(
                "MODEL_EMPTY_RESPONSE",
                false,
                AppStrings.get(
                    R.string.loop_err_empty_model_response,
                    "模型未返回正文或工具调用，请检查服务商状态。",
                ),
            )
        }
    }

    private fun appendPendingSteeringMessage(): Boolean {
        val supplement = runController.pollSteeringMessage() ?: return false
        appendMessage(steeringMessage(supplement))
        context.userAppended()
        // 仅当上一段已经产出可见正文气泡时重置分段计时；纯工具段被插话纠偏时继续累加，避免丢账。
        if (hasAssistantTextInSegment) {
            turnMetrics.reset()
            hasAssistantTextInSegment = false
        }
        fetchedWebSources.clear()
        searchedWebSources.clear()
        return true
    }

    private fun appendPendingSteeringOrSeal(): Boolean {
        val supplement = runController.pollSteeringOrSeal() ?: return false
        appendMessage(steeringMessage(supplement))
        context.userAppended()
        if (hasAssistantTextInSegment) {
            turnMetrics.reset()
            hasAssistantTextInSegment = false
        }
        fetchedWebSources.clear()
        searchedWebSources.clear()
        return true
    }

    private fun collectLocalWebSources(outcome: ToolOutcome) {
        val name = if (outcome.call.name == AgentToolLoadout.GATEWAY_TOOL_NAME) {
            AgentToolLoadout.unwrapCall(outcome.call.argumentsJson)?.first ?: outcome.call.name
        } else {
            outcome.call.name
        }
        if (name == AgentSubagentToolCatalog.TOOL_NAME) {
            val payload = runCatching { JSONObject(outcome.result.content) }.getOrNull() ?: return
            val sources = payload.optJSONArray("sources") ?: return
            for (index in 0 until sources.length()) {
                val item = sources.optJSONObject(index) ?: continue
                val url = item.optString("url")
                val title = if (item.isNull("title")) "" else item.optString("title")
                if (url.isNotBlank()) fetchedWebSources += CitationSource(url = url, title = title)
            }
            return
        }
        if (name != "fetch_url" && name != "web_search") return
        val payload = runCatching { JSONObject(outcome.result.content) }.getOrNull() ?: return
        if (!payload.optBoolean("ok", false)) return
        if (name == "fetch_url") {
            val url = payload.optString("final_url").ifBlank { payload.optString("requested_url") }
            val title = if (payload.isNull("title")) "" else payload.optString("title")
            if (url.isNotBlank()) fetchedWebSources += CitationSource(url = url, title = title)
            return
        }
        val results = payload.optJSONArray("results") ?: return
        for (index in 0 until results.length()) {
            val item = results.optJSONObject(index) ?: continue
            val url = item.optString("url")
            val title = if (item.isNull("title")) "" else item.optString("title")
            if (url.isNotBlank()) searchedWebSources += CitationSource(url = url, title = title)
        }
    }

    private fun steeringPrompt(supplement: String): String =
        "用户补充指令：$supplement\n\n请基于当前任务上下文继续执行，不要从头重复已经完成或已经验证过的操作。"

    private fun steeringMessage(supplement: String): AgentMessage.User =
        AgentMessage.userText(
            text = steeringPrompt(supplement),
            messageId = "user-$operationId-supplement-${++supplementIndex}",
            origin = AgentUserTurnOrigin.STEERING,
        )

    private fun wrapUpReminderMessage(round: Int, text: String): AgentMessage.User =
        AgentMessage.userText(
            text = text,
            messageId = "user-$operationId-guard-$round-${++supplementIndex}",
            origin = AgentUserTurnOrigin.STEERING,
        )

    private fun toolBatchSignature(toolCalls: List<AgentModelClient.ToolCall>): String =
        toolCalls.joinToString("\u001f") { call ->
            "${call.name.trim()}:${call.argumentsJson.trim()}"
        }

    private fun executeToolBatch(
        round: Int,
        toolCalls: List<AgentModelClient.ToolCall>,
        stopReason: AssistantStopReason,
    ): List<ToolOutcome> {
        if (stopReason != AssistantStopReason.TOOL_USE) {
            return toolCalls.map { call ->
                when (stopReason) {
                    AssistantStopReason.OUTPUT_LIMIT -> rejectedToolOutcome(
                        round, call, "TRUNCATED_TOOL_CALL",
                        "模型输出达到长度上限，工具参数可能不完整；本次调用未执行，请重新提交完整参数。",
                    )
                    else -> rejectedToolOutcome(
                        round, call, "UNEXPECTED_TOOL_CALL",
                        "模型在 ${stopReason.name} 终止状态下返回了工具调用；本批调用未执行，请重新规划。",
                    )
                }
            }
        }

        val outcomes = mutableListOf<ToolOutcome>()
        var index = 0
        while (index < toolCalls.size) {
            val current = toolCalls[index]
            if (current.name == AgentSubagentToolCatalog.TOOL_NAME && current.name in availableToolNames) {
                val parallelBatch = mutableListOf<AgentModelClient.ToolCall>()
                while (
                    index < toolCalls.size &&
                    toolCalls[index].name == AgentSubagentToolCatalog.TOOL_NAME &&
                    toolCalls[index].name in availableToolNames
                ) {
                    parallelBatch += toolCalls[index].copy(round = round)
                    index += 1
                }
                if (parallelBatch.size == 1) {
                    outcomes += executeTool(round, parallelBatch.single())
                } else {
                    outcomes += executeParallelSubagents(round, parallelBatch)
                }
            } else {
                outcomes += executeTool(round, current.copy(round = round))
                index += 1
            }
        }
        return outcomes
    }

    private fun executeParallelSubagents(
        round: Int,
        calls: List<AgentModelClient.ToolCall>,
    ): List<ToolOutcome> {
        runController.throwIfCancelled()
        calls.forEach { toolCall ->
            synchronized(toolBatchLock) {
                onEvent(
                    AgentEvent.ToolStarted(
                        round = round,
                        toolCallId = toolCall.id,
                        name = toolCall.name,
                        argsPreview = traceFormatter.summarizeArguments(toolCall),
                        command = traceFormatter.displayCommand(toolCall),
                    ),
                )
            }
        }
        val outcomes = runBlocking(Dispatchers.IO) {
            supervisorScope {
                calls.map { toolCall ->
                    async {
                        val toolStartMs = monotonicNowMs()
                        val result = try {
                            toolExecutor.execute(toolCall)
                        } catch (throwable: Exception) {
                            if (runController.isCancelled) {
                                AgentModelClient.ToolResult(
                                    content = JSONObject()
                                        .put("ok", false)
                                        .put("code", "SUBAGENT_CANCELLED")
                                        .put("message", "已停止")
                                        .toString(),
                                )
                            } else {
                                AgentModelClient.ToolResult(
                                    content = JSONObject()
                                        .put("ok", false)
                                        .put("code", "TOOL_ERROR")
                                        .put("message", throwable.message ?: throwable.javaClass.simpleName)
                                        .toString(),
                                )
                            }
                        }
                        val elapsedMs = (monotonicNowMs() - toolStartMs).coerceAtLeast(0L)
                        synchronized(toolBatchLock) {
                            if (!runController.isCancelled) {
                                turnMetrics.recordToolMs(elapsedMs)
                                emitToolFinished(round, toolCall, result)
                                val updatedUsage = turnMetrics.snapshot()
                                if (!updatedUsage.isEmpty) {
                                    onEvent(AgentEvent.UsageReceived(round = round, usage = updatedUsage))
                                }
                            }
                        }
                        ToolOutcome(toolCall, result)
                    }
                }.awaitAll()
            }
        }
        runController.throwIfCancelled()
        return outcomes
    }

    private fun executeTool(
        round: Int,
        toolCall: AgentModelClient.ToolCall,
    ): ToolOutcome {
        runController.throwIfCancelled()
        if (toolCall.name !in availableToolNames) {
            val hint = missingToolHint?.invoke(toolCall.name)
            return rejectedToolOutcome(
                round = round,
                toolCall = toolCall,
                code = "TOOL_NOT_AVAILABLE",
                message = hint ?: "工具未在本轮能力目录中提供，请使用当前可用工具",
            )
        }
        val roundCall = if (toolCall.round == round) toolCall else toolCall.copy(round = round)
        onEvent(
            AgentEvent.ToolStarted(
                round = round,
                toolCallId = roundCall.id,
                name = roundCall.name,
                argsPreview = traceFormatter.summarizeArguments(roundCall),
                command = traceFormatter.displayCommand(roundCall),
            )
        )

        val toolStartMs = monotonicNowMs()
        val result = try {
            toolExecutor.execute(roundCall)
        } catch (throwable: Exception) {
            runController.throwIfCancelled()
            AgentModelClient.ToolResult(
                content = JSONObject()
                    .put("ok", false)
                    .put("code", "TOOL_ERROR")
                    .put("message", throwable.message ?: throwable.javaClass.simpleName)
                    .toString(),
            )
        }
        turnMetrics.recordToolMs((monotonicNowMs() - toolStartMs).coerceAtLeast(0L))

        emitToolFinished(round, roundCall, result)
        val updatedUsage = turnMetrics.snapshot()
        if (!updatedUsage.isEmpty) {
            onEvent(AgentEvent.UsageReceived(round = round, usage = updatedUsage))
        }
        return ToolOutcome(roundCall, result)
    }

    private fun rejectedToolOutcome(
        round: Int,
        toolCall: AgentModelClient.ToolCall,
        code: String,
        message: String,
    ): ToolOutcome {
        onEvent(
            AgentEvent.ToolStarted(
                round = round,
                toolCallId = toolCall.id,
                name = toolCall.name,
                argsPreview = traceFormatter.summarizeArguments(toolCall),
                command = traceFormatter.displayCommand(toolCall),
            )
        )
        val result = AgentModelClient.ToolResult(
            content = JSONObject()
                .put("ok", false)
                .put("code", code)
                .put("message", message)
                .toString(),
        )
        emitToolFinished(round, toolCall, result)
        return ToolOutcome(toolCall, result)
    }

    private fun emitToolFinished(
        round: Int,
        toolCall: AgentModelClient.ToolCall,
        result: AgentModelClient.ToolResult,
    ) {
        onEvent(
            AgentEvent.ToolFinished(
                round = round,
                toolCallId = toolCall.id,
                name = toolCall.name,
                resultSummary = traceFormatter.summarizeResult(toolCall, result),
                imageCount = result.images.size,
                imageBytes = result.images.sumOf { it.bytes },
                success = traceFormatter.isSuccessResult(result),
                command = result.command,
            )
        )
    }

    private fun appendToolImages(
        round: Int,
        outcomes: List<ToolOutcome>,
    ) {
        // 每个已完成结果立即落盘；图片观察仍统一放在完整工具批次之后。
        val imageOutcomes = outcomes.filter { outcome -> outcome.result.images.isNotEmpty() }
        if (imageOutcomes.isEmpty()) {
            return
        }

        // 工具截图按 append-only 保留并在同会话跨 Run 复用：既维持前缀稳定命中 Prompt Cache，又让模型可回看多页截图；
        // 持久化 transcript 仅保留轻文本，二进制图片独立存入有界会话缓存。
        if (provider.capabilities.toolResultImages) {
            imageOutcomes.forEach { outcome ->
                // 若服务商跨轮复用同一 toolCallId，改用唯一 messageId 避免覆盖前轮截图破坏前缀缓存。
                val imageKey = if (outcome.call.id in retainedToolResultImages && outcome.messageId.isNotBlank()) {
                    outcome.messageId
                } else {
                    outcome.call.id
                }
                retainedToolResultImages[imageKey] = outcome.result.images
                sessionCache?.recordToolImages(sessionId, imageKey, outcome.result.images)
            }
        } else {
            val toolNames = imageOutcomes.map { it.call.name }.distinct().joinToString(", ")
            messages.add(
                AgentMessage.user(
                    text = "Latest observation image(s) returned by tool(s): $toolNames.",
                    images = imageOutcomes.flatMap { it.result.images },
                    origin = AgentUserTurnOrigin.OBSERVATION,
                ),
            )
        }

        imageOutcomes.forEach { outcome ->
            onEvent(
                AgentEvent.ToolImagesAttached(
                    round = round,
                    toolName = outcome.call.name,
                    imageCount = outcome.result.images.size,
                    imageBytes = outcome.result.images.sumOf { it.bytes },
                )
            )
        }
    }

    private fun ProviderEvent.toAgentEvent(round: Int): AgentEvent? =
        when (this) {
            ProviderEvent.RequestStarted -> AgentEvent.ProviderRequestStarted(round)
            is ProviderEvent.ResponseHeaders -> AgentEvent.ProviderResponseStarted(round, httpCode)
            is ProviderEvent.BlockStart -> AgentEvent.AssistantBlockStart(
                round = round,
                kind = kind.toRuntimeKind(),
                index = index,
                blockId = blockId,
                name = name,
                startedAtEpochMs = if (kind == AssistantBlockKind.THINKING) System.currentTimeMillis() else null,
            )
            is ProviderEvent.BlockDelta -> AgentEvent.AssistantBlockDelta(
                round = round,
                kind = kind.toRuntimeKind(),
                index = index,
                deltaChars = delta.length,
                delta = delta,
            )
            is ProviderEvent.BlockEnd -> AgentEvent.AssistantBlockEnd(
                round = round,
                kind = kind.toRuntimeKind(),
                index = index,
                blockId = blockId,
                name = name,
                contentChars = content.length,
                replacementContent = content.takeIf { replaceContent },
                elapsedMs = if (kind == AssistantBlockKind.THINKING) {
                    thinkingBlockStartMs.remove(round to index)
                        ?.let { startedAt -> (monotonicNowMs() - startedAt).coerceAtLeast(0L) }
                } else {
                    null
                },
                sources = sources,
            )
            is ProviderEvent.Usage -> AgentEvent.UsageReceived(round = round, usage = usage)
            is ProviderEvent.HostedToolStarted -> AgentEvent.HostedToolStarted(
                round = round,
                toolCallId = id,
                name = name,
            )
            is ProviderEvent.HostedToolFinished -> AgentEvent.HostedToolFinished(
                round = round,
                toolCallId = id,
                name = name,
                success = success,
            )
            is ProviderEvent.Completed -> null
        }

    private fun AssistantBlockKind.toRuntimeKind(): AgentEvent.AssistantBlockKind =
        when (this) {
            AssistantBlockKind.TEXT -> AgentEvent.AssistantBlockKind.TEXT
            AssistantBlockKind.THINKING -> AgentEvent.AssistantBlockKind.THINKING
            AssistantBlockKind.TOOL_CALL -> AgentEvent.AssistantBlockKind.TOOL_CALL
        }

    private fun monotonicNowMs(): Long = System.nanoTime() / 1_000_000L

    private class TurnMetricsAccumulator {
        private var stepCount: Int = 0
        private var llmMs: Long = 0L
        private var toolMs: Long = 0L
        private var ttftMs: Long = 0L
        private var ttftSteps: Int = 0
        private var decodeMs: Long = 0L
        private var decodeTokens: Int = 0
        private var contextTokens: Int? = null
        private var inputTokens: Int? = null
        private var outputTokens: Int? = null
        private var reasoningTokens: Int? = null
        private var cachedTokens: Int? = null
        private var cacheWriteTokens: Int? = null

        fun reset() {
            stepCount = 0
            llmMs = 0L
            toolMs = 0L
            ttftMs = 0L
            ttftSteps = 0
            decodeMs = 0L
            decodeTokens = 0
            contextTokens = null
            inputTokens = null
            outputTokens = null
            reasoningTokens = null
            cachedTokens = null
            cacheWriteTokens = null
        }

        fun recordStep(
            stepLlmMs: Long,
            stepTtftMs: Long?,
            stepDecodeMs: Long?,
            stepUsage: AgentTokenUsage?,
            stepPromptTokens: Int? = null,
        ): AgentTokenUsage {
            stepCount += 1
            llmMs += stepLlmMs.coerceAtLeast(0L)
            if (stepTtftMs != null) {
                ttftMs += stepTtftMs.coerceAtLeast(0L)
                ttftSteps += 1
            }
            val stepOut = stepUsage?.outputTokens
            if (stepDecodeMs != null && stepOut != null && stepOut > 0) {
                decodeMs += stepDecodeMs.coerceAtLeast(0L)
                decodeTokens += stepOut
            }
            stepUsage?.contextTokens?.let { contextTokens = it }
            (stepPromptTokens ?: stepUsage?.inputTokens)?.let { inputTokens = (inputTokens ?: 0) + it }
            stepUsage?.outputTokens?.let { outputTokens = (outputTokens ?: 0) + it }
            stepUsage?.reasoningTokens?.let { reasoningTokens = (reasoningTokens ?: 0) + it }
            stepUsage?.cachedTokens?.let { cachedTokens = (cachedTokens ?: 0) + it }
            stepUsage?.cacheWriteTokens?.let { cacheWriteTokens = (cacheWriteTokens ?: 0) + it }
            return snapshot()
        }

        fun recordFailedAttempt(
            stepLlmMs: Long,
            stepUsage: AgentTokenUsage?,
            stepPromptTokens: Int? = null,
        ): AgentTokenUsage {
            llmMs += stepLlmMs.coerceAtLeast(0L)
            (stepPromptTokens ?: stepUsage?.inputTokens)?.let { inputTokens = (inputTokens ?: 0) + it }
            stepUsage?.outputTokens?.let { outputTokens = (outputTokens ?: 0) + it }
            stepUsage?.reasoningTokens?.let { reasoningTokens = (reasoningTokens ?: 0) + it }
            stepUsage?.cachedTokens?.let { cachedTokens = (cachedTokens ?: 0) + it }
            stepUsage?.cacheWriteTokens?.let { cacheWriteTokens = (cacheWriteTokens ?: 0) + it }
            return snapshot()
        }

        fun snapshot(): AgentTokenUsage = AgentTokenUsage(
            contextTokens = contextTokens,
            inputTokens = inputTokens,
            outputTokens = outputTokens,
            reasoningTokens = reasoningTokens,
            cachedTokens = cachedTokens,
            cacheWriteTokens = cacheWriteTokens,
            requestKind = AgentTokenUsage.REQUEST_KIND_CHAT,
            stepCount = stepCount.takeIf { it > 0 },
            llmMs = llmMs.takeIf { stepCount > 0 || it > 0L },
            toolMs = toolMs.takeIf { it > 0L },
            ttftMs = ttftMs.takeIf { ttftSteps > 0 },
            ttftSteps = ttftSteps.takeIf { it > 0 },
            decodeMs = decodeMs.takeIf { decodeTokens > 0 && it > 0L },
            decodeTokens = decodeTokens.takeIf { decodeMs > 0L && it > 0 },
        )

        fun recordToolMs(elapsedMs: Long) {
            toolMs += elapsedMs.coerceAtLeast(0L)
        }
    }

    companion object {
        private const val REPEAT_BREAKER_WARN_AT = 3
        private const val REPEAT_BREAKER_FORCE_WRAP_UP = 6
    }
}
