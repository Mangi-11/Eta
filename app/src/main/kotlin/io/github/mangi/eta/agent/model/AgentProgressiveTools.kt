package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.model.catalog.AgentRecipeToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentToolDirectory
import io.github.mangi.eta.agent.model.catalog.AgentToolGroup
import io.github.mangi.eta.agent.model.catalog.AgentToolGroupCatalog
import io.github.mangi.eta.agent.model.catalog.AgentToolGroups
import io.github.mangi.eta.agent.model.catalog.AgentToolSearch
import io.github.mangi.eta.agent.model.catalog.AgentToolSearchCatalog
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.imagegen.ImageGenToolCatalog
import io.github.mangi.eta.agent.tool.AgentToolNaming
import io.github.mangi.eta.data.model.ToolRecipeConstants
import io.github.mangi.eta.config.Prefs
import org.json.JSONArray
import org.json.JSONObject

/** 从运行目录投影原生工具。打开组只改变转发权限与结果，不改写请求前缀。 */
internal class AgentProgressiveTools(
    mode: String,
    dynamicGroups: List<AgentToolGroup>,
    private val nativeGroups: Set<String>,
    initialOpened: Set<String>,
    private val liveRecipeSchema: ((String) -> JSONObject?)? = null,
) {
    private val searchEnabled = mode == Prefs.Keys.TOOL_LOADING_MODE_SEARCH
    private val progressive = mode != Prefs.Keys.TOOL_LOADING_MODE_OFF
    private var dynamicGroups = dynamicGroups
    private val opened = initialOpened.toMutableSet()
    private val authoredRounds = mutableMapOf<String, Int>()
    private var published = emptySet<String>()
    private var deferred = emptyMap<String, JSONObject>()
    private var native = emptyMap<String, JSONObject>()
    private var availableGroups = emptyMap<String, AgentToolGroup>()

    fun project(
        full: JSONArray,
        frozenTools: JSONArray? = null,
        dynamicGroups: List<AgentToolGroup> = this.dynamicGroups,
    ): JSONArray {
        this.dynamicGroups = dynamicGroups
        val groups = if (progressive) (AgentToolGroups.deferredGroups + dynamicGroups)
            .filter { it.deferredByDefault && it.id !in nativeGroups }.associateBy { it.id } else emptyMap()
        val schemas = AgentToolDirectory.schemas(full).filterKeys { it !in AgentToolGroupCatalog.names }
        deferred = schemas.filterKeys { it !in ImageGenToolCatalog.names && groupOf(it) in groups }
        native = schemas.filterKeys { it !in deferred }
        availableGroups = groups.values.mapNotNull { group ->
            val names = group.toolNames.filterTo(linkedSetOf(), deferred::containsKey)
            if (names.isEmpty()) return@mapNotNull null
            if (group.id.startsWith(ToolRecipeConstants.GROUP_PREFIX) && names != group.toolNames) {
                group.copy(summary = AgentToolGroups.recipeSummary(group.label, names), toolNames = names)
            } else group
        }.associateBy { it.id }

        val tools = frozenTools ?: JSONArray().also { projected ->
            native.values.forEach(projected::put)
            val authoringAvailable = liveRecipeSchema != null && AgentRecipeToolCatalog.AUTHOR_TOOL in schemas
            // These entry points can only discover or forward to schemas from the filtered directory.
            if (availableGroups.isNotEmpty()) {
                projected.put(AgentToolGroupCatalog.useGroupSchema(availableGroups.keys))
                if (searchEnabled) projected.put(AgentToolSearchCatalog.schema())
            }
            if (availableGroups.isNotEmpty() || authoringAvailable) {
                projected.put(AgentToolGroupCatalog.toolCallSchema(authoringAvailable, authoringOnly = !progressive))
            }
        }
        usePublishedTools(tools)
        return tools
    }

    fun usePublishedTools(tools: JSONArray) {
        published = AgentToolDirectory.schemas(tools).keys
        native = native.filterKeys { it in published }
    }

    fun indexMessage(): String? =
        if (AgentToolGroupCatalog.USE_GROUP in published && AgentToolGroupCatalog.CALL in published) {
            AgentToolGroups.indexMessage(availableGroups.values.toList(), AgentToolSearchCatalog.SEARCH in published)
        } else null

    private fun groupOf(name: String): String? = AgentToolGroups.groupOfTool(name, dynamicGroups)

    fun execute(
        call: AgentModelClient.ToolCall,
        dispatch: (AgentModelClient.ToolCall) -> AgentModelClient.ToolResult,
    ): AgentModelClient.ToolResult {
        if (call.name in AgentToolGroupCatalog.names && call.name !in published) {
            return result(error("TOOL_NOT_AVAILABLE", "This tool is unavailable in the current directory."))
        }
        return when (call.name) {
            AgentToolGroupCatalog.USE_GROUP -> discover(call, ::openGroup)
            AgentToolSearchCatalog.SEARCH -> if (searchEnabled) discover(call, ::search)
                else result(error("TOOL_NOT_AVAILABLE", "Tool search is disabled for this run."))
            AgentToolGroupCatalog.CALL -> {
                val target = AgentToolGroupCatalog.target(call)
                if (target == null) {
                    result(error("INVALID_TOOL_ARGUMENTS", "Provide a tool name and an arguments object."))
                } else {
                    val authoredRound = authoredRounds[target.name]
                    val schema = if (authoredRound != null) {
                        if (target.round > authoredRound) liveRecipeSchema?.invoke(target.name) else null
                    } else {
                        deferred[target.name]?.takeIf { groupOf(target.name) in opened }
                            ?: native[target.name]?.takeIf { progressive && target.name !in ImageGenToolCatalog.names }
                    }
                    if (schema == null) {
                        val message = if (target.name in ImageGenToolCatalog.names && target.name in native) {
                            "Call generate_image directly using its native declaration."
                        } else "Use a currently loaded tool. A newly saved recipe is available starting on the next turn."
                        result(error("TOOL_NOT_AVAILABLE", message))
                    } else {
                        val invalid = invalidArguments(schema, JSONObject(target.argumentsJson))
                        if (invalid == null) dispatchAndRecord(target, dispatch)
                        else result(error("INVALID_TOOL_ARGUMENTS", invalid))
                    }
                }
            }
            in authoredRounds -> result(error("TOOL_NOT_AVAILABLE", "Call the updated recipe with tool_call on the next turn."))
            else -> dispatchAndRecord(call, dispatch)
        }
    }

    private fun dispatchAndRecord(
        call: AgentModelClient.ToolCall,
        dispatch: (AgentModelClient.ToolCall) -> AgentModelClient.ToolResult,
    ): AgentModelClient.ToolResult = dispatch(call).also { response ->
        if (call.name != AgentRecipeToolCatalog.AUTHOR_TOOL || liveRecipeSchema == null) return@also
        val json = runCatching { JSONObject(response.content) }.getOrNull() ?: return@also
        if (json.optBoolean("ok") && json.optString("action") in setOf("create", "update")) {
            val name = json.optString("tool_name")
            if (name.startsWith(ToolRecipeConstants.TOOL_PREFIX)) authoredRounds[name] = call.round
        }
    }

    private fun invalidArguments(schema: JSONObject, arguments: JSONObject): String? {
        val parameters = schema.getJSONObject("function").optJSONObject("parameters") ?: return null
        val required = parameters.optJSONArray("required")
        if (required != null) {
            for (index in 0 until required.length()) {
                val name = required.optString(index)
                if (arguments.isNull(name)) return "Missing required argument: $name."
            }
        }
        val properties = parameters.optJSONObject("properties") ?: return null
        for (name in arguments.keys()) {
            val value = arguments.opt(name)
            val type = properties.optJSONObject(name)?.optString("type")
            val valid = when (type) {
                "object" -> value is JSONObject
                "array" -> value is JSONArray
                "string" -> value is String
                "boolean" -> value is Boolean
                "number" -> value is Number
                "integer" -> value is Number && value.toDouble() % 1.0 == 0.0
                else -> true
            }
            if (!valid) return "Argument $name must have type $type."
        }
        return null
    }

    private fun discover(call: AgentModelClient.ToolCall, action: (JSONObject) -> JSONObject): AgentModelClient.ToolResult {
        val args = runCatching { JSONObject(call.argumentsJson) }.getOrNull()
            ?: return result(error("INVALID_TOOL_ARGUMENTS", "Provide a JSON arguments object."))
        return result(action(args))
    }

    private fun openGroup(args: JSONObject): JSONObject {
        val requested = args.opt("group") as? String
        val group = AgentToolGroups.resolveGroup(requested, availableGroups.values)
            ?: return error("UNKNOWN_TOOL_GROUP", "Choose a group from the deferred tool index.")
                .put("requested", requested).put("available_groups", JSONArray(availableGroups.keys))
        val names = group.toolNames.filterTo(linkedSetOf(), deferred::containsKey)
        opened += group.id
        return AgentToolGroupCatalog.result(group, names, docs(names))
    }

    private fun search(args: JSONObject): JSONObject {
        val query = (args.opt("query") as? String)?.trim()?.takeIf(String::isNotEmpty)
            ?: return error("INVALID_QUERY", "Provide a non-empty tool search query.")
        val candidates = deferred.map { (name, schema) ->
            val group = availableGroups.getValue(checkNotNull(groupOf(name)))
            AgentToolSearch.Candidate(
                name = name,
                description = schema.getJSONObject("function").optString("description"),
                searchHint = (listOf(AgentToolNaming.face(name).label, group.label) + group.aliases).joinToString(" "),
                mcp = group.id.startsWith("mcp:"),
                groupId = group.id,
            )
        }
        val hits = AgentToolSearch.search(query, candidates, args.optInt("max_results", AgentToolSearch.DEFAULT_RESULTS).coerceIn(1, 20))
        if (hits.isEmpty()) return error("NO_MATCHING_TOOLS", "Try a different keyword or open a group from the index.")
            .put("available_groups", JSONArray(availableGroups.keys))
        opened += hits.map { it.groupId }
        return AgentToolSearchCatalog.result(hits, availableGroups, docs(hits.map { it.name }))
    }

    private fun docs(names: Collection<String>) =
        JSONArray(names.map { deferred.getValue(it).getJSONObject("function") })

    private fun result(json: JSONObject) = AgentModelClient.ToolResult(json.toString())

    private fun error(code: String, message: String) =
        JSONObject().put("ok", false).put("code", code).put("message", message)
}
