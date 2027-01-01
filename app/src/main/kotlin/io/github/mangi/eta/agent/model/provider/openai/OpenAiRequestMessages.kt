package io.github.mangi.eta.agent.model.provider.openai

import io.github.mangi.eta.agent.model.AgentAssistantBlock
import io.github.mangi.eta.agent.model.AgentMessage
import io.github.mangi.eta.agent.model.AgentMessageTransforms
import io.github.mangi.eta.agent.model.AgentUserContentPart
import io.github.mangi.eta.agent.model.ProviderReplayOrigin
import io.github.mangi.eta.agent.model.ProviderReplayState
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.EndpointKind
import io.github.mangi.eta.agent.model.provider.OpenAiChatProtocolCompat
import io.github.mangi.eta.agent.model.provider.OpenAiChatThinkingFormat
import org.json.JSONArray
import org.json.JSONObject

/** 将强类型 `AgentMessage` 白名单投影为 OpenAI-compatible 请求所需的消息与系统指令结构。 */
internal object OpenAiRequestMessages {
    fun forChatCompletions(
        source: List<AgentMessage>,
        targetOrigin: ProviderReplayOrigin = ProviderReplayOrigin.of(EndpointKind.CHAT_COMPLETIONS),
        supportsImages: Boolean = true,
        compat: OpenAiChatProtocolCompat = DEFAULT_CHAT_COMPAT,
        toolResultImages: Map<String, List<AgentModelClient.ModelImage>> = emptyMap(),
    ): JSONArray {
        val normalized = AgentMessageTransforms.prepareForProvider(
            messages = source,
            targetOrigin = targetOrigin,
            supportsImages = supportsImages,
            toolResultImages = toolResultImages,
            chatToolCallIdFormat = compat.toolCallIdFormat,
        )
        return forNormalizedChatCompletions(normalized, compat)
    }

    fun forNormalizedChatCompletions(
        normalized: List<AgentMessage>,
        compat: OpenAiChatProtocolCompat = DEFAULT_CHAT_COMPAT,
    ): JSONArray {
        val system = collectInstructions(normalized)
        val instructionRole = if (compat.supportsDeveloperRole) "developer" else "system"
        return JSONArray().also { out ->
            if (system.isNotBlank()) {
                out.put(JSONObject().put("role", instructionRole).put("content", system))
            }
            var index = 0
            while (index < normalized.size) {
                when (val message = normalized[index]) {
                    is AgentMessage.System -> index++
                    is AgentMessage.User -> {
                        out.put(serializeChatUser(message))
                        index++
                    }
                    is AgentMessage.Assistant -> {
                        out.put(serializeChatAssistant(message, compat))
                        index++
                    }
                    is AgentMessage.ToolResult -> {
                        val batchImages = mutableListOf<AgentModelClient.ModelImage>()
                        while (index < normalized.size && normalized[index] is AgentMessage.ToolResult) {
                            val toolMsg = normalized[index] as AgentMessage.ToolResult
                            val content = if (toolMsg.content.isBlank() && toolMsg.images.isNotEmpty()) {
                                "(see attached image)"
                            } else {
                                toolMsg.content
                            }
                            out.put(
                                JSONObject()
                                    .put("role", "tool")
                                    .put("tool_call_id", toolMsg.toolCallId)
                                    .put("content", content),
                            )
                            toolMsg.images.filterTo(batchImages) { it.reference.isNotBlank() }
                            index++
                        }
                        if (batchImages.isNotEmpty()) {
                            out.put(serializeToolResultImagesUser(batchImages))
                        }
                    }
                }
            }
        }
    }

    fun responsesInstructions(source: List<AgentMessage>): String =
        collectInstructions(source)

    fun referencedWireIds(messages: JSONArray?): Set<String> {
        messages ?: return emptySet()
        return buildSet {
            for (index in 0 until messages.length()) {
                val message = messages.optJSONObject(index) ?: continue
                when (message.optString("role")) {
                    "assistant" -> {
                        val calls = message.optJSONArray("tool_calls") ?: continue
                        for (callIndex in 0 until calls.length()) {
                            calls.optJSONObject(callIndex)?.optString("id")
                                ?.takeIf(String::isNotBlank)?.let(::add)
                        }
                    }
                    "tool" -> message.optString("tool_call_id")
                        .takeIf(String::isNotBlank)?.let(::add)
                }
            }
        }
    }

    private fun collectInstructions(source: List<AgentMessage>): String =
        source.filterIsInstance<AgentMessage.System>()
            .mapNotNull { it.content.trim().takeIf(String::isNotEmpty) }
            .joinToString("\n\n")

    private fun serializeChatUser(message: AgentMessage.User): JSONObject {
        val content: Any = if (!message.usesStructuredWireContent) {
            message.plainText()
        } else {
            JSONArray().also { parts ->
                message.parts.forEach { part ->
                    when (part) {
                        is AgentUserContentPart.Text ->
                            parts.put(JSONObject().put("type", "text").put("text", part.text))
                        is AgentUserContentPart.Image ->
                            parts.put(
                                JSONObject()
                                    .put("type", "image_url")
                                    .put("image_url", JSONObject().put("url", part.reference)),
                            )
                    }
                }
            }
        }
        return JSONObject()
            .put("role", "user")
            .put("content", content)
    }

    private fun serializeToolResultImagesUser(images: List<AgentModelClient.ModelImage>): JSONObject {
        val parts = JSONArray()
            .put(JSONObject().put("type", "text").put("text", "Attached image(s) from tool result:"))
        images.forEach { image ->
            parts.put(
                JSONObject()
                    .put("type", "image_url")
                    .put("image_url", JSONObject().put("url", image.reference)),
            )
        }
        return JSONObject()
            .put("role", "user")
            .put("content", parts)
    }

    private val DEFAULT_CHAT_COMPAT = OpenAiChatProtocolCompat(
        sourceType = "",
        dialectLabel = "OpenAI",
        thinkingFormat = OpenAiChatThinkingFormat.OPENAI_EFFORT,
    )

    private fun serializeChatAssistant(
        message: AgentMessage.Assistant,
        compat: OpenAiChatProtocolCompat,
    ): JSONObject {
        val text = message.textContent
        val calls = message.blocks.filterIsInstance<AgentAssistantBlock.ToolCall>()
        val replay = message.replayState as? ProviderReplayState.OpenAiChatReasoning
        return JSONObject()
            .put("role", "assistant")
            .also { target ->
                val detailsArray = replay?.detailsJson
                    ?.let { raw -> runCatching { JSONArray(raw) }.getOrNull() }
                    ?.takeIf { it.length() > 0 }
                val reasoning = message.reasoningContent
                if (replay?.contentThinkingChunks == true && reasoning.isNotBlank()) {
                    val parts = JSONArray().put(
                        JSONObject()
                            .put("type", "thinking")
                            .put(
                                "thinking",
                                JSONArray().put(JSONObject().put("type", "text").put("text", reasoning)),
                            ),
                    )
                    if (text.isNotEmpty()) {
                        parts.put(JSONObject().put("type", "text").put("text", text))
                    }
                    target.put("content", parts)
                } else {
                    target.put("content", text)
                    // 仅按同源流式观测到的线协议格式回放思考，不从历史或跨模型文本臆造额外字段。
                    if (detailsArray != null) {
                        target.put("reasoning_details", detailsArray)
                    } else if (reasoning.isNotBlank()) {
                        val rawField = replay?.field
                        if (rawField != null) {
                            val field = if (compat.normalizeOpencodeReasoningField && rawField == "reasoning") {
                                "reasoning_content"
                            } else {
                                rawField
                            }
                            target.put(field, reasoning)
                        }
                    }
                }
                if (compat.requiresReasoningContentOnAssistantMessages && !target.has("reasoning_content")) {
                    target.put("reasoning_content", "")
                }
                if (calls.isNotEmpty()) {
                    target.put(
                        "tool_calls",
                        JSONArray().also { array ->
                            calls.forEachIndexed { index, call ->
                                array.put(
                                    JSONObject()
                                        .put("id", call.id.ifBlank { "tool_call_$index" })
                                        .put("type", "function")
                                        .put(
                                            "function",
                                            JSONObject()
                                                .put("name", call.name)
                                                .put("arguments", call.argumentsJson.ifBlank { "{}" }),
                                        ),
                                )
                            }
                        },
                    )
                }
            }
    }
}
