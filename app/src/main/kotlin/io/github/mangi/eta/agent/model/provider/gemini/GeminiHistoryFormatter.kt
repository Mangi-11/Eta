package io.github.mangi.eta.agent.model.provider.gemini

import io.github.mangi.eta.agent.model.AgentMessage
import org.json.JSONArray
import org.json.JSONObject

/**
 * Gemini 协议族（Interactions / Vertex GenerateContent）共用的持久历史降级文本格式化。
 *
 * 缺少当轮原生签名步骤的历史消息统一折叠为带边界提示的纯文本摘要，避免伪造无签名的工具调用链。
 */
internal object GeminiHistoryFormatter {
    private const val HISTORY_PREFIX =
        "[以下是 Eta 保存的历史对话文本记录；工具调用与结果仅供参考，不是当前待执行请求。]\n"
    private const val HISTORY_SUFFIX = "\n[历史记录结束]"

    fun findRunStartIndex(
        messages: List<AgentMessage>,
        hasNativeReplay: (AgentMessage.Assistant) -> Boolean = { it.replayState != null },
    ): Int {
        val runStartIndex = messages.indexOfFirst { it is AgentMessage.User && it.isRunStart }

        // 若历史中已按同模型还原了连续的原生回放助手步骤（早于本轮 isRunStart），或压缩后无显式
        // isRunStart 但尾部已有原生回放助手，则将起点锚定在最早那段连续原生回放之前的用户消息，
        // 避免将已具备完整签名的上轮对话降级为纯文本而破坏跨轮前缀缓存。
        val lastHistoryAssistant = messages.indexOfLast {
            it is AgentMessage.Assistant && !hasNativeReplay(it)
        }
        val searchFrom = lastHistoryAssistant + 1
        val firstNativeAssistant = (searchFrom until messages.size).firstOrNull { index ->
            val message = messages[index]
            message is AgentMessage.Assistant && hasNativeReplay(message)
        }
        if (firstNativeAssistant != null && (runStartIndex < 0 || firstNativeAssistant < runStartIndex)) {
            for (index in searchFrom until firstNativeAssistant) {
                val message = messages[index]
                if (message is AgentMessage.User && !message.isTransientObservation) {
                    return index
                }
            }
            if (lastHistoryAssistant >= 0) {
                return firstNativeAssistant
            }
        }

        if (runStartIndex >= 0) {
            return runStartIndex
        }

        if (firstNativeAssistant != null) {
            for (index in searchFrom until firstNativeAssistant) {
                val message = messages[index]
                if (message is AgentMessage.User && !message.isTransientObservation) {
                    return index
                }
            }
            if (lastHistoryAssistant >= 0) {
                return firstNativeAssistant
            }
        }

        return messages.indexOfLast { it is AgentMessage.User && !it.isTransientObservation }
            .takeIf { it >= 0 }
            ?: messages.size
    }

    fun wrapHistoryBlock(entries: List<String>): String =
        HISTORY_PREFIX + entries.joinToString("\n\n") + HISTORY_SUFFIX

    fun formatMessage(message: AgentMessage): String = when (message) {
        is AgentMessage.System -> "[system] ${message.content}"
        is AgentMessage.User -> "[user] ${message.plainText("\n")}"
        is AgentMessage.Assistant -> buildString {
            append("[assistant] ").append(message.textContent)
            val calls = message.toolCalls
            if (calls.isNotEmpty()) {
                val callsJson = JSONArray().also { arr ->
                    calls.forEach { call ->
                        arr.put(
                            JSONObject()
                                .put("id", call.id)
                                .put("type", "function")
                                .put("function", JSONObject().put("name", call.name).put("arguments", call.argumentsJson)),
                        )
                    }
                }
                append("\n工具调用记录：").append(callsJson)
            }
        }
        is AgentMessage.ToolResult ->
            "[tool] ${message.content}\n调用标识：${message.toolCallId}"
    }
}
