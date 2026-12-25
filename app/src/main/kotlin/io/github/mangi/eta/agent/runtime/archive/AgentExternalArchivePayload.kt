package io.github.mangi.eta.agent.runtime.archive

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.data.model.ReasoningEffort
import org.json.JSONObject

/**
 * 外部入口（系统语音浮层、定时任务、后台主动心智脉搏等）向主聊天归档的通用载荷契约。
 *
 * 入口适配器可在 [adapterPayload] 中附带私有运行上下文，主聊天归档只读取下方标准字段；
 * 当 [agentInitiated] 为 `true` 时，表示由 Agent 主动发起的先开口会话，允许 [userText] 为空串，
 * 但终态落盘归档仍要求存在有效 assistant 回复或非空会话轨迹。
 */
internal data class AgentExternalArchivePayload(
    val userText: String,
    val conversationKey: String,
    val title: String,
    val thinkingEnabled: Boolean? = null,
    val reasoningEffort: ReasoningEffort? = null,
    val adapterPayload: JSONObject = JSONObject(),
    val agentInitiated: Boolean = false,
    val originSummary: String? = null,
    val briefSlug: String? = null,
    val dispatchId: String? = null,
    val pendingActionJson: String? = null,
) {
    /**
     * 校验运行终态是否具备可写入主聊天归档的有效内容：
     * - 常规用户或任务入口（`!agentInitiated`）已由 [from] 保证 [userText] 非空；
     * - Agent 先开口会话（`agentInitiated == true`）允许 [userText] 为空，但必须存在有效回复或轨迹，
     *   避免静默空跑或启动前失败产生空白幽灵会话。
     */
    fun hasArchivableOutput(
        assistantContent: String,
        transcript: List<AgentModelClient.ConversationMessage>,
    ): Boolean {
        if (!agentInitiated || userText.isNotBlank()) return true
        if (assistantContent.isNotBlank()) return true
        return transcript.any { message ->
            message.content.isNotBlank() ||
                message.contentJson.isNotBlank() ||
                message.toolCallsJson.isNotBlank()
        }
    }

    fun toJson(): String =
        JSONObject()
            .put("type", TYPE)
            .put("version", VERSION)
            .put("userText", userText)
            .put("conversationKey", conversationKey)
            .put("title", title)
            .also { json ->
                (thinkingEnabled ?: reasoningEffort?.enablesReasoning)
                    ?.let { json.put("thinkingEnabled", it) }
                reasoningEffort?.let { json.put("reasoningEffort", it.wireValue) }
                if (adapterPayload.length() > 0) {
                    json.put("adapterPayload", adapterPayload)
                }
                if (agentInitiated) {
                    json.put("agentInitiated", true)
                }
                originSummary?.takeIf { it.isNotBlank() }?.let { json.put("originSummary", it) }
                briefSlug?.takeIf { it.isNotBlank() }?.let { json.put("briefSlug", it) }
                dispatchId?.takeIf { it.isNotBlank() }?.let { json.put("dispatchId", it) }
                pendingActionJson?.takeIf { it.isNotBlank() }?.let { json.put("pendingActionJson", it) }
            }
            .toString()

    companion object {
        private const val TYPE = "external_archive"
        private const val VERSION = 1

        private fun JSONObject.optNonBlankString(key: String): String? {
            if (!has(key) || isNull(key)) return null
            return optString(key).takeIf { it.isNotBlank() }
        }

        fun from(raw: String): AgentExternalArchivePayload? =
            runCatching {
                val json = JSONObject(raw)
                if (json.optString("type") != TYPE) return null
                AgentExternalArchivePayload(
                    userText = json.optString("userText"),
                    conversationKey = json.optString("conversationKey"),
                    title = json.optString("title"),
                    thinkingEnabled = if (json.has("thinkingEnabled") && !json.isNull("thinkingEnabled")) {
                        json.optBoolean("thinkingEnabled")
                    } else {
                        null
                    },
                    reasoningEffort = if (json.has("reasoningEffort") && !json.isNull("reasoningEffort")) {
                        ReasoningEffort.fromWireValue(json.optString("reasoningEffort"))
                            ?: ReasoningEffort.DEFAULT
                    } else {
                        null
                    },
                    adapterPayload = json.optJSONObject("adapterPayload") ?: JSONObject(),
                    agentInitiated = json.optBoolean("agentInitiated", false),
                    originSummary = json.optNonBlankString("originSummary"),
                    briefSlug = json.optNonBlankString("briefSlug"),
                    dispatchId = json.optNonBlankString("dispatchId"),
                    pendingActionJson = json.optNonBlankString("pendingActionJson"),
                )
            }.getOrNull()?.takeIf { payload ->
                payload.conversationKey.isNotBlank() &&
                    (payload.agentInitiated || payload.userText.isNotBlank())
            }
    }
}
