package io.github.mangi.eta.agent.model.provider.anthropic

import io.github.mangi.eta.agent.model.AgentAssistantBlock
import io.github.mangi.eta.agent.model.AgentMessage
import io.github.mangi.eta.agent.model.AgentMessageTransforms
import io.github.mangi.eta.agent.model.AgentToolDefinition
import io.github.mangi.eta.agent.model.AgentUserContentPart
import io.github.mangi.eta.agent.model.AgentUserTurnOrigin
import io.github.mangi.eta.agent.model.ProviderReplayState
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.CustomBodyFilter
import io.github.mangi.eta.agent.model.provider.DataUrlImage
import io.github.mangi.eta.agent.model.provider.EndpointKind
import io.github.mangi.eta.agent.model.provider.ProtocolCompat
import io.github.mangi.eta.agent.model.provider.ProviderReasoning
import io.github.mangi.eta.agent.model.provider.ProviderRequestPurpose
import io.github.mangi.eta.agent.model.provider.RequestBodyMerge
import org.json.JSONArray
import org.json.JSONObject

internal object AnthropicMessagesRequest {
    private val TOP_LEVEL_COMBINATORS = listOf("oneOf", "anyOf", "allOf")

    fun build(
        config: AgentModelClient.ModelConfig,
        messages: List<AgentMessage>,
        tools: List<AgentToolDefinition> = emptyList(),
        purpose: ProviderRequestPurpose = ProviderRequestPurpose.CHAT,
        toolResultImages: Map<String, List<AgentModelClient.ModelImage>> = emptyMap(),
    ): JSONObject {
        val compat = ProtocolCompat.anthropic(config)
        val targetOrigin = ProtocolCompat.replayOrigin(EndpointKind.ANTHROPIC_MESSAGES, config)
        val normalized = AgentMessageTransforms.prepareForProvider(
            messages = messages,
            targetOrigin = targetOrigin,
            supportsImages = config.supportsImageInput,
            toolResultImages = toolResultImages,
        )
        val useCacheBreakpoints = compat.supportsCacheControl

        val systemParts = mutableListOf<String>()
        val turns = mutableListOf<PendingTurn>()
        // 当前轮（最后一条真实用户消息之后）的助手消息都原样带回签名块：工具循环中逐轮保持
        // 同一前缀，缓存才能在每一轮续用；压缩指令与运行内 steering 补充不推进当前轮起点，
        // 以免剥离此前已缓存轮次的思考签名导致前缀缓存失效。
        val currentTurnStart = normalized.indexOfLast { message ->
            message is AgentMessage.User && message.isRealUserPrompt
        }

        var index = 0
        while (index < normalized.size) {
            when (val message = normalized[index]) {
                is AgentMessage.System -> {
                    message.content.trim().takeIf { it.isNotEmpty() }?.let(systemParts::add)
                    index++
                }
                is AgentMessage.User -> {
                    appendTurn(
                        turns = turns,
                        role = "user",
                        blocks = convertUserParts(
                            message.parts,
                            isTransient = message.isTransientObservation ||
                                message.origin == AgentUserTurnOrigin.COMPACTION_PROMPT,
                        ),
                    )
                    index++
                }
                is AgentMessage.Assistant -> {
                    val preserveSignedThinking = index > currentTurnStart &&
                        message.replayState is ProviderReplayState.AnthropicSignedTurn
                    appendTurn(
                        turns = turns,
                        role = "assistant",
                        blocks = convertAssistantBlocks(message, preserveSignedThinking),
                    )
                    index++
                }
                is AgentMessage.ToolResult -> {
                    // 同一批连续工具结果统一合并到同一条 user 消息前端；若报错结果附带图片，
                    // 按 Anthropic 约束将图片拆到全部 tool_result 块之后。
                    val resultBlocks = mutableListOf<PendingBlock>()
                    val trailingErrorImageBlocks = mutableListOf<PendingBlock>()
                    while (index < normalized.size && normalized[index] is AgentMessage.ToolResult) {
                        val toolMsg = normalized[index] as AgentMessage.ToolResult
                        val split = AgentMessageTransforms.splitErrorToolResultImages(toolMsg)
                        if (split != null) {
                            resultBlocks += PendingBlock(
                                json = JSONObject()
                                    .put("type", "tool_result")
                                    .put("tool_use_id", toolMsg.toolCallId)
                                    .put("content", split.textContent)
                                    .put("is_error", true),
                                isTransient = false,
                                isToolResult = true,
                            )
                            trailingErrorImageBlocks += PendingBlock(
                                json = JSONObject().put("type", "text").put("text", split.caption),
                                isTransient = true,
                            )
                            split.images.mapNotNull { convertImageReference(it.reference) }.forEach { img ->
                                trailingErrorImageBlocks += PendingBlock(json = img, isTransient = true)
                            }
                        } else {
                            val hasImages = toolMsg.images.isNotEmpty()
                            resultBlocks += PendingBlock(
                                json = buildToolResultBlock(toolMsg),
                                // 携带瞬态观察截图的 tool_result 下一轮会恢复为纯文本，不能把缓存断点打在它上面。
                                isTransient = hasImages,
                                isToolResult = true,
                            )
                        }
                        index++
                    }
                    appendTurn(
                        turns = turns,
                        role = "user",
                        blocks = resultBlocks + trailingErrorImageBlocks,
                    )
                }
            }
        }

        val anthropicMessages = serializeTurns(turns, markCacheBreakpoint = useCacheBreakpoints)

        // Anthropic 修改 tool_choice 会使整个 messages 缓存失效；压缩主路径保持与对话一致的 tool_choice，
        // 靠指令禁止调用工具并在流中拦截，从而兼顾 tools/system/messages 全链路缓存命中。
        val customBody = CustomBodyFilter.sanitize(config.customBody)
        return JSONObject()
            .put("model", config.model)
            .put("max_tokens", compat.defaultMaxTokens)
            .put("stream", true)
            .put("messages", anthropicMessages)
            .also { request ->
                val system = systemParts.joinToString("\n\n").trim()
                if (system.isNotBlank()) {
                    val systemBlock = JSONObject().put("type", "text").put("text", system)
                    if (useCacheBreakpoints) cacheBreakpoint(systemBlock)
                    request.put("system", JSONArray().put(systemBlock))
                }
                val convertedTools = convertTools(tools)
                if (convertedTools != null) {
                    if (compat.supportsCacheControlOnTools) {
                        convertedTools.optJSONObject(convertedTools.length() - 1)?.let(::cacheBreakpoint)
                    }
                    request.put("tools", convertedTools)
                }
                RequestBodyMerge.mergeCustomBody(request, customBody)
                val explicitMaxTokens = request.opt("max_tokens")
                    .takeIf { customBody.any { body -> body.key == "max_tokens" } }
                ProviderReasoning.applyAnthropicRequest(request, config)
                if (!compat.supportsTemperature) {
                    request.remove("temperature")
                }
                if (explicitMaxTokens != null) {
                    request.put("max_tokens", explicitMaxTokens)
                } else {
                    val estimatedInput = estimateAnthropicInputTokens(system, anthropicMessages, convertedTools)
                    request.put(
                        "max_tokens",
                        ProtocolCompat.clampMaxTokensToContext(
                            requestedMaxTokens = request.optInt("max_tokens", compat.defaultMaxTokens),
                            contextWindow = config.knownContextWindow,
                            estimatedInputTokens = estimatedInput,
                        ),
                    )
                }
            }
    }

    private fun buildToolResultBlock(toolMsg: AgentMessage.ToolResult): JSONObject {
        val imageBlocks = toolMsg.images.mapNotNull { convertImageReference(it.reference) }
        val block = JSONObject()
            .put("type", "tool_result")
            .put("tool_use_id", toolMsg.toolCallId)
        if (imageBlocks.isEmpty()) {
            block.put("content", toolMsg.content)
        } else {
            val content = JSONArray()
            val text = toolMsg.content.ifBlank { "(see attached image)" }
            content.put(JSONObject().put("type", "text").put("text", text))
            imageBlocks.forEach(content::put)
            block.put("content", content)
        }
        if (toolMsg.isError) {
            block.put("is_error", true)
        }
        return block
    }

    /**
     * Anthropic 只缓存显式标记的前缀。工具目录与系统提示各设一个断点，跨会话复用；
     * 最后一条消息再设一个随轮前移的断点，下一轮按最长匹配前缀读取，覆盖整个工具循环。
     */
    private fun cacheBreakpoint(block: JSONObject): JSONObject =
        block.put("cache_control", JSONObject().put("type", "ephemeral"))

    private fun estimateAnthropicInputTokens(
        system: String,
        messages: JSONArray,
        tools: JSONArray?,
    ): Int {
        var chars = system.length + (tools?.toString()?.length ?: 0)
        var imageCount = 0
        for (turnIndex in 0 until messages.length()) {
            val content = messages.optJSONObject(turnIndex)?.optJSONArray("content") ?: continue
            for (blockIndex in 0 until content.length()) {
                val block = content.optJSONObject(blockIndex) ?: continue
                when (block.optString("type")) {
                    "image" -> imageCount++
                    "tool_result" -> {
                        val inner = block.opt("content")
                        if (inner is JSONArray) {
                            for (i in 0 until inner.length()) {
                                val item = inner.optJSONObject(i) ?: continue
                                if (item.optString("type") == "image") {
                                    imageCount++
                                } else {
                                    chars += item.toString().length
                                }
                            }
                        } else if (inner != null) {
                            chars += inner.toString().length
                        }
                    }
                    else -> chars += block.toString().length
                }
            }
        }
        return (chars + 2) / 3 + imageCount * 1_600
    }

    private data class PendingBlock(
        val json: JSONObject,
        val isTransient: Boolean = false,
        val isToolResult: Boolean = false,
    )

    private class PendingTurn(
        val role: String,
        val blocks: MutableList<PendingBlock>,
    )

    /**
     * 同一批工具结果、随后的观察图片与用户补充必须落在同一条 user 消息里，且 tool_result 在前。
     * 官方接口会合并连续同角色消息，但兼容端点不一定这样做，会把第二条 tool_result 判为孤立块。
     */
    private fun appendTurn(
        turns: MutableList<PendingTurn>,
        role: String,
        blocks: List<PendingBlock>,
    ) {
        if (blocks.isEmpty()) return
        val previous = turns.lastOrNull()
        if (previous?.role != role) {
            turns += PendingTurn(role, blocks.toMutableList())
            return
        }
        previous.blocks += blocks
        if (role == "user" && previous.blocks.any { it.isToolResult }) {
            val toolResults = previous.blocks.filter { it.isToolResult }
            val others = previous.blocks.filterNot { it.isToolResult }
            previous.blocks.clear()
            previous.blocks += toolResults
            previous.blocks += others
        }
    }

    private fun serializeTurns(
        turns: List<PendingTurn>,
        markCacheBreakpoint: Boolean,
    ): JSONArray {
        if (markCacheBreakpoint && turns.isNotEmpty()) {
            // 观察截图与一次性压缩指令只活本轮，断点回落到它们之前的最后一个稳定历史块上，
            // 既命中热缓存又避免为一次性指令支付 cache write 费用；思考块不可标记，空文本标记会被拒绝。
            val target = turns.asReversed().firstNotNullOfOrNull { turn ->
                turn.blocks.lastOrNull { pending ->
                    !pending.isTransient && when (pending.json.optString("type")) {
                        "text" -> pending.json.optString("text").isNotEmpty()
                        "image", "tool_result", "tool_use", "document" -> true
                        else -> false
                    }
                }
            }
            target?.let { cacheBreakpoint(it.json) }
        }
        return JSONArray().also { out ->
            turns.forEach { turn ->
                val content = JSONArray().also { arr ->
                    turn.blocks.forEach { arr.put(it.json) }
                }
                out.put(JSONObject().put("role", turn.role).put("content", content))
            }
        }
    }

    private fun convertUserParts(
        parts: List<AgentUserContentPart>,
        isTransient: Boolean,
    ): List<PendingBlock> {
        if (parts.size == 1 && parts[0] is AgentUserContentPart.Text) {
            val text = (parts[0] as AgentUserContentPart.Text).text
            return listOf(PendingBlock(JSONObject().put("type", "text").put("text", text), isTransient = isTransient))
        }
        val blocks = buildList {
            for (part in parts) {
                when (part) {
                    is AgentUserContentPart.Text ->
                        if (part.text.isNotBlank()) {
                            add(PendingBlock(JSONObject().put("type", "text").put("text", part.text), isTransient = isTransient))
                        }
                    is AgentUserContentPart.Image ->
                        convertImageReference(part.reference)?.let {
                            add(PendingBlock(it, isTransient = isTransient))
                        }
                }
            }
        }
        return blocks.ifEmpty {
            listOf(PendingBlock(JSONObject().put("type", "text").put("text", ""), isTransient = isTransient))
        }
    }

    private fun convertAssistantBlocks(
        message: AgentMessage.Assistant,
        preserveSignedThinking: Boolean,
    ): List<PendingBlock> {
        val converted = buildList {
            for (block in message.blocks) {
                when (block) {
                    is AgentAssistantBlock.Thinking -> {
                        if (!preserveSignedThinking) continue
                        if (block.redacted) {
                            val data = block.signature ?: continue
                            add(
                                PendingBlock(
                                    JSONObject()
                                        .put("type", "redacted_thinking")
                                        .put("data", data),
                                ),
                            )
                        } else if (!block.signature.isNullOrEmpty() || block.thinking.isNotEmpty()) {
                            val json = JSONObject()
                                .put("type", "thinking")
                                .put("thinking", block.thinking)
                            if (!block.signature.isNullOrEmpty()) {
                                json.put("signature", block.signature)
                            }
                            add(PendingBlock(json))
                        }
                    }
                    is AgentAssistantBlock.Text -> {
                        val keepText = if (preserveSignedThinking) {
                            block.text.isNotEmpty()
                        } else {
                            block.text.isNotBlank() && block.text != "null"
                        }
                        if (keepText) {
                            add(PendingBlock(JSONObject().put("type", "text").put("text", block.text)))
                        }
                    }
                    is AgentAssistantBlock.ToolCall -> {
                        add(
                            PendingBlock(
                                JSONObject()
                                    .put("type", "tool_use")
                                    .put("id", block.id.ifBlank { "tool_call_${this.size}" })
                                    .put("name", block.name)
                                    .put("input", parseJsonObject(block.argumentsJson)),
                            ),
                        )
                    }
                }
            }
        }
        return converted.ifEmpty {
            listOf(PendingBlock(JSONObject().put("type", "text").put("text", "")))
        }
    }

    private fun convertTools(tools: List<AgentToolDefinition>): JSONArray? {
        if (tools.isEmpty()) return null
        val converted = JSONArray()
        for (tool in tools) {
            converted.put(
                JSONObject()
                    .put("name", tool.name)
                    .put("description", tool.description)
                    .put("input_schema", sanitizeInputSchema(tool.parametersObject())),
            )
        }
        return converted.takeIf { it.length() > 0 }
    }

    /**
     * input_schema 顶层不接受 oneOf/anyOf/allOf，否则整个请求 400。只在发送副本上移除；
     * 参数交给对应工具执行，执行结果随工具回合返回模型。
     */
    private fun sanitizeInputSchema(parameters: JSONObject): JSONObject {
        TOP_LEVEL_COMBINATORS.forEach(parameters::remove)
        return parameters
    }

    private fun convertImageReference(url: String): JSONObject? {
        val parsed = DataUrlImage.parseBase64(url) ?: return null
        return JSONObject()
            .put("type", "image")
            .put(
                "source",
                JSONObject()
                    .put("type", "base64")
                    .put("media_type", parsed.mimeType)
                    .put("data", parsed.base64Data),
            )
    }

    private fun parseJsonObject(raw: String): JSONObject =
        runCatching { JSONObject(raw.ifBlank { "{}" }) }.getOrDefault(JSONObject())
}
