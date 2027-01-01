package io.github.mangi.eta.agent.model.provider.openai

import io.github.mangi.eta.agent.model.AgentAssistantBlock
import io.github.mangi.eta.agent.model.AgentMessage
import io.github.mangi.eta.agent.model.AgentMessageTransforms
import io.github.mangi.eta.agent.model.AgentToolDefinition
import io.github.mangi.eta.agent.model.AgentUserContentPart
import io.github.mangi.eta.agent.model.ProviderReplayState
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.EndpointKind
import io.github.mangi.eta.agent.model.provider.ProtocolCompat
import io.github.mangi.eta.agent.model.provider.ProviderReasoning
import io.github.mangi.eta.agent.model.provider.ProviderRequestPurpose
import io.github.mangi.eta.agent.model.provider.RequestBodyMerge
import org.json.JSONArray
import org.json.JSONObject

internal object ResponsesRequestBuilder {
    private const val DEFAULT_PROMPT_CACHE_KEY_MAX_LENGTH = 64

    fun build(
        config: AgentModelClient.ModelConfig,
        messages: List<AgentMessage>,
        tools: List<AgentToolDefinition> = emptyList(),
        purpose: ProviderRequestPurpose = ProviderRequestPurpose.CHAT,
        sessionId: String = "",
        toolResultImages: Map<String, List<AgentModelClient.ModelImage>> = emptyMap(),
    ): JSONObject {
        val compat = ProtocolCompat.openAiResponses(config)
        val targetOrigin = ProtocolCompat.replayOrigin(EndpointKind.RESPONSES, config)
        val normalized = AgentMessageTransforms.prepareForProvider(
            messages = messages,
            targetOrigin = targetOrigin,
            supportsImages = config.supportsImageInput,
            toolResultImages = toolResultImages,
        )
        val input = buildInput(normalized)
        val responseTools = buildTools(tools, config.usesHostedWebSearch)
        val instructions = OpenAiRequestMessages.responsesInstructions(normalized)
            .ifBlank { config.systemPrompt }
        val request = JSONObject()
        mergeExtraBody(request, config.extraBodyJson)
        RequestBodyMerge.mergeCustomBody(request, config.customBody)

        // 这些字段决定协议正确性、隐私边界和 Eta 本轮行为，必须由运行时最终写入。
        if (purpose == ProviderRequestPurpose.COMPACTION) {
            listOf("messages", "system", "system_instruction").forEach(request::remove)
        }
        request.put("model", config.model)
        request.put("instructions", instructions)
        request.put("input", input)
        request.put("stream", true)
        request.put("store", false)
        if (responseTools.length() > 0) {
            request.put("tools", responseTools)
            request.put("tool_choice", if (purpose == ProviderRequestPurpose.COMPACTION) "none" else "auto")
        } else {
            request.remove("tools")
            request.remove("tool_choice")
        }
        request.remove("previous_response_id")
        request.remove("reasoning")
        ProviderReasoning.applyResponsesRequest(request, config)
        SubscriptionResponsesRequest.configure(request, config)
        if (compat.supportsMaxOutputTokens && !request.has("max_output_tokens")) {
            val fallbackInstructions = if (normalized.any { it is AgentMessage.System && it.content.isNotBlank() }) {
                ""
            } else {
                instructions
            }
            val estimatedInputTokens = ProtocolCompat.estimateInputTokens(
                messages = normalized,
                tools = tools,
                extraText = fallbackInstructions,
            )
            ProtocolCompat.resolveMaxOutputTokens(
                requestedMaxTokens = config.knownMaxOutputTokens,
                contextWindow = config.knownContextWindow,
                estimatedInputTokens = estimatedInputTokens,
                minFloor = ProtocolCompat.OPENAI_RESPONSES_MIN_OUTPUT_TOKENS,
            )?.let { limit ->
                request.put("max_output_tokens", limit)
            }
        }
        val sentEffort = request.optJSONObject("reasoning")?.optString("effort")?.takeIf(String::isNotBlank)
        if (!ProtocolCompat.allowsTemperature(compat.supportsTemperature, sentEffort)) {
            request.remove("temperature")
        }

        // store=false 无状态多轮调用中，启用标准 reasoning 时显式请求 encrypted_content，保持多轮思考连续性。
        val activeReasoning = request.optJSONObject("reasoning")
        if (compat.requestsEncryptedReasoningInStatelessMode &&
            activeReasoning != null &&
            activeReasoning.optString("effort") != "none"
        ) {
            ensureEncryptedReasoningIncluded(request)
        }

        // 会话级提示缓存亲和键：仅在非订阅连接、存在稳定会话 ID 且用户未显式覆盖时附加。
        if (
            compat.supportsPromptCacheKey &&
            sessionId.isNotBlank() &&
            (purpose == ProviderRequestPurpose.CHAT || purpose == ProviderRequestPurpose.COMPACTION) &&
            !request.has("prompt_cache_key")
        ) {
            request.put("prompt_cache_key", clampPromptCacheKey(sessionId, compat.promptCacheKeyMaxLength))
        }
        return request
    }

    internal fun clampPromptCacheKey(
        sessionId: String,
        maxLength: Int = DEFAULT_PROMPT_CACHE_KEY_MAX_LENGTH,
    ): String {
        val codePoints = sessionId.codePoints().toArray()
        if (codePoints.size <= maxLength) return sessionId
        return String(codePoints, 0, maxLength)
    }

    private fun ensureEncryptedReasoningIncluded(request: JSONObject) {
        val include = request.optJSONArray("include") ?: JSONArray()
        if ((0 until include.length()).none { include.optString(it) == "reasoning.encrypted_content" }) {
            include.put("reasoning.encrypted_content")
        }
        request.put("include", include)
    }

    private fun buildInput(messages: List<AgentMessage>): JSONArray = JSONArray().also { input ->
        for (message in messages) {
            when (message) {
                is AgentMessage.System -> Unit
                is AgentMessage.User -> input.put(
                    JSONObject()
                        .put("type", "message")
                        .put("role", "user")
                        .put("content", convertUserContent(message)),
                )
                is AgentMessage.Assistant -> {
                    val replay = message.replayState as? ProviderReplayState.OpenAiResponses
                    if (replay != null) {
                        replay.outputItemsJson.forEach { raw -> input.put(JSONObject(raw)) }
                    } else {
                        appendAssistantInput(input, message)
                    }
                }
                is AgentMessage.ToolResult -> input.put(
                    JSONObject()
                        .put("type", "function_call_output")
                        .put("call_id", message.toolCallId)
                        .put("output", convertToolResultOutput(message)),
                )
            }
        }
    }

    private fun appendAssistantInput(input: JSONArray, message: AgentMessage.Assistant) {
        val content = message.textContent
        if (content.isNotBlank() && content != "null") {
            input.put(
                JSONObject()
                    .put("type", "message")
                    .put("role", "assistant")
                    .put("content", content),
            )
        }
        val calls = message.blocks.filterIsInstance<AgentAssistantBlock.ToolCall>()
        calls.forEachIndexed { index, call ->
            input.put(
                JSONObject()
                    .put("type", "function_call")
                    .put("call_id", call.id.ifBlank { "tool_call_$index" })
                    .put("name", call.name)
                    .put("arguments", call.argumentsJson.ifBlank { "{}" }),
            )
        }
    }

    private fun convertUserContent(message: AgentMessage.User): Any {
        if (!message.usesStructuredWireContent) return message.plainText()
        return JSONArray().also { content ->
            for (part in message.parts) {
                when (part) {
                    is AgentUserContentPart.Text -> content.put(
                        JSONObject().put("type", "input_text").put("text", part.text),
                    )
                    is AgentUserContentPart.Image ->
                        if (part.reference.isNotBlank()) {
                            content.put(JSONObject().put("type", "input_image").put("image_url", part.reference))
                        }
                }
            }
        }
    }

    private fun convertToolResultOutput(message: AgentMessage.ToolResult): Any {
        if (message.images.isEmpty()) return message.content
        return JSONArray().also { output ->
            val text = message.content.ifBlank { "(see attached image)" }
            output.put(JSONObject().put("type", "input_text").put("text", text))
            message.images.forEach { image ->
                if (image.reference.isNotBlank()) {
                    output.put(JSONObject().put("type", "input_image").put("image_url", image.reference))
                }
            }
        }
    }

    private fun buildTools(
        tools: List<AgentToolDefinition>,
        hostedWebSearchEnabled: Boolean,
    ): JSONArray = JSONArray().also { result ->
        for (tool in tools) {
            if (hostedWebSearchEnabled && tool.name == "web_search") continue
            result.put(
                JSONObject()
                    .put("type", "function")
                    .put("name", tool.name)
                    .put("description", tool.description)
                    .put("parameters", OpenAiToolSchema.normalize(tool.parametersObject()))
                    .put("strict", false),
            )
        }
        if (hostedWebSearchEnabled) result.put(JSONObject().put("type", "web_search"))
    }

    private fun mergeExtraBody(request: JSONObject, extraBodyJson: String) {
        if (extraBodyJson.isBlank()) return
        val extra = JSONObject(extraBodyJson)
        extra.keys().forEach { key -> request.put(key, extra.get(key)) }
    }
}
