package io.github.mangi.eta.agent.model.catalog

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import org.json.JSONArray
import org.json.JSONObject

internal object AgentToolGroupCatalog {
    const val USE_GROUP = "tools_use_group"
    const val CALL = "tool_call"
    val discoveryNames = setOf(USE_GROUP, AgentToolSearchCatalog.SEARCH)
    val names = discoveryNames + CALL

    fun useGroupSchema(groupIds: Collection<String>): JSONObject = AgentToolSchema.function(
        USE_GROUP,
        "Load a deferred group from the index. The result lists the available tools and their parameters for tool_call.",
        JSONObject().put("type", "object")
            .put("properties", JSONObject().put("group", JSONObject().put("type", "string").apply {
                if (groupIds.isNotEmpty()) put("enum", JSONArray(groupIds))
            }))
            .put("required", JSONArray().put("group")).put("additionalProperties", false),
    )

    fun toolCallSchema(authoringAvailable: Boolean, authoringOnly: Boolean = false): JSONObject = AgentToolSchema.function(
        CALL,
        buildString {
            if (!authoringOnly) {
                append("Call a published tool or use the name and arguments in a tools_use_group or tools_search result.")
            }
            if (authoringAvailable) {
                if (isNotEmpty()) append(' ')
                append("Starting on the next turn after eta_author_tool creates or updates a recipe, call it here ")
                append("with the recipe_<name> and parameters returned by that tool.")
            }
        },
        JSONObject().put("type", "object")
            .put("properties", JSONObject()
                .put("name", JSONObject().put("type", "string"))
                .put("arguments", JSONObject().put("type", "object")))
            .put("required", JSONArray().put("name"))
            .put("additionalProperties", false),
    )

    fun result(group: AgentToolGroup, names: Set<String>, docs: JSONArray): JSONObject =
        JSONObject().put("ok", true).put("group", group.id).put("tools", JSONArray(names))
            .put("tool_docs", docs).put("available", "now").put("call_via", CALL).apply {
                AgentToolGroups.groupUsage(group.id)?.let { put("usage", it) }
            }

    fun target(call: AgentModelClient.ToolCall): AgentModelClient.ToolCall? {
        if (call.name != CALL) return null
        val args = runCatching { JSONObject(call.argumentsJson) }.getOrNull() ?: return null
        val name = (args.opt("name") as? String)?.takeIf(String::isNotBlank) ?: return null
        val values = if (args.has("arguments")) args.optJSONObject("arguments") ?: return null else JSONObject()
        return call.copy(name = name, argumentsJson = values.toString())
    }
}
