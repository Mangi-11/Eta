package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.imagegen.ImageGenToolCatalog
import io.github.mangi.eta.agent.mcp.McpCatalogTools
import io.github.mangi.eta.agent.model.catalog.AgentConversationToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentMindToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentToolSchema
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.scheduler.ScheduledTaskToolCatalog
import java.util.Locale
import kotlin.math.ln
import org.json.JSONArray
import org.json.JSONObject

/**
 * 面向单次会话的稳定工具载荷：
 * - 将高频核心工具保留为模型顶层直接声明（`directTools`）；
 * - 将低频、重型或外部扩展工具收敛到延迟目录（`deferredTools`），仅通过固定轻量的 [GATEWAY_TOOL_NAME] 暴露检索与调用入口；
 * - 顶层工具声明在会话内保持确定性顺序且不因检索或调用扩展工具而变动，确保全协议 Prompt Cache 持续命中。
 */
internal class AgentToolLoadout private constructor(
    val directTools: List<AgentToolDefinition>,
    val deferredTools: List<AgentToolDefinition>,
    val allTools: List<AgentToolDefinition>,
    private val directByName: Map<String, AgentToolDefinition>,
    private val deferredByName: Map<String, AgentToolDefinition>,
    private val deferredDomains: Map<String, String>,
) {
    val hasDeferredTools: Boolean get() = deferredTools.isNotEmpty()

    val directToolNames: Set<String> get() = directByName.keys

    val allToolNames: Set<String> get() = directByName.keys + deferredByName.keys

    fun isDeferred(name: String): Boolean = name in deferredByName

    fun findDeferred(name: String): AgentToolDefinition? = deferredByName[name]

    /**
     * 渲染 `<extended_tools>` 极简域索引（每域一行，无参数 Schema），供模型知晓可通过 [GATEWAY_TOOL_NAME] 触达的能力。
     */
    fun renderDeferredSummary(): String {
        if (deferredTools.isEmpty()) return ""
        val grouped = linkedMapOf<String, MutableList<AgentToolDefinition>>()
        for (tool in deferredTools) {
            val domain = deferredDomains[tool.name] ?: DOMAIN_OTHER
            grouped.getOrPut(domain) { mutableListOf() }.add(tool)
        }
        return buildString {
            appendLine("Additional tools available via `$GATEWAY_TOOL_NAME` (`action=\"search\"` for schemas, `action=\"call\"` to invoke):")
            for (domain in DOMAIN_ORDER) {
                val list = grouped.remove(domain) ?: continue
                appendDomainLine(domain, list)
            }
            for ((domain, list) in grouped) {
                appendDomainLine(domain, list)
            }
        }.trim()
    }

    private fun StringBuilder.appendDomainLine(
        domain: String,
        tools: List<AgentToolDefinition>,
    ) {
        val label = DOMAIN_LABELS[domain]
        if (domain == DOMAIN_MCP && tools.size > MAX_INLINE_MCP_NAMES) {
            appendLine("- $domain: ${tools.size} external MCP tools (search via $GATEWAY_TOOL_NAME(action=\"search\", domain=\"mcp\", query=...))")
            return
        }
        val names = tools.joinToString(", ") { it.name }
        if (label != null) {
            appendLine("- $domain: $names — $label")
        } else {
            appendLine("- $domain: $names")
        }
    }

    /** 模型误将延迟工具当作顶层工具直接调用时，返回带参数概览的可操作纠偏提示。 */
    fun directCallHint(toolName: String): String? {
        val tool = deferredByName[toolName] ?: return null
        val paramSummary = summarizeParameterNames(tool)
        val paramPart = if (paramSummary.isNotBlank()) " Parameters: $paramSummary." else ""
        return "Tool '$toolName' is in the extended catalog. Inspect its schema with $GATEWAY_TOOL_NAME(action=\"search\", names=[\"$toolName\"]) or invoke it via $GATEWAY_TOOL_NAME(action=\"call\", name=\"$toolName\", arguments={...}).$paramPart"
    }

    /**
     * 仅增不减地合并新发现能力：
     * - 新出现的直达工具追加到 `directTools` 末尾（`use_tool` 保持在原位或末尾，不打乱既有顺序）；
     * - 新出现的延迟工具只并入延迟表，不改动顶层工具数组，最大限度保护已有前缀缓存。
     */
    fun mergeAdditive(
        latestAllTools: List<AgentToolDefinition>,
        hasInstalledSkills: Boolean,
    ): AgentToolLoadout {
        val latest = build(latestAllTools, hasInstalledSkills = hasInstalledSkills)
        val nextDirect = directTools.toMutableList()
        val nextDirectNames = directByName.keys.toMutableSet()
        for (tool in latest.directTools) {
            if (tool.name !in nextDirectNames) {
                nextDirect += tool
                nextDirectNames += tool.name
            }
        }
        val nextDeferredMap = LinkedHashMap(deferredByName)
        val nextDeferredDomains = LinkedHashMap(deferredDomains)
        for (tool in latest.deferredTools) {
            if (tool.name !in nextDirectNames) {
                nextDeferredMap[tool.name] = tool
                nextDeferredDomains[tool.name] = latest.deferredDomains[tool.name] ?: classifyDomain(tool.name)
            }
        }
        if (nextDeferredMap.isNotEmpty() && GATEWAY_TOOL_NAME !in nextDirectNames) {
            val gateway = gatewayToolDefinition()
            nextDirect += gateway
            nextDirectNames += gateway.name
        }
        val mergedDirectByName = nextDirect.associateByTo(linkedMapOf()) { it.name }
        val mergedDeferred = nextDeferredMap.values.toList()
        val mergedAll = buildList {
            nextDirect.filterNot { it.name == GATEWAY_TOOL_NAME }.forEach(::add)
            addAll(mergedDeferred)
        }
        return AgentToolLoadout(
            directTools = nextDirect,
            deferredTools = mergedDeferred,
            allTools = mergedAll,
            directByName = mergedDirectByName,
            deferredByName = nextDeferredMap,
            deferredDomains = nextDeferredDomains,
        )
    }

    /** 执行 [GATEWAY_TOOL_NAME] 调用（`search` 内存检索，`call` 转发至统一执行管线）。 */
    fun executeGateway(
        call: AgentModelClient.ToolCall,
        delegate: (AgentModelClient.ToolCall) -> AgentModelClient.ToolResult,
    ): AgentModelClient.ToolResult {
        val args = runCatching { JSONObject(call.argumentsJson.ifBlank { "{}" }) }.getOrNull()
            ?: return errorResult("INVALID_ARGUMENTS", "$GATEWAY_TOOL_NAME arguments must be a valid JSON object")
        val action = args.optString("action").trim().lowercase(Locale.ROOT)
        return when (action) {
            "search", "list", "describe" -> AgentModelClient.ToolResult(searchDeferred(args).toString())
            "call", "execute" -> executeDeferredCall(call, args, delegate)
            "" -> errorResult("INVALID_ARGUMENTS", "Missing required parameter 'action' (expected: search, call)")
            else -> errorResult("INVALID_ARGUMENTS", "Unsupported action '$action' (expected: search, call)")
        }
    }

    fun searchDeferred(args: JSONObject): JSONObject {
        val requestedNames = buildList {
            val arr = args.optJSONArray("names")
            if (arr != null) {
                for (index in 0 until arr.length()) {
                    arr.optString(index).trim().takeIf(String::isNotEmpty)?.let(::add)
                }
            }
            args.optString("name").trim().takeIf(String::isNotEmpty)?.let(::add)
        }.distinct()
        val query = args.optString("query").trim()
        val domainFilter = args.optString("domain").trim().lowercase(Locale.ROOT)
        val limit = args.optInt("limit", DEFAULT_SEARCH_LIMIT).coerceIn(1, MAX_SEARCH_LIMIT)

        val matched: List<AgentToolDefinition> = when {
            requestedNames.isNotEmpty() -> requestedNames.mapNotNull { name ->
                deferredByName[name] ?: directByName[name]?.takeUnless { it.name == GATEWAY_TOOL_NAME }
            }
            else -> {
                val pool = if (domainFilter.isEmpty()) {
                    deferredTools
                } else {
                    deferredTools.filter { tool ->
                        val domain = deferredDomains[tool.name] ?: DOMAIN_OTHER
                        domain == domainFilter || domain.contains(domainFilter)
                    }
                }
                if (query.isEmpty()) {
                    pool.take(limit)
                } else {
                    rankByBm25(pool, query, domainFilter.isEmpty()).take(limit)
                }
            }
        }

        val toolsJson = JSONArray()
        var usedBytes = 0
        var truncated = false
        for (tool in matched) {
            val entry = JSONObject()
                .put("name", tool.name)
                .put("domain", deferredDomains[tool.name] ?: classifyDomain(tool.name))
                .put("description", tool.description)
                .put("parameters", tool.parametersObject())
            val entryBytes = entry.toString().toByteArray().size
            if (toolsJson.length() > 0 && usedBytes + entryBytes > MAX_SEARCH_RESPONSE_BYTES) {
                truncated = true
                break
            }
            toolsJson.put(entry)
            usedBytes += entryBytes
        }

        return JSONObject()
            .put("ok", true)
            .put("total_deferred", deferredTools.size)
            .put("returned", toolsJson.length())
            .put("tools", toolsJson)
            .apply {
                if (truncated) put("truncated", true)
                if (requestedNames.isNotEmpty()) {
                    val missing = requestedNames.filter { name ->
                        name !in deferredByName && (name !in directByName || name == GATEWAY_TOOL_NAME)
                    }
                    if (missing.isNotEmpty()) put("not_found", JSONArray(missing))
                }
            }
    }

    private fun executeDeferredCall(
        outerCall: AgentModelClient.ToolCall,
        args: JSONObject,
        delegate: (AgentModelClient.ToolCall) -> AgentModelClient.ToolResult,
    ): AgentModelClient.ToolResult {
        val targetName = args.optString("name").trim()
        if (targetName.isEmpty()) {
            return errorResult("INVALID_ARGUMENTS", "action=call requires parameter 'name'")
        }
        if (targetName == GATEWAY_TOOL_NAME) {
            return errorResult("INVALID_ARGUMENTS", "Cannot invoke $GATEWAY_TOOL_NAME recursively")
        }
        val target = deferredByName[targetName] ?: directByName[targetName]
        if (target == null) {
            val suggestions = rankByBm25(deferredTools, targetName, includeDomain = true)
                .take(3)
                .map { it.name }
            val hint = if (suggestions.isNotEmpty()) {
                " Similar tools: ${suggestions.joinToString(", ")}."
            } else {
                ""
            }
            return errorResult(
                "TOOL_NOT_AVAILABLE",
                "Extended tool '$targetName' is not available.$hint Use $GATEWAY_TOOL_NAME(action=\"search\") to find available tools.",
            )
        }
        val rawArgs = args.opt("arguments")
        val targetArgsJson = when (rawArgs) {
            null, JSONObject.NULL -> "{}"
            is JSONObject -> rawArgs.toString()
            is String -> {
                val trimmed = rawArgs.trim()
                if (trimmed.isEmpty()) {
                    "{}"
                } else {
                    val parsed = runCatching { JSONObject(trimmed) }.getOrNull()
                        ?: return errorResult("INVALID_ARGUMENTS", "'arguments' must be a valid JSON object")
                    parsed.toString()
                }
            }
            else -> return errorResult("INVALID_ARGUMENTS", "'arguments' must be a JSON object")
        }
        val innerCall = outerCall.copy(
            name = target.name,
            argumentsJson = targetArgsJson,
        )
        return delegate(innerCall)
    }

    private fun rankByBm25(
        pool: List<AgentToolDefinition>,
        query: String,
        includeDomain: Boolean,
    ): List<AgentToolDefinition> {
        val queryTerms = tokenize(query)
        if (queryTerms.isEmpty()) return pool
        val normalizedQuery = query.lowercase(Locale.ROOT)
        val docs = pool.map { tool ->
            val domain = deferredDomains[tool.name] ?: DOMAIN_OTHER
            val domainLabel = DOMAIN_LABELS[domain].orEmpty()
            val nameTokens = tokenize(tool.name)
            val textTokens = tokenize("${tool.description} ${extractParamText(tool)}")
            val domainTokens = if (includeDomain) tokenize("$domain $domainLabel") else emptyList()
            IndexedDoc(
                tool = tool,
                nameTokens = nameTokens,
                nameFreq = frequencyMap(nameTokens),
                textTokens = textTokens,
                textFreq = frequencyMap(textTokens),
                domainFreq = frequencyMap(domainTokens),
            )
        }
        val docCount = docs.size.coerceAtLeast(1)
        val avgTextLen = docs.map { it.textTokens.size }.average().coerceAtLeast(1.0)
        val uniqueQueryTerms = queryTerms.distinct()
        val idf = uniqueQueryTerms.associateWith { term ->
            val df = docs.count { doc ->
                term in doc.nameFreq || term in doc.textFreq || term in doc.domainFreq
            }
            ln((docCount - df + 0.5) / (df + 0.5) + 1.0)
        }

        val scored = docs.mapNotNull { doc ->
            val lowerName = doc.tool.name.lowercase(Locale.ROOT)
            val exactName = lowerName == normalizedQuery || lowerName.endsWith("__$normalizedQuery")
            var covered = 0
            var score = 0.0
            for (term in uniqueQueryTerms) {
                val termIdf = idf[term] ?: 0.0
                val nameTf = doc.nameFreq[term] ?: 0
                val textTf = doc.textFreq[term] ?: 0
                val domainTf = doc.domainFreq[term] ?: 0
                if (nameTf > 0 || textTf > 0 || domainTf > 0) {
                    covered += 1
                }
                if (nameTf > 0) {
                    val tfScore = (nameTf * (BM25_K1 + 1.0)) / (nameTf + BM25_K1)
                    score += NAME_WEIGHT * termIdf * tfScore
                }
                if (textTf > 0) {
                    val norm = 1.0 - BM25_B + BM25_B * (doc.textTokens.size / avgTextLen)
                    val tfScore = (textTf * (BM25_K1 + 1.0)) / (textTf + BM25_K1 * norm)
                    score += TEXT_WEIGHT * termIdf * tfScore
                }
                if (domainTf > 0) {
                    val tfScore = (domainTf * (BM25_K1 + 1.0)) / (domainTf + BM25_K1)
                    score += DOMAIN_WEIGHT * termIdf * tfScore
                }
            }
            if (!exactName && covered == 0) return@mapNotNull null
            ScoredDoc(doc.tool, exactName, covered, score)
        }
        return scored
            .sortedWith(
                compareByDescending<ScoredDoc> { it.exactName }
                    .thenByDescending { it.covered }
                    .thenByDescending { it.score }
                    .thenBy { it.tool.name },
            )
            .map { it.tool }
    }

    private data class IndexedDoc(
        val tool: AgentToolDefinition,
        val nameTokens: List<String>,
        val nameFreq: Map<String, Int>,
        val textTokens: List<String>,
        val textFreq: Map<String, Int>,
        val domainFreq: Map<String, Int>,
    )

    private data class ScoredDoc(
        val tool: AgentToolDefinition,
        val exactName: Boolean,
        val covered: Int,
        val score: Double,
    )

    companion object {
        const val GATEWAY_TOOL_NAME = "use_tool"

        private const val DEFAULT_SEARCH_LIMIT = 6
        private const val MAX_SEARCH_LIMIT = 20
        private const val MAX_SEARCH_RESPONSE_BYTES = 40 * 1024
        private const val MAX_INLINE_MCP_NAMES = 8
        private const val BM25_K1 = 1.2
        private const val BM25_B = 0.75
        private const val NAME_WEIGHT = 3.0
        private const val TEXT_WEIGHT = 1.0
        private const val DOMAIN_WEIGHT = 0.6

        private const val DOMAIN_BROWSER = "browser"
        private const val DOMAIN_SCHEDULER = "scheduler"
        private const val DOMAIN_MIND = "mind"
        private const val DOMAIN_SKILLS = "skills"
        private const val DOMAIN_FILES = "files"
        private const val DOMAIN_TERMINAL = "terminal"
        private const val DOMAIN_DEVICE = "device"
        private const val DOMAIN_APP_FUNCTIONS = "app_functions"
        private const val DOMAIN_HISTORY = "history"
        private const val DOMAIN_IMAGE = "image"
        private const val DOMAIN_MCP = "mcp"
        private const val DOMAIN_OTHER = "other"

        private val DOMAIN_ORDER = listOf(
            DOMAIN_BROWSER,
            DOMAIN_APP_FUNCTIONS,
            DOMAIN_MIND,
            DOMAIN_SCHEDULER,
            DOMAIN_SKILLS,
            DOMAIN_FILES,
            DOMAIN_TERMINAL,
            DOMAIN_DEVICE,
            DOMAIN_HISTORY,
            DOMAIN_IMAGE,
            DOMAIN_MCP,
            DOMAIN_OTHER,
        )

        private val DOMAIN_LABELS = mapOf(
            DOMAIN_BROWSER to "built-in browser interaction, JS pages, and screenshots",
            DOMAIN_APP_FUNCTIONS to "discover and invoke Android AppFunctions",
            DOMAIN_MIND to "proactive follow-ups, rapport preferences, and research briefs",
            DOMAIN_SCHEDULER to "manage scheduled tasks",
            DOMAIN_SKILLS to "list skills, read skill resources, and install from GitHub",
            DOMAIN_FILES to "directory listing, stat, glob, and literal content grep",
            DOMAIN_TERMINAL to "background jobs and persistent daemons",
            DOMAIN_DEVICE to "app search, clipboard, system panels, and bill summaries",
            DOMAIN_HISTORY to "read archived or compacted conversation history",
            DOMAIN_IMAGE to "image generation and editing",
            DOMAIN_MCP to "external MCP server tools",
        )

        /** 默认收口到延迟目录的低频或重型内置工具。 */
        private val BUILTIN_DEFERRED_TOOL_NAMES: Set<String> = setOf(
            "browser_use",
            ScheduledTaskToolCatalog.TOOL_MANAGE,
            AgentMindToolCatalog.READ,
            AgentMindToolCatalog.UPDATE,
            AgentMindToolCatalog.WRITE_BRIEF,
            AgentMindToolCatalog.FORGET,
            "skills_list",
            "skills_read_resource",
            "skills_list_curated",
            "skills_inspect_github",
            "skills_install_from_github",
            "stat_file",
            "list_directory",
            "glob_files",
            "grep_files",
            "terminal_job",
            "terminal_daemon",
            "search_apps",
            "set_clipboard",
            "get_clipboard",
            "open_system_panel",
            "summarize_bills",
            "app_functions",
            AgentConversationToolCatalog.READ_HISTORY,
            ImageGenToolCatalog.TOOL_NAME,
        )

        fun build(
            allTools: List<AgentToolDefinition>,
            hasInstalledSkills: Boolean = false,
        ): AgentToolLoadout {
            if (allTools.isEmpty()) {
                return AgentToolLoadout(
                    directTools = emptyList(),
                    deferredTools = emptyList(),
                    allTools = emptyList(),
                    directByName = emptyMap(),
                    deferredByName = emptyMap(),
                    deferredDomains = emptyMap(),
                )
            }
            val deduped = linkedMapOf<String, AgentToolDefinition>()
            for (tool in allTools) {
                if (tool.name !in deduped) {
                    deduped[tool.name] = tool
                }
            }
            val direct = mutableListOf<AgentToolDefinition>()
            val deferred = mutableListOf<AgentToolDefinition>()
            val deferredDomains = linkedMapOf<String, String>()
            for (tool in deduped.values) {
                if (tool.name == GATEWAY_TOOL_NAME) continue
                if (shouldDefer(tool.name, hasInstalledSkills)) {
                    deferred += tool
                    deferredDomains[tool.name] = classifyDomain(tool.name)
                } else {
                    direct += tool
                }
            }
            if (deferred.isNotEmpty()) {
                direct += gatewayToolDefinition()
            }
            return AgentToolLoadout(
                directTools = direct,
                deferredTools = deferred,
                allTools = deduped.values.toList(),
                directByName = direct.associateByTo(linkedMapOf()) { it.name },
                deferredByName = deferred.associateByTo(linkedMapOf()) { it.name },
                deferredDomains = deferredDomains,
            )
        }

        /** 解析外层 `use_tool(action="call")` 指向的内部工具名与参数，供 UI 轨迹格式化与安全护栏透明复用。 */
        fun unwrapCall(argumentsJson: String): Pair<String, String>? {
            val args = runCatching { JSONObject(argumentsJson.ifBlank { "{}" }) }.getOrNull() ?: return null
            val action = args.optString("action").trim().lowercase(Locale.ROOT)
            if (action != "call" && action != "execute") return null
            val targetName = args.optString("name").trim()
            if (targetName.isEmpty()) return null
            val rawArgs = args.opt("arguments")
            val targetArgs = when (rawArgs) {
                null, JSONObject.NULL -> "{}"
                is JSONObject -> rawArgs.toString()
                is String -> rawArgs.trim().ifEmpty { "{}" }
                else -> "{}"
            }
            return targetName to targetArgs
        }

        private fun shouldDefer(name: String, hasInstalledSkills: Boolean): Boolean {
            if (name == "skills_read") return !hasInstalledSkills
            if (name in BUILTIN_DEFERRED_TOOL_NAMES) return true
            if (name.startsWith("mcp_") || McpCatalogTools.isMetaTool(name)) return true
            return false
        }

        private fun classifyDomain(name: String): String = when {
            name == "browser_use" -> DOMAIN_BROWSER
            name == ScheduledTaskToolCatalog.TOOL_MANAGE -> DOMAIN_SCHEDULER
            name in AgentMindToolCatalog.names -> DOMAIN_MIND
            name.startsWith("skills_") -> DOMAIN_SKILLS
            name in setOf("stat_file", "list_directory", "glob_files", "grep_files") -> DOMAIN_FILES
            name in setOf("terminal_job", "terminal_daemon") -> DOMAIN_TERMINAL
            name == "app_functions" -> DOMAIN_APP_FUNCTIONS
            name == AgentConversationToolCatalog.READ_HISTORY -> DOMAIN_HISTORY
            name == ImageGenToolCatalog.TOOL_NAME -> DOMAIN_IMAGE
            name.startsWith("mcp_") || McpCatalogTools.isMetaTool(name) -> DOMAIN_MCP
            name in setOf("search_apps", "set_clipboard", "get_clipboard", "open_system_panel", "summarize_bills") ->
                DOMAIN_DEVICE
            else -> DOMAIN_OTHER
        }

        /** 固定不变的扩展工具网关 Schema：不嵌入动态工具名列表，保证顶层工具前缀跨轮稳定命中缓存。 */
        fun gatewayToolDefinition(): AgentToolDefinition = AgentToolDefinition.of(
            name = GATEWAY_TOOL_NAME,
            description = "Search and invoke tools in the extended catalog (listed in <extended_tools>). " +
                "Use action=\"search\" to inspect parameter schemas, or action=\"call\" directly when you already know the tool name and arguments.",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "action",
                            JSONObject()
                                .put("type", "string")
                                .put("enum", JSONArray(listOf("search", "call")))
                                .put("description", "search: find tools and return parameter schemas; call: invoke a tool."),
                        )
                        .put(
                            "query",
                            JSONObject()
                                .put("type", "string")
                                .put("description", "Optional keywords for search, ranked by name, domain, and description."),
                        )
                        .put(
                            "domain",
                            JSONObject()
                                .put("type", "string")
                                .put("description", "Optional domain filter for search (e.g. browser, mind, skills, scheduler, files, terminal, device, history, app_functions, image, mcp)."),
                        )
                        .put(
                            "names",
                            JSONObject()
                                .put("type", "array")
                                .put("items", JSONObject().put("type", "string"))
                                .put("description", "Optional exact tool names for search to fetch their full schemas."),
                        )
                        .put(
                            "limit",
                            JSONObject()
                                .put("type", "integer")
                                .put("minimum", 1)
                                .put("maximum", MAX_SEARCH_LIMIT)
                                .put("description", "Max tools to return for search (default $DEFAULT_SEARCH_LIMIT)."),
                        )
                        .put(
                            "name",
                            JSONObject()
                                .put("type", "string")
                                .put("description", "Required for call: exact name of the extended tool."),
                        )
                        .put(
                            "arguments",
                            JSONObject()
                                .put("type", "object")
                                .put("additionalProperties", true)
                                .put("description", "JSON arguments object for the target tool; omit or pass {} if none."),
                        ),
                )
                .put("required", JSONArray().put("action")),
        )

        private fun summarizeParameterNames(tool: AgentToolDefinition): String {
            val schema = runCatching { tool.parametersObject() }.getOrNull() ?: return ""
            val props = schema.optJSONObject("properties") ?: return ""
            val required = hashSetOf<String>()
            val reqArr = schema.optJSONArray("required")
            if (reqArr != null) {
                for (i in 0 until reqArr.length()) {
                    reqArr.optString(i).takeIf(String::isNotBlank)?.let(required::add)
                }
            }
            val names = mutableListOf<String>()
            val keys = props.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                names += if (key in required) "$key*" else key
            }
            return names.take(12).joinToString(", ").let { summary ->
                if (names.size > 12) "$summary (+${names.size - 12} more)" else summary
            }
        }

        private fun extractParamText(tool: AgentToolDefinition): String {
            val schema = runCatching { tool.parametersObject() }.getOrNull() ?: return ""
            val props = schema.optJSONObject("properties") ?: return ""
            return buildString {
                val keys = props.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    append(' ').append(key)
                    val propObj = props.optJSONObject(key) ?: continue
                    val desc = propObj.optString("description")
                    if (desc.isNotBlank()) append(' ').append(desc)
                    val enumArr = propObj.optJSONArray("enum")
                    if (enumArr != null) {
                        for (i in 0 until enumArr.length()) {
                            append(' ').append(enumArr.optString(i))
                        }
                    }
                }
            }
        }

        private fun tokenize(text: String): List<String> {
            if (text.isBlank()) return emptyList()
            val out = mutableListOf<String>()
            val asciiBuf = StringBuilder()
            val cjkBuf = StringBuilder()
            fun flushAscii() {
                if (asciiBuf.isEmpty()) return
                val raw = asciiBuf.toString()
                asciiBuf.setLength(0)
                // 拆分 camelCase / PascalCase，并保留小写词项。
                val split = raw.replace(CAMEL_BOUNDARY, "$1 $2").lowercase(Locale.ROOT)
                split.split(' ').forEach { part ->
                    if (part.isNotEmpty() && part !in STOP_WORDS) out += part
                }
            }
            fun flushCjk() {
                if (cjkBuf.isEmpty()) return
                val seq = cjkBuf.toString()
                cjkBuf.setLength(0)
                if (seq.length == 1) {
                    out += seq
                } else {
                    for (i in seq.indices) {
                        out += seq[i].toString()
                        if (i + 1 < seq.length) {
                            out += seq.substring(i, i + 2)
                        }
                    }
                }
            }
            for (ch in text) {
                when {
                    ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' -> {
                        flushCjk()
                        asciiBuf.append(ch)
                    }
                    isCjk(ch) -> {
                        flushAscii()
                        cjkBuf.append(ch)
                    }
                    else -> {
                        flushAscii()
                        flushCjk()
                    }
                }
            }
            flushAscii()
            flushCjk()
            return out
        }

        private fun isCjk(ch: Char): Boolean {
            val code = ch.code
            return code in 0x4E00..0x9FFF || code in 0x3400..0x4DBF
        }

        private fun frequencyMap(tokens: List<String>): Map<String, Int> {
            if (tokens.isEmpty()) return emptyMap()
            val map = hashMapOf<String, Int>()
            for (token in tokens) {
                map[token] = (map[token] ?: 0) + 1
            }
            return map
        }

        private fun errorResult(code: String, message: String): AgentModelClient.ToolResult =
            AgentModelClient.ToolResult(
                JSONObject()
                    .put("ok", false)
                    .put("code", code)
                    .put("message", message)
                    .toString(),
            )

        private val CAMEL_BOUNDARY = Regex("([a-z0-9])([A-Z])")
        private val STOP_WORDS = setOf(
            "the", "a", "an", "and", "or", "for", "to", "of", "in", "on", "by", "with", "is", "are", "be",
        )
    }
}
