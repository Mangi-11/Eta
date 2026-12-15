package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AssistantStopReason
import io.github.mangi.eta.agent.model.provider.EndpointKind
import org.json.JSONObject

/**
 * 运行时统一不可变消息模型。
 *
 * 循环、上下文压缩、角色投影与协议适配器统一基于强类型消息流转；
 * 各协议在网络边界按白名单生成请求 JSON，避免把内部运行期标记混入请求体。
 */
internal sealed interface AgentMessage {
    val messageId: String

    data class System(
        val content: String,
        override val messageId: String = "",
        val isCharacterPersona: Boolean = false,
    ) : AgentMessage

    data class User(
        val parts: List<AgentUserContentPart>,
        override val messageId: String = "",
        val origin: AgentUserTurnOrigin = AgentUserTurnOrigin.PROMPT,
        val structuredContent: Boolean = false,
        /** 助理唤醒时自动采集的屏幕与应用上下文，仅投影到模型请求，不写入持久会话或摘要输入。 */
        val screenContext: String = "",
        /** 标记单次运行起点，供需要原生步骤连续性的协议区分本次运行与历史记录。 */
        val isRunStart: Boolean = false,
    ) : AgentMessage {
        val isTransientObservation: Boolean
            get() = origin == AgentUserTurnOrigin.OBSERVATION

        val isRealUserPrompt: Boolean
            get() = origin == AgentUserTurnOrigin.PROMPT

        val usesStructuredWireContent: Boolean
            get() = structuredContent ||
                parts.size != 1 ||
                parts.firstOrNull() !is AgentUserContentPart.Text

        fun plainText(separator: String = ""): String =
            parts.filterIsInstance<AgentUserContentPart.Text>()
                .joinToString(separator) { it.text }
    }

    data class Assistant(
        val blocks: List<AgentAssistantBlock>,
        override val messageId: String = "",
        val stopReason: AssistantStopReason = AssistantStopReason.END_TURN,
        val rawStopReason: String = "",
        val refusalExplanation: String? = null,
        val summaryMeta: AgentCompactionSummaryMeta? = null,
        /** 单次运行内的协议原生回放状态；落盘、跨协议切换或上下文压缩后自动剥离。 */
        val replayState: ProviderReplayState? = null,
    ) : AgentMessage {
        val textContent: String
            get() = blocks.filterIsInstance<AgentAssistantBlock.Text>()
                .joinToString("") { it.text }

        val reasoningContent: String
            get() = blocks.filterIsInstance<AgentAssistantBlock.Thinking>()
                .filterNot { it.redacted }
                .joinToString("") { it.thinking }

        val toolCalls: List<AgentModelClient.ToolCall>
            get() = blocks.filterIsInstance<AgentAssistantBlock.ToolCall>()
                .map { call ->
                    AgentModelClient.ToolCall(
                        id = call.id,
                        name = call.name,
                        argumentsJson = call.argumentsJson.ifBlank { "{}" },
                    )
                }

        val isContextSummary: Boolean
            get() = summaryMeta != null

        fun withoutReplayState(): Assistant = copy(
            blocks = blocks.mapNotNull { block ->
                when (block) {
                    is AgentAssistantBlock.Thinking ->
                        if (block.redacted || block.thinking.isEmpty()) {
                            null
                        } else {
                            block.copy(signature = null, redacted = false)
                        }
                    is AgentAssistantBlock.Text -> block.copy(textSignature = null)
                    is AgentAssistantBlock.ToolCall -> block.copy(thoughtSignature = null)
                }
            },
            replayState = null,
        )

        /** 剥离异源协议回放载荷与思考块，仅用于发送副本，避免把其他模型的思考注入新模型上下文。 */
        fun withoutForeignThinking(): Assistant = copy(
            blocks = blocks.mapNotNull { block ->
                when (block) {
                    is AgentAssistantBlock.Thinking -> null
                    is AgentAssistantBlock.Text -> block.copy(textSignature = null)
                    is AgentAssistantBlock.ToolCall -> block.copy(thoughtSignature = null)
                }
            },
            replayState = null,
        )

        fun withNormalizedToolCalls(): Assistant {
            if (blocks.none { it is AgentAssistantBlock.ToolCall }) return this
            val usedIds = mutableSetOf<String>()
            var callIndex = 0
            var changed = false
            val normalizedBlocks = blocks.map { block ->
                if (block !is AgentAssistantBlock.ToolCall) {
                    block
                } else {
                    val idx = callIndex++
                    val candidateId = block.id.trim().ifEmpty { "tool_call_$idx" }
                    val stableId = if (usedIds.add(candidateId)) {
                        candidateId
                    } else {
                        generateSequence(1) { it + 1 }
                            .map { suffix -> "${candidateId}_$suffix" }
                            .first(usedIds::add)
                    }
                    val normalizedName = block.name.trim().ifEmpty { "unknown_tool" }
                    val normalizedArgs = block.argumentsJson.ifBlank { "{}" }
                    if (stableId != block.id || normalizedName != block.name || normalizedArgs != block.argumentsJson) {
                        changed = true
                        block.copy(id = stableId, name = normalizedName, argumentsJson = normalizedArgs)
                    } else {
                        block
                    }
                }
            }
            return if (changed) copy(blocks = normalizedBlocks) else this
        }
    }

    data class ToolResult(
        val toolCallId: String,
        val content: String,
        val toolName: String = "",
        val images: List<AgentModelClient.ModelImage> = emptyList(),
        val isError: Boolean = isStructuredErrorPayload(content),
        override val messageId: String = "",
    ) : AgentMessage

    companion object {
        fun system(
            content: String,
            messageId: String = "",
            isCharacterPersona: Boolean = false,
        ): System = System(
            content = content,
            messageId = messageId,
            isCharacterPersona = isCharacterPersona,
        )

        fun userText(
            text: String,
            messageId: String = "",
            origin: AgentUserTurnOrigin = AgentUserTurnOrigin.PROMPT,
            screenContext: String = "",
            isRunStart: Boolean = false,
        ): User = User(
            parts = listOf(AgentUserContentPart.Text(text)),
            messageId = messageId,
            origin = origin,
            structuredContent = false,
            screenContext = screenContext,
            isRunStart = isRunStart,
        )

        fun user(
            text: String,
            images: List<AgentModelClient.ModelImage>,
            messageId: String = "",
            origin: AgentUserTurnOrigin = AgentUserTurnOrigin.PROMPT,
            screenContext: String = "",
            isRunStart: Boolean = false,
        ): User {
            if (images.isEmpty()) {
                return userText(
                    text = text,
                    messageId = messageId,
                    origin = origin,
                    screenContext = screenContext,
                    isRunStart = isRunStart,
                )
            }
            val parts = buildList {
                add(AgentUserContentPart.Text(text))
                images.forEach { image ->
                    require(isProviderImageReference(image.reference)) {
                        "模型图片尚未在 Agent Runtime 中物化"
                    }
                    add(
                        AgentUserContentPart.Image(
                            reference = image.reference,
                            mimeType = image.mimeType,
                        ),
                    )
                }
            }
            return User(
                parts = parts,
                messageId = messageId,
                origin = origin,
                structuredContent = true,
                screenContext = screenContext,
                isRunStart = isRunStart,
            )
        }

        fun assistant(
            content: String = "",
            reasoningContent: String = "",
            toolCalls: List<AgentModelClient.ToolCall> = emptyList(),
            stopReason: AssistantStopReason = if (toolCalls.isNotEmpty()) {
                AssistantStopReason.TOOL_USE
            } else {
                AssistantStopReason.END_TURN
            },
            rawStopReason: String = "",
            refusalExplanation: String? = null,
            messageId: String = "",
            summaryMeta: AgentCompactionSummaryMeta? = null,
            replayState: ProviderReplayState? = null,
        ): Assistant {
            val blocks = buildList {
                if (reasoningContent.isNotEmpty()) {
                    add(AgentAssistantBlock.Thinking(thinking = reasoningContent))
                }
                if (content.isNotEmpty()) {
                    add(AgentAssistantBlock.Text(text = content))
                }
                toolCalls.forEach { call ->
                    add(
                        AgentAssistantBlock.ToolCall(
                            id = call.id,
                            name = call.name,
                            argumentsJson = call.argumentsJson.ifBlank { "{}" },
                        ),
                    )
                }
            }
            return Assistant(
                blocks = blocks,
                messageId = messageId,
                stopReason = stopReason,
                rawStopReason = rawStopReason,
                refusalExplanation = refusalExplanation,
                summaryMeta = summaryMeta,
                replayState = replayState,
            )
        }

        fun toolResult(
            toolCall: AgentModelClient.ToolCall,
            result: AgentModelClient.ToolResult,
            messageId: String = "",
        ): ToolResult = ToolResult(
            toolCallId = toolCall.id,
            content = result.content,
            toolName = toolCall.name,
            isError = isStructuredErrorPayload(result.content),
            messageId = messageId,
        )

        fun isProviderImageReference(reference: String): Boolean =
            reference.startsWith("https://", ignoreCase = true) ||
                reference.startsWith("http://", ignoreCase = true) ||
                reference.startsWith("data:image/", ignoreCase = true) ||
                reference.startsWith("gs://", ignoreCase = true)

        fun isStructuredErrorPayload(raw: String): Boolean {
            val trimmed = raw.trim()
            if (!trimmed.startsWith("{")) return false
            val parsed = runCatching { JSONObject(trimmed) }.getOrNull() ?: return false
            return (parsed.has("ok") && !parsed.optBoolean("ok", true)) ||
                parsed.optBoolean("is_error", false)
        }
    }
}

internal enum class AgentUserTurnOrigin {
    PROMPT,
    STEERING,
    OBSERVATION,
    COMPACTION_PROMPT,
}

internal sealed interface AgentUserContentPart {
    data class Text(val text: String) : AgentUserContentPart
    data class Image(
        val reference: String,
        val mimeType: String = "",
    ) : AgentUserContentPart
}

internal sealed interface AgentAssistantBlock {
    data class Text(
        val text: String,
        val textSignature: String? = null,
    ) : AgentAssistantBlock

    data class Thinking(
        val thinking: String,
        val signature: String? = null,
        val redacted: Boolean = false,
    ) : AgentAssistantBlock

    data class ToolCall(
        val id: String,
        val name: String,
        val argumentsJson: String,
        val thoughtSignature: String? = null,
    ) : AgentAssistantBlock
}

internal data class AgentCompactionSummaryMeta(
    val archiveId: String = "",
    val compactedUserTurns: Int = 0,
    val summaryThroughUserTurn: Int = 0,
)

/**
 * 协议原生回放载荷的来源标识（协议端点 + 服务商类型 + 模型标识）。
 *
 * 仅当目标与来源的端点一致，且已记录的服务商与模型标识均一致时才原样回放签名与不透明输出项；
 * 同协议跨厂商（如 Claude 切到 MiniMax Anthropic 端点）或跨模型切换时自动剥离异构签名。
 */
internal data class ProviderReplayOrigin(
    val endpoint: EndpointKind,
    val sourceType: String = "",
    val model: String = "",
) {
    fun isCompatibleWith(target: ProviderReplayOrigin): Boolean {
        if (endpoint != target.endpoint) return false
        if (sourceType.isNotBlank() && target.sourceType.isNotBlank() &&
            !sourceType.equals(target.sourceType, ignoreCase = true)
        ) {
            return false
        }
        if (model.isNotBlank() && target.model.isNotBlank() &&
            !model.trim().equals(target.model.trim(), ignoreCase = true)
        ) {
            return false
        }
        return true
    }

    companion object {
        fun of(endpoint: EndpointKind): ProviderReplayOrigin =
            ProviderReplayOrigin(endpoint = endpoint)
    }
}

/**
 * 协议专属单轮运行回放载荷。
 *
 * 全部采用深度不可变表示，公共编排层只识别签名锁与协议归属，不耦合任何具体协议的 JSON 结构。
 */
internal sealed interface ProviderReplayState {
    val origin: ProviderReplayOrigin
    val endpoint: EndpointKind
        get() = origin.endpoint
    val locksSignedToolChain: Boolean
        get() = false

    data class AnthropicSignedTurn(
        override val origin: ProviderReplayOrigin = ProviderReplayOrigin(EndpointKind.ANTHROPIC_MESSAGES),
        val hasToolCalls: Boolean = true,
    ) : ProviderReplayState {
        override val locksSignedToolChain: Boolean
            get() = hasToolCalls
    }

    data class OpenAiChatReasoning(
        val field: String? = null,
        val detailsJson: String? = null,
        val contentThinkingChunks: Boolean = false,
        override val origin: ProviderReplayOrigin = ProviderReplayOrigin(EndpointKind.CHAT_COMPLETIONS),
    ) : ProviderReplayState

    data class OpenAiResponses(
        val outputItemsJson: List<String>,
        override val origin: ProviderReplayOrigin = ProviderReplayOrigin(EndpointKind.RESPONSES),
    ) : ProviderReplayState

    data class GeminiInteractions(
        val stepsJson: List<String>,
        val hasFunctionCall: Boolean,
        override val origin: ProviderReplayOrigin = ProviderReplayOrigin(EndpointKind.GEMINI_INTERACTIONS),
    ) : ProviderReplayState {
        override val locksSignedToolChain: Boolean
            get() = hasFunctionCall
    }

    data class GeminiGenerateContent(
        val partsJson: List<String>,
        val hasFunctionCall: Boolean,
        val hasSignedFunctionCall: Boolean = false,
        override val origin: ProviderReplayOrigin = ProviderReplayOrigin(EndpointKind.GEMINI_GENERATE_CONTENT),
    ) : ProviderReplayState {
        override val locksSignedToolChain: Boolean
            get() = hasFunctionCall && hasSignedFunctionCall
    }

    data class VertexGenerateContent(
        val partsJson: List<String>,
        val hasFunctionCall: Boolean,
        override val origin: ProviderReplayOrigin = ProviderReplayOrigin(EndpointKind.VERTEX_GENERATE_CONTENT),
    ) : ProviderReplayState {
        override val locksSignedToolChain: Boolean
            get() = hasFunctionCall
    }
}
