package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.model.catalog.AgentTerminalToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentRecipeToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentToolGroup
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

    @Test
    fun existingRecipesNeedDiscoveryButSuccessfulAuthoringUsesLiveSchemaOnNextTurn() {
        val name = "recipe_fixture"
        val created = "recipe_new_fixture"
        val group = AgentToolGroup("recipe:default", "Fixtures", setOf(name))
        val live = mutableMapOf(
            name to schema(name),
            created to schema(created),
        )
        val projection = AgentProgressiveTools(
            Prefs.Keys.TOOL_LOADING_MODE_GROUP, listOf(group), setOf("extensions"), emptySet(),
            liveRecipeSchema = live::get,
        )
        val directory = JSONArray().put(schema(name)).put(schema(AgentRecipeToolCatalog.AUTHOR_TOOL))
        val published = projection.project(directory).toString()
        val executed = mutableListOf<String>()
        fun invoke(tool: String, args: JSONObject, round: Int) = JSONObject(projection.execute(
            AgentModelClient.ToolCall("$round-$tool", tool, args.toString(), round),
        ) { call ->
            executed += call.name
            val reply = JSONObject().put("ok", true)
            if (call.name == AgentRecipeToolCatalog.AUTHOR_TOOL) {
                reply.put("action", args.getString("action")).put("tool_name", args.getString("tool_name"))
            }
            AgentModelClient.ToolResult(reply.toString())
        }.content)
        fun call(target: String, round: Int, args: JSONObject = JSONObject()) =
            invoke(AgentToolGroupCatalog.CALL, JSONObject().put("name", target).put("arguments", args), round)

        assertEquals("TOOL_NOT_AVAILABLE", call(name, 1).getString("code"))
        assertEquals("TOOL_NOT_AVAILABLE", call(created, 1).getString("code"))
        assertEquals("recipe:default", invoke(AgentToolGroupCatalog.USE_GROUP,
            JSONObject().put("group", group.id), 1).getString("group"))
        assertEquals(true, call(name, 2).getBoolean("ok"))

        invoke(AgentRecipeToolCatalog.AUTHOR_TOOL, JSONObject().put("action", "create").put("tool_name", created), 2)
        assertEquals("TOOL_NOT_AVAILABLE", call(created, 2).getString("code"))
        assertEquals(true, call(created, 3).getBoolean("ok"))

        live[name] = AgentToolSchema.function(name, "Updated", JSONObject().put("type", "object")
            .put("properties", JSONObject().put("value", JSONObject().put("type", "string")))
            .put("required", JSONArray().put("value")))
        invoke(AgentRecipeToolCatalog.AUTHOR_TOOL, JSONObject().put("action", "update").put("tool_name", name), 3)
        assertEquals("TOOL_NOT_AVAILABLE", call(name, 3).getString("code"))
        assertEquals("INVALID_TOOL_ARGUMENTS", call(name, 4).getString("code"))
        assertEquals(true, call(name, 4, JSONObject().put("value", "updated")).getBoolean("ok"))

        live.remove(created)
        assertEquals("TOOL_NOT_AVAILABLE", call(created, 5).getString("code"))
        assertEquals(published, projection.project(directory).toString())
        assertEquals(listOf(name, AgentRecipeToolCatalog.AUTHOR_TOOL, created, AgentRecipeToolCatalog.AUTHOR_TOOL, name), executed)
    }

    @Test
    fun restoredRecipeGroupCanBeCalledAndPromotedGroupPublishesNativeTool() {
        val name = "recipe_fixture"
        val group = AgentToolGroup("recipe:default", "Fixtures", setOf(name))
        val directory = JSONArray().put(schema(name))
        val restored = AgentProgressiveTools("search", listOf(group), emptySet(), setOf(group.id))
        restored.project(directory)
        val call = AgentModelClient.ToolCall("call", AgentToolGroupCatalog.CALL, """{"name":"$name"}""")
        assertEquals("called $name", restored.execute(call) { AgentModelClient.ToolResult("called ${it.name}") }.content)

        val promoted = AgentProgressiveTools("search", listOf(group), setOf(group.id), emptySet())
        assertEquals(setOf(name), AgentToolDirectory.schemas(promoted.project(directory)).keys)
        assertEquals(null, promoted.indexMessage())
    }

    private fun progressive(nativeGroups: Set<String> = emptySet()) = AgentProgressiveTools(
        Prefs.Keys.TOOL_LOADING_MODE_SEARCH, emptyList(), nativeGroups, emptySet(),
    )

    private fun schema(name: String) = AgentToolSchema.function(name, name, JSONObject().put("type", "object"))
}
