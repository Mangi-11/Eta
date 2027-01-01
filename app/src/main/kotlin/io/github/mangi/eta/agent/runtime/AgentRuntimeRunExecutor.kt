package io.github.mangi.eta.agent.runtime

import android.content.Context
import android.os.Handler
import android.os.Looper
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.accessibility.AgentAccessibilityKeeper
import io.github.mangi.eta.agent.browser.AgentBrowserSession
import io.github.mangi.eta.agent.browser.BrowserSessionRegistry
import io.github.mangi.eta.agent.device.AgentDeviceProfile
import io.github.mangi.eta.agent.mind.MindDeepResearchRunner
import io.github.mangi.eta.agent.mind.MindPulseSandboxRegistry
import io.github.mangi.eta.agent.mind.ProactiveActionGate
import io.github.mangi.eta.agent.model.AgentComposerDirectives
import io.github.mangi.eta.agent.model.AgentComposerPromptExpander
import io.github.mangi.eta.agent.model.AgentContextReference
import io.github.mangi.eta.agent.model.AgentConversationCodec
import io.github.mangi.eta.agent.model.AgentSessionContextCache
import io.github.mangi.eta.agent.model.AgentMessage
import io.github.mangi.eta.agent.model.AgentMindVaultTarget
import io.github.mangi.eta.agent.model.catalog.AgentConversationToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentMindToolCatalog
import io.github.mangi.eta.agent.tool.chat.ConversationHistoryTool
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AgentModelExecutionException
import io.github.mangi.eta.agent.model.provider.AgentModelFailure
import io.github.mangi.eta.agent.model.provider.AgentHttpClient
import io.github.mangi.eta.agent.imagegen.ImageGenToolCatalog
import io.github.mangi.eta.agent.imagegen.ImageGenToolExecutor
import io.github.mangi.eta.agent.memory.AgentMemoryContext
import io.github.mangi.eta.agent.memory.AgentMemoryContextBuilder
import io.github.mangi.eta.agent.memory.ConversationMemoryPins
import io.github.mangi.eta.agent.roleplay.CharacterMemoryTools
import io.github.mangi.eta.agent.project.ProjectRunContext
import io.github.mangi.eta.agent.roleplay.RoleplayRunContext
import io.github.mangi.eta.agent.terminal.TerminalExecutionContext
import io.github.mangi.eta.agent.scheduler.ScheduledTaskRunContext
import io.github.mangi.eta.agent.scheduler.ScheduledTaskToolCatalog
import io.github.mangi.eta.agent.scheduler.ScheduledTaskToolExecutor
import io.github.mangi.eta.agent.subagent.AgentSubagentToolCatalog
import io.github.mangi.eta.agent.subagent.SubagentExecutor
import io.github.mangi.eta.agent.subagent.SubagentSessionStore
import io.github.mangi.eta.agent.mcp.McpRunSnapshot
import io.github.mangi.eta.agent.mcp.McpToolExecutor
import io.github.mangi.eta.agent.mcp.RoutingToolExecutor
import io.github.mangi.eta.agent.overlay.AgentOverlayVisibilityPolicy
import io.github.mangi.eta.agent.skill.SkillCompatibilityChecker
import io.github.mangi.eta.agent.skill.SkillContext
import io.github.mangi.eta.agent.skill.SkillIndexService
import io.github.mangi.eta.agent.skill.SkillLoader
import io.github.mangi.eta.agent.skill.SkillRuntime
import io.github.mangi.eta.agent.skill.PublicGitHubSkillSource
import io.github.mangi.eta.agent.tool.AgentLocalTools
import io.github.mangi.eta.agent.tool.AgentToolRequirements
import io.github.mangi.eta.agent.tool.AgentToolCapabilities
import io.github.mangi.eta.agent.tool.PendingSkillConflictCapabilityParser
import io.github.mangi.eta.agent.tool.ToolExecutionDecision
import io.github.mangi.eta.agent.voice.EtaAssistantOverlayService
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.core.safeLogType
import io.github.mangi.eta.data.mind.MindVaultRepository
import io.github.mangi.eta.data.mind.MindVolume
import io.github.mangi.eta.data.model.McpServerSetting
import io.github.mangi.eta.data.model.ScheduledTaskSessionMode
import io.github.mangi.eta.data.repository.AgentMemoryRepository
import io.github.mangi.eta.data.repository.ImageGenSettingsRepository
import io.github.mangi.eta.data.repository.McpServerRepository
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import io.github.mangi.eta.agent.runtime.archive.AgentExternalArchivePayload
import io.github.mangi.eta.agent.runtime.archive.AgentRunArchiveStore
import io.github.mangi.eta.agent.runtime.archive.AgentRunCheckpointRecorder
import io.github.mangi.eta.agent.runtime.archive.AgentRunCheckpointStore
import io.github.mangi.eta.agent.runtime.archive.recoveryProjection
import io.github.mangi.eta.agent.runtime.ipc.AgentEvent
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeWire
import io.github.mangi.eta.agent.runtime.ipc.AgentUiHandoffPayload

/**
 * 单次 Runtime run 的阻塞执行器。
 *
 * 它只拥有模型、工具和终态提交，不持有 Service、Messenger、Compose 或 WindowManager 状态。
 * 所有外部副作用都通过窄回调交回宿主。
 */
internal class AgentRuntimeRunExecutor(
    context: Context,
    private val currentPermissions: () -> AgentRuntimePolicy.Permissions,
    private val snapshotRequest: (AgentRuntimeWire.RunRequest) -> AgentRuntimeWire.RunRequest,
    private val guiControl: GuiControlCoordinator,
    private val onAcceptedEvent: (AgentEvent, EntrySurfaceGuard?) -> Unit,
    private val onFinalizing: () -> Unit = {},
    private val persistArtifacts: (
        AgentRuntimeWire.RunRequest,
        AgentRuntimeWire.RunResult,
        List<AgentEvent>,
    ) -> Unit,
) {
    data class Outcome(
        val result: AgentRuntimeWire.RunResult,
        val entrySurfaceGuard: EntrySurfaceGuard?,
        val completedRequest: AgentRuntimeWire.RunRequest? = null,
        val response: AgentModelClient.ModelResponse.Text? = null,
        val shouldUpdateHost: Boolean,
    )

    private val appContext = context.applicationContext

    fun execute(
        session: AgentRuntimeSession,
        request: AgentRuntimeWire.RunRequest,
    ): Outcome {
        val runController = session.controller
        val archivedEvents = AgentRunArchiveStore.createEventBuffer(request.handoff)
        var entrySurfaceGuard: EntrySurfaceGuard? = null
        var toolExecutor: AutoCloseable? = null
        var toolsBinding: AgentRunController.ResourceBinding? = null
        var guiRun: GuiControlCoordinator.RunControl? = null
        var browserBinding: AutoCloseable? = null
        var disposableBrowserKey: String? = null
        var isolatedProactiveBrowser: AgentBrowserSession? = null
        val proactiveBrowserDisposeRequested = java.util.concurrent.atomic.AtomicBoolean(false)
        var pulseGate: ProactiveActionGate? = null
        var response: AgentModelClient.ModelResponse.Text? = null
        var cancelled = false
        var checkpointRecorder: AgentRunCheckpointRecorder? = null
        val timing = AgentRunTiming(AndroidAgentLogger)

        // 失败清理需要在 try 外拿到会话 id。
        var memoryConversationId: String? = null
        val result = try {
            val contextWindow = request.config.knownContextWindow
            checkpointRecorder = AgentRunCheckpointRecorder.create(appContext, request)
            entrySurfaceGuard = EntrySurfaceGuard.from(
                handoff = request.handoff,
                logger = AndroidAgentLogger,
                etaVoiceSurfaceDismissal = {
                    EtaAssistantOverlayService.dismissForForegroundOperation(appContext)
                },
            )
            val skillIndexService = SkillRuntime.createIndexService(appContext)
            val skillLoader = SkillRuntime.createLoader(appContext)
            val skillResourceReader = SkillRuntime.createResourceReader(appContext)
            val skillPackageInstaller = SkillRuntime.createPackageInstaller(appContext)
            val githubSkillSource = PublicGitHubSkillSource(
                cacheRoot = appContext.cacheDir,
                baseClient = AgentHttpClient.client,
                sharedCache = PublicGitHubSkillSource.processCache,
            )
            val skillContext = runCatching {
                SkillContext(
                    installedSkills = skillIndexService.listInstalledSkills()
                        .filter { SkillCompatibilityChecker.evaluate(it).available },
                )
            }.getOrElse { error ->
                AndroidAgentLogger.warn("Agent skill index load skipped: type=${error.safeLogType()}")
                SkillContext.EMPTY
            }
            val memoryEnabled = runBlocking { AgentMemoryRepository.isEnabled() }
            val uiPayload = request.handoff
                ?.takeIf { it.source == AgentRuntimeWire.AGENT_UI_HANDOFF_SOURCE }
                ?.let { AgentUiHandoffPayload.from(it.payload) }
            val scheduledRunContext = request.handoff
                ?.takeIf { it.source == AgentRuntimeWire.SCHEDULED_TASK_HANDOFF_SOURCE }
                ?.let { AgentExternalArchivePayload.from(it.payload)?.adapterPayload }
                ?.let(ScheduledTaskRunContext::fromAdapterPayload)
            val conversationId = uiPayload?.conversationId
                ?.takeIf { it.isNotBlank() }
            memoryConversationId = conversationId
            val roleplayContext = conversationId?.let { id ->
                runBlocking { RoleplayRunContext.resolve(appContext, id, contextWindow, memoryEnabled) }
            }
            val baseTerminalContext = TerminalExecutionContext.capture(appContext)
            val projectContext = conversationId?.let { id ->
                runBlocking { ProjectRunContext.resolve(appContext, id, baseTerminalContext) }
            }
            val effectiveTerminalContext = projectContext?.applyTo(baseTerminalContext) ?: baseTerminalContext
            if (request.operation == AgentRuntimeWire.OP_REWRITE_REPLY) {
                require(roleplayContext != null) {
                    AppStrings.get(R.string.runtime_err_rewrite_roleplay_only, "只有角色会话可以改写角色回复")
                }
                val target = request.rewriteTargetMessageId?.takeIf { it.isNotBlank() && it.length <= 256 }
                    ?: throw IllegalArgumentException(
                        AppStrings.get(R.string.runtime_err_rewrite_target_missing, "缺少有效的角色回复目标")
                    )
                require(runBlocking {
                    EtaDatabase.get(appContext).conversationDao().hasAssistantMessage(conversationId, target)
                }) {
                    AppStrings.get(
                        R.string.runtime_err_rewrite_target_not_found,
                        "角色回复目标不存在或不属于当前会话",
                    )
                }
            }
            val characterMemoryTools = roleplayContext?.let { roleplay ->
                CharacterMemoryTools(appContext, roleplay.characterId) {
                    runBlocking { AgentMemoryRepository.isEnabled() }
                }
            }
            val memoryContext = if (memoryEnabled) {
                runCatching {
                    ConversationMemoryPins.contextFor(
                        conversationId = conversationId,
                        snapshot = AgentMemoryRepository.snapshot(),
                        contextWindow = request.config.contextWindow,
                    )
                }.getOrElse { throwable ->
                    AndroidAgentLogger.warnThrottled("agent_memory_context_failed") {
                        "Agent memory context unavailable: type=${throwable.safeLogType()}"
                    }
                    AgentMemoryContextBuilder.empty(request.config.contextWindow)
                }
            } else {
                AgentMemoryContext.DISABLED
            }
            if (request.config.terminalTools || request.config.deviceDirectTools) {
                // 启动探测由 App 拥有；模型首轮等待其结果，并在历史曾授权但临时未就绪时自动复检。
                runController.throwIfCancelled()
                io.github.mangi.eta.agent.device.RootAccess.awaitOrRetryIfPreviouslyGranted(appContext)
            }
            val pendingSkillConflict = PendingSkillConflictCapabilityParser.parse(request.history)
            val isMindPulseRun = request.handoff?.source == AgentRuntimeWire.ETA_MIND_PULSE_HANDOFF_SOURCE
            if (isMindPulseRun) {
                pulseGate = MindPulseSandboxRegistry.get(request.runId)?.gate
                    ?: ProactiveActionGate(initiallyTainted = true)
            }
            val mcpSnapshot = if (isMindPulseRun || scheduledRunContext?.capabilities?.mcpTools == false) {
                McpRunSnapshot.EMPTY
            } else {
                runBlocking {
                    runCatching { McpRunSnapshot.load() }.getOrElse { throwable ->
                        AndroidAgentLogger.warnThrottled("agent_mcp_snapshot_failed") {
                            "MCP tool snapshot unavailable: type=${throwable.safeLogType()}"
                        }
                        McpRunSnapshot.EMPTY
                    }
                }
            }
            val mcpTools = JSONArray().also(mcpSnapshot::appendModelTools)
            val browserKey = AgentConversationIdentity.fromHandoff(request.handoff, request.runId)
            val targetBrowserSession = if (isMindPulseRun) {
                lateinit var proactiveSession: AgentBrowserSession
                proactiveSession = AgentBrowserSession(
                    onIdle = {
                        if (proactiveBrowserDisposeRequested.get()) {
                            Handler(Looper.getMainLooper()).post {
                                runCatching {
                                    if (proactiveSession.releaseIdlePage(dispose = true)) {
                                        io.github.mangi.eta.agent.browser.BrowserWebViewController
                                            .clearIsolatedProfileData(ProactiveActionGate.ISOLATED_BROWSER_PROFILE)
                                    }
                                }
                            }
                        }
                    },
                    isolatedProfileName = ProactiveActionGate.ISOLATED_BROWSER_PROFILE,
                )
                isolatedProactiveBrowser = proactiveSession
                proactiveSession
            } else {
                browserBinding = BrowserSessionRegistry.acquireRun(browserKey, request.runId)
                if (shouldDisposeBrowserSessionOnFinish(request.handoff, browserKey, scheduledRunContext)) {
                    disposableBrowserKey = browserKey
                }
                BrowserSessionRegistry.get(browserKey)
            }
            guiRun = if (isMindPulseRun) {
                null
            } else {
                guiControl.openRun(request.runId, runController) { status ->
                    acceptEvent(
                        session, AgentEvent.GuiControlChanged(status), archivedEvents,
                        entrySurfaceGuard, checkpointRecorder,
                    )
                }
            }
            fun createLocalTools(
                targetBrowserRunId: String,
                targetBrowserSession: io.github.mangi.eta.agent.browser.AgentBrowserSession? = null,
                targetBrowserSessionProvider: (() -> io.github.mangi.eta.agent.browser.AgentBrowserSession)? = null,
                targetGuiControl: GuiControlCoordinator.RunControl?,
                targetConversationId: String? = null,
            ): AgentLocalTools = AgentLocalTools(
                context = appContext,
                logger = AndroidAgentLogger,
                browserRunId = targetBrowserRunId,
                browserSession = targetBrowserSession,
                browserSessionProvider = targetBrowserSessionProvider,
                guiControl = targetGuiControl,
                imageBudgetProvider = {
                    io.github.mangi.eta.agent.media.ModelImageBudget.forProviderType(request.config.providerType)
                },
                browserToolsEnabled = {
                    request.config.browserTools && currentPermissions().browserTools
                },
                terminalToolsEnabled = {
                    request.config.terminalTools && currentPermissions().terminalTools
                },
                deviceDirectToolsEnabled = {
                    request.config.deviceDirectTools && currentPermissions().deviceDirectTools
                },
                deviceSensitiveReadToolsEnabled = {
                    request.config.deviceSensitiveReadTools &&
                        currentPermissions().deviceSensitiveReadTools
                },
                deviceSensitiveActionToolsEnabled = {
                    request.config.deviceSensitiveActionTools &&
                        currentPermissions().deviceSensitiveActionTools
                },
                supportsImageInput = { request.config.supportsImageInput },
                memoryToolsEnabled = {
                    runBlocking { AgentMemoryRepository.isEnabled() }
                },
                memoryWritable = roleplayContext == null,
                screenshotExcludedPackages = {
                    entrySurfaceGuard?.consumeScreenshotExcludedPackages().orEmpty()
                },
                beforeToolExecution = { toolName ->
                    val requiresAccessibility =
                        AgentToolRequirements.requiresAccessibility(toolName)
                    if (
                        !requiresAccessibility &&
                        !AgentOverlayVisibilityPolicy.requiresEntrySurfaceDismissal(toolName)
                    ) {
                        ToolExecutionDecision.Allow
                    } else {
                        val accessibility = if (requiresAccessibility) {
                            AgentAccessibilityKeeper.ensureEnabledForGuiOperation(appContext)
                        } else {
                            null
                        }
                        when {
                            accessibility != null && !accessibility.available ->
                                ToolExecutionDecision.Reject(
                                    code = accessibility.code,
                                    message = accessibility.message,
                                )
                            entrySurfaceGuard?.dismissOnce() == false ->
                                ToolExecutionDecision.Reject(
                                    code = "ENTRY_SURFACE_NOT_READY",
                                    message = "入口窗口关闭未完成；本次工具未执行，请勿在当前任务中重复调用",
                                )
                            else -> ToolExecutionDecision.Allow
                        }
                    }
                },
                skillIndexService = skillIndexService,
                skillLoader = skillLoader,
                skillResourceReader = skillResourceReader,
                githubSkillSource = githubSkillSource,
                skillPackageInstaller = skillPackageInstaller,
                runAvailableSkillIds = skillContext.installedSkills.mapTo(mutableSetOf()) { it.id },
                pendingSkillConflict = pendingSkillConflict,
                virtualDisplayEnabled = { currentPermissions().virtualDisplay },
                terminalExecutionContextOverride = effectiveTerminalContext,
                conversationId = targetConversationId,
            )

            val interactiveConversationId = conversationId?.takeIf {
                request.operation == AgentRuntimeWire.OP_CHAT &&
                    request.handoff?.source == AgentRuntimeWire.AGENT_UI_HANDOFF_SOURCE
            }
            val executor = createLocalTools(
                targetBrowserRunId = request.runId,
                targetBrowserSession = targetBrowserSession,
                targetGuiControl = guiRun,
                targetConversationId = interactiveConversationId,
            )
            val routingExecutor = RoutingToolExecutor(
                local = executor,
                mcp = McpToolExecutor(mcpSnapshot, appContext),
            )
            toolExecutor = routingExecutor
            toolsBinding = runController.register(routingExecutor::close)
            timing.preparationFinished(skillContext.installedSkills.size)
            // 手动压缩复用主会话工具目录以保持 Provider 前缀缓存，必须暴露与 OP_CHAT 一致的 conversation_history。
            val trustedDirectives = resolveTrustedComposerDirectives(request)
            val historyTool = if (!isMindPulseRun && supportsHistoryTool(request.operation)) {
                val crossConversationLoader: (String) -> List<AgentModelClient.ConversationMessage>? = { targetId ->
                    loadStoredConversation(targetId)?.messages
                }
                val id = conversationId
                if (id != null) {
                    ConversationHistoryTool(
                        currentConversationId = id,
                        conversationLoader = crossConversationLoader,
                    ) {
                        val checkpoint = runBlocking { EtaDatabase.get(appContext).conversationDao().contextCheckpoint(id) }
                        val journal = AgentConversationCodec.decodeTranscript(checkpoint?.journalJson)
                            .ifEmpty { AgentConversationCodec.decodeTranscript(checkpoint?.historyJson) }
                        journal + session.transcript
                    }
                } else {
                    val baseHistory = request.history + listOfNotNull(
                        request.prompt.takeIf { it.isNotBlank() || request.images.isNotEmpty() }?.let { prompt ->
                            AgentModelClient.buildUserHistoryMessage(prompt, request.images)
                                .copy(messageId = "user-${request.runId}")
                        },
                    )
                    ConversationHistoryTool(
                        currentConversationId = null,
                        conversationLoader = crossConversationLoader,
                    ) { baseHistory + session.transcript }
                }
            } else null
            val subagentAllowed = {
                !isMindPulseRun && request.config.subagentTools && currentPermissions().subagentTools
            }
            val scheduledToolExecutor = ScheduledTaskToolExecutor(
                context = appContext,
                activeRunContext = scheduledRunContext,
            )
            val imageGenEnabled = !isMindPulseRun && runBlocking {
                runCatching { ImageGenSettingsRepository.settings().enabled }.getOrDefault(false)
            } && Prefs.isToolEnabled(ImageGenToolCatalog.TOOL_NAME) &&
                request.operation == AgentRuntimeWire.OP_CHAT
            val isVoiceOverlay = request.handoff?.source == AgentRuntimeWire.ETA_VOICE_HANDOFF_SOURCE
            val imageGenToolExecutor = ImageGenToolExecutor(
                context = appContext,
                conversationId = conversationId,
                sessionKey = conversationId ?: request.effectiveModelSessionId,
                currentTurnUserImages = {
                    // 助手浮层自动采集的屏幕截图不属于用户授权附件，避免误传给第三方生图服务。
                    if (isVoiceOverlay) emptyList()
                    else request.images.filterNot { it.preserveOriginal }
                },
                runController = runController,
            )
            val runTools = buildRunTools(
                mcpTools = mcpTools,
                subagentAllowed = subagentAllowed(),
                includeHistoryTool = historyTool != null,
                includeCharacterMemoryTools = characterMemoryTools != null && memoryEnabled,
                includeScheduledManageTool = !isMindPulseRun && scheduledRunContext == null &&
                    supportsHistoryTool(request.operation),
                includeScheduledSelfRunTools = !isMindPulseRun && scheduledRunContext != null,
                includeImageGenTool = imageGenEnabled,
            )
            val scheduledToolFilter: ((JSONArray) -> JSONArray)? =
                when {
                    pulseGate != null -> pulseGate::filterTools
                    scheduledRunContext != null && !scheduledRunContext.capabilities.guiTools -> { sourceTools ->
                        JSONArray().also { filtered ->
                            for (index in 0 until sourceTools.length()) {
                                val tool = sourceTools.getJSONObject(index)
                                val name = tool.optJSONObject("function")?.optString("name").orEmpty()
                                if (!AgentToolRequirements.requiresGuiControl(name)) {
                                    filtered.put(tool)
                                }
                            }
                        }
                    }
                    else -> null
                }
            val deviceProfile = AgentDeviceProfile.current()
            val extraSystemContext = listOfNotNull(
                projectContext?.buildSystemGuidance()?.takeIf { it.isNotBlank() },
                scheduledRunContext?.buildSystemGuidance()?.takeIf { it.isNotBlank() },
            ).joinToString("\n\n")

            val forkHistoryProviderRef = AtomicReference<() -> List<AgentModelClient.ConversationMessage>> {
                request.history
            }

            val subagentExecutor = SubagentExecutor(
                appContext = appContext,
                parentRunId = request.runId,
                sessionScopeKey = browserKey,
                conversationId = conversationId,
                parentController = runController,
                settingsProvider = {
                    runBlocking { RuntimeConfigRepository.subagentSettings() }
                },
                configProvider = { forked ->
                    val rawSubagentConfig = runBlocking {
                        RuntimeConfigRepository.subagentRuntimeConfig(
                            primaryConfig = request.config,
                            forked = forked,
                        )
                    }
                    AgentRuntimePolicy.constrain(rawSubagentConfig, currentPermissions())
                },
                capabilitiesProvider = { AgentToolCapabilities.capture(appContext) },
                scopedToolsFactory = { subagentId, childController, resourceScope ->
                    val childGuiRun = if (scheduledRunContext != null && !scheduledRunContext.capabilities.guiTools) {
                        null
                    } else {
                        guiControl.openRun("${request.runId}:$subagentId", childController).also {
                            resourceScope.attachCloseable(it)
                        }
                    }
                    val childLocalTools = createLocalTools(
                        targetBrowserRunId = resourceScope.browserRunId,
                        targetBrowserSessionProvider = resourceScope::acquireIsolatedBrowserSession,
                        targetGuiControl = childGuiRun,
                    )
                    val childRouting = RoutingToolExecutor(
                        local = childLocalTools,
                        mcp = McpToolExecutor(mcpSnapshot),
                    )
                    resourceScope.attachCloseable(childRouting)
                    AgentModelClient.ToolExecutor { subCall ->
                        if (scheduledRunContext != null &&
                            !scheduledRunContext.capabilities.guiTools &&
                            AgentToolRequirements.requiresGuiControl(subCall.name)
                        ) {
                            AgentModelClient.ToolResult(
                                JSONObject()
                                    .put("ok", false)
                                    .put("code", "GUI_DISABLED_IN_SCHEDULED_TASK")
                                    .put("message", "当前定时任务未开启应用界面（GUI）操作权限，本次未执行")
                                    .toString(),
                            )
                        } else if (subCall.name == AgentConversationToolCatalog.READ_HISTORY && historyTool != null) {
                            historyTool.execute(subCall)
                        } else if (subCall.name in CharacterMemoryTools.NAMES && characterMemoryTools != null) {
                            if (!Prefs.isToolEnabled(subCall.name)) {
                                AgentModelClient.ToolResult(
                                    JSONObject()
                                        .put("ok", false)
                                        .put("code", "TOOL_DISABLED")
                                        .put("message", "工具 ${subCall.name} 已在工具列表中关闭，本次未执行")
                                        .toString(),
                                )
                            } else {
                                characterMemoryTools.execute(subCall)
                            }
                        } else {
                            childRouting.execute(subCall)
                        }
                    }
                },
                skillContext = skillContext,
                memoryContext = memoryContext,
                roleplayContext = roleplayContext,
                extraSystemContext = extraSystemContext,
                deviceProfile = deviceProfile,
                additionalToolsProvider = { JSONArray(runTools.toString()) },
                parentToolFilter = scheduledToolFilter,
                forkHistoryProvider = { forkHistoryProviderRef.get().invoke() },
                executionContext = executor.terminalExecutionContext,
                onProgress = { progressEvent ->
                    acceptEvent(
                        session,
                        progressEvent,
                        archivedEvents,
                        entrySurfaceGuard,
                        checkpointRecorder,
                    )
                },
            )
            val baseRunToolExecutor = AgentModelClient.ToolExecutor { call ->
                if (call.name in ImageGenToolCatalog.names) {
                    if (!Prefs.isToolEnabled(call.name)) {
                        AgentModelClient.ToolResult(
                            JSONObject()
                                .put("ok", false)
                                .put("code", "TOOL_DISABLED")
                                .put("message", "工具 ${call.name} 已在工具列表中关闭，本次未执行")
                                .toString(),
                        )
                    } else {
                        imageGenToolExecutor.execute(call)
                    }
                } else if (call.name in ScheduledTaskToolCatalog.manageNames) {
                    scheduledToolExecutor.executeManage(call)
                } else if (call.name in ScheduledTaskToolCatalog.selfRunNames) {
                    scheduledToolExecutor.executeSelfRun(call)
                } else if (scheduledRunContext != null &&
                    !scheduledRunContext.capabilities.guiTools &&
                    AgentToolRequirements.requiresGuiControl(call.name)
                ) {
                    AgentModelClient.ToolResult(
                        JSONObject()
                            .put("ok", false)
                            .put("code", "GUI_DISABLED_IN_SCHEDULED_TASK")
                            .put("message", "当前定时任务未开启应用界面（GUI）操作权限，本次未执行")
                            .toString(),
                    )
                } else if (call.name in AgentSubagentToolCatalog.names) {
                    if (!subagentAllowed()) {
                        AgentModelClient.ToolResult(
                            JSONObject()
                                .put("ok", false)
                                .put("code", "SUBAGENT_DISABLED")
                                .put("message", "Subagent 权限已关闭")
                                .toString(),
                        )
                    } else {
                        subagentExecutor.execute(call.round, call)
                    }
                } else if (call.name == AgentConversationToolCatalog.READ_HISTORY && historyTool != null) {
                    historyTool.execute(call)
                } else if (call.name in CharacterMemoryTools.NAMES && characterMemoryTools != null) {
                    if (!Prefs.isToolEnabled(call.name)) {
                        AgentModelClient.ToolResult(
                            JSONObject()
                                .put("ok", false)
                                .put("code", "TOOL_DISABLED")
                                .put("message", "工具 ${call.name} 已在工具列表中关闭，本次未执行")
                                .toString(),
                        )
                    } else {
                        characterMemoryTools.execute(call)
                    }
                } else routingExecutor.execute(call).also { result ->
                    if (call.name == "memory_write" || call.name == AgentMindToolCatalog.UPDATE) {
                        runCatching { JSONObject(result.content) }.getOrNull()
                            ?.takeIf { it.optBoolean("ok") && (call.name == "memory_write" || it.optString("volume") == "memory") }
                            ?.let { ConversationMemoryPins.recordOwnWrite(conversationId, it.optString("revision")) }
                    }
                }
            }
            val activePulseGate = pulseGate
            val runToolExecutor = if (activePulseGate != null) {
                AgentModelClient.ToolExecutor { call ->
                    activePulseGate.executeThroughGate(call, baseRunToolExecutor::execute)
                }
            } else {
                baseRunToolExecutor
            }
            val effectivePrompt = expandComposerDirectivesPrompt(
                request = request,
                directives = trustedDirectives,
                currentConversationId = conversationId,
                modelContextWindowTokens = contextWindow,
                skillIndexService = skillIndexService,
                skillLoader = skillLoader,
                availableSkillIds = skillContext.installedSkills.mapTo(mutableSetOf()) { it.id },
                mcpSnapshot = mcpSnapshot,
                isRoleplay = roleplayContext != null,
            )
            AgentSessionContextCache.shared.bindCacheDir(appContext.cacheDir)
            val completedResponse = AgentModelClient.complete(
                config = request.config,
                sessionId = request.effectiveModelSessionId,
                sessionCache = AgentSessionContextCache.shared,
                operationId = request.runId,
                initialUserMessageId = uiPayload?.promptMessageId(request.runId) ?: "user-${request.runId}",
                initialSupplementIndex = uiPayload?.lastSupplementIndex ?: 0,
                roleplayContext = roleplayContext,
                rewriteReply = request.operation == AgentRuntimeWire.OP_REWRITE_REPLY,
                compactOnly = request.operation == AgentRuntimeWire.OP_COMPACT,
                onContextSnapshot = { snapshot ->
                    // 压缩会把历史里的记忆写入摘要掉，下一轮需要重新注入最新记忆。
                    ConversationMemoryPins.forget(conversationId)
                    val committed = snapshot.copy(operationId = request.runId)
                    AgentRunCheckpointStore.saveContext(appContext, request.runId, committed)
                    session.updateContext(committed)
                },
                onTranscript = { transcript ->
                    AgentRunCheckpointStore.saveTranscript(appContext, request.runId, transcript)
                    session.updateTranscript(transcript)
                },
                capabilitiesProvider = { AgentToolCapabilities.capture(appContext) },
                prompt = effectivePrompt,
                assistantScreenContext = request.assistantScreenContext,
                extraSystemContext = extraSystemContext,
                deviceProfile = deviceProfile,
                toolFilter = scheduledToolFilter,
                maxRounds = if (isMindPulseRun) MindDeepResearchRunner.MAX_RESEARCH_ROUNDS else null,
                repeatToolBreakerEnabled = isMindPulseRun,
                subagentsDigestProvider = {
                    SubagentSessionStore.formatCompactionDigest(appContext, browserKey)
                },
                onForkHistoryProviderReady = { provider ->
                    forkHistoryProviderRef.set(provider)
                },
                toolExecutor = runToolExecutor,
                images = request.images,
                history = request.history,
                runController = runController,
                skillContext = skillContext,
                memoryContext = memoryContext,
                additionalTools = runTools,
                executionContext = executor.terminalExecutionContext,
            ) { event ->
                timing.accept(event)
                acceptEvent(
                    session,
                    event,
                    archivedEvents,
                    entrySurfaceGuard,
                    checkpointRecorder,
                )
            }
            response = completedResponse
            AgentRuntimeWire.RunResult(
                runId = request.runId,
                ok = true,
                content = completedResponse.content,
                reasoningContent = completedResponse.reasoningContent,
                transcript = completedResponse.transcript,
                contextSnapshot = completedResponse.contextSnapshot?.copy(operationId = request.runId),
                operation = request.operation,
                rewriteTargetMessageId = request.rewriteTargetMessageId,
            )
        } catch (throwable: Throwable) {
            // 失败时历史是否完整落盘不确定，放弃固定的记忆快照；记忆未变时重新注入的内容逐字节相同。
            ConversationMemoryPins.forget(memoryConversationId)
            cancelled = runController.isCancelled || throwable is AgentRunCancelledException
            val modelFailure = throwable as? AgentModelExecutionException
            val message = if (cancelled) {
                AppStrings.get(R.string.runtime_err_stopped, "已停止")
            } else {
                throwable.message ?: throwable.javaClass.simpleName
            }
            if (cancelled) {
                AndroidAgentLogger.info("Agent runtime stopped")
            } else {
                val requestFailure = modelFailure?.cause as? AgentModelFailure
                AndroidAgentLogger.error(
                    "Agent runtime failed: type=${throwable.safeLogType()}, " +
                        "model_code=${requestFailure?.code.orEmpty()}, " +
                        "cause_type=${requestFailure?.cause?.safeLogType().orEmpty()}"
                )
                val event = AgentEvent.RunFailed(message)
                runCatching {
                    acceptEvent(
                        session,
                        event,
                        archivedEvents,
                        entrySurfaceGuard,
                        checkpointRecorder,
                    )
                }.onFailure { checkpointFailure ->
                    AndroidAgentLogger.error(
                        "Agent runtime failure checkpoint failed: " +
                            "type=${checkpointFailure.safeLogType()}"
                    )
                    session.emit(event)
                }
            }
            AgentRuntimeWire.RunResult(
                runId = request.runId,
                ok = false,
                content = "",
                error = message,
                reasoningContent = modelFailure?.reasoningContent.orEmpty(),
                transcript = modelFailure?.transcript.orEmpty(),
                contextSnapshot = modelFailure?.contextSnapshot?.copy(operationId = request.runId) ?: session.contextSnapshot,
                operation = request.operation,
                rewriteTargetMessageId = request.rewriteTargetMessageId,
            )
        } finally {
            // 先标记收尾，再释放 GUI 控制权，防止释放胶囊到 session.complete 落盘之间出现灵动岛误提升空窗。
            try {
                onFinalizing()
            } catch (_: Exception) {
                // 收尾标记失败不影响后续资源释放。
            }
            runCatching { toolsBinding?.close() }
            runCatching { toolExecutor?.close() }
            runCatching { guiRun?.close() }
            runCatching { browserBinding?.close() }
            disposableBrowserKey?.let { key ->
                runCatching { BrowserSessionRegistry.requestRemove(key) }
            }
            isolatedProactiveBrowser?.let { sessionToDispose ->
                proactiveBrowserDisposeRequested.set(true)
                runCatching {
                    Handler(Looper.getMainLooper()).post {
                        runCatching {
                            if (sessionToDispose.releaseIdlePage(dispose = true)) {
                                io.github.mangi.eta.agent.browser.BrowserWebViewController
                                    .clearIsolatedProfileData(ProactiveActionGate.ISOLATED_BROWSER_PROFILE)
                            }
                        }
                    }
                }
            }
        }

        if (cancelled && session.isTerminal) {
            runCatching {
                persistArtifacts(snapshotRequest(request), result, snapshotArchivedEvents(archivedEvents))
            }.onFailure { throwable ->
                AndroidAgentLogger.error(
                    "Agent runtime cancelled result persistence failed: " +
                        "type=${throwable.safeLogType()}"
                )
            }
            return Outcome(
                result = result,
                entrySurfaceGuard = entrySurfaceGuard,
                shouldUpdateHost = true,
            )
        }

        val completedRequest = runCatching { snapshotRequest(request) }
            .getOrElse { throwable ->
                AndroidAgentLogger.error(
                    "Agent runtime request snapshot failed: type=${throwable.safeLogType()}"
                )
                request
            }
            .let { snapped ->
                val gate = pulseGate
                if (gate != null) enrichPulseArchivePayload(snapped, gate) else snapped
            }
        val committed = session.complete(result) {
            runCatching { checkpointRecorder?.seal() }
                .onFailure { throwable ->
                    AndroidAgentLogger.error(
                        "Agent runtime checkpoint seal failed: type=${throwable.safeLogType()}"
                    )
                }
            runCatching { persistArtifacts(completedRequest, result, snapshotArchivedEvents(archivedEvents)) }
                .onFailure { throwable ->
                    AndroidAgentLogger.error(
                        "Agent runtime artifact persistence failed: type=${throwable.safeLogType()}"
                    )
                }
        }
        return Outcome(
            result = result,
            entrySurfaceGuard = entrySurfaceGuard,
            completedRequest = completedRequest.takeIf { committed },
            response = response.takeIf { committed },
            shouldUpdateHost = committed,
        )
    }

    private fun acceptEvent(
        session: AgentRuntimeSession,
        event: AgentEvent,
        archivedEvents: MutableList<AgentEvent>?,
        entrySurfaceGuard: EntrySurfaceGuard?,
        checkpointRecorder: AgentRunCheckpointRecorder?,
    ) {
        checkpointRecorder?.accept(event)
        if (!session.emit(event)) return
        // 多 Subagent 并发会跨线程回调 acceptEvent；只缓存可落盘事件，避免瞬态进度堆积内存。
        if (archivedEvents != null) {
            event.recoveryProjection()?.let { durable ->
                synchronized(archivedEvents) {
                    archivedEvents.add(durable)
                }
            }
        }
        if (event is AgentEvent.ModelRetryScheduled) {
            AndroidAgentLogger.warn("Agent runtime event: ${event.toLogLine()}")
        } else if (event !is AgentEvent.AssistantBlockDelta) {
            AndroidAgentLogger.debug { "Agent runtime event: ${event.toLogLine()}" }
        }
        runCatching { onAcceptedEvent(event, entrySurfaceGuard) }
            .onFailure { throwable ->
                AndroidAgentLogger.warnThrottled("runtime_event_projection_failed") {
                    "Agent runtime event projection failed: type=${throwable.safeLogType()}"
                }
            }
    }

    private fun snapshotArchivedEvents(archivedEvents: MutableList<AgentEvent>?): List<AgentEvent> {
        if (archivedEvents == null) return emptyList()
        return synchronized(archivedEvents) { archivedEvents.toList() }
    }

    private fun expandComposerDirectivesPrompt(
        request: AgentRuntimeWire.RunRequest,
        directives: AgentComposerDirectives,
        currentConversationId: String?,
        modelContextWindowTokens: Int?,
        skillIndexService: SkillIndexService,
        skillLoader: SkillLoader,
        availableSkillIds: Set<String>,
        mcpSnapshot: McpRunSnapshot,
        isRoleplay: Boolean,
    ): String {
        if (directives.isEmpty) return request.prompt
        val enabledMcpServers: List<McpServerSetting> by lazy {
            runBlocking {
                runCatching { McpServerRepository.enabledServers() }
                    .onFailure { throwable ->
                        AndroidAgentLogger.warnThrottled("composer_mcp_servers_lookup_failed") {
                            "Enabled MCP servers lookup failed: type=${throwable.safeLogType()}"
                        }
                    }
                    .getOrDefault(emptyList())
            }
        }
        return AgentComposerPromptExpander.expand(
            basePrompt = request.prompt,
            directives = directives,
            resolveSkill = { skillId ->
                val entry = runCatching { skillIndexService.findInstalledSkill(skillId) }
                    .onFailure { throwable ->
                        AndroidAgentLogger.warnThrottled("composer_explicit_skill_lookup_failed") {
                            "Explicit skill lookup failed: type=${throwable.safeLogType()}"
                        }
                    }
                    .getOrNull()
                when {
                    entry == null || !entry.installed || !entry.enabled ->
                        AgentComposerPromptExpander.ExplicitSkillResolution.Unavailable(
                            skillId = skillId,
                            reasonCode = "not_found_or_disabled",
                        )
                    !SkillCompatibilityChecker.evaluate(entry).available || entry.id !in availableSkillIds ->
                        AgentComposerPromptExpander.ExplicitSkillResolution.Unavailable(
                            skillId = entry.id,
                            reasonCode = "incompatible",
                        )
                    else -> {
                        val loaded = runCatching {
                            skillLoader.load(entry, "user explicit skill invocation")
                        }.onFailure { throwable ->
                            AndroidAgentLogger.warnThrottled("composer_explicit_skill_load_failed") {
                                "Explicit skill load failed: type=${throwable.safeLogType()}"
                            }
                        }.getOrNull()
                        if (loaded == null) {
                            AgentComposerPromptExpander.ExplicitSkillResolution.Unavailable(
                                skillId = entry.id,
                                reasonCode = "load_failed",
                            )
                        } else {
                            AgentComposerPromptExpander.ExplicitSkillResolution.Loaded(
                                skillId = entry.id,
                                name = entry.name,
                                source = entry.source,
                                bodyMarkdown = loaded.bodyMarkdown,
                                rootPath = entry.rootPath,
                                skillFilePath = entry.skillFilePath,
                                scriptsDir = loaded.scriptsDir,
                                assetsDir = loaded.assetsDir,
                                references = loaded.loadedReferences,
                            )
                        }
                    }
                }
            },
            readMindVault = { target ->
                runCatching {
                    when (target) {
                        AgentMindVaultTarget.Memory ->
                            MindVaultRepository.snapshot(appContext, MindVolume.MEMORY).content
                        AgentMindVaultTarget.Focus ->
                            MindVaultRepository.snapshot(appContext, MindVolume.FOCUS).content
                        AgentMindVaultTarget.Rapport ->
                            MindVaultRepository.snapshot(appContext, MindVolume.RAPPORT).content
                        is AgentMindVaultTarget.Brief ->
                            MindVaultRepository.readBrief(appContext, target.slug)?.content
                    }
                }.onFailure { throwable ->
                    AndroidAgentLogger.warnThrottled("composer_mind_vault_read_failed") {
                        "Mind vault context reference read failed: type=${throwable.safeLogType()}"
                    }
                }.getOrNull()
            },
            isRoleplay = isRoleplay,
            resolveMcpHint = { hint ->
                resolveMcpHintAgainstEnabledServers(
                    hint = hint,
                    enabledServers = enabledMcpServers,
                    snapshot = mcpSnapshot,
                )
            },
            resolveConversation = { targetId ->
                val stored = loadStoredConversation(targetId)
                if (stored == null) {
                    AgentComposerPromptExpander.ConversationResolution.NotFound(targetId)
                } else {
                    buildConversationResolution(
                        conversationId = stored.conversationId,
                        title = stored.title,
                        messages = stored.messages,
                        isTargetRoleplay = stored.isRoleplay,
                    )
                }
            },
            modelContextWindowTokens = modelContextWindowTokens,
            currentConversationId = currentConversationId,
        )
    }

    private data class StoredConversationRecord(
        val conversationId: String,
        val title: String,
        val messages: List<AgentModelClient.ConversationMessage>,
        val isRoleplay: Boolean,
    )

    private fun loadStoredConversation(targetConversationId: String): StoredConversationRecord? {
        val cleanId = targetConversationId.trim()
        if (cleanId.isEmpty() || cleanId.length > 128) return null
        return runBlocking {
            runCatching {
                val dao = EtaDatabase.get(appContext).conversationDao()
                val metadata = dao.conversationMetadataRow(cleanId) ?: return@runCatching null
                val checkpoint = dao.contextCheckpoint(cleanId)
                val transcript = runCatching {
                    AgentConversationCodec.decodeTranscript(checkpoint?.journalJson)
                }.getOrDefault(emptyList())
                    .ifEmpty {
                        runCatching {
                            AgentConversationCodec.decodeTranscript(checkpoint?.historyJson)
                        }.getOrDefault(emptyList())
                    }
                    .ifEmpty {
                        dao.messagesPage(cleanId, limit = 500, offset = 0).mapNotNull { row ->
                            if (row.type != "user" && row.type != "assistant") return@mapNotNull null
                            if (row.content.isBlank()) return@mapNotNull null
                            AgentModelClient.ConversationMessage(
                                role = row.type,
                                content = row.content,
                                messageId = row.id,
                            )
                        }
                    }
                StoredConversationRecord(
                    conversationId = metadata.id,
                    title = metadata.title,
                    messages = transcript,
                    isRoleplay = metadata.roleplayJson.isNotBlank(),
                )
            }.onFailure { throwable ->
                AndroidAgentLogger.warnThrottled("runtime_cross_conversation_load_failed") {
                    "Cross-conversation history load failed: type=${throwable.safeLogType()}"
                }
            }.getOrNull()
        }
    }

    private fun enrichPulseArchivePayload(
        request: AgentRuntimeWire.RunRequest,
        gate: ProactiveActionGate,
    ): AgentRuntimeWire.RunRequest {
        val handoff = request.handoff ?: return request
        val payload = AgentExternalArchivePayload.from(handoff.payload) ?: return request
        val briefSlug = gate.writtenBriefSlug ?: payload.briefSlug
        val proposal = gate.pendingProposal?.let { prop ->
            if (prop.evidenceBriefSlug == null && briefSlug != null) {
                prop.copy(evidenceBriefSlug = briefSlug)
            } else {
                prop
            }
        }
        val pendingJson = proposal?.encode() ?: payload.pendingActionJson
        if (briefSlug == payload.briefSlug && pendingJson == payload.pendingActionJson) {
            return request
        }
        val updated = payload.copy(
            briefSlug = briefSlug,
            pendingActionJson = pendingJson,
        )
        return request.copy(
            handoff = handoff.copy(payload = updated.toJson()),
        )
    }

    companion object {
        /**
         * 仅信任来自 Eta UI（`AGENT_UI_HANDOFF_SOURCE`）的正常对话请求；
         * 其他来源或非对话操作一律忽略结构化指令，防止伪造注入。
         */
        internal fun resolveTrustedComposerDirectives(
            request: AgentRuntimeWire.RunRequest,
        ): AgentComposerDirectives {
            if (request.operation != AgentRuntimeWire.OP_CHAT) return AgentComposerDirectives.EMPTY
            val handoff = request.handoff
                ?.takeIf { it.source == AgentRuntimeWire.AGENT_UI_HANDOFF_SOURCE }
                ?: return AgentComposerDirectives.EMPTY
            val uiPayload = AgentUiHandoffPayload.from(handoff.payload)
            return AgentComposerDirectives.merge(
                primary = AgentComposerDirectives(
                    explicitSkillIds = request.explicitSkillIds,
                    contextReferences = request.contextReferences,
                ),
                secondary = AgentComposerDirectives(
                    explicitSkillIds = uiPayload.explicitSkillIds,
                    contextReferences = uiPayload.contextReferences,
                ),
            )
        }

        /**
         * 将前端传入的 [AgentContextReference.McpHint] 对照真实已启用的 MCP 服务器列表校验：
         * 仅放行已启用服务器及其已启用工具，绝不信任未启用或伪造的 ID，且不透出 URL 或凭据。
         */
        internal fun resolveMcpHintAgainstEnabledServers(
            hint: AgentContextReference.McpHint,
            enabledServers: List<McpServerSetting>,
            snapshot: McpRunSnapshot = McpRunSnapshot.EMPTY,
        ): AgentComposerPromptExpander.McpHintResolution {
            val server = enabledServers.firstOrNull { it.enabled && it.id == hint.serverId }
                ?: return AgentComposerPromptExpander.McpHintResolution.Unavailable(
                    serverId = hint.serverId,
                    reasonCode = "server_not_enabled",
                )
            val activeToolNames = server.activeTools.map { it.name }
            if (activeToolNames.isEmpty()) {
                return AgentComposerPromptExpander.McpHintResolution.Unavailable(
                    serverId = server.id,
                    reasonCode = "no_enabled_tools",
                )
            }
            val modelToolNamesByRaw = snapshot.tools
                .asSequence()
                .filter { it.server.id == server.id }
                .associate { it.definition.name to it.modelName }
            val requestedTool = hint.toolName?.trim()?.takeIf { it.isNotEmpty() }
            if (requestedTool != null) {
                if (requestedTool !in activeToolNames) {
                    return AgentComposerPromptExpander.McpHintResolution.Unavailable(
                        serverId = server.id,
                        reasonCode = "tool_not_enabled",
                    )
                }
                return AgentComposerPromptExpander.McpHintResolution.Resolved(
                    serverId = server.id,
                    serverName = server.name,
                    targetToolName = requestedTool,
                    targetModelToolName = modelToolNamesByRaw[requestedTool],
                    usesCatalogMode = snapshot.usesCatalogMode,
                )
            }
            return AgentComposerPromptExpander.McpHintResolution.Resolved(
                serverId = server.id,
                serverName = server.name,
                enabledToolNames = activeToolNames,
                enabledModelToolNames = modelToolNamesByRaw,
                usesCatalogMode = snapshot.usesCatalogMode,
            )
        }

        internal fun buildConversationResolution(
            conversationId: String,
            title: String,
            messages: List<AgentModelClient.ConversationMessage>,
            isTargetRoleplay: Boolean = false,
        ): AgentComposerPromptExpander.ConversationResolution.Found {
            val excerpts = messages.mapIndexedNotNull { index, item ->
                if (item.role != "user" && item.role != "assistant") return@mapIndexedNotNull null
                val plainText = when (val parsed = runCatching { AgentConversationCodec.toAgentMessage(item) }.getOrNull()) {
                    is AgentMessage.User -> parsed.plainText("\n")
                    is AgentMessage.Assistant -> parsed.textContent
                    else -> item.content
                }.trim()
                if (plainText.isEmpty()) return@mapIndexedNotNull null
                val isCheckpoint = item.contextSummary || item.compactionArchiveId.isNotBlank()
                AgentComposerPromptExpander.ConversationTurnExcerpt(
                    index = index,
                    role = item.role,
                    content = plainText,
                    isCheckpoint = isCheckpoint,
                )
            }
            return AgentComposerPromptExpander.ConversationResolution.Found(
                conversationId = conversationId,
                title = title,
                messages = excerpts,
                totalMessages = messages.size,
                isTargetRoleplay = isTargetRoleplay,
            )
        }

        internal fun shouldDisposeBrowserSessionOnFinish(
            handoff: AgentRuntimeWire.EntryHandoff?,
            browserKey: String,
            scheduledRunContext: ScheduledTaskRunContext?,
        ): Boolean =
            browserKey.startsWith("run:") ||
                handoff?.source == AgentRuntimeWire.ETA_MIND_PULSE_HANDOFF_SOURCE ||
                scheduledRunContext?.sessionMode == ScheduledTaskSessionMode.ISOLATED

        internal fun supportsHistoryTool(operation: String): Boolean =
            operation == AgentRuntimeWire.OP_CHAT || operation == AgentRuntimeWire.OP_COMPACT

        internal fun buildRunTools(
            mcpTools: JSONArray,
            subagentAllowed: Boolean,
            includeHistoryTool: Boolean,
            includeCharacterMemoryTools: Boolean,
            isToolEnabled: (String) -> Boolean = Prefs::isToolEnabled,
            includeScheduledManageTool: Boolean = false,
            includeScheduledSelfRunTools: Boolean = false,
            includeImageGenTool: Boolean = false,
        ): JSONArray = JSONArray(mcpTools.toString()).also { tools ->
            if (subagentAllowed) AgentSubagentToolCatalog.appendSchemas(tools)
            if (includeHistoryTool) tools.put(AgentConversationToolCatalog.schema())
            if (includeScheduledManageTool) ScheduledTaskToolCatalog.appendManageTool(tools)
            if (includeScheduledSelfRunTools) ScheduledTaskToolCatalog.appendSelfRunTools(tools)
            if (includeImageGenTool) ImageGenToolCatalog.appendTo(tools)
            if (includeCharacterMemoryTools) {
                val temp = JSONArray().also(CharacterMemoryTools::appendSchemas)
                for (index in 0 until temp.length()) {
                    val schema = temp.getJSONObject(index)
                    val name = schema.getJSONObject("function").getString("name")
                    if (isToolEnabled(name)) {
                        tools.put(schema)
                    }
                }
            }
        }
    }
}
