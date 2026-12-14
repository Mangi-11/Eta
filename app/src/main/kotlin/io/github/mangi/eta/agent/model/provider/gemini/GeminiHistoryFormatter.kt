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
        messages.indexOfFirst { it is AgentMessage.User && it.isRunStart }
            .takeIf { it >= 0 }
            ?.let { return it }

        // 无显式 isRunStart（如压缩后）但尾部已有当轮原生回放助手时，起点锚定在它之前的用户消息，
        // 避免后续 steering 补充将正在进行的工具调用链与结果误降级为纯文本历史。
        val lastHistoryAssistant = messages.indexOfLast {
            it is AgentMessage.Assistant && !hasNativeReplay(it)
        }
        val searchFrom = lastHistoryAssistant + 1
        val firstNativeAssistant = (searchFrom until messages.size).firstOrNull { index ->
            val message = messages[index]
            message is AgentMessage.Assistant && hasNativeReplay(message)
        }
        if (firstNativeAssistant != null) {
            for (index in firstNativeAssistant - 1 downTo searchFrom) {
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
