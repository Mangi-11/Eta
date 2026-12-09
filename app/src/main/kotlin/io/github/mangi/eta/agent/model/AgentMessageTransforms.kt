package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.EndpointKind
import java.security.MessageDigest

/**
 * 协议请求发送前的跨协议消息归一化：
 * 1. 隔离非当前协议的原生回放载荷与思考签名，防止切换协议后回传异构字段触发 400；
 * 2. 对不支持视觉输入的协议将图片降级为明确占位说明；
 * 3. 按目标协议约束归一化并同步重映射工具调用 ID（如 Responses 管道长 ID 转 Anthropic 64 字符集限制）；
 * 4. 拆分报错工具结果中的附加图片，兼容拒绝在 `is_error=true` 的 `tool_result` 中嵌入图片的端点。
 */
internal object AgentMessageTransforms {
    private const val NON_VISION_USER_IMAGE_PLACEHOLDER = "[模型不支持图片输入，图片已省略]"
    private const val NON_VISION_TOOL_IMAGE_PLACEHOLDER = "[模型不支持图片输入，工具图片已省略]"
    const val ERROR_TOOL_IMAGE_PLACEHOLDER = "(image attached after the tool results)"

    private val ANTHROPIC_TOOL_ID_REGEX = Regex("^[a-zA-Z0-9_-]{1,64}$")
    private const val ANTHROPIC_MAX_TOOL_ID_LEN = 64
    private const val CHAT_MAX_PIPE_TOOL_ID_LEN = 40

    data class SplitErrorToolResult(
        val textContent: String,
        val caption: String,
        val images: List<AgentModelClient.ModelImage>,
    )

    fun prepareForProvider(
        messages: List<AgentMessage>,
        targetEndpoint: EndpointKind,
        supportsImages: Boolean = true,
        toolResultImages: Map<String, List<AgentModelClient.ModelImage>> = emptyMap(),
    ): List<AgentMessage> = prepareForProvider(
        messages = messages,
        targetOrigin = ProviderReplayOrigin.of(targetEndpoint),
        supportsImages = supportsImages,
        toolResultImages = toolResultImages,
    )

    fun prepareForProvider(
        messages: List<AgentMessage>,
        targetOrigin: ProviderReplayOrigin,
        supportsImages: Boolean = true,
        toolResultImages: Map<String, List<AgentModelClient.ModelImage>> = emptyMap(),
    ): List<AgentMessage> {
        val screenProjected = AssistantScreenContextProjection.project(messages)
        val withAttachedToolImages = attachToolResultImages(screenProjected, toolResultImages)
        val imageNormalized = if (supportsImages) {
            withAttachedToolImages
        } else {
            downgradeUnsupportedImages(withAttachedToolImages)
        }
        val replayFiltered = stripForeignReplayState(imageNormalized, targetOrigin)
        val idNormalized = when (targetOrigin.endpoint) {
            EndpointKind.ANTHROPIC_MESSAGES ->
                normalizeToolCallIds(replayFiltered, ANTHROPIC_MAX_TOOL_ID_LEN, ::normalizeAnthropicToolCallId)
            EndpointKind.CHAT_COMPLETIONS ->
                ChatToolCallHistory.repairCompleteBatches(
                    normalizeToolCallIds(replayFiltered, CHAT_MAX_PIPE_TOOL_ID_LEN, ::normalizeChatCompletionsToolCallId),
                )
            EndpointKind.RESPONSES,
            EndpointKind.GEMINI_INTERACTIONS,
            EndpointKind.GEMINI_GENERATE_CONTENT,
            EndpointKind.VERTEX_GENERATE_CONTENT,
            -> replayFiltered
        }
        return idNormalized
    }

    fun splitErrorToolResultImages(message: AgentMessage.ToolResult): SplitErrorToolResult? {
        if (!message.isError || message.images.isEmpty()) return null
        val text = if (message.content.isBlank()) {
            ERROR_TOOL_IMAGE_PLACEHOLDER
        } else {
            "${message.content}\n$ERROR_TOOL_IMAGE_PLACEHOLDER"
        }
        val toolLabel = message.toolName.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
        return SplitErrorToolResult(
            textContent = text,
            caption = "Images from the error result of tool call ${message.toolCallId}$toolLabel:",
            images = message.images,
        )
    }

    private fun attachToolResultImages(
        messages: List<AgentMessage>,
        toolResultImages: Map<String, List<AgentModelClient.ModelImage>>,
    ): List<AgentMessage> {
        if (toolResultImages.isEmpty()) return messages
        return messages.map { message ->
            if (message is AgentMessage.ToolResult && message.images.isEmpty()) {
                val attached = toolResultImages[message.toolCallId].orEmpty()
                if (attached.isNotEmpty()) message.copy(images = attached) else message
            } else {
                message
            }
        }
    }

    private fun downgradeUnsupportedImages(messages: List<AgentMessage>): List<AgentMessage> =
        messages.map { message ->
            when (message) {
                is AgentMessage.User -> {
                    if (message.parts.none { it is AgentUserContentPart.Image }) {
                        message
                    } else {
                        val parts = buildList {
                            var previousWasPlaceholder = false
                            for (part in message.parts) {
                                when (part) {
                                    is AgentUserContentPart.Image -> {
                                        if (!previousWasPlaceholder) {
                                            add(AgentUserContentPart.Text(NON_VISION_USER_IMAGE_PLACEHOLDER))
                                            previousWasPlaceholder = true
                                        }
                                    }
                                    is AgentUserContentPart.Text -> {
                                        add(part)
                                        previousWasPlaceholder = part.text == NON_VISION_USER_IMAGE_PLACEHOLDER
                                    }
                                }
                            }
                        }
                        message.copy(parts = parts)
                    }
                }
                is AgentMessage.ToolResult -> {
                    if (message.images.isEmpty()) {
                        message
                    } else {
                        val note = if (message.content.isBlank()) {
                            NON_VISION_TOOL_IMAGE_PLACEHOLDER
                        } else {
                            "${message.content}\n$NON_VISION_TOOL_IMAGE_PLACEHOLDER"
                        }
                        message.copy(content = note, images = emptyList())
                    }
                }
                is AgentMessage.System,
                is AgentMessage.Assistant,
                -> message
            }
        }

    private fun stripForeignReplayState(
        messages: List<AgentMessage>,
        targetOrigin: ProviderReplayOrigin,
    ): List<AgentMessage> = messages.map { message ->
        if (message !is AgentMessage.Assistant) {
            message
        } else {
            val replay = message.replayState
            if (replay != null && !replay.origin.isCompatibleWith(targetOrigin)) {
                message.withoutReplayState()
            } else if (replay == null && targetOrigin.endpoint != EndpointKind.ANTHROPIC_MESSAGES) {
                // 非 Anthropic 目标不消费 Anthropic 的 thinking signature / redacted 块。
                val hasAnthropicSpecificThinking = message.blocks.any { block ->
                    block is AgentAssistantBlock.Thinking && (block.redacted || block.signature != null)
                }
                if (hasAnthropicSpecificThinking) message.withoutReplayState() else message
            } else {
                message
            }
        }
    }

    private fun normalizeToolCallIds(
        messages: List<AgentMessage>,
        maxLength: Int,
        normalize: (String) -> String,
    ): List<AgentMessage> {
        val reserved = ChatToolCallHistory.referencedIds(messages).toMutableSet()
        val idMap = mutableMapOf<String, String>()
        var changed = false

        val remappedCalls = messages.map { message ->
            if (message !is AgentMessage.Assistant) {
                message
            } else {
                var assistantChanged = false
                val blocks = message.blocks.map { block ->
                    if (block !is AgentAssistantBlock.ToolCall) {
                        block
                    } else {
                        val candidate = normalize(block.id)
                        val resolved = if (candidate == block.id) {
                            block.id
                        } else {
                            assistantChanged = true
                            changed = true
                            idMap.getOrPut(block.id) {
                                allocateUniqueNormalizedId(candidate, block.id, reserved, maxLength)
                            }
                        }
                        if (resolved == block.id) block else block.copy(id = resolved)
                    }
                }
                if (assistantChanged) message.copy(blocks = blocks) else message
            }
        }

        if (!changed) return messages
        return remappedCalls.map { message ->
            if (message is AgentMessage.ToolResult) {
                val mapped = idMap[message.toolCallId]
                if (mapped != null && mapped != message.toolCallId) {
                    message.copy(toolCallId = mapped)
                } else {
                    message
                }
            } else {
                message
            }
        }
    }

    private fun allocateUniqueNormalizedId(
        candidate: String,
        original: String,
        reserved: MutableSet<String>,
        maxLength: Int,
    ): String {
        if (reserved.add(candidate)) return candidate
        val hash = shortHexHash(original)
        var attempt = 0
        while (true) {
            val suffix = if (attempt == 0) "_$hash" else "_${hash}_$attempt"
            val maxPrefix = (maxLength - suffix.length).coerceAtLeast(1)
            val basePrefix = candidate.take(maxPrefix).trimEnd('_')
                .ifEmpty { "call".take(maxPrefix) }
            val candidateWithHash = basePrefix + suffix
            if (reserved.add(candidateWithHash)) return candidateWithHash
            attempt++
        }
    }

    internal fun normalizeAnthropicToolCallId(id: String): String {
        val trimmed = id.trim()
        if (trimmed.isEmpty()) return "toolu_0"
        if (ANTHROPIC_TOOL_ID_REGEX.matches(trimmed)) return trimmed
        val sanitized = trimmed.replace(Regex("[^a-zA-Z0-9_-]"), "_").trim('_').ifEmpty { "toolu" }
        if (sanitized.length <= ANTHROPIC_MAX_TOOL_ID_LEN && !trimmed.contains('|')) {
            return sanitized
        }
        val hash = shortHexHash(trimmed)
        val prefixLen = (ANTHROPIC_MAX_TOOL_ID_LEN - hash.length - 1).coerceAtLeast(1)
        val prefix = sanitized.substringBefore('_').takeIf { it.isNotEmpty() && trimmed.contains('|') }
            ?.let {
                val callPart = trimmed.substringBefore('|').replace(Regex("[^a-zA-Z0-9_-]"), "_").trim('_')
                callPart.ifEmpty { sanitized }
            } ?: sanitized
        return "${prefix.take(prefixLen).trimEnd('_').ifEmpty { "call" }}_$hash"
    }

    internal fun normalizeChatCompletionsToolCallId(id: String): String {
        if (!id.contains('|')) return id
        val callId = id.substringBefore('|').replace(Regex("[^a-zA-Z0-9_-]"), "_").trim('_')
        val itemId = id.substringAfter('|').replace(Regex("[^a-zA-Z0-9_-]"), "_").trim('_')
        val combined = when {
            callId.isNotEmpty() && itemId.isNotEmpty() -> "${callId}_$itemId"
            callId.isNotEmpty() -> callId
            itemId.isNotEmpty() -> itemId
            else -> "call"
        }
        if (combined.length <= CHAT_MAX_PIPE_TOOL_ID_LEN) return combined
        val hash = shortHexHash(id)
        val prefix = (callId.ifEmpty { combined }).take((CHAT_MAX_PIPE_TOOL_ID_LEN - hash.length - 1).coerceAtLeast(1))
            .trimEnd('_')
            .ifEmpty { "call" }
        return "${prefix}_$hash"
    }

    private fun shortHexHash(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return buildString(8) {
            for (i in 0 until 4) {
                append(String.format("%02x", digest[i].toInt() and 0xff))
            }
        }
    }
}
