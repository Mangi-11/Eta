package io.github.mangi.eta.agent.model.provider.openai

import io.github.mangi.eta.R
import io.github.mangi.eta.agent.model.AgentAssistantBlock
import io.github.mangi.eta.agent.model.AgentMessage
import io.github.mangi.eta.agent.model.ProviderReplayOrigin
import io.github.mangi.eta.agent.model.ProviderReplayState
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
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal object OpenAiChatCompletionsStream {
    private const val MAX_ERROR_CHARS = 600
    private val PLAIN_REASONING_FIELDS = listOf("reasoning_content", "reasoning", "reasoning_text")

    fun read(
        stream: InputStream?,
        runController: AgentRunController,
        existingToolCallIds: Set<String>,
        origin: ProviderReplayOrigin = ProviderReplayOrigin.of(EndpointKind.CHAT_COMPLETIONS),
        onEvent: (ProviderEvent) -> Unit,
    ): AgentMessage.Assistant {
        if (stream == null) error(AppStrings.get(R.string.provider_err_no_response_stream, "模型接口未返回响应流"))
        val content = StringBuilder()
        val reasoningContent = StringBuilder()
        var streamedReasoningField: String? = null
        var sawContentThinkingChunks = false
        val streamedReasoningDetails = mutableListOf<StreamingReasoningDetail>()
        val toolCalls = linkedMapOf<Int, StreamingToolCall>()
        var sawStreamData = false
        var sawDone = false
        var finishReason: String? = null
        var nextContentIndex = 0
        var activeVisibleBlock: StreamingVisibleBlock? = null

        fun finishActiveVisibleBlock() {
            val block = activeVisibleBlock ?: return
            onEvent(
                ProviderEvent.BlockEnd(
                    kind = block.kind,
                    index = block.contentIndex,
                    content = block.content.toString(),
                ),
            )
            activeVisibleBlock = null
        }

        fun appendVisibleDelta(kind: AssistantBlockKind, delta: String) {
            if (delta.isEmpty()) return
            var block = activeVisibleBlock
            if (block?.kind != kind) {
                // 尚未建立思考块前忽略前导纯空白增量，避免空壳思考块；建块后保留内部空格与换行。
                if (kind == AssistantBlockKind.THINKING && delta.isBlank()) return
                finishActiveVisibleBlock()
                block = StreamingVisibleBlock(
                    kind = kind,
                    contentIndex = nextContentIndex++,
                ).also { created ->
                    activeVisibleBlock = created
                    onEvent(ProviderEvent.BlockStart(kind, created.contentIndex))
                }
            }
            block.content.append(delta)
            onEvent(ProviderEvent.BlockDelta(kind, block.contentIndex, delta))
        }

        readProviderSse(stream, runController) { _, data ->
            sawStreamData = true
            val payload = data.trim()
            if (payload == "[DONE]") {
                sawDone = true
                return@readProviderSse false
            }
            val chunk = JSONObject(payload)
            throwStreamingErrorIfPresent(chunk)
            parseUsage(chunk)?.let { parsedUsage ->
                onEvent(ProviderEvent.Usage(parsedUsage))
            }
            val choices = chunk.optJSONArray("choices")
            if (choices == null || choices.length() == 0) return@readProviderSse true
            val choice = choices.optJSONObject(0) ?: return@readProviderSse true
            val reason = choice.optString("finish_reason")
            if (reason.isNotBlank() && reason != "null") {
                finishReason = reason
            }
            if (reason == "error") {
                error(AppStrings.get(R.string.provider_err_sse_ended_error, "模型接口 SSE 以 error 结束"))
            }
            val delta = choice.optJSONObject("delta") ?: JSONObject()
            val plainReasoning = extractPlainReasoningDelta(delta)
            if (plainReasoning != null && streamedReasoningField == null) {
                streamedReasoningField = plainReasoning.first
            }
            val detailsDeltaText = collectReasoningDetails(delta.optJSONArray("reasoning_details"), streamedReasoningDetails)
            val reasoningDelta = plainReasoning?.second ?: detailsDeltaText
            if (reasoningDelta.isNotEmpty()) {
                reasoningContent.append(reasoningDelta)
                appendVisibleDelta(AssistantBlockKind.THINKING, reasoningDelta)
            }
            if (delta.has("content") && !delta.isNull("content")) {
                when (val rawContent = delta.opt("content")) {
                    is String -> if (rawContent.isNotEmpty()) {
                        content.append(rawContent)
                        appendVisibleDelta(AssistantBlockKind.TEXT, rawContent)
                    }
                    is JSONArray -> consumeStructuredContentDelta(
                        chunks = rawContent,
                        onThinking = { thinkingDelta ->
                            sawContentThinkingChunks = true
                            reasoningContent.append(thinkingDelta)
                            appendVisibleDelta(AssistantBlockKind.THINKING, thinkingDelta)
                        },
                        onText = { textDelta ->
                            content.append(textDelta)
                            appendVisibleDelta(AssistantBlockKind.TEXT, textDelta)
                        },
                    )
                }
            }
            val deltaToolCalls = delta.optJSONArray("tool_calls") ?: JSONArray()
            if (deltaToolCalls.length() > 0) finishActiveVisibleBlock()
            for (i in 0 until deltaToolCalls.length()) {
                val item = deltaToolCalls.optJSONObject(i) ?: continue
                val index = item.optInt("index", i)
                val call = toolCalls.getOrPut(index) {
                    StreamingToolCall(
                        index = index,
                        contentIndex = nextContentIndex++,
                    ).also { created ->
                        onEvent(
                            ProviderEvent.BlockStart(
                                kind = AssistantBlockKind.TOOL_CALL,
                                index = created.contentIndex,
                            ),
                        )
                    }
                }
                if (item.has("id") && !item.isNull("id")) {
                    item.optString("id").takeIf(String::isNotBlank)?.let { call.id = it }
                }
                if (item.has("type") && !item.isNull("type")) call.type = item.optString("type").ifBlank { "function" }
                val function = item.optJSONObject("function")
                val nameDelta = function?.takeIf { it.has("name") && !it.isNull("name") }?.optString("name").orEmpty()
                val argsDelta = function?.takeIf { it.has("arguments") && !it.isNull("arguments") }?.optString("arguments").orEmpty()
                if (nameDelta.isNotEmpty()) call.name.append(nameDelta)
                if (argsDelta.isNotEmpty()) call.arguments.append(argsDelta)
                if (argsDelta.isNotEmpty()) {
                    onEvent(
                        ProviderEvent.BlockDelta(
                            kind = AssistantBlockKind.TOOL_CALL,
                            index = call.contentIndex,
                            delta = argsDelta,
                        ),
                    )
                }
            }
            if (finishReason != null) finishActiveVisibleBlock()
            true
        }

        if (!sawStreamData) throw AgentModelFailure.incompleteStream(
            AppStrings.get(R.string.provider_err_no_sse_chunk, "模型接口未返回 SSE data chunk"),
        )
        if (!sawDone && finishReason == null) throw AgentModelFailure.incompleteStream(
            AppStrings.get(R.string.provider_err_sse_not_ended, "模型接口 SSE 流未正常结束"),
        )

        finishActiveVisibleBlock()
        resolveToolCallIds(toolCalls.values, existingToolCallIds)
        toolCalls.values.sortedBy { it.contentIndex }.forEach { call ->
            onEvent(
                ProviderEvent.BlockEnd(
                    kind = AssistantBlockKind.TOOL_CALL,
                    index = call.contentIndex,
                    blockId = call.id,
                    name = call.name.toString().ifBlank { null },
                    content = call.arguments.toString(),
                ),
            )
        }

        val rawReason = finishReason.orEmpty()
        val orderedCalls = toolCalls.values.sortedBy { it.index }
        val blocks = buildList {
            if (reasoningContent.isNotBlank()) {
                add(AgentAssistantBlock.Thinking(thinking = reasoningContent.toString()))
            }
            if (content.isNotEmpty()) {
                add(AgentAssistantBlock.Text(text = content.toString()))
            }
            orderedCalls.forEach { call ->
                add(call.toBlock())
            }
        }
        val replayState = if (
            streamedReasoningDetails.isNotEmpty() ||
            streamedReasoningField != null ||
            sawContentThinkingChunks
        ) {
            ProviderReplayState.OpenAiChatReasoning(
                field = streamedReasoningField,
                detailsJson = streamedReasoningDetails.takeIf { it.isNotEmpty() }?.let(::encodeReasoningDetails),
                contentThinkingChunks = sawContentThinkingChunks &&
                    streamedReasoningDetails.isEmpty() &&
                    streamedReasoningField == null,
                origin = origin,
            )
        } else {
            null
        }
        return AgentMessage.Assistant(
            blocks = blocks,
            stopReason = AssistantStopReason.fromWireValue(
                rawReason.ifBlank { if (orderedCalls.isNotEmpty()) "tool_calls" else "stop" },
            ),
            rawStopReason = rawReason,
            replayState = replayState,
        )
    }

    private fun resolveToolCallIds(calls: Collection<StreamingToolCall>, existingIds: Set<String>) {
        if (calls.isEmpty()) return
        val reservedIds = existingIds.toMutableSet().apply {
            calls.mapNotNullTo(this) { it.id }
        }
        val assignedIds = existingIds.toMutableSet()
        val prefix = "call_eta_${UUID.randomUUID().toString().replace("-", "")}_"
        var nextId = 0
        // 先保留所有服务端 ID，再统一补齐；结束事件和历史必须使用同一个已定稿 ID。
        calls.sortedBy { it.index }.forEach { call ->
            if (call.id?.let(assignedIds::add) != true) {
                var generated: String
                do {
                    generated = "$prefix${nextId++}"
                } while (!reservedIds.add(generated))
                call.id = generated
                assignedIds += generated
            }
        }
    }

    private data class StreamingToolCall(
        val index: Int,
        val contentIndex: Int,
        var id: String? = null,
        var type: String = "function",
        val name: StringBuilder = StringBuilder(),
        val arguments: StringBuilder = StringBuilder(),
    ) {
        fun toBlock(): AgentAssistantBlock.ToolCall = AgentAssistantBlock.ToolCall(
            id = requireNotNull(id),
            name = name.toString().trim(),
            argumentsJson = arguments.toString().ifBlank { "{}" },
        )
    }

    private data class StreamingVisibleBlock(
        val kind: AssistantBlockKind,
        val contentIndex: Int,
        val content: StringBuilder = StringBuilder(),
    )

    private data class StreamingReasoningDetail(
        val type: String,
        var id: String? = null,
        var format: String? = null,
        var index: Int? = null,
        val text: StringBuilder = StringBuilder(),
        var signature: String? = null,
        val data: String? = null,
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("type", type)
            id?.let { put("id", it) }
            format?.let { put("format", it) }
            index?.let { put("index", it) }
            when (type) {
                "reasoning.text" -> {
                    put("text", text.toString())
                    signature?.let { put("signature", it) }
                }
                "reasoning.summary" -> put("summary", text.toString())
                "reasoning.encrypted" -> put("data", data.orEmpty())
            }
        }
    }

    private fun consumeStructuredContentDelta(
        chunks: JSONArray,
        onThinking: (String) -> Unit,
        onText: (String) -> Unit,
    ) {
        for (index in 0 until chunks.length()) {
            when (val item = chunks.opt(index)) {
                is String -> if (item.isNotEmpty()) onText(item)
                is JSONObject -> when (item.optString("type")) {
                    "thinking" -> {
                        val nested = item.optJSONArray("thinking")
                        val thinkingDelta = if (nested != null) {
                            buildString {
                                for (partIndex in 0 until nested.length()) {
                                    val part = nested.optJSONObject(partIndex) ?: continue
                                    val text = part.opt("text") as? String ?: continue
                                    append(text)
                                }
                            }
                        } else {
                            (item.opt("text") as? String).orEmpty()
                        }
                        if (thinkingDelta.isNotEmpty()) onThinking(thinkingDelta)
                    }
                    "text" -> {
                        val textDelta = (item.opt("text") as? String).orEmpty()
                        if (textDelta.isNotEmpty()) onText(textDelta)
                    }
                }
            }
        }
    }

    private fun extractPlainReasoningDelta(delta: JSONObject): Pair<String, String>? {
        // 同一分片的纯文本与结构化字段可重复携带相同思考，只消费一种表示，并记录原始字段名用于同轮回放。
        for (key in PLAIN_REASONING_FIELDS) {
            val text = (delta.opt(key) as? String)?.takeIf { it.isNotEmpty() } ?: continue
            return key to text
        }
        return null
    }

    private fun collectReasoningDetails(
        details: JSONArray?,
        target: MutableList<StreamingReasoningDetail>,
    ): String {
        details ?: return ""
        return buildString {
            for (i in 0 until details.length()) {
                val raw = details.optJSONObject(i) ?: continue
                val type = raw.optString("type")
                val id = (raw.opt("id") as? String)?.takeIf(String::isNotEmpty)
                val format = (raw.opt("format") as? String)?.takeIf(String::isNotEmpty)
                val itemIndex = (raw.opt("index") as? Number)?.toInt()
                when (type) {
                    "reasoning.text" -> {
                        val text = raw.opt("text") as? String
                        val sig = (raw.opt("signature") as? String)?.takeIf(String::isNotEmpty)
                        if (text == null && sig == null) continue
                        val chunk = text.orEmpty()
                        if (chunk.isNotEmpty()) append(chunk)
                        val last = target.lastOrNull()
                        val sameEntry = last != null &&
                            last.type == "reasoning.text" &&
                            (last.index == null || itemIndex == null || last.index == itemIndex)
                        if (sameEntry) {
                            last.text.append(chunk)
                            if (last.signature == null && sig != null) last.signature = sig
                            if (last.id == null) last.id = id
                            if (last.format == null) last.format = format
                            if (last.index == null) last.index = itemIndex
                        } else {
                            target += StreamingReasoningDetail(
                                type = type,
                                id = id,
                                format = format,
                                index = itemIndex,
                                text = StringBuilder(chunk),
                                signature = sig,
                            )
                        }
                    }

                    "reasoning.summary" -> {
                        val summary = raw.opt("summary") as? String ?: continue
                        if (summary.isNotEmpty()) append(summary)
                        val last = target.lastOrNull()
                        val sameEntry = last != null &&
                            last.type == "reasoning.summary" &&
                            (last.index == null || itemIndex == null || last.index == itemIndex)
                        if (sameEntry) {
                            last.text.append(summary)
                            if (last.id == null) last.id = id
                            if (last.format == null) last.format = format
                            if (last.index == null) last.index = itemIndex
                        } else {
                            target += StreamingReasoningDetail(
                                type = type,
                                id = id,
                                format = format,
                                index = itemIndex,
                                text = StringBuilder(summary),
                            )
                        }
                    }

                    "reasoning.encrypted" -> {
                        val encrypted = (raw.opt("data") as? String)?.takeIf(String::isNotEmpty) ?: continue
                        target += StreamingReasoningDetail(
                            type = type,
                            id = id,
                            format = format,
                            index = itemIndex,
                            data = encrypted,
                        )
                    }
                }
            }
        }
    }

    private fun encodeReasoningDetails(details: List<StreamingReasoningDetail>): String =
        JSONArray().also { arr ->
            details.forEach { arr.put(it.toJson()) }
        }.toString()

    private fun throwStreamingErrorIfPresent(chunk: JSONObject) {
        val streamError = chunk.optJSONObject("error") ?: return
        val code = streamError.opt("code")
            ?.toString()
            ?.takeIf { it.isNotBlank() && it != "null" }
        val errorType = streamError.optJSONObject("metadata")
            ?.optString("error_type")
            ?.takeIf { it.isNotBlank() && it != "null" }
        val context = listOfNotNull(
            code?.let { "code=$it" },
            errorType?.let { "type=$it" },
        ).joinToString(", ")
        val message = streamError.optString("message")
            .ifBlank { AppStrings.get(R.string.provider_err_no_error_message, "未提供错误信息") }
            .compactError()
        val detailContext = context.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
        throw AgentModelFailure.stream(
            streamError,
            AppStrings.get(R.string.provider_err_sse_error_detail, "模型接口 SSE 返回错误%1\$s：%2\$s", detailContext, message),
        )
    }

    private fun parseUsage(chunk: JSONObject): AgentTokenUsage? {
        val usage = chunk.optJSONObject("usage") ?: return null
        val cacheMiss = usage.firstInt("prompt_cache_miss_tokens")
        val explicitCached = usage.firstNestedInt(
            "prompt_tokens_details",
            childKey = "cached_tokens",
        ) ?: usage.firstInt("cache_read_input_tokens", "prompt_cache_hit_tokens", "cached_tokens")
        val rawInput = usage.firstInt("prompt_tokens", "input_tokens")
            ?: if (explicitCached != null && cacheMiss != null) explicitCached + cacheMiss else null
        val resolvedCached = explicitCached
            ?: if (rawInput != null && cacheMiss != null) (rawInput - cacheMiss).coerceAtLeast(0) else null
        val cacheWrite = usage.firstNestedInt(
            "prompt_tokens_details",
            childKey = "cache_write_tokens",
        ) ?: usage.firstInt("cache_creation_input_tokens", "cache_write_tokens")
        return AgentTokenUsage(
            contextTokens = usage.firstInt("total_tokens"),
            inputTokens = rawInput,
            outputTokens = usage.firstInt("completion_tokens", "output_tokens"),
            reasoningTokens = usage.firstNestedInt(
                "completion_tokens_details",
                "output_tokens_details",
                childKey = "reasoning_tokens",
            ),
            // 兼容端点各用各的字段：OpenAI 嵌套在 prompt_tokens_details，DeepSeek 为 prompt_cache_hit_tokens / prompt_cache_miss_tokens，
            // 部分端点直接放在顶层 cached_tokens。
            cachedTokens = resolvedCached,
            cacheWriteTokens = cacheWrite,
        ).takeUnless { it.isEmpty }
    }

    private fun JSONObject.firstInt(vararg keys: String): Int? {
        for (key in keys) {
            if (!has(key) || isNull(key)) continue
            val raw = opt(key)
            when (raw) {
                is Number -> return raw.toInt()
                is String -> raw.toIntOrNull()?.let { return it }
            }
        }
        return null
    }

    private fun JSONObject.firstNestedInt(
        vararg parentKeys: String,
        childKey: String,
    ): Int? {
        for (parentKey in parentKeys) {
            val parent = optJSONObject(parentKey) ?: continue
            parent.firstInt(childKey)?.let { return it }
        }
        return null
    }

    private fun String.compactError(): String =
        replace('\n', ' ')
            .replace('\r', ' ')
            .let { if (it.length > MAX_ERROR_CHARS) it.take(MAX_ERROR_CHARS) + "..." else it }
}
