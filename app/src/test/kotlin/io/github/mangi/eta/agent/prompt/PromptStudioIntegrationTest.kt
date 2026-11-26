package io.github.mangi.eta.agent.prompt

import android.app.Application
import io.github.mangi.eta.agent.memory.AgentMemoryContext
import io.github.mangi.eta.agent.model.AgentPromptBuilder
import io.github.mangi.eta.agent.model.EditableSystemMessage
import io.github.mangi.eta.agent.model.catalog.AgentToolDirectory
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.ProviderRequest
import io.github.mangi.eta.agent.runtime.AgentConversationRuntimeState
import io.github.mangi.eta.agent.runtime.FrozenPrefixState
import io.github.mangi.eta.agent.scheduler.ScheduledTaskToolCatalog
import io.github.mangi.eta.data.db.ConversationContextCheckpointEntity
import io.github.mangi.eta.data.db.ConversationEntity
import io.github.mangi.eta.data.db.EtaDatabase
import kotlinx.coroutines.runBlocking
import io.github.mangi.eta.agent.skill.SkillContext
import io.github.mangi.eta.agent.tool.AgentToolCapabilities
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.ui.screens.prompts.PromptEditDiff
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class PromptStudioIntegrationTest {
    private val config = AgentModelClient.ModelConfig(
        baseUrl = "https://example.invalid/v1", apiKey = "test", model = "test-model",
        systemPrompt = "Provider identity", terminalTools = true, browserTools = true,
    )

    @Before
    fun setUp() {
        Prefs.initLocal(RuntimeEnvironment.getApplication())
        Prefs.localAgentPreferences()!!.edit().clear().commit()
    }

    @After
    fun tearDown() {
        Prefs.localAgentPreferences()!!.edit().clear().commit()
    }

    @Test
    fun disabledCustomizationLeavesTheOfficialPromptByteForByteUnchanged() {
        val baseline = system(PromptCustomization())
        val disabled = system(PromptCustomization(
            enabled = false,
            segmentOverrides = mapOf("base" to "Ignored identity", "core" to "Ignored rules", "web" to ""),
        ))
        assertEquals(baseline.toString(), disabled.toString())
    }

    @Test
    fun customizationReplacesOnlySelectedSegmentsAndSkipsInactiveOverrides() {
        val edited = system(PromptCustomization(
            enabled = true,
            segmentOverrides = mapOf("base" to "", "web" to "Custom web rules", "memory" to "Inactive memory rules"),
        ))
        assertFalse(edited.contents().contains("Provider identity"))
        assertFalse(edited.contents().contains("Inactive memory rules"))
        assertTrue(edited.contents().first().startsWith("当前配置的模型：\"test-model\"。"))
        assertEquals(SystemPromptSegment.MODEL_IDENTITY, (edited.getJSONObject(0) as EditableSystemMessage).segment)
        val web = (0 until edited.length()).map(edited::getJSONObject)
            .filterIsInstance<EditableSystemMessage>().single { it.segment == SystemPromptSegment.WEB }
        assertEquals("Custom web rules", web.getString("content"))
        assertTrue(web.overridden)
        assertFalse(web.has("segment"))
    }

    @Test
    fun editDiffDetectsEqualLengthChangesAndSkipsInactiveSegments() {
        val defaults = listOf(SystemPromptDefault(SystemPromptSegment.CORE, "old"))
        val draft = PromptCustomization(enabled = true, segmentOverrides = mapOf("core" to "new", "terminal" to "edit"))
        val diff = PromptEditDiff.of(defaults, PromptCustomization(), draft)
        assertEquals(listOf(PromptEditDiff.SegmentDelta(SystemPromptSegment.CORE, 3, 3)), diff.changedSegments)
        assertTrue(PromptEditDiff.of(defaults, PromptCustomization(), draft.copy(enabled = false)).changedSegments.isEmpty())
    }

    @Test
    fun presetImportAndRenamePersistDraftOverridesAndResetRestoresVersionZero() {
        val preset = PromptPreset("fixture", enabled = false, segmentOverrides = mapOf("core" to "", "web" to "draft"))
        val applied = PromptPresetRepository.importAndApply(preset)!!
        assertEquals(applied, PromptCustomizationStore.load())
        assertEquals(preset.segmentOverrides, applied.segmentOverrides)
        assertFalse(applied.enabled)
        assertEquals(1, applied.version)
        assertEquals(preset, PromptPresetRepository.imported().single())
        val renamed = preset.copy(name = "renamed")
        assertTrue(PromptPresetRepository.upsert(renamed, previousName = preset.name))
        assertEquals(renamed, PromptPresetRepository.imported().single())
        assertTrue(PromptPresetRepository.removeImported(renamed.name))
        assertTrue(PromptPresetRepository.imported().isEmpty())
        assertTrue(PromptCustomizationStore.save(applied.resetToDefault()))
        val reset = PromptCustomizationStore.load()
        assertEquals(0, reset.version)
        assertTrue(reset.segmentOverrides.isEmpty())
        assertTrue(reset.history.isEmpty())
    }

    @Test
    fun directoryStillUsesCapabilitySettingsAndPerToolDisables() {
        val manage = ScheduledTaskToolCatalog.TOOL_MANAGE
        Prefs.localAgentPreferences()!!.edit()
            .putString(Prefs.Keys.AGENT_DISABLED_TOOLS_JSON, JSONArray(listOf(manage)).toString()).commit()
        val additional = JSONArray().put(schema("mcp_example")).also {
            ScheduledTaskToolCatalog.appendManageTool(it)
        }
        val names = directory(additional).names()
        assertTrue("get_current_context" in names)
        assertTrue("mcp_example" in names)
        assertFalse(manage in names)
        assertTrue(manage in directory(additional, disabledTools = emptySet()).names())
        assertEquals(0, directory(additional, rewriteReply = true).length())
    }

    @Test
    fun roleplayDirectoryDoesNotExposeTaskManagement() {
        val tools = directory(JSONArray(), memoryWritable = false).names()
        assertFalse(tools.any { it in ScheduledTaskToolCatalog.manageNames })
    }

    @Test
    fun deletingConversationClearsItsToolSessionState() = runBlocking {
        val dao = EtaDatabase.get(RuntimeEnvironment.getApplication()).conversationDao()
        val ids = listOf("prompt-studio-conversation", "prompt-studio-other")
        val epoch = FrozenPrefixState.Epoch("provider:model", "config", "")
        val prefix = FrozenPrefixState(epoch, AgentToolCapabilities(rootAvailable = false),
            FrozenPrefixState.Prompt("[]"), "[]", toolLoadingMode = "search", nativeGroups = setOf("web"))
        val runtime = AgentConversationRuntimeState(frozenPrefix = prefix).encode()
        try {
            dao.insertConversations(ids.map { id ->
                ConversationEntity(id, "Prompt fixture", thinkingEnabled = true, createdAt = 1, updatedAt = 1)
            })
            dao.insertContextCheckpoints(ids.map { id ->
                ConversationContextCheckpointEntity(id, historyJson = "[]", runtimeStateJson = runtime)
            })
            dao.deleteConversation(ids.first())
            assertEquals(null, dao.contextCheckpointRow(ids.first()))
            assertEquals(runtime, dao.contextCheckpointRow(ids.last())?.runtimeStateJson)
        } finally {
            ids.forEach { dao.deleteConversation(it) }
        }
    }

    @Test
    fun snapshotsKeepPromptMetadataAndExcludeCredentialsAndNonSystemContent() {
        assertEquals(0, AgentRequestSnapshot.retainLimit())
        val prompt = system(PromptCustomization(true, mapOf("core" to "custom core", "gui_screen" to "")))
        prompt.put(JSONObject().put("role", "user").put("content", "private user message"))
        prompt.put(JSONObject().put("role", "tool").put("content", "private tool result"))
        val request = ProviderRequest(config.copy(apiKey = "secret api key"), prompt, JSONArray(),
            omittedSystemSegments = setOf("gui_screen"))
        val snapshot = AgentRequestSnapshot.encode(request, 1L)
        val serialized = snapshot.toString()
        assertTrue(serialized.contains("custom core"))
        assertTrue(serialized.contains("overridden"))
        assertEquals("gui_screen", snapshot.getJSONArray("omitted_system_segments").getString(0))
        assertFalse(serialized.contains("secret api key"))
        assertFalse(serialized.contains("private user message"))
        assertFalse(serialized.contains("private tool result"))
        assertFalse(prompt.toString().contains("overridden"))
    }

    private fun system(customization: PromptCustomization) = AgentPromptBuilder.buildSystemMessages(
        config, SkillContext.EMPTY, AgentMemoryContext.DISABLED, rootAvailable = true,
        customization = customization,
    )

    private fun directory(
        additional: JSONArray, disabledTools: Set<String> = Prefs.disabledTools(),
        memoryWritable: Boolean = true, rewriteReply: Boolean = false,
    ) = AgentToolDirectory.build(
        terminalTools = true, browserTools = true, deviceDirectTools = true,
        deviceSensitiveReadTools = true, deviceSensitiveActionTools = true,
        skillGitHubDiscovery = true, skillGitHubInstall = true, memoryTools = true,
        memoryWritable = memoryWritable, capabilities = AgentToolCapabilities(rootAvailable = true),
        localWebSearch = true, disabledTools = disabledTools,
        additionalTools = additional, rewriteReply = rewriteReply,
    )

    private fun schema(name: String) = JSONObject().put("type", "function").put(
        "function", JSONObject().put("name", name).put("parameters", JSONObject().put("type", "object")),
    )
    private fun JSONArray.names() = (0 until length()).map {
        getJSONObject(it).getJSONObject("function").getString("name")
    }.toSet()
    private fun JSONArray.contents() = (0 until length()).map { getJSONObject(it).getString("content") }
}
