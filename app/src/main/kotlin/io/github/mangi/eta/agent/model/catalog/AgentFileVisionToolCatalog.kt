package io.github.mangi.eta.agent.model.catalog

import org.json.JSONArray
import org.json.JSONObject

/** 文件路径与模型视觉输入/聊天图片展示的通用能力，不依赖任何个人数据 Provider。 */
internal object AgentFileVisionToolCatalog {
    fun appendTo(tools: JSONArray) {
        tools.put(
            AgentToolSchema.function(
                name = "read_image",
                description = "Load one image from a file path or content URI as model vision input only (does not show a card in chat; use show_image for that). Call at most once per turn; wait to inspect before reading another.",
                parameters = pathParameters(),
            ),
        )
        tools.put(
            AgentToolSchema.function(
                name = "show_image",
                description = "Display a local image (path, file URI, or gallery content URI) as an image card in chat without feeding image bytes back into model context (use read_image to inspect it yourself).",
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
                    .put("description", "Absolute image path, file URI, or gallery content URI"),
            ),
        )
        .put("required", JSONArray(listOf("path")))
}
