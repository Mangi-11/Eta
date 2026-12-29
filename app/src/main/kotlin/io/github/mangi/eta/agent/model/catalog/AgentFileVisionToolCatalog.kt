package io.github.mangi.eta.agent.model.catalog

import org.json.JSONArray
import org.json.JSONObject

/** 文件路径与模型视觉输入/聊天图片展示的通用能力，不依赖任何个人数据 Provider。 */
internal object AgentFileVisionToolCatalog {
    fun appendTo(tools: JSONArray) {
        tools.put(
            AgentToolSchema.function(
                name = "read_image",
                description = "读取用户指定路径或系统相册 URI 中的一张图片，并仅作为视觉输入提供给模型（不会在用户聊天界面显示图片卡片；如需向用户展示图片请调用 show_image）。同一轮最多调用一次；需要查看多张图片时，等待当前图片返回并观察后，再在下一轮读取下一张。",
                parameters = pathParameters(),
            ),
        )
        tools.put(
            AgentToolSchema.function(
                name = "show_image",
                description = "将本机路径、file URI 或系统相册 content URI 中的图片以图片卡片形式直接展示在用户聊天界面中（不把图像内容回传给模型，不消耗视觉上下文；如需亲自观察图片内容请另行调用 read_image）。",
                parameters = pathParameters(),
            ),
        )
    }

    private fun pathParameters(): JSONObject = JSONObject()
        .put("type", "object")
        .put(
            "properties",
            JSONObject().put(
                "path",
                JSONObject()
                    .put("type", "string")
                    .put("maxLength", 1_024)
                    .put("description", "任意绝对图片路径、file URI 或系统相册 content URI；本机路径由 Root 读取"),
            ),
        )
        .put("required", JSONArray(listOf("path")))
}
