package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.model.catalog.AgentToolGroupCatalog
import io.github.mangi.eta.agent.model.catalog.AgentToolSearchCatalog
import org.json.JSONArray
import org.json.JSONObject

/**
 * 折叠旧工具结果，保留最近 8 组 assistant 交换与按上下文窗口缩放的字符尾部，不改 transcript 或签名链。
 * 仅由 AgentContextSession 在上下文压力触发后调用；普通步骤不得改写旧结果。
 * 同一用户轮次内也只在压力触发后折叠，最近保护区不受影响。
 */
internal object AgentToolOutputFolder {
    const val LARGE_OUTPUT_CHARS = 6_000
    const val MAX_FOLDED_CHARS = 3_000
    const val MAX_READ_FILE_FOLDED_CHARS = 6_000
    private const val PROTECTED_TAIL_CHARS = 120_000
    private const val MIN_PROTECTED_TAIL_CHARS = 16_000
    private const val PROTECTED_ASSISTANTS = 8
    private val envelopeKeys = listOf("ok", "tool", "group", "path", "code", "next_offset_bytes", "revision",
        "document_id", "subagent_id", "environment", "identity", "offset_bytes", "next_offset_chars",
        "next_cursor", "complete", "partial", "truncated", "stop_reason", "next_offset", "has_more", "session_id",
        "offset", "limit", "start_line", "end_line", "line_count", "total_lines", "offset_chars", "limit_chars",
        "next_line", "start_line_reached", "line_truncated", "size_bytes", "bytes_read", "total_chars")

    data class FoldResult(val changedMessages: Int = 0, val savedTokens: Int = 0)

    fun fold(messages: JSONArray, systemCount: Int, contextWindow: Int? = null): FoldResult {
        if (SignedToolContext.hasPendingResponse(messages)) return FoldResult()
        val pendingCalls = mutableSetOf<String>()
        val toolNames = mutableMapOf<String, String>()
        val splits = mutableListOf<Int>()
        val assistants = mutableListOf<Int>()
        for (index in systemCount until messages.length()) {
            val message = messages.optJSONObject(index) ?: continue
            val role = message.optString("role")
            if (role == "assistant") {
                if (pendingCalls.isNotEmpty()) return FoldResult()
                assistants += index
                AgentConversationCodec.parseToolCalls(message).forEach {
                    pendingCalls += it.id
                    toolNames[it.id] = AgentToolGroupCatalog.target(it)?.name ?: it.name
                }
            } else if (role == "tool") {
                if (!pendingCalls.remove(message.optString("tool_call_id"))) return FoldResult()
            } else if (pendingCalls.isNotEmpty()) return FoldResult()
            if (pendingCalls.isEmpty() && messages.optJSONObject(index + 1)?.optString("role") != "tool") splits += index + 1
        }
        if (pendingCalls.isNotEmpty() || assistants.size <= PROTECTED_ASSISTANTS) return FoldResult()
        val protectedTailChars = contextWindow?.let {
            minOf(PROTECTED_TAIL_CHARS, (it.toLong() * 35L / 100L).toInt().coerceAtLeast(MIN_PROTECTED_TAIL_CHARS))
        } ?: PROTECTED_TAIL_CHARS
        var tailStart = messages.length()
        var tailChars = 0L
        while (tailStart > systemCount && tailChars < protectedTailChars) {
            tailStart--
            tailChars += messages.getJSONObject(tailStart).toString().length
        }
        // 同轮也可折叠：SignedToolContext.hasPendingResponse 前置拦截签名链，open 检查
        // 拒绝未闭合交换，splits 只取完整交换边界，因此不会拆开调用与兄弟工具结果。
        val bound = minOf(tailStart, assistants[assistants.size - PROTECTED_ASSISTANTS])
        val end = splits.lastOrNull { it <= bound } ?: return FoldResult()
        var changed = 0
        var savedTokens = 0L
        for (index in systemCount until end) {
            val message = messages.optJSONObject(index) ?: continue
            if (message.optString("role") != "tool") continue
            val content = message.opt("content") as? String ?: continue // Never rewrite image/structured provider blocks.
            if (content.length <= LARGE_OUTPUT_CHARS) continue
            val source = if (content.trimStart().startsWith('{')) runCatching { JSONObject(content) }.getOrNull() else null
            if (source?.optBoolean("older_tool_output_folded") == true) continue
            val toolName = toolNames[message.optString("tool_call_id")]
            val folded = foldedContent(content, toolName, source) ?: continue
            // appendMessage shares objects with the append-only transcript. Replace the
            // array slot with a copy; mutating message.content would also mutate journal.
            val copy = JSONObject()
            message.keys().forEach { key -> copy.put(key, message.opt(key)) }
            copy.put("content", folded)
            val saving = AgentTokenEstimator.json(message) - AgentTokenEstimator.json(copy)
            if (saving <= 0 || copy.toString().length >= message.toString().length) continue
            messages.put(index, copy)
            changed++
            savedTokens += saving
        }
        return FoldResult(changed, AgentTokenEstimator.bounded(savedTokens))
    }

    private fun foldedContent(content: String, toolName: String?, source: JSONObject?): String? {
        val envelope = JSONObject()
        envelopeKeys.forEach { key ->
            val value = source?.opt(key) ?: return@forEach
            if (value is JSONObject || value is JSONArray) return@forEach
            // Keep exact scalar metadata when bounded, not invented/truncated revisions.
            envelope.put(key, value)
            if (envelope.toString().length > 800) envelope.remove(key)
        }
        if (toolName == AgentToolSearchCatalog.SEARCH && source != null && !source.has("group")) {
            source.optJSONArray("matches")?.let { matches ->
                val groups = (0 until matches.length()).mapNotNull { index ->
                    (matches.optJSONObject(index)?.opt("group") as? String)?.takeIf(String::isNotBlank)
                }.distinct()
                if (groups.isNotEmpty()) envelope.put("groups", JSONArray(groups))
            }
        }
        envelope.put("older_tool_output_folded", true)
        val readFile = toolName == "read_file" || source?.optString("tool") == "read_file"
        val hint = when {
            toolName in AgentToolGroupCatalog.discoveryNames ->
                "已折叠工具组文档；可再次调用 tools_use_group 查看参数 schema"
            readFile ->
                "上下文压力下已裁剪旧文件输出；优先沿用已确认的证据继续任务，仅在关键代码确实缺失时按范围补查（offset_bytes/max_lines/max_bytes，续读带 expected_revision），不要从头重读"
            else -> "已折叠旧工具输出，需要细节时按范围查询"
        }
        val maxChars = if (readFile) MAX_READ_FILE_FOLDED_CHARS else MAX_FOLDED_CHARS
        // JSON escaping can expand quotes/control characters. Fit the serialized result,
        // not just the preview; the binary search is deterministic for identical input.
        var low = 0
        var high = if (readFile) 5_000 else 2_500
        while (low < high) {
            val size = (low + high + 1) / 2
            envelope.put("preview", preview(content, size, hint))
            if (envelope.toString().length <= maxChars) low = size else high = size - 1
        }
        return envelope.put("preview", preview(content, low, hint)).toString().takeIf { it.length <= maxChars }
    }

    private fun preview(text: String, size: Int, hint: String): String {
        var head = size / 2
        var tail = size - head
        if (head > 0 && text[head - 1].isHighSurrogate()) head--
        if (tail > 0 && text[text.length - tail].isLowSurrogate()) tail--
        return text.take(head) + "\n[... $hint；省略 ${text.length - head - tail} 字符 ...]\n" + text.takeLast(tail)
    }
}
