package io.github.mangi.eta.agent.imagegen

import io.github.mangi.eta.agent.model.catalog.AgentToolSchema
import org.json.JSONArray
import org.json.JSONObject

/**
 * AI 生图与图像编辑统一工具 Schema。
 *
 * 仅在用户在「设置 → AI 生图」启用后注入模型工具列表，避免未配置时占用上下文 Token。
 */
internal object ImageGenToolCatalog {
    const val TOOL_NAME = "generate_image"

    val names: Set<String> = setOf(TOOL_NAME)

    fun appendTo(target: JSONArray) {
        val properties = JSONObject()
            .put(
                "prompt",
                JSONObject()
                    .put("type", "string")
                    .put(
                        "description",
                        "Detailed image generation or editing prompt describing subject, composition, style, lighting, mood, and any exact text to render.",
                    ),
            )
            .put(
                "aspect_ratio",
                JSONObject()
                    .put("type", "string")
                    .put("enum", JSONArray(listOf("auto", "1:1", "16:9", "9:16", "4:3", "3:4", "3:2", "2:3")))
                    .put("description", "Aspect ratio; pass auto to follow user default when unspecified."),
            )
            .put(
                "resolution",
                JSONObject()
                    .put("type", "string")
                    .put("enum", JSONArray(listOf("1K", "2K", "4K", "8K")))
                    .put("description", "Optional resolution tier; omit to follow user default."),
            )
            .put(
                "count",
                JSONObject()
                    .put("type", "integer")
                    .put("minimum", 1)
                    .put("maximum", 4)
                    .put("description", "Number of images to generate (default 1, max 4)."),
            )
            .put(
                "reference_images",
                JSONObject()
                    .put("type", "array")
                    .put("items", JSONObject().put("type", "string"))
                    .put(
                        "description",
                        "Optional reference images for image-to-image, editing, or style transfer: \"latest_user_image\", \"latest_generated_image\", a generated image ID (img_...), or an absolute local path.",
                    ),
            )
        target.put(
            AgentToolSchema.function(
                name = TOOL_NAME,
                description = "Generate or edit images using the user's configured image model. Generated images appear directly in the chat UI; do not fabricate image URLs.",
                parameters = JSONObject()
                    .put("type", "object")
                    .put("properties", properties)
                    .put("required", JSONArray(listOf("prompt"))),
            ),
        )
    }
}
