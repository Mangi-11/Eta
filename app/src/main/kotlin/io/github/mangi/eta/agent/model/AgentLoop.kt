package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.model.catalog.AgentToolGroup
import io.github.mangi.eta.agent.model.catalog.AgentToolGroupCatalog
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeWire
import io.github.mangi.eta.agent.runtime.SteeringMessage
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.runtime.ipc.AgentEvent
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.agent.runtime.AgentTokenUsage
import io.github.mangi.eta.agent.roleplay.RoleplayRunContext
import io.github.mangi.eta.agent.subagent.AgentSubagentToolCatalog
import io.github.mangi.eta.core.AppStrings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.job
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import org.json.JSONArray
import org.json.JSONObject
import io.github.mangi.eta.agent.model.format.AgentTraceFormatter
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
    private val messages: JSONArray,
    private val tools: JSONArray,
    private val provider: AgentProviderClient,
    private val toolExecutor: AgentModelClient.ToolExecutor,
    private val runController: AgentRunController,
    private val traceFormatter: AgentTraceFormatter,
    private val onEvent: (AgentEvent) -> Unit,
    private val toolsForRound: (() -> JSONArray)? = null,
    private val modelRetry: AgentModelRetry = AgentModelRetry(),
    private val sessionId: String = java.util.UUID.randomUUID().toString(),
    private val transcript: JSONArray = JSONArray(),
    private val systemCount: Int = 0,
    private val operationId: String = sessionId,
    private val onContextSnapshot: (AgentContextSnapshot) -> Unit = {},
    private val onTranscript: (List<AgentModelClient.ConversationMessage>) -> Unit = {},
    private val purpose: ProviderRequestPurpose = ProviderRequestPurpose.CHAT,
    private val roleplayContext: RoleplayRunContext? = null,
    initialSupplementIndex: Int = 0,
    private val requestContext: AgentRequestContext? = null,
    private val maxToolRounds: Int? = null,
    private val systemCountProvider: () -> Int = { systemCount },
    dynamicToolGroups: List<AgentToolGroup> = emptyList(),
    preserveOpenedToolGroups: Boolean = false,
    initialTokenBaseline: AgentContextTokenBaseline? = null,
    private val omittedSystemSegments: Set<String>? = null,
) {
    data class Result(
        val content: String,
        val reasoningContent: String,
    )

    private data class ToolOutcome(
        val call: AgentModelClient.ToolCall,
        val result: AgentModelClient.ToolResult,
    )

    private var availableToolNames = emptySet<String>()
    private val accumulatedReasoning = StringBuilder()
    private val thinkingBlockStartMs = mutableMapOf<Pair<Int, Int>, Long>()
    private val toolBatchLock = Any()
    private var pendingToolImageMessage: JSONObject? = null
    private var pendingToolResultImages = emptyMap<String, List<AgentModelClient.ModelImage>>()
    private val turnMetrics = TurnMetricsAccumulator()
    private val readRepeatGuard = AgentReadRepeatGuard()
    private var precedingTools: JSONArray? = null
    private val context = AgentContextSession(
        config, messages, systemCount, operationId, provider, runController,
        onEvent, onContextSnapshot, {
            AgentToolBatchRecovery.completeInterrupted(AgentConversationCodec.transcript(transcript, 0)).size
        },
        roleplay = roleplayContext != null,
        mainToolsProvider = { precedingTools ?: tools },
        mainSessionId = sessionId,
        initialTokenBaseline = initialTokenBaseline,
        systemCountProvider = systemCountProvider,
        requestProjection = ::projectRequest,
        prefixProjector = roleplayContext?.let { roleplay ->
            { source, end -> AssistantScreenContextProjection.project(roleplay.projectMessages(source, end)) }
        },
        dynamicToolGroups = dynamicToolGroups,
        preserveOpenedToolGroups = preserveOpenedToolGroups,
        enableCacheReuse = true,
        modelRetry = modelRetry,
    )
    private var supplementIndex = initialSupplementIndex

    fun contextSnapshot(): AgentContextSnapshot? = context.snapshot()

    fun checkpointContext() = context.checkpoint()

    private fun projectRequest(source: JSONArray): JSONArray =
        AssistantScreenContextProjection.project(roleplayContext?.projectMessages(source) ?: source)

    private fun appendMessage(message: JSONObject) {
        messages.put(message)
        transcript.put(message)
    }

    /**
     * 运行中插话等持久消息必须落在瞬态工具观察截图（`_eta_observation`）之前，
     * 避免下轮摘除尾部截图时改变该消息的前缀位置并击穿提示缓存断点。
     */
    private fun appendMessageBeforePendingObservation(message: JSONObject) {
        val pending = pendingToolImageMessage
        var inserted = false
        if (pending != null) {
            for (index in messages.length() - 1 downTo 0) {
                if (messages.optJSONObject(index) === pending) {
                    for (shift in messages.length() downTo index + 1) {
                        messages.put(shift, messages.get(shift - 1))
                    }
                    messages.put(index, message)
                    inserted = true
                    break
                }
            }
        }
        if (!inserted) {
            messages.put(message)
        }
        transcript.put(message)
    }

    private var publishedTranscriptSize = 0

    private fun publishTranscript() {
        if (publishedTranscriptSize == transcript.length()) return
        onTranscript(AgentConversationCodec.transcript(transcript, 0))
        publishedTranscriptSize = transcript.length()
    }

    fun compactOnly(): Result {
        context.compact(force = true)
        return Result("", "")
    }

    fun reasoningSnapshot(): String = accumulatedReasoning.toString().trim()


    fun run(): Result {
        var round = 1
        var toolRounds = 0
        var contextRecoveries = 0

        while (true) {
            runController.throwIfCancelled()
            if (maxToolRounds != null && toolRounds >= maxToolRounds) {
                throw AgentModelFailure("SUBAGENT_ROUND_LIMIT", false,
                    "Subagent 已达到 $maxToolRounds 轮工具批次上限，保留已收集结果。")
            }
            if (purpose.allowsTools) appendPendingSteeringMessage()

            // 带签名的工具链沿用发出调用时的请求前缀，工具链完成后再刷新目录。
            val roundTools = if (SignedToolContext.hasPendingResponse(messages)) {
                precedingTools ?: tools
            } else if (purpose.allowsTools) {
                toolsForRound?.invoke() ?: tools
            } else {
                JSONArray()
            }
            availableToolNames = (0 until roundTools.length()).mapNotNullTo(mutableSetOf()) { index ->
                roundTools.optJSONObject(index)?.optJSONObject("function")?.optString("name")
            }
            publishTranscript()
            if (roleplayContext == null) requestContext?.prepare(messages)
            context.prepareRequest(roundTools)
            if (purpose.allowsTools) context.compact()
            if (roleplayContext == null) requestContext?.prepare(messages)
            context.captureRequest()
            val requestMessages = projectRequest(messages)
            precedingTools = roundTools
            var roundInputTokens: Int? = null
            var roundUsage: AgentTokenUsage? = null
            var stepStartedAtMs = monotonicNowMs()
            var firstTokenAtMs: Long? = null
            val reasoningLengthBeforeRound = accumulatedReasoning.length
            var hostedToolStarted = false
            var recoveringContext = false
            var lastAttemptRound = round
            val completedRound = try {
                modelRetry.complete(
                    initialRound = round,
                    request = ProviderRequest(
                        config, requestMessages, roundTools, sessionId, purpose, pendingToolResultImages,
                        omittedSystemSegments = omittedSystemSegments,
                    ),
                    provider = provider,
                    controller = runController,
                    onEvent = { event ->
                        if (event is AgentEvent.RoundStarted) {
                            hostedToolStarted = false
                            lastAttemptRound = event.round
                            roundInputTokens = null
                            roundUsage = null
                            stepStartedAtMs = monotonicNowMs()
                            firstTokenAtMs = null
                        }
                        onEvent(event)
                    },
                    onProviderEvent = { attemptRound, providerEvent ->
                        if (providerEvent is ProviderEvent.HostedToolStarted) hostedToolStarted = true
                        if (!purpose.allowsTools && (providerEvent is ProviderEvent.HostedToolStarted ||
                                providerEvent is ProviderEvent.SearchSuggestions ||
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
                runController.throwIfCancelled()
                if (purpose != ProviderRequestPurpose.CHAT || hostedToolStarted ||
                    SignedToolContext.hasPendingResponse(messages) || contextRecoveries >= 2 ||
                    !failure.canRecoverContext(context.effectiveTokens(), config.knownContextWindow)
                ) throw failure
                contextRecoveries++
                accumulatedReasoning.setLength(reasoningLengthBeforeRound)
                context.compact(force = true, emergency = true)
                onEvent(AgentEvent.ModelRetryScheduled(lastAttemptRound, contextRecoveries, 2, 0, failure.code))
                round = lastAttemptRound + 1
                recoveringContext = true
                continue
            } finally {
                if (!recoveringContext) clearPendingToolImages()
            }
            val completedAtMs = monotonicNowMs()
            val stepLlmMs = (completedAtMs - stepStartedAtMs).coerceAtLeast(0L)
            val stepTtftMs = firstTokenAtMs?.let { (it - stepStartedAtMs).coerceAtLeast(0L) }
            val stepDecodeMs = firstTokenAtMs?.let { (completedAtMs - it).coerceAtLeast(0L) }
            context.observeInputTokens(roundInputTokens)
            if (purpose.allowsTools) context.checkpoint()
            round = completedRound.round
            val providerResponse = completedRound.response

            runController.throwIfCancelled()
            val assistantMessage = providerResponse.assistantMessage
            val toolCalls = AgentConversationCodec.parseToolCalls(assistantMessage)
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
            val assistantReasoning = assistantMessage.optString("reasoning_content")
            if (
                assistantReasoning.isNotBlank() &&
                accumulatedReasoning.length == reasoningLengthBeforeRound
            ) {
                accumulatedReasoning.append(assistantReasoning)
            }

            appendMessage(
                AgentConversationCodec.assistantHistoryMessage(
                    source = assistantMessage,
                    toolCalls = toolCalls,
                ).put("_eta_message_id", "assistant-$operationId-$round")
            )
            onEvent(
                AgentEvent.AssistantReceived(
                    round = round,
                    contentChars = assistantMessage.optString("content").length,
                    reasoningContent = assistantReasoning,
                    toolNames = toolCalls.map(::effectiveToolName),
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
                publishTranscript() // Persist the call before entering a potentially interrupted tool batch.
                val outcomes = executeToolBatch(round, toolCalls, providerResponse.stopReason,
                    allowParallel = hasUnambiguousToolCalls(assistantMessage))
                // Completed results were journaled immediately, including before a
                // cancellation. Only the model projection is ordered by call position.
                val resultStart = messages.length() - outcomes.size
                outcomes.forEachIndexed { index, outcome ->
                    // Observe once in source order after parallel results are complete.
                    // Enrich only the new model projection; keep the raw journal intact.
                    val name = effectiveToolName(outcome.call)
                    val observed = readRepeatGuard.observe(name, outcome.result)
                    messages.put(resultStart + index, AgentConversationCodec.toolResultMessage(outcome.call, observed))
                }
                appendToolImages(round, outcomes)
                round += 1
                toolRounds += 1
                continue
            }

            publishTranscript()

            // assistant 已自然结束时再检查 steering。这样补充消息不会丢掉刚完成的回答。
            if (purpose.allowsTools && appendPendingSteeringOrSeal()) {
                round += 1
                continue
            }

            val content = assistantMessage.optString("content").trim()
            if (content.isBlank() || content == "null") {
                val finishReason = assistantMessage.optString("finish_reason")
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
            onEvent(AgentEvent.RunFinished(round = round, contentChars = content.length))
            return Result(
                content = content,
                reasoningContent = reasoningSnapshot(),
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
        val explanation = response.assistantMessage.optJSONObject("stop_details")
            ?.let { details -> details.optString("explanation").takeUnless { details.isNull("explanation") } }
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
        if (AgentConversationCodec.parseToolCalls(message).isNotEmpty()) return
        val content = message.optString("content").trim()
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

    private fun appendPendingSteeringMessage(): Boolean =
        runController.pollSteeringMessage()?.let(::appendSteeringMessage) ?: false

    private fun appendPendingSteeringOrSeal(): Boolean =
        runController.pollSteeringOrSeal()?.let(::appendSteeringMessage) ?: false

    private fun appendSteeringMessage(supplement: SteeringMessage): Boolean {
        val human = supplement.source != AgentRuntimeWire.SUPPLEMENT_SOURCE_BACKGROUND_JOB
        val messageId = "user-$operationId-supplement-${++supplementIndex}"
        if (human && roleplayContext == null) {
            requestContext?.userInput(messageId, supplement.text, AgentRuntimeWire.SUPPLEMENT_SOURCE_USER)
        }
        val message = if (human) AgentConversationCodec.userTextMessage(
            "$USER_STEERING_PREFIX${supplement.text}\n\n请基于当前任务上下文继续执行，不要从头重复已经完成或已经验证过的操作。",
        ) else AgentConversationCodec.jobNoticeMessage(supplement.text)
        appendMessageBeforePendingObservation(message
            .put("_eta_message_id", messageId)
            .put("_eta_steering", true))
        context.supplementAppended(human)
        if (human) {
            turnMetrics.reset()
            readRepeatGuard.reset()
        }
        return true
    }

    private fun executeToolBatch(
        round: Int,
        toolCalls: List<AgentModelClient.ToolCall>,
        stopReason: AssistantStopReason,
        allowParallel: Boolean,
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
        fun isParallelRead(call: AgentModelClient.ToolCall): Boolean =
            call.name in availableToolNames && effectiveToolName(call) in PARALLEL_READ_TOOLS
        var index = 0
        while (index < toolCalls.size) {
            val current = toolCalls[index]
            if (allowParallel && effectiveToolName(current) == AgentSubagentToolCatalog.TOOL_NAME && current.name in availableToolNames) {
                val parallelBatch = mutableListOf<AgentModelClient.ToolCall>()
                while (
                    index < toolCalls.size &&
                    effectiveToolName(toolCalls[index]) == AgentSubagentToolCatalog.TOOL_NAME &&
                    toolCalls[index].name in availableToolNames
                ) {
                    parallelBatch += toolCalls[index].copy(round = round)
                    index += 1
                }
                if (parallelBatch.size == 1) {
                    outcomes += executeTool(round, parallelBatch.single())
                } else {
                    outcomes += executeParallelTools(round, parallelBatch)
                }
            } else if (allowParallel && isParallelRead(current)) {
                val batch = mutableListOf<AgentModelClient.ToolCall>()
                // Repeated time/location snapshots retain source order (including steering
                // between snapshots); a snapshot may still share a batch with other reads.
                while (index < toolCalls.size && batch.size < 4 &&
                    isParallelRead(toolCalls[index]) &&
                    (toolCalls[index].name != "get_current_context" ||
                        batch.none { it.name == "get_current_context" })) {
                    batch += toolCalls[index++].copy(round = round)
                }
                outcomes += if (batch.size == 1) listOf(executeTool(round, batch.single())) else executeParallelTools(round, batch)
            } else {
                outcomes += executeTool(round, current.copy(round = round))
                index += 1
            }
        }
        return outcomes
    }

    /** Repaired/ambiguous provider calls keep their original serial execution contract. */
    private fun hasUnambiguousToolCalls(message: JSONObject): Boolean {
        val calls = message.optJSONArray("tool_calls") ?: return false
        val ids = mutableSetOf<String>()
        for (index in 0 until calls.length()) {
            val call = calls.optJSONObject(index) ?: return false
            val id = call.optString("id")
            if (id.isBlank() || !ids.add(id) || call.optJSONObject("function")?.optString("name").isNullOrBlank()) {
                return false
            }
        }
        return true
    }

    private fun executeParallelTools(
        round: Int,
        calls: List<AgentModelClient.ToolCall>,
    ): List<ToolOutcome> {
        runController.throwIfCancelled()
        calls.forEach { toolCall ->
            runController.throwIfCancelled()
            val displayedCall = AgentToolGroupCatalog.target(toolCall) ?: toolCall
            synchronized(toolBatchLock) {
                onEvent(
                    AgentEvent.ToolStarted(
                        round = round,
                        toolCallId = toolCall.id,
                        name = displayedCall.name,
                        argsPreview = traceFormatter.summarizeArguments(displayedCall),
                        command = traceFormatter.displayCommand(displayedCall),
                    ),
                )
            }
        }
        val outcomes = try {
            runBlocking {
                val cancellation = runController.register { coroutineContext.job.cancel() }
                try {
                    supervisorScope {
                        val completed = Channel<Int>(Channel.UNLIMITED)
                        val tasks = calls.mapIndexed { index, toolCall ->
                            async {
                                try {
                                    runInterruptible(Dispatchers.IO) { executeParallelCall(toolCall) }
                                } finally {
                                    completed.trySend(index)
                                }
                            }
                        }
                        val ordered = arrayOfNulls<ToolOutcome>(calls.size)
                        repeat(calls.size) {
                            val index = completed.receive()
                            val (outcome, elapsedMs) = tasks[index].await()
                            runController.throwIfCancelled()
                            // Only execution runs in workers. Keep terminal UI events,
                            // metrics and checkpoint callbacks on this thread.
                            turnMetrics.recordToolMs(elapsedMs)
                            emitToolFinished(round, outcome.call, outcome.result)
                            ordered[index] = outcome
                        }
                        ordered.map { checkNotNull(it) }
                    }
                } finally {
                    cancellation.close()
                }
            }
        } catch (failure: Exception) {
            runController.throwIfCancelled()
            throw failure
        }
        runController.throwIfCancelled()
        return outcomes
    }

    private fun executeParallelCall(toolCall: AgentModelClient.ToolCall): Pair<ToolOutcome, Long> {
        runController.throwIfCancelled()
        val started = monotonicNowMs()
        val result = try {
            toolExecutor.execute(toolCall)
        } catch (failure: Exception) {
            runController.throwIfCancelled()
            if (failure is java.util.concurrent.CancellationException || failure is InterruptedException ||
                Thread.currentThread().isInterrupted) throw failure
            AgentModelClient.ToolResult(JSONObject().put("ok", false).put("code", "TOOL_ERROR")
                .put("message", failure.message ?: failure.javaClass.simpleName).toString())
        }
        return ToolOutcome(toolCall, result) to (monotonicNowMs() - started).coerceAtLeast(0L)
    }

    private fun executeTool(
        round: Int,
        toolCall: AgentModelClient.ToolCall,
    ): ToolOutcome {
        runController.throwIfCancelled()
        if (toolCall.name !in availableToolNames) {
            return rejectedToolOutcome(
                round = round,
                toolCall = toolCall,
                code = "TOOL_NOT_AVAILABLE",
                message = "工具未在本轮能力目录中提供，请使用当前可用工具",
            )
        }
        val roundCall = if (toolCall.round == round) toolCall else toolCall.copy(round = round)
        val displayedCall = AgentToolGroupCatalog.target(roundCall) ?: roundCall
        onEvent(
            AgentEvent.ToolStarted(
                round = round,
                toolCallId = roundCall.id,
                name = displayedCall.name,
                argsPreview = traceFormatter.summarizeArguments(displayedCall),
                command = traceFormatter.displayCommand(displayedCall),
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

    private fun effectiveToolName(call: AgentModelClient.ToolCall): String =
        AgentToolGroupCatalog.target(call)?.name ?: call.name

    private fun emitToolFinished(
        round: Int,
        toolCall: AgentModelClient.ToolCall,
        result: AgentModelClient.ToolResult,
    ) {
        appendMessage(AgentConversationCodec.toolResultMessage(toolCall, result))
        publishTranscript()
        onEvent(
            AgentEvent.ToolFinished(
                round = round,
                toolCallId = toolCall.id,
                name = effectiveToolName(toolCall),
                resultSummary = traceFormatter.summarizeResult(effectiveToolName(toolCall), result),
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

        // 工具截图是瞬时观察，不是会话资产。下一次思考消费后立即删除。
        if (provider.capabilities.toolResultImages) {
            pendingToolResultImages = imageOutcomes.associate { it.call.id to it.result.images }
        } else {
            val toolNames = imageOutcomes.map { effectiveToolName(it.call) }.distinct().joinToString(", ")
            pendingToolImageMessage = AgentConversationCodec.userMessage(
                text = "Latest observation image(s) returned by tool(s): $toolNames.",
                images = imageOutcomes.flatMap { it.result.images },
            ).put("_eta_observation", true).also(messages::put)
        }

        imageOutcomes.forEach { outcome ->
            onEvent(
                AgentEvent.ToolImagesAttached(
                    round = round,
                    toolName = effectiveToolName(outcome.call),
                    imageCount = outcome.result.images.size,
                    imageBytes = outcome.result.images.sumOf { it.bytes },
                )
            )
        }
    }

    private fun clearPendingToolImages() {
        pendingToolResultImages = emptyMap()
        val pending = pendingToolImageMessage ?: return
        pendingToolImageMessage = null
        for (index in messages.length() - 1 downTo 0) {
            if (messages.optJSONObject(index) === pending) {
                messages.remove(index)
                return
            }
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
            is ProviderEvent.SearchSuggestions -> AgentEvent.SearchSuggestions(round, index, html)
            is ProviderEvent.Completed -> null
        }

    private fun AssistantBlockKind.toRuntimeKind(): AgentEvent.AssistantBlockKind =
        when (this) {
            AssistantBlockKind.TEXT -> AgentEvent.AssistantBlockKind.TEXT
            AssistantBlockKind.THINKING -> AgentEvent.AssistantBlockKind.THINKING
            AssistantBlockKind.TOOL_CALL -> AgentEvent.AssistantBlockKind.TOOL_CALL
        }

    private fun monotonicNowMs(): Long = System.nanoTime() / 1_000_000L

    companion object {
        const val USER_STEERING_PREFIX = "用户补充指令："
        const val JOB_STEERING_PREFIX = "后台命令完成通知（系统注入，不是用户发言）："
        // Explicit opt-in only: shell, GUI, images, mutable memory/tasks and MCP remain barriers.
        private val PARALLEL_READ_TOOLS = setOf(
            "read_file", "stat_file", "list_directory", "glob_files", "grep_files",
            "get_current_context", "search_apps", "device_status", "network_info", "inspect_app",
            "top_memory_apps", "top_storage_apps", "get_display_state", "get_sound_state",
            "get_flashlight", "get_hotspot", "get_device_state", "get_current_location",
            "get_device_environment", "recent_app_activity", "app_usage_summary",
            "search_notification_history", "recent_notifications", "list_alarms", "list_active_timers",
            "get_health_summary", "search_clipboard_history", "list_calendars", "read_calendar_event",
            "search_calendar_events", "web_search", "fetch_url", "skills_list", "skills_read",
            "skills_read_resource", "skills_list_curated", "skills_inspect_github", "read_personal_item",
            "search_bills", "search_todos", "search_calendar_todos", "search_memory_collections",
            "search_daily_events", "search_flights", "search_hotels", "search_trains", "summarize_bills",
            "search_media", "search_audio", "search_recordings", "search_files", "search_contacts",
            "search_call_history", "search_messages", "search_downloads", "search_notes",
            "search_coloros_recordings", "search_recording_summaries", "search_system_memories",
            "search_saved_places", "search_personal_orders", "search_qq_chat_images", "search_wechat_chat_images",
            "wifi_credentials", "get_setting", "read_sms_code", "get_logcat",
        )
    }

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
            return AgentTokenUsage(
                contextTokens = contextTokens,
                inputTokens = inputTokens,
                outputTokens = outputTokens,
                reasoningTokens = reasoningTokens,
                cachedTokens = cachedTokens,
                cacheWriteTokens = cacheWriteTokens,
                requestKind = AgentTokenUsage.REQUEST_KIND_CHAT,
                stepCount = stepCount.takeIf { it > 0 },
                llmMs = llmMs.takeIf { stepCount > 0 },
                toolMs = toolMs.takeIf { it > 0L },
                ttftMs = ttftMs.takeIf { ttftSteps > 0 },
                ttftSteps = ttftSteps.takeIf { it > 0 },
                decodeMs = decodeMs.takeIf { decodeTokens > 0 && it > 0L },
                decodeTokens = decodeTokens.takeIf { decodeMs > 0L && it > 0 },
            )
        }

        fun recordToolMs(elapsedMs: Long) {
            toolMs += elapsedMs.coerceAtLeast(0L)
        }
    }
}
