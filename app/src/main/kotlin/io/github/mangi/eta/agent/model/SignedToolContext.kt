package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.model.provider.AgentModelFailure
import io.github.mangi.eta.agent.model.provider.EndpointKind

/** 签名工具链完成前保持请求前缀，避免压缩或目录刷新破坏下一轮回传。 */
internal object SignedToolContext {
    fun hasPendingResponse(messages: List<AgentMessage>): Boolean {
        val latestAssistant = messages.asReversed()
            .firstOrNull { it is AgentMessage.Assistant } as? AgentMessage.Assistant
            ?: return false
        val replay = latestAssistant.replayState ?: return false
        return replay.locksSignedToolChain && latestAssistant.toolCalls.isNotEmpty()
    }

    fun compactionFailure(messages: List<AgentMessage>): AgentModelFailure {
        val endpoint = (messages.asReversed()
            .firstOrNull { it is AgentMessage.Assistant } as? AgentMessage.Assistant)
            ?.replayState
            ?.endpoint
        return when (endpoint) {
            EndpointKind.GEMINI_INTERACTIONS,
            EndpointKind.GEMINI_GENERATE_CONTENT,
            EndpointKind.VERTEX_GENERATE_CONTENT,
            -> AgentModelFailure(
                "GEMINI_THINKING_CONTEXT_LOCKED",
                false,
                "当前 Gemini 工具链尚未完成，提交工具结果前无法压缩带签名的上下文。",
            )
            else -> AgentModelFailure(
                "ANTHROPIC_THINKING_CONTEXT_LOCKED",
                false,
                "当前 Anthropic 工具回合的思考签名绑定原始上下文，提交工具结果前无法压缩上下文。",
            )
        }
    }
}
