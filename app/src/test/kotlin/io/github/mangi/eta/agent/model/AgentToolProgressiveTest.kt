package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.model.catalog.AgentTerminalToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentToolDirectory
import io.github.mangi.eta.agent.model.catalog.AgentToolGroupCatalog
import io.github.mangi.eta.agent.model.catalog.AgentToolSchema
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.config.Prefs
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class AgentToolProgressiveTest {
    @Test
    fun groupEnumMatchesAvailableGroupsAndUnknownGroupEchoesRawInput() {
        val progressive = progressive()
        val full = JSONArray().put(schema("fetch_url")).put(schema("tap"))
        val projected = progressive.project(full)
        val group = AgentToolDirectory.schemas(projected).getValue(AgentToolGroupCatalog.USE_GROUP)
            .getJSONObject("function").getJSONObject("parameters").getJSONObject("properties").getJSONObject("group")
        val expected = """["screen","web"]"""
        assertEquals(expected, group.getJSONArray("enum").toString())

        fun open(args: String) = JSONObject(progressive.execute(
            AgentModelClient.ToolCall("open", AgentToolGroupCatalog.USE_GROUP, args),
        ) { error("Group discovery must stay local") }.content)
        val unknown = open("""{"group":" Web "}""")
        assertEquals("UNKNOWN_TOOL_GROUP", unknown.getString("code"))
        assertEquals(" Web ", unknown.getString("requested"))
        assertEquals(expected, unknown.getJSONArray("available_groups").toString())
        assertFalse(open("""{"group":42}""").has("requested"))

        assertEquals("web", open("""{"group":"web"}""").getString("group"))
        assertEquals(projected.toString(), progressive.project(full).toString())
    }

    @Test
    fun callForwardsNativeToolsWithValidationAndRejectsUnavailableTargets() {
        val progressive = progressive(nativeGroups = setOf("terminal"))
        val full = JSONArray().also(AgentTerminalToolCatalog::appendTo).put(schema("fetch_url"))
            .put(schema("recipe_disabled"))
        AgentToolGroupCatalog.names.forEach { full.put(schema(it)) }
        progressive.project(full)

        val dispatched = mutableListOf<AgentModelClient.ToolCall>()
        fun call(name: String, arguments: JSONObject = JSONObject()): JSONObject = JSONObject(progressive.execute(
            AgentModelClient.ToolCall("call", AgentToolGroupCatalog.CALL,
                JSONObject().put("name", name).put("arguments", arguments).toString(), round = 2),
        ) { target ->
            dispatched += target
            AgentModelClient.ToolResult("""{"ok":true}""")
        }.content)

        assertEquals(true, call("terminal", JSONObject().put("command", "pwd")).getBoolean("ok"))
        assertEquals("INVALID_TOOL_ARGUMENTS", call("terminal", JSONObject().put("command", 42)).getString("code"))
        for (name in AgentToolGroupCatalog.names + setOf("fetch_url", "recipe_disabled", "unknown")) {
            assertEquals(name, "TOOL_NOT_AVAILABLE", call(name).getString("code"))
        }
        assertEquals(AgentModelClient.ToolCall("call", "terminal", """{"command":"pwd"}""", round = 2), dispatched.single())
    }

    @Test
    fun reusedPrefixPublishesAndForwardsOnlyItsNativeTools() {
        val progressive = progressive()
        val frozen = progressive.project(JSONArray().put(schema("get_current_context")).put(schema("fetch_url")))
        val current = JSONArray().put(schema("get_current_context")).put(schema("search_apps")).put(schema("fetch_url"))
        assertEquals(frozen.toString(), progressive.project(current, frozen).toString())
        val result = progressive.execute(AgentModelClient.ToolCall(
            "call", AgentToolGroupCatalog.CALL, """{"name":"search_apps"}""",
        )) { error("Unpublished native tool was called") }
        assertEquals("TOOL_NOT_AVAILABLE", JSONObject(result.content).getString("code"))
    }

    private fun progressive(nativeGroups: Set<String> = emptySet()) = AgentProgressiveTools(
        Prefs.Keys.TOOL_LOADING_MODE_SEARCH, emptyList(), nativeGroups, emptySet(), recipeSchema = { null },
    )

    private fun schema(name: String) = AgentToolSchema.function(name, name, JSONObject().put("type", "object"))
}
