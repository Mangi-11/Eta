package io.github.mangi.eta.ui.screens.prompts

import io.github.mangi.eta.agent.model.catalog.AssistantStateToolAccess
import io.github.mangi.eta.data.repository.AssistantStatePrompt
import io.github.mangi.eta.data.repository.AgentStateFilesRepository
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.agent.device.RootAccess
import io.github.mangi.eta.agent.mcp.McpRunSnapshot
import io.github.mangi.eta.agent.tool.RecipeRunSnapshot
import io.github.mangi.eta.data.repository.AgentToolRecipeRepository
import io.github.mangi.eta.agent.memory.AgentMemoryContext
import io.github.mangi.eta.agent.memory.AgentMemoryContextBuilder
import io.github.mangi.eta.agent.memory.openviking.OpenVikingContextCache
import io.github.mangi.eta.agent.memory.openviking.OpenVikingOpening
import io.github.mangi.eta.agent.model.AgentProgressiveTools
import io.github.mangi.eta.agent.model.AgentPromptBuilder
import io.github.mangi.eta.agent.model.catalog.AgentOpenVikingToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentToolDirectory
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.prompt.SystemPromptDefault
import io.github.mangi.eta.agent.runtime.AgentRuntimePolicy
import io.github.mangi.eta.agent.scheduler.ScheduledTaskToolCatalog
import io.github.mangi.eta.agent.skill.SkillCompatibilityChecker
import io.github.mangi.eta.agent.skill.SkillContext
import io.github.mangi.eta.agent.skill.SkillRuntime
import io.github.mangi.eta.agent.terminal.TerminalExecutionContext
import io.github.mangi.eta.agent.terminal.linux.LinuxEnvironmentPaths
import io.github.mangi.eta.agent.terminal.linux.SharedFolderMounts
import io.github.mangi.eta.agent.terminal.terminalEnvironment
import io.github.mangi.eta.agent.tool.AgentToolCapabilities
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.model.selectedOrFirstModel
import io.github.mangi.eta.data.repository.AgentMemoryException
import io.github.mangi.eta.data.repository.AgentMemoryRepository
import io.github.mangi.eta.data.repository.LinuxEnvironmentSettingsRepository
import io.github.mangi.eta.data.repository.OpenVikingSecretStore
import io.github.mangi.eta.data.repository.OpenVikingSecretsUnavailable
import io.github.mangi.eta.data.repository.OpenVikingSettingsRepository
import io.github.mangi.eta.data.repository.ProviderRepository
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray

private var cachedEnvironment by mutableStateOf<Map<Boolean, List<SystemPromptDefault>>>(emptyMap())

/** The overview warms the live defaults before entry into the editor. */
@Composable
internal fun rememberPromptEditorSegments(roleplay: Boolean = false): List<SystemPromptDefault> {
    val context = LocalContext.current.applicationContext
    val root by RootAccess.state.collectAsStateWithLifecycle()
    PromptResumeEffect(context, root.isGranted, roleplay) {
        val environment = withContext(Dispatchers.IO) {
            try {
                loadEnvironment(context, roleplay)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }
        if (environment != null) cachedEnvironment = cachedEnvironment + (roleplay to environment)
    }
    return cachedEnvironment[roleplay].orEmpty()
}

private suspend fun loadEnvironment(context: Context, roleplay: Boolean): List<SystemPromptDefault> {
    val permissions = AgentRuntimePolicy.permissions(Prefs.localAgentPreferences())
    val selection = ProviderRepository.settings()
    val selected = selection.selectedProviderId?.let { ProviderRepository.providerById(it) }
    val runtimeConfig = selected?.takeIf { it.isEnabled }?.let { provider ->
        provider.selectedOrFirstModel(selection.selectedModelId)?.let { model ->
            RuntimeConfigRepository.buildRuntimeConfig(provider, model)
        }
    }
    val config = (runtimeConfig ?: AgentModelClient.loadConfig()).copy(
        apiKey = "",
        customHeaders = emptyList(),
        customBody = emptyList(),
        extraBodyJson = "",
        supportsSearchSuggestions = true,
        terminalTools = permissions.terminalTools,
        browserTools = permissions.browserTools,
        deviceDirectTools = permissions.deviceDirectTools,
        deviceSensitiveReadTools = permissions.deviceSensitiveReadTools,
        deviceSensitiveActionTools = permissions.deviceSensitiveActionTools,
        subagentTools = permissions.subagentTools,
    )
    val capabilities = AgentToolCapabilities.capture(context)
    val openViking = OpenVikingSettingsRepository.settings()
    val openVikingActive = !roleplay && OpenVikingSettingsRepository.isActive(context)
    val memoryContext = if (!openVikingActive && AgentMemoryRepository.isEnabled()) {
        try {
            AgentMemoryContextBuilder.build(AgentMemoryRepository.snapshot(readOnly = true), config.contextWindow)
        } catch (_: AgentMemoryException) {
            AgentMemoryContextBuilder.empty(config.contextWindow)
        }
    } else AgentMemoryContext.DISABLED
    val skillContext = SkillContext(
        installedSkills = SkillRuntime.createIndexService(context).listInstalledSkills(readOnly = true)
            .filter { SkillCompatibilityChecker.evaluate(it).available },
    )
    val mode = Prefs.toolLoadingMode()
    val progressiveEnabled = mode != Prefs.Keys.TOOL_LOADING_MODE_OFF
    val mcp = if (progressiveEnabled && Prefs.mcpToolExposureDeferred()) McpRunSnapshot.loadCached()
        else McpRunSnapshot.EMPTY
    val recipesEnabled = !roleplay && Prefs.isEnabled(Prefs.Keys.AGENT_SELF_AUTHOR_TOOLS)
    val recipes = if (recipesEnabled) {
        RecipeRunSnapshot.load(AgentToolRecipeRepository.get(context), capabilities.rootAvailable)
    } else RecipeRunSnapshot.EMPTY
    val dynamicGroups = mcp.deferredGroups() + recipes.deferredGroups()
    val directory = AgentToolDirectory.buildForRun(
        config = config,
        capabilities = capabilities,
        memoryEnabled = memoryContext.enabled,
        openVikingTools = if (openVikingActive) AgentOpenVikingToolCatalog.allowedNames(openViking) else emptySet(),
        additionalTools = JSONArray().also { tools ->
            mcp.appendModelTools(tools)
            if (!roleplay) ScheduledTaskToolCatalog.appendManageTool(tools)
        },
        recipeTools = JSONArray().also { recipes.appendTools(it, null) },
        recipeGroupsDeferred = progressiveEnabled,
        recipesEnabled = recipesEnabled,
        memoryWritable = !roleplay,
        stateToolAccess = if (roleplay) AssistantStateToolAccess.READ else AssistantStateToolAccess.WRITE,
    )
    val progressive = if (progressiveEnabled || recipesEnabled) AgentProgressiveTools(
        mode = mode,
        dynamicGroups = dynamicGroups,
        nativeGroups = emptySet(),
        initialOpened = emptySet(),
        liveRecipeSchema = if (recipesEnabled) recipes::schema else null,
    ) else null
    val publishedTools = progressive?.project(directory) ?: directory
    val openVikingTools = AgentToolDirectory.schemas(publishedTools).keys.intersect(AgentOpenVikingToolCatalog.names)
    val promptConnection = openViking.connectionId()?.takeIf { openVikingActive && openViking.soulPromptEnabled }
    val openVikingPrompt = if (promptConnection != null) {
        val cache = OpenVikingContextCache(EtaDatabase.get(context), OpenVikingSecretStore(context))
        try {
            OpenVikingOpening.SystemPrompt(
                soul = cache.cachedPromptFile(promptConnection, OpenVikingOpening.PromptFile.SOUL).orEmpty(),
                identity = cache.cachedPromptFile(promptConnection, OpenVikingOpening.PromptFile.IDENTITY).orEmpty(),
            )
        } catch (_: OpenVikingSecretsUnavailable) {
            OpenVikingOpening.SystemPrompt()
        }
    } else OpenVikingOpening.SystemPrompt()

    val prefix = AgentPromptBuilder.snapshotPrompt(
        config = config,
        skillContext = skillContext,
        memoryContext = memoryContext,
        rootAvailable = capabilities.rootAvailable,
        executionContext = if (config.terminalTools) {
            val distribution = LinuxEnvironmentSettingsRepository.current(context)
            TerminalExecutionContext(
                linuxEnvironment = distribution.terminalEnvironment,
                linuxRootfsPath = LinuxEnvironmentPaths.rootfsDir(context, distribution).absolutePath,
                sharedMounts = SharedFolderMounts.current(),
            )
        } else null,
        deferredToolIndex = progressive?.indexMessage(),
        openVikingPrompt = openVikingPrompt,
        assistantState = if (roleplay) AssistantStatePrompt()
            else AgentStateFilesRepository.prompt(includeHeartbeat = true),
    )
    return AgentPromptBuilder.editableSegments(
        config = config,
        memoryEnabled = memoryContext.enabled,
        rootAvailable = capabilities.rootAvailable,
        roleplay = roleplay,
        openVikingEnabled = openVikingActive,
        openVikingToolNames = openVikingTools,
        prefix = prefix,
    )
}
