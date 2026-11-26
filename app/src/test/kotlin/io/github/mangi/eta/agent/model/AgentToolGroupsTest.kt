package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.model.catalog.AgentConversationToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentOpenVikingToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentToolDirectory
import io.github.mangi.eta.agent.model.catalog.AgentToolGroupCatalog
import io.github.mangi.eta.agent.model.catalog.AgentToolGroups
import io.github.mangi.eta.agent.model.catalog.AgentToolSchema
import io.github.mangi.eta.agent.model.catalog.AgentToolSearchCatalog
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AgentProviderClient
import io.github.mangi.eta.agent.model.provider.EndpointKind
import io.github.mangi.eta.agent.model.provider.ProviderCapabilities
import io.github.mangi.eta.agent.model.provider.ProviderEvent
import io.github.mangi.eta.agent.model.provider.ProviderRequest
import io.github.mangi.eta.agent.model.provider.ProviderResponse
import io.github.mangi.eta.agent.imagegen.ImageGenToolCatalog
import io.github.mangi.eta.agent.scheduler.ScheduledTaskToolCatalog
import io.github.mangi.eta.agent.mcp.McpRunSnapshot
import io.github.mangi.eta.agent.mcp.McpRunTool
import io.github.mangi.eta.agent.roleplay.CharacterMemoryTools
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.agent.subagent.AgentSubagentToolCatalog
import io.github.mangi.eta.agent.tool.AgentToolCapabilities
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.data.model.McpServerSetting
import io.github.mangi.eta.data.model.McpToolDefinition
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AgentToolGroupsTest {
    @Test
    fun everyEtaSchemaHasExactlyOneGroup() {
        val additional = JSONArray().also {
            AgentSubagentToolCatalog.appendSchemas(it)
            it.put(AgentConversationToolCatalog.schema())
            ScheduledTaskToolCatalog.appendManageTool(it)
            ImageGenToolCatalog.appendTo(it)
            CharacterMemoryTools.appendSchemas(it)
        }
        val schemas = AgentToolDirectory.build(
            terminalTools = true, browserTools = true, deviceDirectTools = true,
            deviceSensitiveReadTools = true, deviceSensitiveActionTools = true, skillGitHubDiscovery = true,
            skillGitHubInstall = true, memoryTools = true, memoryWritable = true, localWebSearch = true,
            capabilities = AgentToolCapabilities(rootAvailable = true, lsposedAvailable = true),
            openVikingTools = AgentOpenVikingToolCatalog.names, additionalTools = additional, disabledTools = emptySet(),
        )
        val members = AgentToolGroups.groups.flatMap { it.toolNames }
        val names = AgentToolDirectory.schemas(schemas).keys
        assertEquals("Ungrouped schemas", emptySet<String>(), names - members.toSet())
        assertEquals("Orphan group entries", emptySet<String>(), members.toSet() - names)
        assertEquals("Duplicate group membership", members.size, members.toSet().size)
        assertTrue(AgentToolGroups.BASIC_GROUP.toolNames.containsAll(AgentOpenVikingToolCatalog.names))
    }

    @Test
    fun loadingMcpSearchAppendsDocsAndKeepsPrefixStable() {
        val fixture = tool()
        val snapshot = McpRunSnapshot(listOf(fixture))
        val requests = mutableListOf<ProviderRequest>()
        val executed = mutableListOf<String>()
        val result = AgentModelClient.complete(
            config, "Use the integration", AgentModelClient.ToolExecutor { call ->
                executed += call.name
                AgentModelClient.ToolResult("""{"ok":true}""")
            },
            mcpProjection = snapshot, toolLoadingMode = Prefs.Keys.TOOL_LOADING_MODE_SEARCH,
            provider = provider { request ->
                requests += request
                val names = AgentToolDirectory.schemas(request.tools).keys
                assertFalse(fixture.modelName in names)
                assertTrue(AgentToolSearchCatalog.SEARCH in names)
                when (requests.size) {
                    1 -> response(AgentToolGroupCatalog.CALL, """{"name":"${fixture.modelName}"}""")
                    2 -> {
                        assertTrue(request.messages.toString().contains("TOOL_NOT_AVAILABLE"))
                        response(AgentToolSearchCatalog.SEARCH, """{"query":"select:${fixture.modelName}"}""")
                    }
                    3 -> {
                        val receipt = JSONObject(request.messages.getJSONObject(request.messages.length() - 1).getString("content"))
                        assertEquals("mcp:fixture", receipt.getJSONArray("matches").getJSONObject(0).getString("group"))
                        assertEquals(fixture.modelName, receipt.getJSONArray("tool_docs").getJSONObject(0).getString("name"))
                        response(AgentToolGroupCatalog.CALL, """{"name":"${fixture.modelName}","arguments":{"query":"hello"}}""")
                    }
                    4 -> response(AgentToolGroupCatalog.USE_GROUP, """{"group":"mcp:${fixture.server.id}"}""")
                    else -> {
                        val receipt = JSONObject(request.messages.getJSONObject(request.messages.length() - 1).getString("content"))
                        assertEquals("mcp:fixture", receipt.getString("group"))
                        response()
                    }
                }
            },
        )
        assertEquals("done", result.content)
        assertEquals(listOf(fixture.modelName), executed)
        assertEquals(1, requests.map { it.tools.toString() }.distinct().size)
        assertEquals(1, requests.map { systemMessages(it).toString() }.distinct().size)
        assertTrue(systemMessages(requests.first()).toString().contains("mcp:fixture"))
    }

    @Test
    fun groupModeOmitsSearchAndOffOrMcpOptOutMountsServerNatively() {
        val fixture = tool()
        val snapshot = McpRunSnapshot(listOf(fixture))
        for ((mode, defer, native) in listOf(
            Triple("group", true, false), Triple("group", false, true), Triple("off", true, true),
        )) {
            AgentModelClient.complete(
                config, "hello", AgentModelClient.ToolExecutor { error("Unexpected call") },
                mcpProjection = snapshot, mcpDeferred = defer, toolLoadingMode = mode,
                provider = provider { request ->
                    val names = AgentToolDirectory.schemas(request.tools).keys
                    assertFalse(AgentToolSearchCatalog.SEARCH in names)
                    assertEquals(native, fixture.modelName in names)
                    assertEquals(mode == "group", AgentToolGroupCatalog.USE_GROUP in names)
                    assertEquals(!native, systemMessages(request).toString().contains("mcp:fixture"))
                    response()
                },
            )
        }
    }

    @Test
    fun firstTurnPrefetchPromotesOnlyAllowedBuiltInGroups() {
        AgentModelClient.complete(
            config.copy(terminalTools = true), "Read a file in the terminal",
            AgentModelClient.ToolExecutor { error("Unexpected call") },
            toolLoadingMode = "search", provider = provider { request ->
                val names = AgentToolDirectory.schemas(request.tools).keys
                assertTrue("read_file" in names)
                assertFalse("tap" in names)
                assertTrue(AgentToolGroups.predictFromText("shell and browser") { it == "web" } == setOf("web"))
                response()
            },
        )
    }

    @Test
    fun scheduledRunToolsAndImageGenerationRemainDirect() {
        val additional = JSONArray().also {
            ScheduledTaskToolCatalog.appendSelfRunTools(it)
            ImageGenToolCatalog.appendTo(it)
        }
        AgentModelClient.complete(
            config, "hello", AgentModelClient.ToolExecutor { error("Unexpected call") },
            toolLoadingMode = "search", additionalTools = additional, toolFilter = { it },
            provider = provider { request ->
                val names = AgentToolDirectory.schemas(request.tools).keys
                assertTrue(names.containsAll(ScheduledTaskToolCatalog.selfRunNames + ImageGenToolCatalog.names))
                response()
            },
        )
        assertEquals("extensions", AgentToolGroups.groupOfTool(ImageGenToolCatalog.TOOL_NAME))
        assertEquals("extensions", AgentToolGroups.groupOfTool(ScheduledTaskToolCatalog.TOOL_MANAGE))
    }

    @Test
    fun markerRoundTripsAndOnlyDurableSummariesRestoreMarkers() {
        val fixture = tool()
        val groups = McpRunSnapshot(listOf(fixture)).deferredGroups()
        val marker = AgentToolGroups.openedGroupsMarker(setOf("web", groups.single().id))!!
        assertEquals(setOf("web", "mcp:fixture"), AgentToolGroups.openedGroupsFromMarkers(listOf("Summary\n$marker")))
        assertTrue(AgentToolGroups.openedGroupsFromHistory(listOf(
            AgentModelClient.ConversationMessage("user", marker),
        ), groups).isEmpty())
        assertEquals(setOf("web", "mcp:fixture"), AgentToolGroups.openedGroupsFromHistory(listOf(
            AgentModelClient.ConversationMessage("assistant", "Summary\n$marker", contextSummary = true),
        ), groups))
    }

    @Test
    fun legacyMcpReceiptsAndBothMarkerFormatsRestoreCanonicalGroup() {
        val fixture = tool()
        val groups = McpRunSnapshot(listOf(fixture)).deferredGroups()
        val legacy = "mcp:${fixture.server.id}"
        val marker = AgentToolGroups.openedGroupsMarker(setOf(legacy))!!
        val oldMarker = """<!-- eta:opened_mcp_groups:["$legacy"] -->"""
        for (content in listOf(marker, oldMarker)) {
            val summary = AgentModelClient.ConversationMessage("assistant", content, contextSummary = true)
            assertEquals(setOf("mcp:fixture"), AgentToolGroups.openedGroupsFromHistory(listOf(summary), groups))
        }
        val history = listOf(
            AgentModelClient.ConversationMessage("assistant", toolCallsJson = """[{"id":"opened","function":{"name":"tools_use_group","arguments":"{}"}}]"""),
            AgentModelClient.ConversationMessage("tool", """{"ok":true,"group":"$legacy"}""", toolCallId = "opened"),
        )
        assertEquals(setOf("mcp:fixture"), AgentToolGroups.openedGroupsFromHistory(history, groups))
    }

    @Test
    fun recipesAreNativeOnlyInOffMode() {
        val recipe = AgentToolSchema.function("recipe_fixture", "Fixture", JSONObject().put("type", "object"))
        for (mode in listOf("off", "search", "group")) {
            var rounds = 0
            val executed = mutableListOf<String>()
            AgentModelClient.complete(
                config, "hello", AgentModelClient.ToolExecutor {
                    executed += it.name
                    AgentModelClient.ToolResult("""{"ok":true}""")
                },
                toolLoadingMode = mode, recipesEnabled = true, recipeToolsProvider = { JSONArray().put(recipe) },
                provider = provider { request ->
                    val native = mode == "off"
                    assertEquals(native, "recipe_fixture" in AgentToolDirectory.schemas(request.tools))
                    if (++rounds == 1) {
                        if (native) response("recipe_fixture") else
                            response(AgentToolGroupCatalog.CALL, """{"name":"recipe_fixture"}""")
                    } else response()
                },
            )
            assertEquals(listOf("recipe_fixture"), executed)
        }
    }

    private fun systemMessages(request: ProviderRequest) =
        (0 until request.messages.length()).map(request.messages::getJSONObject).filter { it.optString("role") == "system" }

    private val config = AgentModelClient.ModelConfig(
        baseUrl = "https://example.invalid/v1", apiKey = "fixture", model = "fixture",
        systemPrompt = "fixed", browserTools = false, terminalTools = false, contextWindow = 128_000,
    )
    private fun tool() = McpRunTool(
        "mcp_fixture_lookup_12345678",
        McpServerSetting("f17c3e00-0000-4000-8000-000000000001", "Fixture", "https://example.invalid/mcp"),
        McpToolDefinition("lookup", inputSchemaJson = """{"type":"object","required":["query"]}"""),
        null,
    )

    private fun response(name: String? = null, arguments: String = "{}"): ProviderResponse {
        val message = JSONObject().put("role", "assistant").put("content", if (name == null) "done" else "")
        if (name != null) message.put("tool_calls", JSONArray().put(JSONObject()
            .put("id", java.util.UUID.randomUUID().toString()).put("type", "function")
            .put("function", JSONObject().put("name", name).put("arguments", arguments))))
        return ProviderResponse(message.put("finish_reason", if (name == null) "stop" else "tool_calls"))
    }

    private fun provider(block: (ProviderRequest) -> ProviderResponse) = object : AgentProviderClient {
        override val id = "progressive-tools-test"
        override val capabilities = ProviderCapabilities(EndpointKind.CHAT_COMPLETIONS, true, true, true, true, false, false)
        override fun complete(request: ProviderRequest, runController: AgentRunController, onEvent: (ProviderEvent) -> Unit) = block(request)
    }
}
