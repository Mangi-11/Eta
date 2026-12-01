package io.github.mangi.eta.agent.imagegen

import java.io.File

/**
 * 让 MCP 工具返回的本地图片复用内置生图的聊天卡片通道。
 *
 * 背景：MCP 工具（例如生图类 MCP 服务器）通常只在文本结果里返回一个本地文件路径，
 * 这些结果此前一律以纯文本的「工具活动」折叠条展示，用户看不到图。
 * 内置 AI 生图则通过 [GeneratedImageActivityPayload] 携带结构化负载，UI 会渲染成图片卡片。
 *
 * 这里只做一件事：扫描 MCP 结果的文本，提取真实存在的本地图片路径，组装成同样的负载。
 * 不改协议、不迁移数据库，实时流 / 历史恢复 / 归档回放都能直接复用现有渲染路径。
 */
internal object McpImagePreviewPayload {

    /** 单次最多预览多少张，避免 MCP 批量返回时把聊天流刷满。 */
    private const val MAX_PREVIEW_IMAGES = 4

    /**
     * 本地图片路径，形如 `/storage/emulated/0/Pictures/a.png`、`/sdcard/a.jpg`、
     * `file:///data/user/0/.../a.webp`。结果本身是 JSON 文本，因此遇到引号即截止。
     */
    private val PATH_PATTERN = Regex(
        pattern = """(?:file://)?/[^\s"'\\,]{2,400}?\.(?:png|jpe?g|webp|gif)""",
        option = RegexOption.IGNORE_CASE,
    )

    /**
     * @param content MCP 工具结果的文本内容（可能是一整段 JSON）。
     * @param prompt 展示用提示词，留空时卡片不回显提示词。
     * @param model 展示用来源标识，通常传 MCP 工具名。
     * @return 可直接写入 `ToolResult.command` 的负载；没有可展示图片时返回 null。
     */
    fun fromContent(
        content: String?,
        prompt: String = "",
        model: String = "",
    ): String? {
        if (content.isNullOrBlank()) return null
        val paths = PATH_PATTERN.findAll(content)
            .map { match -> match.value.trim() }
            .distinct()
            .filter(::isReadableImage)
            .take(MAX_PREVIEW_IMAGES)
            .toList()
        if (paths.isEmpty()) return null
        return GeneratedImageActivityPayload(
            prompt = prompt.take(400),
            aspectRatio = "auto",
            model = model.take(120),
            images = paths.mapIndexed { index, path ->
                GeneratedImageActivityPayload.GeneratedImageItem(
                    id = "mcp-$index-${path.substringAfterLast('/')}",
                    filePath = path,
                    mimeType = mimeTypeOf(path),
                )
            },
        ).encode()
    }

    private fun isReadableImage(path: String): Boolean = runCatching {
        val file = File(path.removePrefix("file://"))
        file.isFile && file.length() > 0
    }.getOrDefault(false)

    private fun mimeTypeOf(path: String): String = when (path.substringAfterLast('.', "").lowercase()) {
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        else -> "image/png"
    }
}
