package io.github.mangi.eta.data.repository

import io.github.mangi.eta.agent.model.provider.gemini.GeminiInteractionsProvider
import io.github.mangi.eta.agent.model.provider.ProviderClientFactory
import io.github.mangi.eta.agent.model.provider.gemini.VertexGenerateContentProvider
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeWire
import io.github.mangi.eta.data.datastore.SettingsDataStore
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.model.CustomBody
import io.github.mangi.eta.data.model.CustomHeader
import io.github.mangi.eta.data.model.CustomProviderSetting
import io.github.mangi.eta.data.model.GeminiEndpointMode
import io.github.mangi.eta.data.model.GeminiProviderSetting
import io.github.mangi.eta.data.model.Model
import io.github.mangi.eta.data.model.ModelReasoningCapabilities
import io.github.mangi.eta.data.model.withModels
import io.github.mangi.eta.data.model.ProviderSetting
import io.github.mangi.eta.data.model.ProviderSourceTypes
import io.github.mangi.eta.data.model.ProviderTypes
import io.github.mangi.eta.data.model.ReasoningEffort
import io.github.mangi.eta.data.provider.BuiltinProviders
import io.github.mangi.eta.data.provider.OfficialModelCatalog
import io.github.mangi.eta.data.model.ApiProtocol
import io.github.mangi.eta.ui.screens.providers.ProviderConfigDraft
import io.github.mangi.eta.ui.screens.providers.providerAccountAuthMode
import io.github.mangi.eta.ui.screens.providers.toProvider
import io.github.mangi.eta.ui.screens.providers.withProtocol
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import io.github.mangi.eta.data.repository.backup.EtaBackupDocument
import io.github.mangi.eta.data.repository.backup.EtaBackupRepository

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GeminiProviderConfigurationTest {
    private val context = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        EtaDatabase.closeForTests()
        context.deleteDatabase("eta.db")
        SettingsDataStore.init(context)
        ProviderRepository.init(context)
        AgentMemoryRepository.init(context)
        runBlocking {
            SettingsDataStore.setSelection(null, null)
            SettingsDataStore.setOfficialModelCatalogRevision(3)
        }
    }

    @Test
    fun customNativeProxyRoundTripsCopiesAndProjectsWithoutAnOpenAiEndpoint() = runBlocking {
        val source = GeminiProviderSetting(
            id = "native-gemini", name = "原生代理", baseUrl = "https://proxy.example/v1beta", apiKey = "fixture-key",
            hostedWebSearchEnabled = true,
            customHeaders = listOf(CustomHeader("x-fixture", "value")),
            customBody = listOf(CustomBody("generation_config.temperature", JsonPrimitive(0.4))),
            models = listOf(Model(id = "native-model", modelId = "gemini-3.8-flash", displayName = "Flash")),
        )
        ProviderRepository.addProvider(source)
        val stored = requireNotNull(ProviderRepository.providerById(source.id))
        assertEquals(source, stored)
        val copied = requireNotNull(ProviderRepository.copyProvider(source.id))
        assertTrue(copied is GeminiProviderSetting)
        assertEquals(ProviderSourceTypes.GEMINI, copied.sourceType)
        assertTrue(copied.id != source.id && copied.models.single().id != source.models.single().id)
        assertTrue(copied.hostedWebSearchEnabled)
        val config = RuntimeConfigRepository.buildRuntimeConfig(stored, stored.models.single().copy(reasoningOverride = false))
        assertEquals(ProviderTypes.GEMINI, config.providerType)
        assertEquals(ProviderSourceTypes.GEMINI, config.providerSourceType)
        assertEquals("", config.openAiEndpointMode)
        assertEquals(ReasoningEffort.DEFAULT, config.reasoningEffort)
        assertEquals(listOf(ReasoningEffort.DEFAULT), requireNotNull(config.reasoningCapabilities).selectableEfforts)
        val raw = Json.encodeToString<ProviderSetting>(stored)
        assertEquals(stored, Json.decodeFromString<ProviderSetting>(raw))
    }

    @Test
    fun unknownManualModelUsesDefaultWithoutInventingThinkingCapabilities() {
        val config = RuntimeConfigRepository.buildRuntimeConfig(
            GeminiProviderSetting(id = "manual-gemini", name = "Gemini"),
            Model(id = "manual-model", modelId = "gemini-future", displayName = "手动模型"),
        )
        assertEquals(ReasoningEffort.DEFAULT, config.reasoningEffort)
        assertEquals(ReasoningEffort.DEFAULT, config.effectiveReasoningEffort)
        val capabilities = requireNotNull(config.reasoningCapabilities)
        assertEquals(listOf(ReasoningEffort.DEFAULT), capabilities.selectableEfforts)
        assertNull(capabilities.defaultEnabled)
        assertFalse(capabilities.mandatory)
    }

    @Test
    fun unknownModelManualEffortsSurvivePersistenceAndRuntimeProjection() = runBlocking {
        val manual = ModelReasoningCapabilities(supportedEfforts = listOf(ReasoningEffort.LOW, ReasoningEffort.HIGH),
            defaultEnabled = true, mandatory = true)
        val provider = GeminiProviderSetting(id = "manual-config", name = "Gemini", models = listOf(
            Model(id = "future", modelId = "gemini-future", displayName = "未来模型",
                reasoningOverride = true, reasoningCapabilitiesOverride = manual),
        ))
        ProviderRepository.addProvider(provider)
        val stored = requireNotNull(ProviderRepository.providerById(provider.id))
        val model = stored.models.single()
        assertEquals(manual, model.reasoningCapabilitiesOverride)
        assertEquals(manual, RuntimeConfigRepository.buildRuntimeConfig(stored, model).reasoningCapabilities)
        assertEquals(listOf(ReasoningEffort.DEFAULT), requireNotNull(
            RuntimeConfigRepository.buildRuntimeConfig(stored, model.copy(reasoningOverride = null,
                reasoningCapabilitiesOverride = null)).reasoningCapabilities).selectableEfforts)
    }

    @Test
    fun heliumUpgradePreservesExistingModelsAndDoesNotRestoreDeletedPresets() = runBlocking {
        val neon = Model(id = "existing-neon", modelId = "gemini-4-neon", displayName = "我的 Neon",
            contextWindowOverride = 200_000)
        val provider = requireNotNull(BuiltinProviders.providerById(BuiltinProviders.GEMINI_ID))
            .withModels(listOf(neon))
        ProviderRepository.addProvider(provider)
        SettingsDataStore.setOfficialModelCatalogRevision(5)
        ProviderRepository.ensureBuiltInsMerged()
        val stored = requireNotNull(ProviderRepository.providerById(provider.id)).models
        assertEquals(neon, stored.first { it.modelId == "gemini-4-neon" })
        assertEquals(
            setOf("gemini-helium", "gemini-4-neon", "gemini-4-hydrogen"),
            stored.mapTo(mutableSetOf()) { it.modelId },
        )
        assertEquals(OfficialModelCatalog.CURRENT_REVISION, SettingsDataStore.officialModelCatalogRevision())
    }

    @Test
    fun heliumUpgradeFromRevisionSixPreservesCustomHeliumAndDoesNotRestoreDeletedPresets() = runBlocking {
        val customHelium = Model(
            id = "existing-helium",
            modelId = "gemini-helium",
            displayName = "我的 Helium",
            contextWindowOverride = 512_000,
        )
        val provider = requireNotNull(BuiltinProviders.providerById(BuiltinProviders.GEMINI_ID))
            .withModels(listOf(customHelium))
        ProviderRepository.addProvider(provider)
        SettingsDataStore.setOfficialModelCatalogRevision(6)
        ProviderRepository.ensureBuiltInsMerged()
        val stored = requireNotNull(ProviderRepository.providerById(provider.id)).models
        assertEquals(listOf(customHelium), stored)
        assertEquals(OfficialModelCatalog.CURRENT_REVISION, SettingsDataStore.officialModelCatalogRevision())
    }

    @Test
    fun builtinMergeAppendsGeminiAndPreservesTheSelectedCompatibleConnection() = runBlocking {
        val source = CustomProviderSetting(
            id = "existing-gemini-compatible", name = "原有兼容连接",
            baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai", apiKey = "fixture-key",
            models = listOf(Model(id = "existing-model", modelId = "gemini-3.8-flash", displayName = "原模型")),
        )
        ProviderRepository.addProvider(source)
        SettingsDataStore.setSelection(source.id, source.models.single().id)
        ProviderRepository.ensureBuiltInsMerged()
        val providers = ProviderRepository.allProviders()
        assertEquals(source, providers.first())
        val gemini = providers.first { it.id == BuiltinProviders.GEMINI_ID }
        assertTrue(gemini is GeminiProviderSetting)
        assertEquals(source.id, SettingsDataStore.settings().selectedProviderId)
        assertEquals(source.models.single().id, SettingsDataStore.settings().selectedModelId)
        assertEquals(4, gemini.models.size)
        assertTrue(gemini.models.any { it.modelId == "gemini-helium" })
        assertTrue(gemini.models.any { it.modelId == "gemini-4-neon" })
        assertTrue(gemini.models.any { it.modelId == "gemini-4-hydrogen" })
        assertTrue(gemini.models.any { it.modelId == "gemini-4-carbon" })
        assertFalse(gemini.models.any { it.modelId == "gemini-3.8-flash" })
        assertFalse(gemini.models.any { it.modelId == "gemini-4-argon" })
        assertFalse(gemini.models.any { it.modelId == "gemini-3.5-flash-lite" })
    }

    @Test
    fun configurationDraftRetainsNativeProtocolAndSearchToggle() {
        val source = GeminiProviderSetting(id = "native", name = "Gemini")
        val draft = ProviderConfigDraft.from(source).copy(
            name = "修改后的名称", baseUrl = "https://proxy.example/v1beta", apiKey = "fixture-key",
            hostedWebSearchEnabled = true,
        )
        val updated = draft.toProvider(source)
        assertTrue(updated is GeminiProviderSetting)
        assertEquals(draft, ProviderConfigDraft.from(updated))
        assertEquals(ApiProtocol.GEMINI_INTERACTIONS, draft.protocol)
        assertNull(providerAccountAuthMode(updated))

        val switchedVertex = ProviderConfigDraft.from(source).withProtocol(ApiProtocol.GEMINI_VERTEX_AI)
        assertEquals(ApiProtocol.GEMINI_VERTEX_AI, switchedVertex.protocol)
        assertEquals(GeminiProviderSetting.DEFAULT_VERTEX_BASE_URL, switchedVertex.baseUrl)
        assertEquals(GeminiProviderSetting.DEFAULT_VERTEX_LOCATION, switchedVertex.vertexLocation)

        val customProxySwitched = draft.withProtocol(ApiProtocol.GEMINI_VERTEX_AI)
        assertEquals("https://proxy.example/v1beta", customProxySwitched.baseUrl)
    }

    @Test
    fun vertexConfigurationPersistsRoutesThroughClientFactoryAndRoundTripsWireAndBackup() = runBlocking {
        val model = Model(id = "vertex-neon", modelId = "gemini-4-neon", displayName = "Gemini 4 Neon")
        val vertex = GeminiProviderSetting(
            id = "vertex-provider",
            name = "Vertex AI",
            baseUrl = GeminiProviderSetting.DEFAULT_VERTEX_BASE_URL,
            apiKey = "AQ.fixture-key",
            endpointMode = GeminiEndpointMode.VERTEX_AI,
            vertexProject = "my-gcp-project",
            vertexLocation = "us-central1",
            hostedWebSearchEnabled = true,
            models = listOf(model),
        )
        ProviderRepository.addProvider(vertex)
        val stored = requireNotNull(ProviderRepository.providerById(vertex.id)) as GeminiProviderSetting
        assertTrue(stored.isVertexAi)
        assertEquals("my-gcp-project", stored.vertexProject)
        assertEquals("us-central1", stored.vertexLocation)

        val config = RuntimeConfigRepository.buildRuntimeConfig(stored, stored.models.single())
        assertEquals(GeminiEndpointMode.VERTEX_AI, config.geminiEndpointMode)
        assertEquals("my-gcp-project", config.vertexProject)
        assertEquals("us-central1", config.vertexLocation)
        assertEquals(VertexGenerateContentProvider, ProviderClientFactory.getClient(config))
        assertEquals(
            GeminiInteractionsProvider,
            ProviderClientFactory.getClient(config.copy(geminiEndpointMode = GeminiEndpointMode.AI_STUDIO)),
        )

        val wireRequest = AgentRuntimeWire.RunRequest(
            runId = "run-vertex",
            prompt = "hi",
            config = config,
            images = emptyList(),
        )
        val roundTripped = AgentRuntimeWire.runRequestFromBundle(AgentRuntimeWire.toBundle(wireRequest, emptyList()))
        assertEquals(GeminiEndpointMode.VERTEX_AI, roundTripped.config.geminiEndpointMode)
        assertEquals("my-gcp-project", roundTripped.config.vertexProject)
        assertEquals("us-central1", roundTripped.config.vertexLocation)

        val output = ByteArrayOutputStream()
        EtaBackupRepository.export(context, output)
        ProviderRepository.deleteProvider(vertex.id)
        EtaBackupRepository.import(context, ByteArrayInputStream(output.toByteArray()))
        val restored = requireNotNull(ProviderRepository.providerById(vertex.id)) as GeminiProviderSetting
        assertTrue(restored.isVertexAi)
        assertEquals("my-gcp-project", restored.vertexProject)
        assertEquals("us-central1", restored.vertexLocation)

        // Vertex AI 未知新模型支持手动勾选思考档位并透传到运行配置。
        val manualCaps = ModelReasoningCapabilities(
            supportedEfforts = listOf(ReasoningEffort.MINIMAL, ReasoningEffort.HIGH, ReasoningEffort.XHIGH),
            defaultEnabled = true,
            mandatory = true,
        )
        val futureVertexModel = Model(
            id = "vertex-future",
            modelId = "gemini-lithium",
            displayName = "Gemini Lithium",
            reasoningOverride = true,
            reasoningCapabilitiesOverride = manualCaps,
        )
        assertEquals(manualCaps, RuntimeConfigRepository.buildRuntimeConfig(restored, futureVertexModel).reasoningCapabilities)
    }

    @Test
    fun backupUsesNewVersionAndRestoresTheNativeType() = runBlocking {
        val source = GeminiProviderSetting(id = "backup-gemini", name = "备份 Gemini", hostedWebSearchEnabled = true)
        ProviderRepository.addProvider(source)
        val output = ByteArrayOutputStream()
        EtaBackupRepository.export(context, output)
        val raw = output.toString(Charsets.UTF_8.name())
        val document = Json.decodeFromString<EtaBackupDocument>(raw)
        assertEquals(4, document.schemaVersion)
        assertTrue(document.schemaVersion > 3)
        assertEquals(ProviderTypes.GEMINI, document.providers.single { it.provider.id == source.id }.provider.type)
        ProviderRepository.deleteProvider(source.id)
        assertNull(ProviderRepository.providerById(source.id))
        EtaBackupRepository.import(context, ByteArrayInputStream(output.toByteArray()))
        val restored = ProviderRepository.providerById(source.id)
        assertTrue(restored is GeminiProviderSetting)
        assertTrue(requireNotNull(restored).hostedWebSearchEnabled)
        assertFalse(restored.isBuiltIn)
    }
}
