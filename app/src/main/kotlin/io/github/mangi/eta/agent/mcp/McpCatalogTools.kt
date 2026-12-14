package io.github.mangi.eta.agent.mcp

import io.github.mangi.eta.agent.model.catalog.AgentToolSchema
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * MCP 超限目录模式的纯逻辑：声明按需检索与调用两个元工具、执行内存检索分页及目标解析。
 *
 * 启用工具数超过 [McpRunSnapshot.DIRECT_TOOL_LIMIT] 时切入本模式，
 * 使 MCP 恒定只占 2 个工具槽位，避免触发 OpenAI / Gemini 的 128 工具数组上限。
 */
internal object McpCatalogTools {
    const val SEARCH_TOOL = "mcp_search_tools"
    const val CALL_TOOL = "mcp_call_tool"

    private const val DEFAULT_LIMIT = 10
    private const val MAX_LIMIT = 25
    private const val MAX_DESCRIPTION_SERVERS = 8
    private const val MAX_RESPONSE_BYTES = 48 * 1024
    private const val MAX_SINGLE_ENTRY_BYTES = 32 * 1024
    private const val MAX_DESCRIPTION_BYTES = 1_024
    private const val MAX_REPORTED_SERVERS = 32
    private const val MAX_AMBIGUOUS_CANDIDATES = 8
    private val QUERY_TOKEN_SPLIT = Regex("[\\s/_.:-]+")

    sealed interface Resolution {
        data class Matched(val tool: McpRunTool) : Resolution
        data class Ambiguous(val candidates: List<McpRunTool>) : Resolution
        data object NotFound : Resolution
    }

    fun isMetaTool(name: String): Boolean = name == SEARCH_TOOL || name == CALL_TOOL

    fun appendSchemas(snapshot: McpRunSnapshot, destination: JSONArray) {
        val summaries = snapshot.serverSummaries()
        val serverPreview = buildString {
            summaries.take(MAX_DESCRIPTION_SERVERS).forEachIndexed { index, (name, count) ->
                if (index > 0) append("、")
                val safeName = name.replace(Regex("[\\r\\n]+"), " ").trim().take(40)
                append(safeName).append("（").append(count).append(" 个）")
            }
            if (summaries.size > MAX_DESCRIPTION_SERVERS) {
                append(" 等 ").append(summaries.size).append(" 台服务器")
            }
        }
        destination.put(
            AgentToolSchema.function(
                name = SEARCH_TOOL,
                description = "检索本次会话已启用的 MCP 工具目录并获取参数 Schema。当前共启用 ${snapshot.tools.size} 个 MCP 工具" +
                    "（已按目录模式加载，包含：$serverPreview）。调用前先按关键词或服务器名搜索，再将返回的 tool 名传入 $CALL_TOOL 执行。",
                parameters = JSONObject()
                    .put("type", "object")
                    .put(
                        "properties",
                        JSONObject()
                            .put("query", prop("string", "可选关键词（空格分词），按服务器名、工具名或说明过滤；省略则按顺序列出。"))
                            .put("server", prop("string", "可选服务器名称，仅搜索指定 MCP 服务器的工具。"))
                            .put(
                                "limit",
                                prop("integer", "单次最多返回数量（1–$MAX_LIMIT，默认 $DEFAULT_LIMIT）。")
                                    .put("minimum", 1)
                                    .put("maximum", MAX_LIMIT),
                            )
                            .put("offset", prop("integer", "分页起始偏移，默认 0。").put("minimum", 0))
                            .put("include_schema", prop("boolean", "是否返回参数 input_schema，默认 true；仅浏览名称列表时可设 false。")),
                    ),
            ),
        )
        destination.put(
            AgentToolSchema.function(
                name = CALL_TOOL,
                description = "调用已启用的 MCP 工具。优先传入 $SEARCH_TOOL 返回的 tool 标识，arguments 按其 input_schema 填写。",
                parameters = JSONObject()
                    .put("type", "object")
                    .put(
                        "properties",
                        JSONObject()
                            .put("tool", prop("string", "$SEARCH_TOOL 返回的 tool 标识，或唯一的原始工具名。"))
                            .put("server", prop("string", "可选服务器名称，仅在传入原始工具名且跨服务器重名时用于消歧。"))
                            .put(
                                "arguments",
                                prop("object", "传给目标 MCP 工具的 JSON 参数对象；无参数时省略或传 {}。")
                                    .put("additionalProperties", true),
                            ),
                    )
                    .put("required", JSONArray().put("tool")),
            ),
        )
    }

    fun search(snapshot: McpRunSnapshot, args: JSONObject): JSONObject {
        val query = args.optString("query").trim()
        val serverFilter = args.optString("server").trim()
        val limit = args.optInt("limit", DEFAULT_LIMIT).coerceIn(1, MAX_LIMIT)
        val offset = args.optInt("offset", 0).coerceAtLeast(0)
        val includeSchema = args.optBoolean("include_schema", true)

        val byServer = if (serverFilter.isEmpty()) {
            snapshot.tools
        } else {
            snapshot.tools.filter { it.server.name.equals(serverFilter, ignoreCase = true) }
                .ifEmpty { snapshot.tools.filter { it.server.name.contains(serverFilter, ignoreCase = true) } }
        }
        val terms = query.split(QUERY_TOKEN_SPLIT)
            .filter(String::isNotEmpty)
            .map { it.lowercase(Locale.ROOT) }
        val normalizedQuery = query.lowercase(Locale.ROOT)
        val matched = if (terms.isEmpty()) {
            byServer
        } else {
            byServer
                .filter { tool ->
                    val haystack = "${tool.server.name}\n${tool.modelName}\n${tool.definition.name}\n" +
                        "${tool.definition.title}\n${tool.definition.description}"
                    val normalized = haystack.lowercase(Locale.ROOT)
                    terms.all(normalized::contains)
                }
                .sortedBy { tool ->
                    val rawName = tool.definition.name.lowercase(Locale.ROOT)
                    val modelName = tool.modelName.lowercase(Locale.ROOT)
                    when {
                        rawName == normalizedQuery || modelName == normalizedQuery -> 0
                        terms.all(rawName::contains) -> 1
                        else -> 2
                    }
                }
        }

        val toolsJson = JSONArray()
        var usedBytes = 0
        var truncatedByBudget = false
        for (tool in matched.drop(offset).take(limit)) {
            val entry = buildSearchEntry(tool, includeSchema)
            var entryBytes = entry.toString().toByteArray().size
            if (toolsJson.length() > 0 && usedBytes + entryBytes > MAX_RESPONSE_BYTES) {
                truncatedByBudget = true
                break
            }
            if (includeSchema && entryBytes > MAX_SINGLE_ENTRY_BYTES) {
                entry.remove("input_schema")
                entry.put("schema_omitted", true)
                entryBytes = entry.toString().toByteArray().size
            }
            toolsJson.put(entry)
            usedBytes += entryBytes
        }

        val returned = toolsJson.length()
        val hasMore = offset + returned < matched.size
        val serversJson = JSONArray().apply {
            snapshot.serverSummaries().take(MAX_REPORTED_SERVERS).forEach { (name, count) ->
                put(JSONObject().put("name", name).put("tools", count))
            }
        }
        return JSONObject()
            .put("ok", true)
            .put("total_enabled", snapshot.tools.size)
            .put("matched", matched.size)
            .put("offset", offset)
            .put("returned", returned)
            .put("has_more", hasMore)
            .put("servers", serversJson)
            .put("tools", toolsJson)
            .apply {
                if (hasMore) put("next_offset", offset + returned)
                if (truncatedByBudget) put("truncated", true)
            }
    }

    fun resolveTarget(
        snapshot: McpRunSnapshot,
        rawTool: String,
        serverFilter: String? = null,
    ): Resolution {
        val trimmed = rawTool.trim()
        if (trimmed.isEmpty()) return Resolution.NotFound
        snapshot.resolve(trimmed)?.let { return Resolution.Matched(it) }

        val normalizedServer = serverFilter?.trim()?.takeIf(String::isNotEmpty)
        val candidates = if (normalizedServer != null) {
            snapshot.tools.filter { it.server.name.equals(normalizedServer, ignoreCase = true) }
        } else {
            snapshot.tools
        }
        val byRawName = candidates.filter { it.definition.name == trimmed }
        if (byRawName.size == 1) return Resolution.Matched(byRawName.single())
        if (byRawName.size > 1) return Resolution.Ambiguous(byRawName)

        if (normalizedServer == null) {
            val qualified = snapshot.tools.filter { tool ->
                trimmed == "${tool.server.name}/${tool.definition.name}" ||
                    trimmed == "${tool.server.name}:${tool.definition.name}"
            }
            if (qualified.size == 1) return Resolution.Matched(qualified.single())
            if (qualified.size > 1) return Resolution.Ambiguous(qualified)
        }
        return Resolution.NotFound
    }

    fun ambiguousPayload(candidates: List<McpRunTool>): JSONObject =
        JSONObject()
            .put("ok", false)
            .put("code", "AMBIGUOUS_MCP_TOOL")
            .put("message", "多个 MCP 服务器存在同名工具，请使用精确 tool 标识或指定 server")
            .put(
                "candidates",
                JSONArray().apply {
                    candidates.take(MAX_AMBIGUOUS_CANDIDATES).forEach { candidate ->
                        put(JSONObject().put("tool", candidate.modelName).put("server", candidate.server.name))
                    }
                },
            )

    private fun buildSearchEntry(tool: McpRunTool, includeSchema: Boolean): JSONObject =
        JSONObject()
            .put("tool", tool.modelName)
            .put("server", tool.server.name)
            .put("name", tool.definition.name)
            .apply {
                tool.definition.title.trim().takeIf(String::isNotEmpty)?.let { put("title", it) }
                tool.definition.description.trim().takeIf(String::isNotEmpty)?.let {
                    put("description", it.takeUtf8Bytes(MAX_DESCRIPTION_BYTES))
                }
                tool.definition.readOnlyHint?.let { put("read_only", it) }
                if (includeSchema) {
                    put("input_schema", McpRunSnapshot.parseSchemaObject(tool.definition.inputSchemaJson))
                }
            }

    private fun prop(type: String, description: String): JSONObject =
        JSONObject().put("type", type).put("description", description)
}
