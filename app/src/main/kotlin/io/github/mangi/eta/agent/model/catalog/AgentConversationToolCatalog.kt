package io.github.mangi.eta.agent.model.catalog

import org.json.JSONObject

/** 声明会话历史检索工具：默认读取当前会话，传入 `conversation_id` 时可跨会话分页或按关键词检索历史原文。 */
internal object AgentConversationToolCatalog {
    const val READ_HISTORY = "conversation_history"

    fun schema(): JSONObject = AgentToolSchema.function(
        name = READ_HISTORY,
        description = "检索或展开会话的完整持久历史（包含已被上下文压缩归档折叠的早期消息）。" +
            "省略 conversation_id 时读取当前会话；传入历史会话 ID 时分页或按关键词检索该历史会话原文。" +
            "传 query 时按关键词检索并返回命中片段与 message_index、offset、total_chars；" +
            "省略 query 时按 message_index 和 offset 按需展开指定消息原文或顺序分页读取。沿 next_message_index 和 next_offset 继续，" +
            "同一会话续读固定同一份历史，从零开始可刷新；不要把分页片段误认为完整历史。瞬时图片与思考签名不在持久历史中。",
        parameters = JSONObject().put("type", "object").put("properties", JSONObject()
            .put(
                "conversation_id",
                JSONObject()
                    .put("type", "string")
                    .put("maxLength", 128)
                    .put("description", "可选目标历史会话 ID；省略时读取当前会话，传入时读取对应历史会话原文。"),
            )
            .put("query", JSONObject().put("type", "string").put("maxLength", 500))
            .put("message_index", JSONObject().put("type", "integer").put("minimum", 0))
            .put("offset", JSONObject().put("type", "integer").put("minimum", 0))
            .put("max_chars", JSONObject().put("type", "integer").put("minimum", 256).put("maximum", 8000))),
    )
}
