package io.github.mangi.eta.agent.model.provider

import io.github.mangi.eta.agent.model.catalog.AssistantStateToolAccess
import io.github.mangi.eta.data.repository.AssistantStatePrompt
import io.github.mangi.eta.agent.model.AgentProgressiveTools
import io.github.mangi.eta.agent.model.catalog.AgentRecipeToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentToolDirectory
import io.github.mangi.eta.agent.model.catalog.AgentToolGroup
import io.github.mangi.eta.agent.model.catalog.AgentToolGroupCatalog
import io.github.mangi.eta.agent.model.catalog.AgentToolGroups
import io.github.mangi.eta.agent.model.AgentContextTokenBaseline
import io.github.mangi.eta.agent.model.AgentTokenEstimator
import io.github.mangi.eta.agent.model.AgentUserWireReplay
import io.github.mangi.eta.agent.model.AgentRequestContext
import io.github.mangi.eta.agent.model.catalog.AgentOpenVikingToolCatalog
import io.github.mangi.eta.agent.prompt.PromptCustomization
import io.github.mangi.eta.agent.prompt.PromptCustomizationStore
import io.github.mangi.eta.agent.prompt.SystemPromptSegment
import io.github.mangi.eta.agent.model.EditableSystemMessage
import io.github.mangi.eta.agent.runtime.FrozenPrefixState
import io.github.mangi.eta.agent.memory.openviking.OpenVikingOpening
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.runtime.ipc.AgentEvent
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.agent.memory.AgentMemoryContext
import io.github.mangi.eta.agent.skill.SkillContext
import io.github.mangi.eta.agent.roleplay.RoleplayRunContext
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.agent.tool.AgentToolCapabilities
import io.github.mangi.eta.agent.tool.AgentToolRequirements
import io.github.mangi.eta.agent.tool.RecipeRunSnapshot
import io.github.mangi.eta.data.model.AnthropicProviderSetting
import io.github.mangi.eta.data.model.CustomBody
import io.github.mangi.eta.data.model.CustomHeader
import io.github.mangi.eta.data.model.GeminiEndpointMode
import io.github.mangi.eta.data.model.GeminiProviderSetting
import io.github.mangi.eta.data.model.OpenAiEndpointMode
import io.github.mangi.eta.data.model.ModelReasoningCapabilities
import io.github.mangi.eta.data.model.ProviderAuthModes
import io.github.mangi.eta.data.model.ProviderTypes
import io.github.mangi.eta.data.model.ReasoningEffort
import io.github.mangi.eta.data.model.ToolRecipeConstants
import io.github.mangi.eta.data.provider.BuiltinProviders
import io.github.mangi.eta.data.provider.GeminiModelCapabilities
import io.github.mangi.eta.data.provider.ProviderSourceRegistry
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import io.github.mangi.eta.agent.terminal.TerminalExecutionContext
import org.json.JSONArray
import org.json.JSONObject
import io.github.mangi.eta.agent.model.AgentContextSnapshot
import io.github.mangi.eta.agent.model.AgentConversationCodec
import io.github.mangi.eta.agent.model.AgentLoop
import io.github.mangi.eta.agent.model.AgentPromptBuilder
import io.github.mangi.eta.agent.model.AgentToolBatchRecovery
import io.github.mangi.eta.agent.model.AssistantScreenContextProjection
import io.github.mangi.eta.agent.model.format.AgentTraceFormatter
import io.github.mangi.eta.agent.model.provider.gemini.GeminiEphemeralState

internal object AgentModelClient {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }
    private val traceFormatter = AgentTraceFormatter()

    interface DynamicToolGroupProjection {
        fun deferredGroups(): List<AgentToolGroup>
        fun appendTools(destination: JSONArray, openedGroupIds: Set<String>?)
    }

    fun loadConfig(): ModelConfig {
        val runtimeJson = Prefs.getString(Prefs.Keys.AGENT_RUNTIME_CONFIG_JSON)
        if (runtimeJson.isNotBlank()) {
            runCatching {
                json.decodeFromString<ModelConfig>(runtimeJson)
            }.getOrNull()?.let { runtime ->
                val thinkingAllowed = Prefs.isEnabled(Prefs.Keys.AGENT_THINKING_ENABLED)
                val effort = if (thinkingAllowed) {
                    runtime.effectiveReasoningEffort
                } else {
                    ReasoningEffort.OFF
                }
                return runtime.copy(
                    terminalTools = Prefs.isEnabled(Prefs.Keys.AGENT_TERMINAL_TOOLS),
                    browserTools = Prefs.isEnabled(Prefs.Keys.AGENT_BROWSER_TOOLS),
                    deviceDirectTools = Prefs.isEnabled(Prefs.Keys.AGENT_DEVICE_DIRECT_TOOLS),
                    deviceSensitiveReadTools =
                        Prefs.isEnabled(Prefs.Keys.AGENT_DEVICE_SENSITIVE_READ_TOOLS),
                    deviceSensitiveActionTools =
                        Prefs.isEnabled(Prefs.Keys.AGENT_DEVICE_SENSITIVE_ACTION_TOOLS),
                    thinkingEnabled = effort.enablesReasoning,
                    reasoningEffort = effort,
                    autoCompactionEnabled = Prefs.isEnabled(Prefs.Keys.AGENT_AUTO_COMPACTION_ENABLED),
                    subagentTools = Prefs.isEnabled(Prefs.Keys.AGENT_SUBAGENT_ENABLED),
                )
            }
        }
        return ModelConfig(
            providerId = "builtin-openai",
            providerName = "OpenAI",
            providerType = ProviderTypes.OPENAI_COMPATIBLE,
            providerSourceType = ProviderSourceRegistry.resolve(
                providerId = "builtin-openai",
                baseUrl = "https://api.openai.com/v1",
                providerType = ProviderTypes.OPENAI_COMPATIBLE,
            ),
            baseUrl = "https://api.openai.com/v1",
            apiKey = "",
            model = "gpt-5.5",
            modelDisplayName = "GPT-5.5",
            systemPrompt = BuiltinProviders.DEFAULT_SYSTEM_PROMPT,
            autoCompactionEnabled = Prefs.isEnabled(Prefs.Keys.AGENT_AUTO_COMPACTION_ENABLED),
            subagentTools = Prefs.isEnabled(Prefs.Keys.AGENT_SUBAGENT_ENABLED),
            terminalTools = Prefs.isEnabled(Prefs.Keys.AGENT_TERMINAL_TOOLS),
            browserTools = Prefs.isEnabled(Prefs.Keys.AGENT_BROWSER_TOOLS),
            deviceDirectTools = Prefs.isEnabled(Prefs.Keys.AGENT_DEVICE_DIRECT_TOOLS),
            deviceSensitiveReadTools =
                Prefs.isEnabled(Prefs.Keys.AGENT_DEVICE_SENSITIVE_READ_TOOLS),
            deviceSensitiveActionTools =
                Prefs.isEnabled(Prefs.Keys.AGENT_DEVICE_SENSITIVE_ACTION_TOOLS),
            thinkingEnabled = Prefs.isEnabled(Prefs.Keys.AGENT_THINKING_ENABLED),
            reasoningEffort = ReasoningEffort.fromLegacy(
                Prefs.isEnabled(Prefs.Keys.AGENT_THINKING_ENABLED)
            ),
        )
    }

    fun complete(
        config: ModelConfig,
        prompt: String,
        toolExecutor: ToolExecutor,
        images: List<ModelImage> = emptyList(),
        history: List<ConversationMessage> = emptyList(),
        provider: AgentProviderClient = ProviderClientFactory.getClient(config),
        runController: AgentRunController = AgentRunController(),
        skillContext: SkillContext = SkillContext.EMPTY,
        memoryContext: AgentMemoryContext = AgentMemoryContext.DISABLED,
        additionalTools: JSONArray = JSONArray(),
        executionContext: TerminalExecutionContext? = null,
        capabilitiesProvider: () -> AgentToolCapabilities = { AgentToolCapabilities(rootAvailable = false) },
        sessionId: String = java.util.UUID.randomUUID().toString(),
        compactOnly: Boolean = false,
        operationId: String = sessionId,
        initialUserMessageId: String = "user-$operationId",
        initialInputIsJobNotice: Boolean = false,
        initialSupplementIndex: Int = 0,
        roleplayContext: RoleplayRunContext? = null,
        rewriteReply: Boolean = false,
        assistantScreenContext: String = "",
        extraSystemContext: String = "",
        toolFilter: ((JSONArray) -> JSONArray)? = null,
        mcpProjection: DynamicToolGroupProjection? = null,
        mcpDeferred: Boolean = true,
        toolLoadingMode: String = Prefs.Keys.TOOL_LOADING_MODE_OFF,
        toolLoadingConversationId: String? = null,
        recipesEnabled: Boolean = false,
        recipeProjectionProvider: (AgentToolCapabilities) -> RecipeRunSnapshot = { RecipeRunSnapshot.EMPTY },
        frozenPrefix: FrozenPrefixState? = null,
        onFrozenPrefix: (FrozenPrefixState) -> Unit = {},
        maxToolRounds: Int? = null,
        initialTokenBaseline: AgentContextTokenBaseline? = null,
        onContextSnapshot: (AgentContextSnapshot) -> Unit = {},
        onTranscript: (List<ConversationMessage>) -> Unit = {},
        requestContext: AgentRequestContext? = null,
        openVikingToolNames: Set<String> = emptySet(),
        openVikingEnabled: Boolean = false,
        openVikingPrewarm: ((Set<String>) -> OpenVikingOpening.SystemPrompt)? = null,
        openVikingPromptAfterCompaction: (() -> OpenVikingOpening.SystemPrompt?)? = null,
        promptCustomization: PromptCustomization = PromptCustomizationStore.load(),
        assistantState: AssistantStatePrompt = AssistantStatePrompt(),
        assistantTurnGuidance: String = "",
        stateToolAccess: AssistantStateToolAccess = AssistantStateToolAccess.NONE,
        readOnlyFileTools: Boolean = config.terminalTools,
        unattendedPatrol: Boolean = false,
        onEvent: (AgentEvent) -> Unit = {}
    ): ModelResponse.Text {
        config.validate()
        val initialCapabilities = capabilitiesProvider()
        val freezePrefix = roleplayContext == null && !rewriteReply
        val progressiveMode = toolLoadingMode != Prefs.Keys.TOOL_LOADING_MODE_OFF && !rewriteReply
        val allowRecipes = recipesEnabled && roleplayContext == null && !rewriteReply
        fun recipeSnapshot(capabilities: AgentToolCapabilities) =
            if (allowRecipes) recipeProjectionProvider(capabilities) else RecipeRunSnapshot.EMPTY

        var recipes = recipeSnapshot(initialCapabilities)
        val mcpGroups = mcpProjection?.deferredGroups().orEmpty()
        fun deferredGroups() = if (progressiveMode) {
            mcpGroups.takeIf { mcpDeferred }.orEmpty() + recipes.deferredGroups()
        } else emptyList()
        val mcpTools = JSONArray().also { mcpProjection?.appendTools(it, null) }
        val extraTools = JSONArray(additionalTools.toString()).apply {
            for (index in 0 until mcpTools.length()) put(mcpTools.getJSONObject(index))
        }
        fun fullDirectory(capabilities: AgentToolCapabilities): JSONArray =
            AgentToolDirectory.buildForRun(
                config = config,
                capabilities = capabilities,
                memoryEnabled = memoryContext.enabled && !openVikingEnabled,
                memoryWritable = roleplayContext == null,
                openVikingTools = openVikingToolNames,
                additionalTools = extraTools,
                recipeTools = JSONArray().also { recipes.appendTools(it, null) },
                recipesEnabled = allowRecipes,
                recipeGroupsDeferred = progressiveMode,
                toolFilter = toolFilter,
                rewriteReply = rewriteReply,
                stateToolAccess = stateToolAccess,
                readOnlyFileTools = readOnlyFileTools,
                unattendedPatrol = unattendedPatrol,
            )

        val directory = fullDirectory(initialCapabilities)
        val dynamicGroups = deferredGroups()
        val historyGroups = if (progressiveMode) mcpGroups + recipes.deferredGroups() else emptyList()
        val prefixInputs = JSONArray(additionalTools.toString()).apply {
            if (promptCustomization.active) put(promptCustomization.revision)
            if (assistantState.independentPersona) put("assistant-state")
            if (stateToolAccess != AssistantStateToolAccess.NONE) put(stateToolAccess.name)
            if (!progressiveMode || !mcpDeferred) put(mcpTools)
            put(JSONArray(dynamicGroups.map { group ->
                JSONArray(listOf(group.id, group.summary, JSONArray(group.toolNames)))
            }))
            put(JSONArray(AgentToolDirectory.schemas(directory).filterKeys {
                it.startsWith(ToolRecipeConstants.TOOL_PREFIX) || it in AgentRecipeToolCatalog.names
            }.values))
            put(toolLoadingMode).put(mcpDeferred).put(allowRecipes)
            if (unattendedPatrol) put("unattended-patrol").put(2).put(readOnlyFileTools)
        }
        var epoch = FrozenPrefixState.Epoch(
            modelKey = "${config.providerId}:${AgentTokenEstimator.modelKey(config)}",
            configurationRevision = prefixRevision(config, memoryContext.enabled, openVikingEnabled,
                openVikingToolNames, prefixInputs, extraSystemContext),
            compactionEpoch = history.lastOrNull { it.contextSummary }?.compactionEpochId.orEmpty(),
        )
        val restored = frozenPrefix?.takeIf {
            freezePrefix && history.isNotEmpty() && it.epoch == epoch && !it.reselectNativeGroupsOnResume &&
                it.capabilities.rootAvailable == initialCapabilities.rootAvailable
        }
        val restoredTools = restored?.let { runCatching { JSONArray(it.publishedToolsJson) }.getOrNull() }
        val restoredSystem = restored?.let { state ->
            runCatching {
                JSONArray(state.prompt.systemMessagesJson).apply {
                    for ((index, metadata) in state.prompt.segmentMetadata) {
                        val segment = SystemPromptSegment.entries.firstOrNull { it.id == metadata.id } ?: continue
                        val text = optJSONObject(index)?.optString("content") ?: continue
                        put(index, EditableSystemMessage(segment, metadata.overridden, text))
                    }
                }
            }.getOrNull()
        }
        val initialOpened = if (progressiveMode) {
            AgentToolGroups.openedGroupsFromHistory(history, historyGroups)
        } else emptySet()
        val nativeGroups = if (progressiveMode) {
            restored?.nativeGroups ?: resolveNativeGroups(
                toolLoadingConversationId, prompt, history, initialOpened, toolNames(directory), recipes.deferredGroups(),
            )
        } else emptySet()
        val projection = if (progressiveMode || allowRecipes) AgentProgressiveTools(
            mode = toolLoadingMode,
            dynamicGroups = dynamicGroups,
            nativeGroups = nativeGroups,
            initialOpened = initialOpened,
            liveRecipeSchema = if (allowRecipes) {
                { name ->
                    recipeSnapshot(capabilitiesProvider()).schema(name)?.let { schema ->
                        val candidate = JSONArray().put(schema)
                        AgentToolDirectory.schemas(toolFilter?.invoke(candidate) ?: candidate)[name]
                    }
                }
            } else null,
        ) else null
        val tools = projection?.project(directory, restoredTools) ?: restoredTools ?: directory
        val useOpenVikingPrompt = openVikingEnabled && roleplayContext == null && !rewriteReply
        val activeOpenVikingTools = toolNames(tools).intersect(AgentOpenVikingToolCatalog.names)
        var openVikingPrompt = openVikingPrewarm?.takeIf { useOpenVikingPrompt }?.invoke(activeOpenVikingTools)
            ?: OpenVikingOpening.SystemPrompt()
        fun localSystemMessages(rootAvailable: Boolean): JSONArray = AgentPromptBuilder.buildLocalSystemMessages(
            config, skillContext, memoryContext, rootAvailable, roleplayContext, executionContext,
            extraSystemContext, useOpenVikingPrompt, projection?.indexMessage(), promptCustomization,
            independentState = assistantState.independentPersona,
        )

        // 状态文件和远程人格都是后缀，编辑文件时不回收已保存的稳定系统段。
        fun appendRemotePrompt(messages: JSONArray) {
            if (roleplayContext == null) AgentPromptBuilder.appendStateAndRemoteMemory(
                messages, assistantState, useOpenVikingPrompt, activeOpenVikingTools, openVikingPrompt, promptCustomization,
            )
            if (assistantTurnGuidance.isNotBlank()) messages.put(
                JSONObject().put("role", "system").put("content", assistantTurnGuidance),
            )

        }

        // Only the local system prefix is stored in the conversation checkpoint.
        // OpenViking persona text is attached from its encrypted cache on every run.
        val messages = restoredSystem ?: localSystemMessages(initialCapabilities.rootAvailable)
        var localSystemCount = messages.length()
        appendRemotePrompt(messages)
        var systemCount = messages.length()
        val replayScope = AgentUserWireReplay.Scope(sessionId, epoch)
        history.forEach { item ->
            runCatching { AgentConversationCodec.toJsonObject(item) }.getOrNull()?.let { message ->
                if (freezePrefix) AgentUserWireReplay.restore(replayScope, item, message)
                messages.put(message)
            }
        }
        messages.put(if (initialInputIsJobNotice) AgentConversationCodec.jobNoticeMessage(prompt)
            else AgentConversationCodec.userMessage(prompt, images))
        if (rewriteReply) {
            messages.put(messages.length() - 1, AgentConversationCodec.userTextMessage(
                "请只改写下面这条角色回复，保持已有事实与实际工具结果，以当前角色设定改善表达。" +
                    "这不是重新执行任务；不得调用任何工具、重读设备、更新记忆或编造缺失证据。只输出替代正文。\n" +
                    "<reply_to_rewrite>\n$prompt\n</reply_to_rewrite>",
            ))
        } else if (!compactOnly) {
            messages.getJSONObject(messages.length() - 1).put("_eta_message_id", initialUserMessageId)
            AssistantScreenContextProjection.attach(messages.getJSONObject(messages.length() - 1), assistantScreenContext)
        }
        if (!compactOnly && config.providerType == ProviderTypes.GEMINI) {
            GeminiEphemeralState.markRunStart(messages.getJSONObject(messages.length() - 1))
        }
        if (compactOnly) messages.remove(messages.length() - 1)
        val transcript = JSONArray()
        var lastSavedPrefix = restored
        var reselectNativeGroupsOnResume = false
        fun publishPrefix(capabilities: AgentToolCapabilities, tools: JSONArray) {
            if (!freezePrefix) return
            val localSystem = JSONArray((0 until localSystemCount).map(messages::getJSONObject))
            val segmentMetadata = (0 until localSystem.length()).mapNotNull { index ->
                val message = localSystem.optJSONObject(index) as? EditableSystemMessage ?: return@mapNotNull null
                index to FrozenPrefixState.SegmentMetadata(message.segment.id, message.overridden)
            }.toMap()
            val next = FrozenPrefixState(
                epoch = epoch,
                capabilities = capabilities,
                prompt = FrozenPrefixState.Prompt(localSystem.toString(), segmentMetadata),
                publishedToolsJson = tools.toString(),
                nativeGroups = nativeGroups,
                toolLoadingMode = toolLoadingMode,
                reselectNativeGroupsOnResume = reselectNativeGroupsOnResume,
            )
            if (next != lastSavedPrefix) {
                onFrozenPrefix(next)
                lastSavedPrefix = next
            }
        }

        fun refreshSystemMessages(rootAvailable: Boolean) {
            val system = localSystemMessages(rootAvailable)
            localSystemCount = system.length()
            appendRemotePrompt(system)
            if (system.length() == systemCount) {
                for (index in 0 until systemCount) messages.put(index, system.getJSONObject(index))
                return
            }
            val history = (systemCount until messages.length()).map(messages::getJSONObject)
            while (messages.length() > 0) messages.remove(messages.length() - 1)
            for (index in 0 until system.length()) messages.put(system.getJSONObject(index))
            history.forEach(messages::put)
            systemCount = system.length()
        }
        onEvent(
            AgentEvent.RunStarted(
                initialImages = images.size,
                initialImageBytes = images.sumOf { it.bytes },
                toolCount = tools.length(),
                terminalTools = config.terminalTools
            )
        )
        // 工具目录与系统提示都是请求前缀，按轮重算会让一次瞬时状态抖动废掉整段缓存。
        // Root 授权真正变化时整体重建；其余能力只增不减：短暂不可用的工具仍保留，执行时自行报告错误码。
        var promptRootAvailable = initialCapabilities.rootAvailable
        var publishedTools = tools
        publishPrefix(initialCapabilities, publishedTools)
        fun toolsForRound(): JSONArray {
            val capabilities = capabilitiesProvider()
            if (capabilities.rootAvailable != promptRootAvailable) {
                promptRootAvailable = capabilities.rootAvailable
                recipes = recipeSnapshot(capabilities)
                val fresh = fullDirectory(capabilities)
                publishedTools = projection?.project(fresh, dynamicGroups = deferredGroups()) ?: fresh
                refreshSystemMessages(capabilities.rootAvailable)
                publishPrefix(capabilities, publishedTools)
                return publishedTools
            }
            // Discovery mutates the available groups without republishing the provider prefix.
            if (progressiveMode) return publishedTools
            val published = toolNames(publishedTools)
            val fresh = fullDirectory(capabilities)
            val projected = projection?.project(fresh) ?: fresh
            val added = (0 until projected.length()).map(projected::getJSONObject).filter { toolName(it) !in published }
            if (added.isNotEmpty()) {
                publishedTools = JSONArray(publishedTools.toString()).also { merged -> added.forEach(merged::put) }
                publishPrefix(capabilities, publishedTools)
            }
            if (projection != null && !toolNames(projected).containsAll(published)) {
                projection.usePublishedTools(publishedTools)
            }
            return publishedTools
        }
        fun dispatch(call: ToolCall): ToolResult {
            val unavailable = AgentToolRequirements.find(call.name)
                ?.let { capabilitiesProvider().unavailableCode(call.name) }
            return if (unavailable == null) toolExecutor.execute(call) else ToolResult(
                JSONObject().put("ok", false).put("code", unavailable)
                    .put("message", "该工具当前不可用（$unavailable），本次未执行").toString(),
            )
        }
        val loop = AgentLoop(
            transcript = transcript,
            systemCount = systemCount,
            operationId = operationId,
            onContextSnapshot = if (rewriteReply) ({ _ -> }) else onContextSnapshot,
            onTranscript = onTranscript,
            sessionId = sessionId,
            config = config,
            messages = messages,
            tools = tools,
            provider = provider,
            toolExecutor = ToolExecutor { call ->
                projection?.execute(call, ::dispatch) ?: dispatch(call)
            },
            runController = runController,
            traceFormatter = traceFormatter,
            onEvent = { event ->
                onEvent(event)
                if (event is AgentEvent.ContextCompaction &&
                    event.phase == AgentEvent.ContextCompaction.PHASE_COMPLETED
                ) {
                    toolLoadingConversationId?.let(Prefs::unlockToolLoadingModeAtCompaction)
                    reselectNativeGroupsOnResume = toolLoadingConversationId != null || progressiveMode
                    epoch = epoch.copy(compactionEpoch = event.operationId)
                    if (useOpenVikingPrompt) {
                        openVikingPromptAfterCompaction?.invoke()?.let { openVikingPrompt = it }
                    }
                    // Rebuild the stable inputs only when the context epoch changes.
                    refreshSystemMessages(promptRootAvailable)
                    publishPrefix(capabilitiesProvider(), publishedTools)
                }
            },
            requestContext = requestContext,
            maxToolRounds = maxToolRounds,
            systemCountProvider = { systemCount },
            dynamicToolGroups = historyGroups,
            preserveOpenedToolGroups = progressiveMode,
            initialTokenBaseline = initialTokenBaseline,
            purpose = if (rewriteReply) ProviderRequestPurpose.REPLY_REWRITE else ProviderRequestPurpose.CHAT,
            roleplayContext = roleplayContext,
            initialSupplementIndex = initialSupplementIndex,
            omittedSystemSegments = promptCustomization.takeIf { it.active }?.let { edits ->
                val blank = edits.segmentOverrides.filterValues(String::isBlank).keys
                if (edits.overrideFor(SystemPromptSegment.FULL) == null) blank
                else blank + SystemPromptSegment.entries.filterNot {
                    it == SystemPromptSegment.FULL || it.remotePersona || it.assistantState
                }.map { it.id }
            },
            toolsForRound = ::toolsForRound,
        )
        val result = try {
            if (compactOnly) loop.compactOnly() else loop.run()
        } catch (throwable: Throwable) {
            if (!rewriteReply && !compactOnly) {
                runCatching { loop.checkpointContext() }.exceptionOrNull()?.takeIf { it !== throwable }
                    ?.let(throwable::addSuppressed)
            }
            throw AgentModelExecutionException(
                cause = throwable,
                contextSnapshot = if (rewriteReply) null else loop.contextSnapshot(),
                reasoningContent = loop.reasoningSnapshot(),
                transcript = AgentToolBatchRecovery.completeInterrupted(AgentConversationCodec.transcript(
                    transcript,
                    0,
                )),
            )
        }
        if (freezePrefix) AgentUserWireReplay.remember(AgentUserWireReplay.Scope(sessionId, epoch), messages, systemCount)
        return ModelResponse.Text(
            content = result.content,
            contextSnapshot = if (rewriteReply) null else loop.contextSnapshot(),
            reasoningContent = result.reasoningContent,
            transcript = AgentConversationCodec.transcript(
                transcript,
                0,
            ),
        )
    }

    internal fun historyToolCalls(message: ConversationMessage): List<ToolCall> {
        if (message.toolCallsJson.isBlank()) return emptyList()
        val calls = runCatching { JSONArray(message.toolCallsJson) }.getOrNull() ?: return emptyList()
        return AgentConversationCodec.parseToolCalls(JSONObject().put("tool_calls", calls))
    }

    internal fun historyToolNames(history: List<ConversationMessage>): Set<String> =
        history.flatMap(::historyToolCalls).mapTo(linkedSetOf()) { call ->
            AgentToolGroupCatalog.target(call)?.name ?: call.name
        }

    private fun resolveNativeGroups(
        conversationId: String?,
        prompt: String,
        history: List<ConversationMessage>,
        historyGroups: Set<String>,
        availableTools: Set<String>,
        recipeGroups: List<AgentToolGroup>,
    ): Set<String> {
        conversationId?.let(Prefs::nativeToolGroups)?.let { return it.groups }
        val eligible = (AgentToolGroups.deferredGroups + recipeGroups).filter { it.toolNames.any(availableTools::contains) }
            .mapTo(linkedSetOf()) { it.id }
        val used = historyGroups.intersect(eligible)
        val groups = if (history.none { it.role == "user" }) {
            used + AgentToolGroups.predictFromText(prompt, eligible::contains)
        } else used
        if (conversationId != null) Prefs.setNativeToolGroups(conversationId, groups, frozen = true)
        return groups
    }

    private fun prefixRevision(
        config: ModelConfig,
        memoryEnabled: Boolean,
        openVikingEnabled: Boolean,
        openVikingTools: Set<String>,
        additionalTools: JSONArray,
        extraSystemContext: String,
    ): String {
        val data = JSONArray(listOf(1, config.systemPrompt, config.terminalTools, config.browserTools,
            config.deviceDirectTools, config.deviceSensitiveReadTools, config.deviceSensitiveActionTools,
            config.subagentTools, config.usesHostedWebSearch, config.hostedWebSearchToolName,
            memoryEnabled, openVikingEnabled, openVikingTools.sorted().joinToString(","),
            Prefs.disabledTools().sorted().joinToString(","), additionalTools.toString(), extraSystemContext))
        return java.security.MessageDigest.getInstance("SHA-256")
            .digest(data.toString().toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    private fun toolName(tool: JSONObject): String? = tool.optJSONObject("function")?.optString("name")

    private fun toolNames(tools: JSONArray): Set<String> =
        (0 until tools.length()).mapNotNullTo(mutableSetOf()) { toolName(tools.getJSONObject(it)) }

    private fun ModelConfig.validate() {
        require(baseUrl.isNotBlank()) {
            AppStrings.get(R.string.model_err_base_url_required, "请先配置 API 地址")
        }
        when {
            authMode == ProviderAuthModes.API_KEY -> require(apiKey.isNotBlank()) {
                AppStrings.get(R.string.model_err_api_key_required, "请先配置 API Key")
            }
            ProviderAuthModes.isOAuth(authMode) -> {
                require(providerId.isNotBlank()) {
                    AppStrings.get(
                        R.string.model_err_oauth_provider_required,
                        "账号登录缺少服务商标识，请重新选择服务商",
                    )
                }
                require(apiKey.isEmpty()) {
                    AppStrings.get(
                        R.string.model_err_oauth_api_key_forbidden,
                        "账号登录配置不能包含 API Key",
                    )
                }
            }
            else -> error(
                AppStrings.get(R.string.model_err_auth_mode_unsupported, "不支持的服务商认证方式")
            )
        }
        require(model.isNotBlank()) {
            AppStrings.get(R.string.model_err_model_required, "请先配置模型名")
        }
        require(
            reasoningCapabilities?.mandatory != true ||
                effectiveReasoningEffort != ReasoningEffort.OFF
        ) {
            AppStrings.get(
                R.string.model_err_mandatory_thinking,
                "当前模型强制启用思考，不能选择 Off 或禁用思考权限",
            )
        }
        if (extraBodyJson.isNotBlank()) {
            runCatching { JSONObject(extraBodyJson) }
                .getOrElse { throwable ->
                    error(
                        AppStrings.get(
                            R.string.model_err_extra_body_invalid,
                            "额外请求体 JSON 无效：%1\$s",
                            throwable.message ?: throwable.javaClass.simpleName,
                        )
                    )
                }
        }
    }

    fun buildUserHistoryMessage(
        text: String,
        images: List<ModelImage>,
        isJobNotice: Boolean = false,
    ): ConversationMessage = AgentConversationCodec.durableMessage(
        if (isJobNotice) AgentConversationCodec.jobNoticeMessage(text) else AgentConversationCodec.userMessage(text, images),
    )

    internal fun summarizeOpenUriArguments(argumentsJson: String): String =
        traceFormatter.summarizeOpenUriArguments(argumentsJson)

    internal fun summarizeBrowserToolArguments(argumentsJson: String): String =
        traceFormatter.summarizeBrowserArguments(argumentsJson)

    internal fun summarizeToolResult(toolName: String, result: ToolResult): String =
        traceFormatter.summarizeResult(toolName, result)

    @Serializable
    data class ModelConfig(
        val providerId: String = "",
        val providerName: String = "",
        val providerType: String = ProviderTypes.OPENAI_COMPATIBLE,
        val providerSourceType: String = "",
        val baseUrl: String,
        val apiKey: String,
        val model: String,
        val modelDisplayName: String = "",
        val contextWindow: Int? = null,
        val systemPrompt: String,
        val anthropicVersion: String = AnthropicProviderSetting.DEFAULT_ANTHROPIC_VERSION,
        val openAiEndpointMode: String = OpenAiEndpointMode.CHAT_COMPLETIONS,
        val geminiEndpointMode: String = GeminiEndpointMode.AI_STUDIO,
        val vertexProject: String = "",
        val vertexLocation: String = GeminiProviderSetting.DEFAULT_VERTEX_LOCATION,
        val hostedWebSearchEnabled: Boolean = false,
        val supportsSearchSuggestions: Boolean = false,
        val terminalTools: Boolean = false,
        val browserTools: Boolean = true,
        val deviceDirectTools: Boolean = true,
        val deviceSensitiveReadTools: Boolean = false,
        val deviceSensitiveActionTools: Boolean = false,
        val thinkingEnabled: Boolean = false,
        val reasoningEffort: ReasoningEffort? = null,
        val reasoningCapabilities: ModelReasoningCapabilities? = null,
        val extraBodyJson: String = "",
        val customHeaders: List<CustomHeader> = emptyList(),
        val customBody: List<CustomBody> = emptyList(),
        val autoCompactionEnabled: Boolean = Prefs.Keys.BOOLEAN_DEFAULTS.getValue(Prefs.Keys.AGENT_AUTO_COMPACTION_ENABLED),
        val subagentTools: Boolean = Prefs.Keys.BOOLEAN_DEFAULTS.getValue(Prefs.Keys.AGENT_SUBAGENT_ENABLED),
        val authMode: String = ProviderAuthModes.API_KEY,
    ) {
        val usesHostedWebSearch: Boolean
            get() = hostedWebSearchEnabled && when (providerType) {
                ProviderTypes.OPENAI_COMPATIBLE -> openAiEndpointMode == OpenAiEndpointMode.RESPONSES
                ProviderTypes.GEMINI -> GeminiEndpointMode.normalize(geminiEndpointMode) == GeminiEndpointMode.AI_STUDIO &&
                    supportsSearchSuggestions && GeminiModelCapabilities.supportsHostedSearch(model)
                else -> false
            }

        val hostedWebSearchToolName: String
            get() = if (providerType == ProviderTypes.GEMINI) "google_search" else "web_search"

        val effectiveReasoningEffort: ReasoningEffort
            get() = reasoningEffort ?: ReasoningEffort.fromLegacy(thinkingEnabled)

        /** 未知窗口不阻断对话：只关闭依赖窗口的自动压缩，手动压缩与服务商溢出错误照常可用。 */
        val knownContextWindow: Int?
            get() = contextWindow?.takeIf { it > 0 }
    }

    @Serializable
    data class ConversationMessage(
        val role: String,
        val content: String = "",
        val contentJson: String = "",
        val toolCallId: String = "",
        val reasoningContent: String = "",
        val toolCallsJson: String = "",
        val contextSummary: Boolean = false,
        val compactedUserTurns: Int = 0,
        val summaryThroughUserTurn: Int = 0,
        val messageId: String = "",
        val compactionArchiveId: String = "",
        val compactionEpochId: String = "",
    )

    fun interface ToolExecutor {
        fun execute(toolCall: ToolCall): ToolResult
    }

    data class ToolCall(
        val id: String,
        val name: String,
        val argumentsJson: String,
        val round: Int = 1,
    )

    data class ToolResult(
        val content: String,
        val images: List<ModelImage> = emptyList(),
        /** Sensitivity metadata for callers and display. Durable replay preserves tool text. */
        val sensitive: Boolean = false,
        val command: String? = null,
    )

    /** 图片引用：入口侧可为本地 URI/路径，进入模型协议前必须解析为远程 URL 或 data URL。 */
    data class ModelImage(
        val reference: String,
        val mimeType: String,
        val bytes: Int,
        val width: Int? = null,
        val height: Int? = null,
        val source: String = "unknown",
        /** 截图已具有可上传编码，跨进程物化时保留字节，不走附件转码。 */
        val preserveOriginal: Boolean = false,
    )

    sealed interface ModelResponse {
        data class Text(
            val content: String,
            val reasoningContent: String = "",
            val transcript: List<ConversationMessage> = emptyList(),
            val contextSnapshot: AgentContextSnapshot? = null,
        ) : ModelResponse
    }

}

internal class AgentModelExecutionException(
    cause: Throwable,
    val reasoningContent: String,
    val transcript: List<AgentModelClient.ConversationMessage>,
    val contextSnapshot: AgentContextSnapshot? = null,
) : RuntimeException(cause.message ?: cause.javaClass.simpleName, cause)
