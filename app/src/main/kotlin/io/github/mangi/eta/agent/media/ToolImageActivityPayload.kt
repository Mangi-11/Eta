package io.github.mangi.eta.agent.media

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 通过既有的 `ToolActivityMessageUi.command` / `AgentEvent.ToolFinished.command` 通道传输的
 * 工具返回图片展示载荷：零数据库迁移、零 IPC 协议破坏，同时完整支持实时流、历史恢复与归档回放。
 */
@Immutable
@Serializable
internal data class ToolImageActivityPayload(
    val schema: String = SCHEMA_V1,
    val sourceKind: String = SOURCE_MCP,
    val serverName: String = "",
    val toolName: String = "",
    val toolTitle: String = "",
    val images: List<ToolImageItem> = emptyList(),
) {
    @Immutable
    @Serializable
    data class ToolImageItem(
        val id: String,
        val filePath: String,
        val mimeType: String = "image/png",
        val width: Int = 0,
        val height: Int = 0,
        val bytes: Long = 0L,
        val preferLightCanvas: Boolean = false,
    )

    fun encode(): String = json.encodeToString(this)

    fun displaySourceLabel(): String {
        val server = serverName.trim()
        val tool = toolTitle.trim().ifBlank {
            if (sourceKind == SOURCE_LOCAL) "" else toolName.trim()
        }
        return when {
            server.isNotEmpty() && tool.isNotEmpty() -> "$server · $tool"
            tool.isNotEmpty() -> tool
            server.isNotEmpty() -> server
            else -> ""
        }
    }

    fun toMarkdownSummary(): String {
        val source = displaySourceLabel()
        val count = images.size
        return buildString {
            if (source.isNotEmpty()) append(source)
            if (count > 0) {
                if (isNotEmpty()) append(" · ")
                append("$count image")
                if (count > 1) append('s')
            }
        }
    }

    companion object {
        const val SCHEMA_V1 = "eta_tool_images_v1"
        const val SOURCE_MCP = "mcp"
        const val SOURCE_LOCAL = "local"
        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        fun isEncoded(raw: String?): Boolean {
            if (raw.isNullOrBlank()) return false
            val trimmed = raw.trim()
            return trimmed.startsWith("{") && trimmed.contains("\"$SCHEMA_V1\"")
        }

        fun decode(raw: String?): ToolImageActivityPayload? {
            if (!isEncoded(raw)) return null
            val parsed = runCatching {
                json.decodeFromString<ToolImageActivityPayload>(raw!!.trim())
            }.getOrNull() ?: return null
            if (parsed.schema != SCHEMA_V1 || parsed.images.isEmpty()) return null
            return parsed
        }

        /**
         * IPC 裁剪保护：超限时按条目删减尾部图片，始终产出合法 JSON，避免截断成半截文本。
         */
        fun sanitizeForWire(raw: String, maxChars: Int): String? {
            val payload = decode(raw) ?: return null
            if (raw.length <= maxChars) return raw
            var current = payload.copy(
                serverName = payload.serverName.take(80),
                toolName = payload.toolName.take(80),
                toolTitle = payload.toolTitle.take(80),
            )
            while (current.images.isNotEmpty()) {
                val encoded = current.encode()
                if (encoded.length <= maxChars) return encoded
                current = current.copy(images = current.images.dropLast(1))
            }
            return null
        }
    }
}
