package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.model.catalog.AgentToolDirectory
import io.github.mangi.eta.agent.model.catalog.AgentToolGroups
import io.github.mangi.eta.agent.model.provider.AgentProviderClient
import io.github.mangi.eta.agent.model.provider.EndpointKind
import io.github.mangi.eta.agent.model.provider.ProviderCapabilities
import io.github.mangi.eta.agent.model.provider.ProviderEvent
import io.github.mangi.eta.agent.model.provider.ProviderRequest
import io.github.mangi.eta.agent.model.provider.ProviderResponse
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.memory.openviking.OpenVikingOpening
import io.github.mangi.eta.agent.prompt.PromptCustomization
import io.github.mangi.eta.agent.runtime.AgentConversationRuntimeState
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.agent.runtime.FrozenPrefixState
import io.github.mangi.eta.agent.tool.AgentToolCapabilities
import io.github.mangi.eta.agent.tool.RecipeRunSnapshot
import io.github.mangi.eta.data.model.ToolRecipe
import io.github.mangi.eta.data.model.ToolRecipeStep
import io.github.mangi.eta.data.repository.AgentToolRecipeRepository
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AgentFrozenPrefixTest {
    @get:Rule val temporary = TemporaryFolder()

    private val config = AgentModelClient.ModelConfig(
        baseUrl = "https://example.invalid/v1", apiKey = "fixture", model = "fixture",
        systemPrompt = "base system prompt", terminalTools = true, autoCompactionEnabled = false,
    )
    private val history = listOf(AgentModelClient.ConversationMessage("user", "earlier turn"))

    @Test
    fun storedPrefixReplaysByteForByteUntilConfigurationOrCompactionChanges() {
        val first = run(config)
        val runtime = AgentConversationRuntimeState(frozenPrefix = first.prefix)
        val restored = checkNotNull(AgentConversationRuntimeState.decode(runtime.encode()).frozenPrefix)
        assertEquals(first.prefix, restored)

        val replayed = run(config, restored, history)
        assertEquals(first.system, replayed.system)
        assertEquals(first.tools, replayed.tools)

        val changed = run(config.copy(systemPrompt = "changed configuration"), restored, history)
        assertNotEquals(first.prefix.epoch, changed.prefix.epoch)
        assertTrue(changed.system.contains("changed configuration"))

        val afterCompaction = run(config, restored, history + AgentModelClient.ConversationMessage(
            "assistant", "summary", contextSummary = true, compactionEpochId = "completed-compaction",
        ))
        assertEquals("completed-compaction", afterCompaction.prefix.epoch.compactionEpoch)
    }

    @Test
    fun remotePersonaComesFromTheEncryptedCachePathOnEveryRunAndStaysOutOfRuntimeMetadata() {
        val persona = OpenVikingOpening.SystemPrompt(soul = "private soul", identity = "private identity")
        val first = run(config, persona = persona)
        assertTrue(first.system.contains("private identity"))
        assertTrue(first.system.contains("private soul"))
        val state = AgentConversationRuntimeState(frozenPrefix = first.prefix)
        assertFalse(state.encode().contains("private soul"))
        assertFalse(state.encode().contains("private identity"))
        val replayed = run(config, first.prefix, history, persona = persona)
        assertEquals(first.system, replayed.system)
        assertEquals(first.tools, replayed.tools)
    }

    @Test
    fun deferredIndexAndDeclarationsAreFrozenAcrossResumedTurns() {
        val browserConfig = config.copy(browserTools = true)
        val first = run(browserConfig, mode = "search")
        val resumed = run(
            browserConfig, frozen = first.prefix, mode = "search", history = listOf(
                AgentModelClient.ConversationMessage("user", "first"),
                AgentModelClient.ConversationMessage(
                    "assistant", toolCallsJson = """[{"id":"group","function":{"name":"tools_use_group","arguments":"{}"}}]""",
                ),
                AgentModelClient.ConversationMessage("tool", """{"ok":true,"group":"web"}""", toolCallId = "group"),
            ),
        )
        assertTrue(first.system.contains(AgentToolGroups.INDEX_HEADING))
        assertEquals(first.system, resumed.system)
        assertEquals(first.tools, resumed.tools)
        assertFalse(AgentToolDirectory.schemas(JSONArray(resumed.tools)).containsKey("fetch_url"))
    }

    @Test
    fun recipePrefixReplaysUntilGlobalModeOrGroupMembershipChanges() {
        val store = AgentToolRecipeRepository(temporary.newFolder())
        val recipe = ToolRecipe(
            "daily_fixture", "Daily fixture", JSONObject().put("type", "object").put("properties", JSONObject()),
            listOf(ToolRecipeStep.Literal("fixture")), group = "Daily checks",
        )
        store.save(recipe)
        val recipes = RecipeRunSnapshot.load(store, rootAvailable = true)
        val first = run(config, mode = "search", recipes = recipes)
        assertTrue(first.system.contains("recipe:daily_checks"))
        assertFalse(first.tools.contains(recipe.modelToolName))
        val marker = AgentToolGroups.openedGroupsMarker(setOf("recipe:daily_checks"))!!
        val resumed = run(
            config, frozen = first.prefix, mode = "search", recipes = recipes,
            history = history + AgentModelClient.ConversationMessage("assistant", marker, contextSummary = true),
        )
        assertEquals(first, resumed)

        val native = run(config, first.prefix, history, mode = "off", recipes = recipes)
        assertTrue(native.tools.contains(recipe.modelToolName))
        assertFalse(native.system.contains("recipe:daily_checks"))
        assertNotEquals(first.prefix.epoch, native.prefix.epoch)

        store.setRecipeGroup(recipe.name, "Other checks")
        val regrouped = run(config, first.prefix, history, mode = "search",
            recipes = RecipeRunSnapshot.load(store, rootAvailable = true))
        assertTrue(regrouped.system.contains("recipe:other_checks"))
        assertNotEquals(first.prefix.epoch, regrouped.prefix.epoch)
    }

    @Test
    fun customizationInvalidatesTheFrozenPrefixAndItsMetadataRoundTrips() {
        val first = run(config)
        val customization = PromptCustomization(true, mapOf("base" to "edited identity", "core" to "edited core"))
        val edited = run(config, frozen = first.prefix, history = history, customization = customization)
        assertNotEquals(first.prefix.epoch, edited.prefix.epoch)
        assertTrue(edited.system.contains("edited core"))
        assertEquals(listOf("base", "core"), edited.prefix.prompt.segmentMetadata.values
            .filter { it.overridden }.map { it.id })
        val stored = checkNotNull(AgentConversationRuntimeState.decode(
            AgentConversationRuntimeState(frozenPrefix = edited.prefix).encode(),
        ).frozenPrefix)
        val replayed = run(config, frozen = stored, history = history, customization = customization)
        assertEquals(edited.prefix, replayed.prefix)
        assertEquals(edited.system, replayed.system)
        assertEquals(edited.tools, replayed.tools)

        val reset = run(config, frozen = edited.prefix, history = history)
        assertEquals(first.prefix.epoch, reset.prefix.epoch)
        assertEquals(first.system, reset.system)
        assertEquals(first.tools, reset.tools)
    }

    private data class Result(val system: String, val tools: String, val prefix: FrozenPrefixState)

    private fun run(
        config: AgentModelClient.ModelConfig,
        frozen: FrozenPrefixState? = null,
        history: List<AgentModelClient.ConversationMessage> = emptyList(),
        mode: String = "off",
        persona: OpenVikingOpening.SystemPrompt? = null,
        customization: PromptCustomization = PromptCustomization(),
        recipes: RecipeRunSnapshot? = null,
    ): Result {
        var published = frozen
        lateinit var captured: ProviderRequest
        val provider = object : AgentProviderClient {
            override val id = "fixture"
            override val capabilities = ProviderCapabilities(EndpointKind.CHAT_COMPLETIONS, true, true, true, true, false, false)
            override fun complete(request: ProviderRequest, runController: AgentRunController, onEvent: (ProviderEvent) -> Unit): ProviderResponse {
                captured = request.copy(messages = JSONArray(request.messages.toString()))
                return ProviderResponse(JSONObject().put("content", "answer").put("finish_reason", "stop"))
            }
        }
        AgentModelClient.complete(config, "current turn", { error("Unexpected tool") },
            provider = provider, history = history, frozenPrefix = frozen, onFrozenPrefix = { published = it },
            toolLoadingMode = mode,
            recipesEnabled = recipes != null,
            recipeProjectionProvider = { recipes ?: RecipeRunSnapshot.EMPTY },
            promptCustomization = customization,
            capabilitiesProvider = { AgentToolCapabilities(rootAvailable = true) },
            openVikingEnabled = persona != null, openVikingPrewarm = persona?.let { prompt -> { _ -> prompt } },
        )
        val systems = (0 until captured.messages.length()).map(captured.messages::getJSONObject)
            .filter { it.optString("role") == "system" }
        return Result(JSONArray(systems).toString(), captured.tools.toString(), checkNotNull(published))
    }
}
