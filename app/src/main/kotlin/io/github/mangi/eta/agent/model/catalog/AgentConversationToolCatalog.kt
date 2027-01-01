package io.github.mangi.eta.agent.model.catalog

import org.json.JSONObject

/** 声明会话历史检索工具：默认读取当前会话，传入 `conversation_id` 时可跨会话分页或按关键词检索历史原文。 */
internal object AgentConversationToolCatalog {
    const val READ_HISTORY = "conversation_history"

    fun schema(): JSONObject = AgentToolSchema.function(
        name = READ_HISTORY,
        description = "Search or read full persisted conversation history, including messages folded by context compaction. Omit conversation_id for the current conversation, or pass a past conversation ID to inspect it. Pass query to search snippets with message_index, offset, and total_chars; omit query to paginate from message_index and offset using next_message_index and next_offset. Do not mistake a page slice for full history; transient images and thinking signatures are not persisted.",
        parameters = JSONObject().put("type", "object").put("properties", JSONObject()
            .put(
                "conversation_id",
                JSONObject()
                    .put("type", "string")
                    .put("maxLength", 128)
                    .put("description", "Optional target conversation ID; omit for the current conversation."),
            )
            .put("query", JSONObject().put("type", "string").put("maxLength", 500))
            .put("message_index", JSONObject().put("type", "integer").put("minimum", 0))
            .put("offset", JSONObject().put("type", "integer").put("minimum", 0))
            .put("max_chars", JSONObject().put("type", "integer").put("minimum", 256).put("maximum", 8000))),
    )
}
