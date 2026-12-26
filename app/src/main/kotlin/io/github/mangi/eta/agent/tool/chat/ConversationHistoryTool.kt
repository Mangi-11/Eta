package io.github.mangi.eta.agent.tool.chat

import io.github.mangi.eta.agent.model.AgentConversationCodec
import io.github.mangi.eta.agent.model.hasUnsupportedControlCharacter
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import org.json.JSONArray
import org.json.JSONObject

/**
 * 会话历史分页与关键词检索工具。
 *
 * - 省略 `conversation_id` 或传入当前会话 ID 时，通过 [loader] 读取当前会话；
 * - 传入其他历史 `conversation_id` 时，通过 [conversationLoader] 只读加载并按 ID 隔离快照缓存；
 * - 所有读取只限制返回内容，绝不修改持久历史。
 */
internal class ConversationHistoryTool(
    private val currentConversationId: String? = null,
    private val conversationLoader: ((String) -> List<AgentModelClient.ConversationMessage>?)? = null,
    private val loader: () -> List<AgentModelClient.ConversationMessage>,
) : AgentModelClient.ToolExecutor {
    private val snapshotLock = Any()
    private val readSnapshots = LinkedHashMap<String, List<AgentModelClient.ConversationMessage>>()

    override fun execute(toolCall: AgentModelClient.ToolCall): AgentModelClient.ToolResult {
        val args = JSONObject(toolCall.argumentsJson)
        val rawConversationId = args.optString("conversation_id").trim()
        val requestedConversationId = rawConversationId.takeIf { it.isNotEmpty() }
        if (
            requestedConversationId != null &&
            (requestedConversationId.length > MAX_CONVERSATION_ID_CHARS ||
                requestedConversationId.hasUnsupportedControlCharacter())
        ) {
            return notFoundResult(requestedConversationId.take(MAX_CONVERSATION_ID_CHARS))
        }
        val query = args.optString("query")
        require(query.length <= 500)
        var index = args.optInt("message_index", 0)
        var offset = args.optInt("offset", 0)
        var remaining = args.optInt("max_chars", MAX_PAGE_CHARS)
        require(index >= 0 && offset >= 0 && remaining in MIN_PAGE_CHARS..MAX_PAGE_CHARS)

        val normalizedCurrentId = currentConversationId?.trim()?.takeIf { it.isNotEmpty() }
        val isExternalConversation = requestedConversationId != null &&
            requestedConversationId != normalizedCurrentId
        val history = resolveHistorySnapshot(
            externalConversationId = requestedConversationId.takeIf { isExternalConversation },
            shouldRefresh = index == 0 && offset == 0,
        ) ?: return notFoundResult(requestedConversationId.orEmpty())

        require(index <= history.size)
        val entries = JSONArray()
        while (index < history.size && remaining > 0 && entries.length() < MAX_ENTRIES_PER_PAGE) {
            val message = history[index]
            val text = AgentConversationCodec.toHistoryEntryJson(message).toString()
            if (query.isBlank()) {
                require(offset <= text.length)
                var end = minOf(text.length, offset + remaining)
                if (end < text.length && end > offset && text[end - 1].isHighSurrogate()) end--
                if (end == offset && offset < text.length) break
                entries.put(
                    buildEntry(
                        index = index,
                        message = message,
                        offset = offset,
                        text = text.substring(offset, end),
                        complete = end == text.length,
                        totalChars = text.length,
                    ),
                )
                remaining -= end - offset
                if (end < text.length) {
                    offset = end
                    break
                }
                index++
                offset = 0
                continue
            }

            if (offset > text.length) {
                index++
                offset = 0
                continue
            }
            val matchPos = text.indexOf(query, startIndex = offset, ignoreCase = true)
            if (matchPos < 0) {
                index++
                offset = 0
                continue
            }
            if (offset == 0 && text.length <= remaining && text.length <= SEARCH_FULL_MESSAGE_THRESHOLD) {
                entries.put(
                    buildEntry(
                        index = index,
                        message = message,
                        offset = 0,
                        text = text,
                        complete = true,
                        totalChars = text.length,
                        matchOffset = matchPos,
                    ),
                )
                remaining -= text.length
                index++
                offset = 0
                continue
            }

            val windowBudget = minOf(remaining, SEARCH_SNIPPET_CHARS)
            if (windowBudget < query.length && entries.length() > 0) break
            var sliceStart = (matchPos - windowBudget / 3).coerceAtLeast(offset)
            sliceStart = minOf(sliceStart, matchPos)
            if (sliceStart > offset && sliceStart < text.length && text[sliceStart].isLowSurrogate()) {
                sliceStart--
            }
            var sliceEnd = minOf(text.length, sliceStart + windowBudget)
            if (sliceEnd < text.length && sliceEnd > sliceStart && text[sliceEnd - 1].isHighSurrogate()) {
                sliceEnd--
            }
            if (sliceEnd <= sliceStart) break
            entries.put(
                buildEntry(
                    index = index,
                    message = message,
                    offset = sliceStart,
                    text = text.substring(sliceStart, sliceEnd),
                    complete = sliceStart == 0 && sliceEnd == text.length,
                    totalChars = text.length,
                    matchOffset = matchPos,
                    snippet = sliceStart > 0 || sliceEnd < text.length,
                ),
            )
            remaining -= sliceEnd - sliceStart
            val hasAnotherMatch = sliceEnd < text.length &&
                text.indexOf(query, startIndex = sliceEnd, ignoreCase = true) >= 0
            if (hasAnotherMatch) {
                offset = sliceEnd
                if (remaining < MIN_SEARCH_CONTINUATION_BUDGET) break
            } else {
                index++
                offset = 0
            }
        }
        return AgentModelClient.ToolResult(
            JSONObject()
                .put("ok", true)
                .apply {
                    if (requestedConversationId != null) {
                        put("conversation_id", requestedConversationId)
                    }
                }
                .put("total_messages", history.size)
                .put("entries", entries)
                .put("has_more", index < history.size)
                .put("next_message_index", index)
                .put("next_offset", offset)
                .toString(),
        )
    }

    private fun resolveHistorySnapshot(
        externalConversationId: String?,
        shouldRefresh: Boolean,
    ): List<AgentModelClient.ConversationMessage>? {
        val cacheKey = externalConversationId?.let { "ext:$it" } ?: CURRENT_SNAPSHOT_KEY
        synchronized(snapshotLock) {
            if (!shouldRefresh) {
                readSnapshots[cacheKey]?.let { return it }
            }
        }
        val loaded = if (externalConversationId == null) {
            loader()
        } else {
            conversationLoader?.invoke(externalConversationId)
        }
        synchronized(snapshotLock) {
            if (loaded == null) {
                readSnapshots.remove(cacheKey)
                return null
            }
            readSnapshots.remove(cacheKey)
            readSnapshots[cacheKey] = loaded
            while (readSnapshots.size > MAX_CACHED_CONVERSATIONS) {
                val oldestKey = readSnapshots.entries.firstOrNull()?.key ?: break
                readSnapshots.remove(oldestKey)
            }
            return loaded
        }
    }

    private fun notFoundResult(conversationId: String): AgentModelClient.ToolResult =
        AgentModelClient.ToolResult(
            JSONObject()
                .put("ok", false)
                .put("error", ERROR_CONVERSATION_NOT_FOUND)
                .put("conversation_id", conversationId)
                .put("message", "未找到指定的历史会话，请确认会话 ID 是否正确或会话是否已被删除。")
                .toString(),
        )

    private fun buildEntry(
        index: Int,
        message: AgentModelClient.ConversationMessage,
        offset: Int,
        text: String,
        complete: Boolean,
        totalChars: Int,
        matchOffset: Int? = null,
        snippet: Boolean = false,
    ): JSONObject =
        JSONObject()
            .put("message_index", index)
            .put("role", message.role)
            .put("offset", offset)
            .put("total_chars", totalChars)
            .put("text", text)
            .put("complete", complete)
            .apply {
                if (message.compactionArchiveId.isNotBlank()) {
                    put("archive_id", message.compactionArchiveId)
                }
                if (matchOffset != null) put("match_offset", matchOffset)
                if (snippet) put("snippet", true)
            }

    private companion object {
        const val CURRENT_SNAPSHOT_KEY = ""
        const val ERROR_CONVERSATION_NOT_FOUND = "conversation_not_found"
        const val MAX_CONVERSATION_ID_CHARS = 128
        const val MAX_CACHED_CONVERSATIONS = 8
        const val MIN_PAGE_CHARS = 256
        const val MAX_PAGE_CHARS = 8_000
        const val MAX_ENTRIES_PER_PAGE = 20
        const val SEARCH_FULL_MESSAGE_THRESHOLD = 1_600
        const val SEARCH_SNIPPET_CHARS = 1_200
        const val MIN_SEARCH_CONTINUATION_BUDGET = 128
    }
}
