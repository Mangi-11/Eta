package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import java.io.InputStream
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/**
 * 运行时强类型 `AgentMessage` 与稳定持久化 `ConversationMessage` 之间的边界编解码器。
 *
 * 持久层保持既有序列化字段兼容，运行期回放载荷、签名、瞬态屏幕文本与内联图片绝不写入持久记录。
 */
internal object AgentConversationCodec {
    const val IMAGE_OMITTED_TEXT = "[图片观察已在当前回合使用，未写入持久会话]"
    const val SENSITIVE_TOOL_OMITTED_TEXT =
        "[敏感工具参数与原始结果仅供当前回合使用，未写入持久会话]"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    fun encodeTranscriptForStorage(messages: List<AgentModelClient.ConversationMessage>): String =
        json.encodeToString(messages.map(::sanitizeMessage))

    fun encodeConversationCheckpoint(messages: List<AgentModelClient.ConversationMessage>): String =
        encodeTranscriptForStorage(messages)

    fun decodeTranscript(raw: String?): List<AgentModelClient.ConversationMessage> =
        if (raw.isNullOrBlank()) {
            emptyList()
        } else {
            json.decodeFromString<List<AgentModelClient.ConversationMessage>>(raw)
        }

    @OptIn(ExperimentalSerializationApi::class)
    fun decodeTranscript(input: InputStream): List<AgentModelClient.ConversationMessage> =
        json.decodeFromStream(input)

    fun encodedSize(messages: List<AgentModelClient.ConversationMessage>): Int =
        json.encodeToString(messages).length

    fun toAgentMessage(message: AgentModelClient.ConversationMessage): AgentMessage? =
        when (message.role.trim()) {
            "system", "developer" -> AgentMessage.System(
                content = extractPlainText(message),
                messageId = message.messageId,
            )
            "user" -> {
                val parsedParts = parseUserContentParts(message)
                AgentMessage.User(
                    parts = parsedParts,
                    messageId = message.messageId,
                    structuredContent = message.contentJson.isNotBlank(),
                )
            }
            "assistant" -> {
                val blocks = buildList {
                    if (message.reasoningContent.isNotBlank()) {
                        add(AgentAssistantBlock.Thinking(thinking = message.reasoningContent))
                    }
                    val visibleText = extractPlainText(message)
                    if (visibleText.isNotEmpty()) {
                        add(AgentAssistantBlock.Text(text = visibleText))
                    }
                    parseToolCallsJson(message.toolCallsJson).forEach { call ->
                        add(
                            AgentAssistantBlock.ToolCall(
                                id = call.id,
                                name = call.name,
                                argumentsJson = call.argumentsJson,
                            ),
                        )
                    }
                }
                val summaryMeta = if (
                    message.contextSummary ||
                    message.compactedUserTurns > 0 ||
                    message.summaryThroughUserTurn > 0 ||
                    message.compactionArchiveId.isNotBlank()
                ) {
                    AgentCompactionSummaryMeta(
                        archiveId = message.compactionArchiveId,
                        compactedUserTurns = message.compactedUserTurns,
                        summaryThroughUserTurn = message.summaryThroughUserTurn,
                    )
                } else {
                    null
                }
                AgentMessage.Assistant(
                    blocks = blocks,
                    messageId = message.messageId,
                    summaryMeta = summaryMeta,
                )
            }
            "tool" -> AgentMessage.ToolResult(
                toolCallId = message.toolCallId,
                content = extractPlainText(message),
                messageId = message.messageId,
            )
            else -> null
        }

    fun toConversationMessage(message: AgentMessage): AgentModelClient.ConversationMessage =
        when (message) {
            is AgentMessage.System -> AgentModelClient.ConversationMessage(
                role = "system",
                content = message.content,
                messageId = message.messageId,
            )
            is AgentMessage.User -> {
                if (!message.usesStructuredWireContent) {
                    AgentModelClient.ConversationMessage(
                        role = "user",
                        content = message.plainText(),
                        messageId = message.messageId,
                    )
                } else {
                    val contentArray = JSONArray()
                    var omittedImage = false
                    message.parts.forEach { part ->
                        when (part) {
                            is AgentUserContentPart.Text -> contentArray.put(
                                JSONObject().put("type", "text").put("text", part.text),
                            )
                            is AgentUserContentPart.Image -> omittedImage = true
                        }
                    }
                    if (omittedImage) {
                        contentArray.put(JSONObject().put("type", "text").put("text", IMAGE_OMITTED_TEXT))
                    }
                    AgentModelClient.ConversationMessage(
                        role = "user",
                        content = "",
                        contentJson = contentArray.toString(),
                        messageId = message.messageId,
                    )
                }
            }
            is AgentMessage.Assistant -> {
                val calls = message.toolCalls
                val toolCallsJson = if (calls.isEmpty()) {
                    ""
                } else {
                    JSONArray().also { array ->
                        calls.forEach { call -> array.put(call.toHistoryJson()) }
                    }.toString()
                }
                val summary = message.summaryMeta
                AgentModelClient.ConversationMessage(
                    role = "assistant",
                    content = message.textContent,
                    reasoningContent = message.reasoningContent,
                    toolCallsJson = sanitizeToolCallsJson(toolCallsJson),
                    contextSummary = summary != null,
                    compactedUserTurns = summary?.compactedUserTurns ?: 0,
                    summaryThroughUserTurn = summary?.summaryThroughUserTurn ?: 0,
                    compactionArchiveId = summary?.archiveId.orEmpty(),
                    messageId = message.messageId,
                )
            }
            is AgentMessage.ToolResult -> AgentModelClient.ConversationMessage(
                role = "tool",
                content = message.content,
                toolCallId = message.toolCallId,
                messageId = message.messageId,
            )
        }

    fun durableMessage(message: AgentMessage): AgentModelClient.ConversationMessage =
        sanitizeMessage(toConversationMessage(message))

    fun transcript(
        messages: List<AgentMessage>,
        startIndex: Int = 0,
        sensitiveToolCallIds: Set<String> = emptySet(),
    ): List<AgentModelClient.ConversationMessage> {
        if (startIndex >= messages.size) return emptyList()
        val redactedIds = sensitiveToolCallIds.toMutableSet()
        for (index in startIndex until messages.size) {
            val assistant = messages[index] as? AgentMessage.Assistant ?: continue
            assistant.toolCalls
                .filter { AgentSensitiveToolPolicy.isSensitive(it.name) }
                .forEach { redactedIds += it.id }
        }
        return buildList {
            for (index in startIndex until messages.size) {
                val redacted = redactSensitiveToolData(messages[index], redactedIds)
                add(durableMessage(redacted))
            }
        }
    }

    /** 供 `read_history` 检索与隔离摘要展示的标准会话条目 JSON，不含内部私有键。 */
    fun toHistoryEntryJson(message: AgentModelClient.ConversationMessage): JSONObject =
        JSONObject()
            .put("role", message.role)
            .also { target ->
                when {
                    message.contentJson.isNotBlank() ->
                        target.put("content", JSONTokener(message.contentJson).nextValue())
                    else -> target.put("content", message.content)
                }
                if (message.toolCallId.isNotBlank()) {
                    target.put("tool_call_id", message.toolCallId)
                }
                if (message.reasoningContent.isNotBlank()) {
                    target.put("reasoning_content", message.reasoningContent)
                }
                if (message.toolCallsJson.isNotBlank()) {
                    target.put("tool_calls", JSONTokener(message.toolCallsJson).nextValue())
                }
            }

    fun parseToolCallsJson(raw: String): List<AgentModelClient.ToolCall> {
        if (raw.isBlank()) return emptyList()
        val rawCalls = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val usedIds = mutableSetOf<String>()
        return buildList {
            for (index in 0 until rawCalls.length()) {
                val rawCall = rawCalls.optJSONObject(index) ?: JSONObject()
                val function = rawCall.optJSONObject("function")
                val arguments = function?.opt("arguments")
                val candidateId = rawCall.optString("id").ifBlank { "tool_call_$index" }
                val stableId = if (usedIds.add(candidateId)) {
                    candidateId
                } else {
                    generateSequence(1) { it + 1 }
                        .map { suffix -> "${candidateId}_$suffix" }
                        .first(usedIds::add)
                }
                add(
                    AgentModelClient.ToolCall(
                        id = stableId,
                        name = function?.optString("name")?.trim().orEmpty().ifBlank { "unknown_tool" },
                        argumentsJson = when (arguments) {
                            is JSONObject -> arguments.toString()
                            is String -> arguments.ifBlank { "{}" }
                            else -> "{}"
                        },
                    ),
                )
            }
        }
    }

    private fun redactSensitiveToolData(
        source: AgentMessage,
        sensitiveToolCallIds: Set<String>,
    ): AgentMessage {
        if (sensitiveToolCallIds.isEmpty()) return source
        return when (source) {
            is AgentMessage.ToolResult ->
                if (source.toolCallId in sensitiveToolCallIds) {
                    source.copy(content = SENSITIVE_TOOL_OMITTED_TEXT, images = emptyList())
                } else {
                    source
                }
            is AgentMessage.Assistant -> {
                var changed = false
                val blocks = source.blocks.map { block ->
                    if (block is AgentAssistantBlock.ToolCall && block.id in sensitiveToolCallIds) {
                        changed = true
                        block.copy(argumentsJson = JSONObject().put("redacted", true).toString())
                    } else {
                        block
                    }
                }
                if (changed) source.copy(blocks = blocks) else source
            }
            is AgentMessage.System,
            is AgentMessage.User,
            -> source
        }
    }

    private fun extractPlainText(message: AgentModelClient.ConversationMessage): String {
        if (message.contentJson.isBlank()) return message.content
        val parsed = runCatching { JSONTokener(message.contentJson).nextValue() }.getOrNull()
        return when (parsed) {
            is JSONArray -> buildString {
                for (index in 0 until parsed.length()) {
                    val item = parsed.optJSONObject(index) ?: continue
                    if (item.optString("type") in setOf("text", "input_text")) {
                        if (isNotEmpty()) append('\n')
                        append(item.optString("text"))
                    }
                }
            }
            is JSONObject -> parsed.optString("text", message.content)
            is String -> parsed
            else -> message.content
        }
    }

    private fun parseUserContentParts(
        message: AgentModelClient.ConversationMessage,
    ): List<AgentUserContentPart> {
        if (message.contentJson.isBlank()) {
            return listOf(AgentUserContentPart.Text(message.content))
        }
        val parsed = runCatching { JSONTokener(message.contentJson).nextValue() }.getOrNull()
        if (parsed !is JSONArray) {
            return listOf(AgentUserContentPart.Text(extractPlainText(message)))
        }
        val parts = buildList {
            for (index in 0 until parsed.length()) {
                val item = parsed.optJSONObject(index) ?: continue
                when (item.optString("type")) {
                    "text", "input_text" -> add(AgentUserContentPart.Text(item.optString("text")))
                    "image_url", "input_image" -> {
                        val url = item.optJSONObject("image_url")?.optString("url")
                            ?: item.optString("image_url")
                        if (url.isNotBlank()) {
                            add(AgentUserContentPart.Image(reference = url))
                        }
                    }
                }
            }
        }
        return parts.ifEmpty { listOf(AgentUserContentPart.Text("")) }
    }

    private fun AgentModelClient.ToolCall.toHistoryJson(): JSONObject =
        JSONObject()
            .put("id", id)
            .put("type", "function")
            .put(
                "function",
                JSONObject()
                    .put("name", name)
                    .put("arguments", argumentsJson),
            )

    private fun sanitizeMessage(
        message: AgentModelClient.ConversationMessage,
    ): AgentModelClient.ConversationMessage =
        message.copy(
            role = message.role,
            content = message.content,
            contentJson = sanitizeContentJson(message.contentJson),
            toolCallId = message.toolCallId,
            reasoningContent = message.reasoningContent,
            toolCallsJson = sanitizeToolCallsJson(message.toolCallsJson),
        )

    /** 防止生图工具调用误传内联 data URL 或原始本地文件路径落入持久 transcript。 */
    private fun sanitizeToolCallsJson(raw: String): String {
        if (raw.isBlank() || !raw.contains("generate_image")) return raw
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return raw
        var modified = false
        for (index in 0 until array.length()) {
            val call = array.optJSONObject(index) ?: continue
            val fn = call.optJSONObject("function") ?: continue
            if (fn.optString("name") != "generate_image") continue
            val argsRaw = fn.optString("arguments")
            val args = runCatching { JSONObject(argsRaw) }.getOrNull() ?: continue
            val refs = args.optJSONArray("reference_images") ?: continue
            val sanitizedRefs = JSONArray()
            var refsChanged = false
            for (i in 0 until refs.length()) {
                val item = refs.optString(i).trim()
                val safe = when {
                    item.startsWith("data:", ignoreCase = true) -> {
                        refsChanged = true
                        "<redacted_inline_image>"
                    }
                    item.startsWith("/") || item.startsWith("file://", ignoreCase = true) -> {
                        refsChanged = true
                        "<redacted_local_path>"
                    }
                    else -> item
                }
                sanitizedRefs.put(safe)
            }
            if (refsChanged) {
                args.put("reference_images", sanitizedRefs)
                fn.put("arguments", args.toString())
                modified = true
            }
        }
        return if (modified) array.toString() else raw
    }

    private fun sanitizeContentJson(raw: String): String {
        if (raw.isBlank()) return ""
        val content = runCatching { JSONTokener(raw).nextValue() }.getOrNull()
        val sanitized = when (content) {
            is JSONArray -> sanitizeContentArray(content)
            is JSONObject -> sanitizeContentObject(content)
            else -> return ""
        }
        return sanitized.toString()
    }

    private fun sanitizeContentArray(source: JSONArray): JSONArray {
        val target = JSONArray()
        var omittedImage = false
        for (index in 0 until source.length()) {
            val item = source.optJSONObject(index) ?: continue
            if (item.optString("type") in setOf("image_url", "input_image", "image") || item.has("source")) {
                omittedImage = true
                continue
            }
            target.put(sanitizeContentObject(item))
        }
        if (omittedImage) {
            target.put(JSONObject().put("type", "text").put("text", IMAGE_OMITTED_TEXT))
        }
        return target
    }

    private fun sanitizeContentObject(source: JSONObject): JSONObject =
        JSONObject().also { target ->
            for (key in source.keys()) {
                if (key == "image_url" || key == "source") continue
                target.put(key, if (key == "text") source.optString("text") else source.get(key))
            }
        }
}
