package io.github.mangi.eta.agent.model.provider.openai

import io.github.mangi.eta.R
import io.github.mangi.eta.agent.model.AgentAssistantBlock
import io.github.mangi.eta.agent.model.AgentMessage
import io.github.mangi.eta.agent.model.ProviderReplayOrigin
import io.github.mangi.eta.agent.model.ProviderReplayState
import io.github.mangi.eta.agent.model.format.CitationFormatter
import io.github.mangi.eta.agent.model.format.CitationSource
import io.github.mangi.eta.agent.model.provider.AgentModelFailure
import io.github.mangi.eta.agent.model.provider.AssistantBlockKind
import io.github.mangi.eta.agent.model.provider.AssistantStopReason
import io.github.mangi.eta.agent.model.provider.EndpointKind
import io.github.mangi.eta.agent.model.provider.ProviderEvent
import io.github.mangi.eta.agent.model.provider.readProviderSse
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.agent.runtime.AgentTokenUsage
import io.github.mangi.eta.core.AppStrings
import java.io.InputStream
import org.json.JSONArray
import org.json.JSONObject

internal object OpenAiResponsesStream {
    private const val MAX_ERROR_CHARS = 600
    private const val RESPONSE_TEXT_FAMILY = "output_text"
    private const val RESPONSE_REASONING_SUMMARY_FAMILY = "reasoning_summary"
    private const val RESPONSE_REASONING_FAMILY = "reasoning"

    fun read(
        stream: InputStream?,
        runController: AgentRunController,
        origin: ProviderReplayOrigin = ProviderReplayOrigin.of(EndpointKind.RESPONSES),
        onEvent: (ProviderEvent) -> Unit,
    ): AgentMessage.Assistant {
        if (stream == null) error(AppStrings.get(R.string.provider_err_no_response_stream, "模型接口未返回响应流"))
        val streamedText = StringBuilder()
        val streamedReasoning = StringBuilder()
        val toolCalls = linkedMapOf<String, StreamingFunctionCall>()
        val hostedTools = linkedMapOf<String, Boolean>()
        val itemOutputIndexes = mutableMapOf<String, Int>()
        val contentBlocks = mutableListOf<StreamingContentBlock>()
        var activeVisibleBlock: StreamingContentBlock? = null
        var nextBlockIndex = 0
        var terminal: JSONObject? = null
        var terminalType: String? = null
        var sawEvent = false

        fun JSONObject.resolveContentIdentity(family: String): ResponsesContentIdentity {
            val itemId = optString("item_id")
            val outputIndex = intValue("output_index") ?: itemOutputIndexes[itemId] ?: -1
            return ResponsesContentIdentity(
                family = family,
                itemId = itemId,
                outputIndex = outputIndex,
                partIndex = when (family) {
                    RESPONSE_REASONING_SUMMARY_FAMILY -> intValue("summary_index", "content_index") ?: 0
                    else -> intValue("content_index") ?: 0
                },
            )
        }

        fun finishContentBlock(
            block: StreamingContentBlock,
            content: String = block.content.toString(),
            sources: List<CitationSource> = emptyList(),
            force: Boolean = false,
        ) {
            if (block.ended && !force) return
            val mergedSources = if (sources.isNotEmpty()) sources else block.sources
            val contentChanged = content != block.content.toString()
            if (contentChanged) {
                block.content.clear()
                block.content.append(content)
            }
            block.sources = mergedSources
            onEvent(
                ProviderEvent.BlockEnd(
                    kind = block.kind,
                    index = block.contentIndex,
                    blockId = block.identity.itemId.ifBlank { null },
                    content = content,
                    replaceContent = force && contentChanged,
                    sources = mergedSources,
                ),
            )
            block.ended = true
            if (activeVisibleBlock === block) activeVisibleBlock = null
        }

        fun finishActiveVisibleBlock() {
            activeVisibleBlock?.let(::finishContentBlock)
        }

        fun appendContentDelta(
            event: JSONObject,
            kind: AssistantBlockKind,
            family: String,
            delta: String,
        ) {
            if (delta.isEmpty()) return
            val identity = event.resolveContentIdentity(family)
            var block = activeVisibleBlock
                ?.takeIf { it.kind == kind && it.identity.matches(identity) }
            if (block == null) {
                finishActiveVisibleBlock()
                block = StreamingContentBlock(
                    kind = kind,
                    contentIndex = nextBlockIndex++,
                    identity = identity,
                ).also { created ->
                    contentBlocks += created
                    activeVisibleBlock = created
                    onEvent(
                        ProviderEvent.BlockStart(
                            kind = kind,
                            index = created.contentIndex,
                            blockId = identity.itemId.ifBlank { null },
                        ),
                    )
                }
            }
            block.content.append(delta)
            onEvent(ProviderEvent.BlockDelta(kind, block.contentIndex, delta))
        }

        fun finishContentEvent(event: JSONObject, family: String, authoritativeKey: String) {
            val identity = event.resolveContentIdentity(family)
            val block = activeVisibleBlock
                ?.takeIf { it.identity.matches(identity) }
                ?: contentBlocks.lastOrNull { !it.ended && it.identity.matches(identity) }
                ?: return
            val authoritative = event.optString(authoritativeKey)
            if (authoritative.isNotEmpty() && authoritative.startsWith(block.content.toString())) {
                val suffix = authoritative.substring(block.content.length)
                if (suffix.isNotEmpty()) {
                    block.content.append(suffix)
                    onEvent(ProviderEvent.BlockDelta(block.kind, block.contentIndex, suffix))
                }
            }
            finishContentBlock(block)
        }

        fun reconcileContentPart(part: FinalContentPart, claimedBlockIndexes: MutableSet<Int>) {
            val primaryMatches = contentBlocks.filter { block ->
                block.kind == part.kind && block.identity.matches(part.identity)
            }
            // 优先按协议主标识（item_id）精确对账；仅在无命中时回退到同一 response.output[] 的
            // 唯一协议槽位（output_index + family + part_index）认领本轮尚未对账的流式块。
            val matchingBlocks = primaryMatches.ifEmpty {
                contentBlocks.filter { block ->
                    block.contentIndex !in claimedBlockIndexes &&
                        block.kind == part.kind &&
                        block.identity.matchesSlot(part.identity)
                }
            }
            if (matchingBlocks.size == 1) {
                val block = matchingBlocks.single()
                claimedBlockIndexes += block.contentIndex
                if (block.identity.outputIndex < 0 && part.identity.outputIndex >= 0) {
                    block.identity = block.identity.copy(outputIndex = part.identity.outputIndex)
                }
                val sourcesUpToDate = part.sources.isEmpty() || part.sources == block.sources
                if (block.ended && part.content == block.content.toString() && sourcesUpToDate) return
                if (!block.ended && part.rawContent.startsWith(block.content.toString())) {
                    val suffix = part.rawContent.substring(block.content.length)
                    if (suffix.isNotEmpty()) {
                        block.content.append(suffix)
                        onEvent(ProviderEvent.BlockDelta(block.kind, block.contentIndex, suffix))
                    }
                }
                finishContentBlock(block, content = part.content, sources = part.sources, force = true)
                return
            }

            if (matchingBlocks.isNotEmpty()) {
                matchingBlocks.forEach { claimedBlockIndexes += it.contentIndex }
                matchingBlocks.filter { !it.ended }.forEach(::finishContentBlock)
                if (part.sources.isNotEmpty() && part.sources != matchingBlocks.last().sources) {
                    finishContentBlock(
                        matchingBlocks.last(),
                        content = matchingBlocks.last().content.toString(),
                        sources = part.sources,
                        force = true,
                    )
                }
                return
            }

            if (part.kind == AssistantBlockKind.THINKING && part.content.isBlank()) return

            finishActiveVisibleBlock()
            val block = StreamingContentBlock(
                kind = part.kind,
                contentIndex = nextBlockIndex++,
                identity = part.identity,
            ).also(contentBlocks::add)
            claimedBlockIndexes += block.contentIndex
            onEvent(
                ProviderEvent.BlockStart(
                    kind = part.kind,
                    index = block.contentIndex,
                    blockId = part.identity.itemId.ifBlank { null },
                ),
            )
            if (part.content.isNotEmpty()) {
                block.content.append(part.content)
                onEvent(ProviderEvent.BlockDelta(part.kind, block.contentIndex, part.content))
            }
            finishContentBlock(block, content = part.content, sources = part.sources)
        }

        fun finishOutputItem(itemId: String, outputIndex: Int) {
            contentBlocks
                .filter { block ->
                    !block.ended && block.identity.matchesItem(itemId, outputIndex)
                }
                .forEach(::finishContentBlock)
        }

        fun startHostedTool(id: String, name: String) {
            finishActiveVisibleBlock()
            if (hostedTools.putIfAbsent(id, false) == null) {
                onEvent(ProviderEvent.HostedToolStarted(id, name))
            }
        }

        fun finishHostedTool(id: String, name: String, success: Boolean) {
            startHostedTool(id, name)
            if (hostedTools[id] != true) {
                hostedTools[id] = true
                onEvent(ProviderEvent.HostedToolFinished(id, name, success))
            }
        }

        readProviderSse(stream, runController) { eventName, data ->
            val payload = data.trim()
            if (payload == "[DONE]") return@readProviderSse true
            sawEvent = true
            val event = JSONObject(payload)
            throwEventError(event)
            when (val type = event.optString("type").ifBlank { eventName }) {
                "response.output_text.delta" -> {
                    val delta = event.optString("delta")
                    if (delta.isNotEmpty()) {
                        streamedText.append(delta)
                        appendContentDelta(
                            event = event,
                            kind = AssistantBlockKind.TEXT,
                            family = RESPONSE_TEXT_FAMILY,
                            delta = delta,
                        )
                    }
                }
                "response.reasoning_summary_text.delta",
                "response.reasoning_text.delta" -> {
                    val delta = event.optString("delta")
                    if (delta.isNotEmpty()) {
                        streamedReasoning.append(delta)
                        appendContentDelta(
                            event = event,
                            kind = AssistantBlockKind.THINKING,
                            family = if (type == "response.reasoning_text.delta") {
                                RESPONSE_REASONING_FAMILY
                            } else {
                                RESPONSE_REASONING_SUMMARY_FAMILY
                            },
                            delta = delta,
                        )
                    }
                }
                "response.output_text.done" ->
                    finishContentEvent(event, RESPONSE_TEXT_FAMILY, "text")

                "response.reasoning_summary_text.done" ->
                    finishContentEvent(event, RESPONSE_REASONING_SUMMARY_FAMILY, "text")

                "response.reasoning_text.done" ->
                    finishContentEvent(event, RESPONSE_REASONING_FAMILY, "text")

                "response.output_item.added" -> {
                    val item = event.optJSONObject("item") ?: JSONObject()
                    val rawItemId = item.optString("id")
                    val outputIndex = event.intValue("output_index") ?: -1
                    if (rawItemId.isNotBlank() && outputIndex >= 0) {
                        itemOutputIndexes[rawItemId] = outputIndex
                    }
                    val itemId = rawItemId.ifBlank { "item_${event.optInt("output_index", 0)}" }
                    val itemType = item.optString("type")
                    when (itemType) {
                        "function_call" -> {
                            finishActiveVisibleBlock()
                            val call = StreamingFunctionCall(
                                itemId = itemId,
                                contentIndex = nextBlockIndex++,
                                callId = item.optString("call_id"),
                                name = item.optString("name"),
                                arguments = StringBuilder(item.optString("arguments")),
                            )
                            toolCalls[itemId] = call
                            onEvent(
                                ProviderEvent.BlockStart(
                                    AssistantBlockKind.TOOL_CALL,
                                    call.contentIndex,
                                    blockId = call.callId.ifBlank { null },
                                    name = call.name.ifBlank { null },
                                ),
                            )
                        }
                        else -> itemType.hostedToolDisplayName()?.let { name ->
                            startHostedTool(itemId, name)
                        }
                    }
                }
                "response.function_call_arguments.delta" -> {
                    val itemId = event.optString("item_id")
                    val call = toolCalls[itemId] ?: return@readProviderSse true
                    val delta = event.optString("delta")
                    call.arguments.append(delta)
                    if (delta.isNotEmpty()) {
                        onEvent(
                            ProviderEvent.BlockDelta(
                                AssistantBlockKind.TOOL_CALL,
                                call.contentIndex,
                                delta,
                            ),
                        )
                    }
                }
                "response.function_call_arguments.done" -> {
                    val call = toolCalls[event.optString("item_id")] ?: return@readProviderSse true
                    if (event.has("arguments")) {
                        call.arguments.clear()
                        call.arguments.append(event.optString("arguments"))
                    }
                }
                "response.output_item.done" -> {
                    val item = event.optJSONObject("item") ?: JSONObject()
                    val rawItemId = item.optString("id")
                    val outputIndex = event.intValue("output_index") ?: -1
                    if (rawItemId.isNotBlank() && outputIndex >= 0) {
                        itemOutputIndexes[rawItemId] = outputIndex
                    }
                    val itemId = rawItemId.ifBlank { "item_${event.optInt("output_index", 0)}" }
                    val itemType = item.optString("type")
                    if (itemType == "message" || itemType == "reasoning") {
                        val claimed = mutableSetOf<Int>()
                        extractOutputItem(item, outputIndex).contentParts.forEach { part ->
                            reconcileContentPart(part, claimed)
                        }
                    }
                    finishOutputItem(itemId, outputIndex)
                    when (itemType) {
                        "function_call" -> toolCalls[itemId]?.let { call ->
                            call.callId = item.optString("call_id").ifBlank { call.callId }
                            call.name = item.optString("name").ifBlank { call.name }
                            if (item.has("arguments")) {
                                call.arguments.clear()
                                call.arguments.append(item.optString("arguments"))
                            }
                            if (!call.ended) {
                                call.ended = true
                                onEvent(call.endEvent())
                            }
                        }
                        else -> itemType.hostedToolDisplayName()?.let { name ->
                            finishHostedTool(
                                itemId,
                                name,
                                item.optString("status") != "failed",
                            )
                        }
                    }
                }
                "response.web_search_call.in_progress",
                "response.web_search_call.searching" -> {
                    val itemId = event.hostedToolId("web_search")
                    startHostedTool(itemId, AppStrings.get(R.string.provider_hosted_tool_web_search, "网页搜索"))
                }
                "response.web_search_call.completed" -> {
                    val itemId = event.hostedToolId("web_search")
                    finishHostedTool(itemId, AppStrings.get(R.string.provider_hosted_tool_web_search, "网页搜索"), success = true)
                }
                "response.web_search_call.failed" -> {
                    val itemId = event.hostedToolId("web_search")
                    finishHostedTool(itemId, AppStrings.get(R.string.provider_hosted_tool_web_search, "网页搜索"), success = false)
                }
                "response.completed", "response.done", "response.incomplete", "response.failed" -> {
                    terminal = event.optJSONObject("response") ?: event
                    terminalType = if (type == "response.done") {
                        when (terminal.optString("status")) {
                            "completed" -> "response.completed"
                            "failed" -> "response.failed"
                            "incomplete" -> "response.incomplete"
                            else -> throw AgentModelFailure.incompleteStream(
                                AppStrings.get(R.string.provider_err_codex_terminal_status, "Codex 终止事件缺少有效状态"),
                            )
                        }
                    } else type
                }
                "error" -> throwTopLevelEventError(event)
            }
            terminal == null
        }

        if (!sawEvent) throw AgentModelFailure.incompleteStream(
            AppStrings.get(R.string.provider_err_no_sse_chunk, "模型接口未返回 SSE data chunk"),
        )
        val finalResponse = terminal ?: throw AgentModelFailure.incompleteStream(
            AppStrings.get(R.string.provider_err_responses_no_terminal, "模型接口 Responses SSE 流缺少合法终止事件"),
        )
        if (terminalType == "response.failed") throwResponseFailure(finalResponse)

        val terminalOutput = finalResponse.optJSONArray("output")
        val hasTerminalOutput = terminalOutput != null && terminalOutput.length() > 0
        val output = terminalOutput ?: JSONArray()
        val finalResult = if (terminalType == "response.completed" && !hasTerminalOutput) {
            // 部分兼容接口只流式下发正文，终态 output 为空。这里只恢复本轮已经收到的
            // 标准增量；不对非空终态做字段级拼补，也不把本地结果冒充为 opaque items。
            finalOutputFromStream(streamedText, streamedReasoning, toolCalls.values)
        } else {
            extractFinalOutput(output)
        }

        val completedClaimed = mutableSetOf<Int>()
        finalResult.contentParts.forEach { part -> reconcileContentPart(part, completedClaimed) }
        finishActiveVisibleBlock()
        contentBlocks.filter { !it.ended }.forEach(::finishContentBlock)

        toolCalls.values.forEach { call ->
            if (!call.ended) onEvent(call.endEvent())
        }
        finalResult.toolCalls.forEach { finalCall ->
            if (toolCalls.values.none { it.callId == finalCall.callId }) {
                val call = StreamingFunctionCall(
                    itemId = finalCall.itemId,
                    contentIndex = nextBlockIndex++,
                    callId = finalCall.callId,
                    name = finalCall.name,
                    arguments = StringBuilder(finalCall.arguments),
                )
                onEvent(
                    ProviderEvent.BlockStart(
                        AssistantBlockKind.TOOL_CALL,
                        call.contentIndex,
                        call.callId,
                        call.name,
                    ),
                )
                onEvent(call.endEvent())
            }
        }
        hostedTools.filterValues { !it }.forEach { (id, _) ->
            onEvent(ProviderEvent.HostedToolFinished(id, AppStrings.get(R.string.provider_hosted_tool_web_search, "网页搜索"), success = true))
        }

        parseUsage(finalResponse.optJSONObject("usage"))?.let { onEvent(ProviderEvent.Usage(it)) }
        val finishReason = finishReason(terminalType, finalResponse, finalResult.toolCalls.isNotEmpty())
        val blocks = buildList {
            if (finalResult.reasoning.isNotBlank()) {
                add(AgentAssistantBlock.Thinking(thinking = finalResult.reasoning))
            }
            if (finalResult.text.isNotEmpty()) {
                add(AgentAssistantBlock.Text(text = finalResult.text))
            }
            finalResult.toolCalls.forEach { call ->
                add(call.toBlock())
            }
        }
        val replayState = if (hasTerminalOutput) {
            ProviderReplayState.OpenAiResponses(
                outputItemsJson = (0 until output.length()).mapNotNull { index ->
                    output.optJSONObject(index)?.toString()
                },
                origin = origin,
            )
        } else {
            null
        }
        return AgentMessage.Assistant(
            blocks = blocks,
            stopReason = AssistantStopReason.fromWireValue(finishReason),
            rawStopReason = finishReason,
            replayState = replayState,
        )
    }

    private fun finalOutputFromStream(
        text: StringBuilder,
        reasoning: StringBuilder,
        calls: Collection<StreamingFunctionCall>,
    ): FinalOutput = FinalOutput(
        text = text.toString(),
        rawText = text.toString(),
        reasoning = reasoning.toString().takeIf { it.isNotBlank() }.orEmpty(),
        toolCalls = calls.map { call ->
            FinalFunctionCall(
                itemId = call.itemId,
                callId = call.callId,
                name = call.name,
                arguments = call.arguments.toString().ifBlank { "{}" },
            )
        },
        contentParts = emptyList(),
    )

    private fun extractFinalOutput(output: JSONArray): FinalOutput {
        val text = StringBuilder()
        val reasoning = StringBuilder()
        val calls = mutableListOf<FinalFunctionCall>()
        val contentParts = mutableListOf<FinalContentPart>()
        for (index in 0 until output.length()) {
            val item = output.optJSONObject(index) ?: continue
            val extracted = extractOutputItem(item, index)
            text.append(extracted.text)
            appendSeparated(reasoning, extracted.reasoning)
            extracted.toolCall?.let(calls::add)
            contentParts += extracted.contentParts
        }
        return FinalOutput(
            text = text.toString(),
            rawText = text.toString(),
            reasoning = reasoning.toString(),
            toolCalls = calls,
            contentParts = contentParts,
        )
    }

    private fun extractOutputItem(item: JSONObject, outputIndex: Int): ExtractedOutputItem {
        val text = StringBuilder()
        val reasoning = StringBuilder()
        val contentParts = mutableListOf<FinalContentPart>()
        var toolCall: FinalFunctionCall? = null
        when (item.optString("type")) {
            "message" -> {
                val itemId = item.optString("id")
                val content = item.optJSONArray("content") ?: JSONArray()
                for (contentIndex in 0 until content.length()) {
                    val part = content.optJSONObject(contentIndex) ?: continue
                    if (part.optString("type") != "output_text") continue
                    val partText = part.optString("text")
                    text.append(partText)
                    val localSources = mutableListOf<CitationSource>()
                    val partAnnotations = part.optJSONArray("annotations") ?: JSONArray()
                    for (annotationIndex in 0 until partAnnotations.length()) {
                        val annotation = partAnnotations.optJSONObject(annotationIndex) ?: continue
                        val citation = annotation.optJSONObject("url_citation") ?: annotation
                        if (citation.optString("type") == "url_citation" || citation.has("url")) {
                            localSources += CitationSource(
                                url = citation.optString("url"),
                                title = citation.optString("title"),
                            )
                        }
                    }
                    contentParts += FinalContentPart(
                        kind = AssistantBlockKind.TEXT,
                        identity = ResponsesContentIdentity(
                            family = RESPONSE_TEXT_FAMILY,
                            itemId = itemId,
                            outputIndex = outputIndex,
                            partIndex = contentIndex,
                        ),
                        rawContent = partText,
                        content = partText,
                        sources = CitationFormatter.normalize(localSources),
                    )
                }
            }
            "reasoning" -> {
                val itemId = item.optString("id")
                val summary = item.optJSONArray("summary") ?: JSONArray()
                for (summaryIndex in 0 until summary.length()) {
                    val part = summary.optJSONObject(summaryIndex) ?: continue
                    val partText = part.optString("text")
                    appendSeparated(reasoning, partText)
                    contentParts += FinalContentPart(
                        kind = AssistantBlockKind.THINKING,
                        identity = ResponsesContentIdentity(
                            family = RESPONSE_REASONING_SUMMARY_FAMILY,
                            itemId = itemId,
                            outputIndex = outputIndex,
                            partIndex = summaryIndex,
                        ),
                        rawContent = partText,
                        content = partText,
                    )
                }
                val content = item.optJSONArray("content") ?: JSONArray()
                val reasoningParts = (0 until content.length()).mapNotNull { contentIndex ->
                    val part = content.optJSONObject(contentIndex) ?: return@mapNotNull null
                    if (part.optString("type") != "reasoning_text") return@mapNotNull null
                    contentIndex to part.optString("text")
                }.ifEmpty {
                    // 兼容旧接口的单字段形式；已有标准 content 时不再重复追加别名。
                    item.optString("reasoning_text").takeIf { it.isNotEmpty() }
                        ?.let { listOf(0 to it) }.orEmpty()
                }
                reasoningParts.forEach { (contentIndex, reasoningText) ->
                    appendSeparated(reasoning, reasoningText)
                    contentParts += FinalContentPart(
                        kind = AssistantBlockKind.THINKING,
                        identity = ResponsesContentIdentity(
                            family = RESPONSE_REASONING_FAMILY,
                            itemId = itemId,
                            outputIndex = outputIndex,
                            partIndex = contentIndex,
                        ),
                        rawContent = reasoningText,
                        content = reasoningText,
                    )
                }
            }
            "function_call" -> {
                val fallbackIndex = outputIndex.coerceAtLeast(0)
                toolCall = FinalFunctionCall(
                    itemId = item.optString("id").ifBlank { "item_$fallbackIndex" },
                    callId = item.optString("call_id").ifBlank { "tool_call_$fallbackIndex" },
                    name = item.optString("name").ifBlank { "unknown_tool" },
                    arguments = item.optString("arguments").ifBlank { "{}" },
                )
            }
        }
        return ExtractedOutputItem(
            text = text.toString(),
            reasoning = reasoning.toString(),
            toolCall = toolCall,
            contentParts = contentParts,
        )
    }

    private fun finishReason(terminalType: String?, response: JSONObject, hasCalls: Boolean): String {
        if (hasCalls && terminalType == "response.completed") return "tool_calls"
        if (terminalType == "response.completed") return "stop"
        val reason = response.optJSONObject("incomplete_details")?.optString("reason")
            .orEmpty()
            .lowercase()
        return when {
            "max" in reason || "length" in reason -> "length"
            "filter" in reason || "content" in reason -> "content_filter"
            else -> "incomplete"
        }
    }

    private fun parseUsage(usage: JSONObject?): AgentTokenUsage? {
        usage ?: return null
        val inputDetails = usage.optJSONObject("input_tokens_details") ?: usage.optJSONObject("prompt_tokens_details")
        return AgentTokenUsage(
            contextTokens = usage.intValue("total_tokens"),
            inputTokens = usage.intValue("input_tokens", "prompt_tokens"),
            outputTokens = usage.intValue("output_tokens", "completion_tokens"),
            cachedTokens = inputDetails?.intValue("cached_tokens"),
            cacheWriteTokens = inputDetails?.intValue("cache_write_tokens"),
            reasoningTokens = usage.optJSONObject("output_tokens_details")?.intValue("reasoning_tokens")
                ?: usage.optJSONObject("completion_tokens_details")?.intValue("reasoning_tokens"),
        ).takeUnless { it.isEmpty }
    }

    private fun throwEventError(event: JSONObject) {
        val error = event.optJSONObject("error") ?: return
        val message = error.optString("message")
            .ifBlank { AppStrings.get(R.string.provider_err_no_error_message, "未提供错误信息") }
            .compactError()
        val type = error.optString("type").takeIf { it.isNotBlank() }
        val detailContext = type?.let { " (type=$it)" }.orEmpty()
        throw AgentModelFailure.stream(
            error,
            AppStrings.get(R.string.provider_err_sse_error_detail, "模型接口 SSE 返回错误%1\$s：%2\$s", detailContext, message),
        )
    }

    private fun throwTopLevelEventError(event: JSONObject): Nothing {
        val message = event.optString("message")
            .ifBlank { AppStrings.get(R.string.provider_err_no_error_message, "未提供错误信息") }
            .compactError()
        val code = event.optString("code").takeIf { it.isNotBlank() }
        val detailContext = code?.let { " (code=$it)" }.orEmpty()
        throw AgentModelFailure.stream(
            event,
            AppStrings.get(R.string.provider_err_sse_error_detail, "模型接口 SSE 返回错误%1\$s：%2\$s", detailContext, message),
        )
    }

    private fun throwResponseFailure(response: JSONObject): Nothing {
        val error = response.optJSONObject("error")
        val message = error?.optString("message").orEmpty()
            .ifBlank { AppStrings.get(R.string.provider_err_no_error_message, "未提供错误信息") }
        throw AgentModelFailure.stream(
            error ?: JSONObject(),
            AppStrings.get(R.string.provider_err_responses_failed, "模型接口 Responses 请求失败：%1\$s", message.compactError()),
        )
    }

    private fun JSONObject.intValue(vararg keys: String): Int? {
        keys.forEach { key ->
            when (val value = opt(key)) {
                is Number -> return value.toInt()
                is String -> value.toIntOrNull()?.let { return it }
            }
        }
        return null
    }

    private fun JSONObject.hostedToolId(fallbackPrefix: String): String =
        optString("item_id")
            .ifBlank { optString("id") }
            .ifBlank { optJSONObject("item")?.optString("id").orEmpty() }
            .ifBlank { "${fallbackPrefix}_${optInt("output_index", 0)}" }

    private fun String.hostedToolDisplayName(): String? = when (this) {
        "web_search_call" -> AppStrings.get(R.string.provider_hosted_tool_web_search, "网页搜索")
        "file_search_call" -> AppStrings.get(R.string.provider_hosted_tool_file_search, "文件搜索")
        "code_interpreter_call" -> AppStrings.get(R.string.provider_hosted_tool_code_interpreter, "代码执行")
        "computer_call" -> AppStrings.get(R.string.provider_hosted_tool_computer, "计算机操作")
        "image_generation_call" -> AppStrings.get(R.string.provider_hosted_tool_image_generation, "图像生成")
        "mcp_call" -> AppStrings.get(R.string.provider_hosted_tool_mcp, "MCP 工具")
        else -> null
    }

    private fun appendSeparated(target: StringBuilder, value: String) {
        if (value.isBlank()) return
        if (target.isNotEmpty() && !target.endsWith("\n")) target.append('\n')
        target.append(value)
    }

    private fun String.compactError(): String =
        replace('\n', ' ').replace('\r', ' ')
            .let { if (it.length > MAX_ERROR_CHARS) it.take(MAX_ERROR_CHARS) + "..." else it }

    private data class StreamingFunctionCall(
        val itemId: String,
        val contentIndex: Int,
        var callId: String,
        var name: String,
        val arguments: StringBuilder,
        var ended: Boolean = false,
    ) {
        fun endEvent() = ProviderEvent.BlockEnd(
            kind = AssistantBlockKind.TOOL_CALL,
            index = contentIndex,
            blockId = callId.ifBlank { null },
            name = name.ifBlank { null },
            content = arguments.toString(),
        )
    }

    private data class StreamingContentBlock(
        val kind: AssistantBlockKind,
        val contentIndex: Int,
        var identity: ResponsesContentIdentity,
        val content: StringBuilder = StringBuilder(),
        var sources: List<CitationSource> = emptyList(),
        var ended: Boolean = false,
    )

    private data class ResponsesContentIdentity(
        val family: String,
        val itemId: String,
        val outputIndex: Int,
        val partIndex: Int,
    ) {
        fun matches(other: ResponsesContentIdentity): Boolean {
            if (family != other.family || partIndex != other.partIndex) return false
            if (itemId.isNotBlank() && other.itemId.isNotBlank()) return itemId == other.itemId
            if (outputIndex >= 0 && other.outputIndex >= 0) return outputIndex == other.outputIndex
            return true
        }

        fun matchesSlot(other: ResponsesContentIdentity): Boolean =
            family == other.family &&
                partIndex == other.partIndex &&
                outputIndex >= 0 &&
                other.outputIndex >= 0 &&
                outputIndex == other.outputIndex

        fun matchesItem(otherItemId: String, otherOutputIndex: Int): Boolean =
            when {
                itemId.isNotBlank() && otherItemId.isNotBlank() -> itemId == otherItemId
                outputIndex >= 0 && otherOutputIndex >= 0 -> outputIndex == otherOutputIndex
                else -> true
            }
    }

    private data class FinalContentPart(
        val kind: AssistantBlockKind,
        val identity: ResponsesContentIdentity,
        val rawContent: String,
        val content: String,
        val sources: List<CitationSource> = emptyList(),
    )

    private data class FinalFunctionCall(
        val itemId: String,
        val callId: String,
        val name: String,
        val arguments: String,
    ) {
        fun toBlock(): AgentAssistantBlock.ToolCall = AgentAssistantBlock.ToolCall(
            id = callId,
            name = name,
            argumentsJson = arguments.ifBlank { "{}" },
        )
    }

    private data class ExtractedOutputItem(
        val text: String,
        val reasoning: String,
        val toolCall: FinalFunctionCall?,
        val contentParts: List<FinalContentPart>,
    )

    private data class FinalOutput(
        val text: String,
        val rawText: String,
        val reasoning: String,
        val toolCalls: List<FinalFunctionCall>,
        val contentParts: List<FinalContentPart>,
    )
}
