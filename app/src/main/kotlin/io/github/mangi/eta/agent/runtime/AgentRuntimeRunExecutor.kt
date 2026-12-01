package io.github.mangi.eta.agent.runtime

import io.github.mangi.eta.agent.tool.ProactiveReadOnlyGate
import io.github.mangi.eta.data.model.ScheduledTaskSessionMode
import io.github.mangi.eta.agent.model.catalog.AssistantStateToolAccess
import io.github.mangi.eta.agent.approval.ApprovalDecision
import io.github.mangi.eta.agent.approval.RuntimeToolApprovals
import io.github.mangi.eta.agent.approval.ToolRiskAssessment
import io.github.mangi.eta.agent.approval.ToolRiskClass
import io.github.mangi.eta.agent.approval.ToolRiskClassifier
import io.github.mangi.eta.agent.model.AgentPromptBuilder
import io.github.mangi.eta.agent.model.catalog.AgentStateToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentToolGroupCatalog
import io.github.mangi.eta.agent.proactive.ProactivePromptBuilder
import io.github.mangi.eta.data.model.ApprovalGateScope
import io.github.mangi.eta.data.model.PersonalAssistantSession
import io.github.mangi.eta.data.model.ProactiveTurnOrigin
import io.github.mangi.eta.data.repository.AgentStateFilesRepository
import io.github.mangi.eta.data.repository.AssistantStatePrompt
import io.github.mangi.eta.agent.tool.AgentToolCapabilitiesCache
import android.content.Context
import io.github.mangi.eta.agent.memory.openviking.OpenVikingMemoryRun
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.accessibility.AgentAccessibilityKeeper
import io.github.mangi.eta.agent.browser.BrowserSessionRegistry
import io.github.mangi.eta.agent.model.AgentConversationCodec
import io.github.mangi.eta.agent.model.catalog.AgentConversationToolCatalog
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
import io.github.mangi.eta.agent.roleplay.RoleplayRunContext
import io.github.mangi.eta.agent.scheduler.ScheduledTaskRunContext
import io.github.mangi.eta.agent.prompt.PromptCustomizationStore
import io.github.mangi.eta.agent.scheduler.ScheduledTaskToolCatalog
import io.github.mangi.eta.agent.scheduler.ScheduledTaskToolExecutor
import io.github.mangi.eta.agent.subagent.AgentSubagentToolCatalog
import io.github.mangi.eta.agent.subagent.SubagentExecutor
import io.github.mangi.eta.agent.mcp.McpRunSnapshot
import io.github.mangi.eta.agent.mcp.McpToolExecutor
import io.github.mangi.eta.agent.mcp.RoutingToolExecutor
import io.github.mangi.eta.agent.overlay.AgentOverlayVisibilityPolicy
import io.github.mangi.eta.agent.skill.SkillCompatibilityChecker
import io.github.mangi.eta.agent.skill.SkillContext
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
import io.github.mangi.eta.data.repository.AgentMemoryRepository
import io.github.mangi.eta.data.repository.ImageGenSettingsRepository
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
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

internal fun usesIndependentAssistantState(personalAssistant: Boolean, origin: ProactiveTurnOrigin): Boolean =
    personalAssistant || origin.isProactive

/** 普通定时任务保留原有工具、记忆和人格装配，仅助理例程走主动任务入口。 */
internal fun resolveRuntimeTurnOrigin(
    requested: ProactiveTurnOrigin?,
    sessionMode: ScheduledTaskSessionMode?,
    isJobNotice: Boolean,
): ProactiveTurnOrigin = requested ?: when {
    sessionMode == ScheduledTaskSessionMode.PERSONAL_ASSISTANT -> ProactiveTurnOrigin.ROUTINE
    isJobNotice -> ProactiveTurnOrigin.BACKGROUND_JOB
    else -> ProactiveTurnOrigin.HUMAN
}

internal fun requiresToolApproval(
    gateEnabled: Boolean, requiresOnce: Boolean, assessment: ToolRiskAssessment,
): Boolean = requiresOnce || assessment.requiresHumanHandoff || gateEnabled && assessment.requiresApproval

internal fun recipesEnabledForRun(
    scheduledRunContext: ScheduledTaskRunContext?,
    roleplay: Boolean,
    globallyEnabled: Boolean = Prefs.isEnabled(Prefs.Keys.AGENT_SELF_AUTHOR_TOOLS),
): Boolean = !roleplay && globallyEnabled && scheduledRunContext?.capabilities?.recipeTools != false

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
    private val persistArtifacts: (
        AgentRuntimeWire.RunRequest,
        AgentRuntimeWire.RunResult,
        List<AgentEvent>,
    ) -> AgentRuntimeWire.RunResult,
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
        var response: AgentModelClient.ModelResponse.Text? = null
        var cancelled = false
        var checkpointRecorder: AgentRunCheckpointRecorder? = null
        val timing = AgentRunTiming(AndroidAgentLogger)
        val capabilities = AgentToolCapabilitiesCache({ AgentToolCapabilities.capture(appContext) })

        var openViking: OpenVikingMemoryRun? = null
        val result = try {
            val contextWindow = request.config.knownContextWindow
            checkpointRecorder = AgentRunCheckpointRecorder.create(appContext, snapshotRequest(request))
            runCatching { AgentRunCheckpointStore.saveSupplements(appContext, snapshotRequest(request)) }
                .onFailure { AndroidAgentLogger.warn("Background job checkpoint failed: type=${it.safeLogType()}") }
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
            )
            val skillContext = SkillContext(
                installedSkills = skillIndexService.listInstalledSkills()
                    .filter { SkillCompatibilityChecker.evaluate(it).available },
            )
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
            val isJobNotice = uiPayload?.promptSupplement?.source == AgentRuntimeWire.SUPPLEMENT_SOURCE_BACKGROUND_JOB
            val origin = resolveRuntimeTurnOrigin(request.proactiveOrigin, scheduledRunContext?.sessionMode, isJobNotice)
            val personalAssistant = conversationId == PersonalAssistantSession.CONVERSATION_ID
            val independentAssistantState = usesIndependentAssistantState(personalAssistant, origin)
            val proactiveSettings = runBlocking { RuntimeConfigRepository.proactiveSettings() }
            val unattendedCheck = ProactiveReadOnlyGate.appliesTo(origin)
            val inspectionEnabled = unattendedCheck && proactiveSettings.backgroundLocalInspection
            val readOnlyFileTools = if (unattendedCheck) inspectionEnabled && currentPermissions().terminalTools
                else request.config.terminalTools
            val gateEnabled = proactiveSettings.approvalGateEnabled &&
                (proactiveSettings.approvalGateScope == ApprovalGateScope.ALL_TURNS || origin.isProactive || personalAssistant)
            val handoffConversationId = conversationId ?: PersonalAssistantSession.CONVERSATION_ID.takeIf { origin.isProactive }
            val roleplayContext = conversationId?.let { id ->
                runBlocking { RoleplayRunContext.resolve(appContext, id, contextWindow, memoryEnabled) }
            }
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
            val browserKey = AgentConversationIdentity.fromHandoff(request.handoff, request.runId)
            val runtimeState = AgentRunConversationState(appContext, conversationId, browserKey)
            val inputId = uiPayload?.promptMessageId(request.runId) ?: "user-${request.runId}"
            val remoteMemory = if (roleplayContext == null && supportsHistoryTool(request.operation)) {
                OpenVikingMemoryRun.start(
                    appContext, request, conversationId ?: browserKey, inputId, runController, memoryEnabled,
                    initialInputIsJobNotice = isJobNotice,
                    independentPersona = independentAssistantState,
                    proactive = origin.isProactive,
                )
            } else null
            openViking = remoteMemory
            val memoryLifecycle = AgentRuntimeMemoryLifecycle(conversationId) { remoteMemory?.compacted(it) }
            val memoryContext = if (memoryEnabled && remoteMemory == null &&
                runBlocking { AgentMemoryRepository.isLocalMemoryEnabled(appContext) }
            ) {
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
            if (readOnlyFileTools || request.config.deviceDirectTools || request.config.deviceSensitiveReadTools) {
                // 启动探测由 App 拥有；模型首轮等待其结果，并在历史曾授权但临时未就绪时自动复检。
                runController.throwIfCancelled()
                io.github.mangi.eta.agent.device.RootAccess.awaitOrRetryIfPreviouslyGranted(appContext)
            }
            val pendingSkillConflict = PendingSkillConflictCapabilityParser.parse(request.history)
            val mcpSnapshot = if (scheduledRunContext?.capabilities?.mcpTools == false) {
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
            val frozenToolMode = runtimeState.restored?.frozenPrefix
                ?.takeUnless { it.reselectNativeGroupsOnResume }?.toolLoadingMode
            val toolLoadingMode = conversationId?.let { Prefs.resolveToolLoadingMode(it, frozenToolMode) }
                ?: Prefs.toolLoadingMode()
            val mcpDeferred = Prefs.mcpToolExposureDeferred()
            val allowStateWrites = roleplayContext == null && !unattendedCheck
            val recipesEnabled = (!unattendedCheck || readOnlyFileTools) &&
                recipesEnabledForRun(scheduledRunContext, roleplay = roleplayContext != null)
            val assistantState = if (roleplayContext != null) AssistantStatePrompt() else runCatching {
                AgentStateFilesRepository.prompt(independentAssistantState)
            }.getOrElse { failure ->
                AndroidAgentLogger.warn("Assistant state unavailable: type=${failure.safeLogType()}")
                AssistantStatePrompt()
            }
            val proactiveGuidance = if (personalAssistant || origin.isProactive) runBlocking {
                ProactivePromptBuilder.guidance(appContext, origin, request.proactiveSourceId,
                    includeMemoryExcerpt = !assistantState.independentPersona && !memoryContext.enabled && remoteMemory == null)
            } else ""
            val approvalGate = RuntimeToolApprovals.get(appContext)
            fun evaluateApproval(
                tool: String, assessment: ToolRiskAssessment, controller: AgentRunController,
                handoffSessionKey: String? = null, argumentsPreview: String = "",
                requireOnce: Boolean = false, onHandoff: () -> Unit = {},
            ): ApprovalDecision {
                if (!requiresToolApproval(gateEnabled || unattendedCheck, requireOnce, assessment)) return ApprovalDecision.ALLOW_ONCE
                return approvalGate.evaluateBlocking(request.runId, handoffConversationId, tool, assessment,
                    controller, handoffSessionKey, onHandoff, allowConversation = !origin.isProactive,
                    argumentsPreview = argumentsPreview) { pending, decision ->
                    // 审批等待是运行期状态，不进入聊天归档。
                    val event = if (decision == null) AgentEvent.ApprovalPending(pending)
                        else AgentEvent.ApprovalResolved(pending.id, decision)
                    acceptEvent(session, event, archivedEvents, entrySurfaceGuard, checkpointRecorder)
                }
            }
            val soulWriteIds = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
            browserBinding = BrowserSessionRegistry.acquireRun(browserKey, request.runId)
            guiRun = guiControl.openRun(request.runId, runController) { status ->
                acceptEvent(
                    session, AgentEvent.GuiControlChanged(status), archivedEvents,
                    entrySurfaceGuard, checkpointRecorder,
                )
            }
            val executor = AgentLocalTools(
                context = appContext,
                logger = AndroidAgentLogger,
                onRootChecked = capabilities::invalidate,
                browserRunId = request.runId,
                originConversationId = conversationId,
                browserSession = BrowserSessionRegistry.get(browserKey),
                guiControl = guiRun,
                imageBudgetProvider = {
                    io.github.mangi.eta.agent.media.ModelImageBudget.forProviderType(request.config.providerType)
                },
                browserToolsEnabled = {
                    request.config.browserTools && currentPermissions().browserTools
                },
                terminalToolsEnabled = {
                    !unattendedCheck && request.config.terminalTools && currentPermissions().terminalTools
                },
                readOnlyFileToolsEnabled = { readOnlyFileTools && currentPermissions().terminalTools },
                unattendedPatrol = unattendedCheck,
                backgroundLocalInspection = { inspectionEnabled && currentPermissions().terminalTools },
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
                memoryToolsEnabled = {
                    runBlocking { AgentMemoryRepository.isEnabled() }
                },
                recipeGroupsDeferred = toolLoadingMode != Prefs.Keys.TOOL_LOADING_MODE_OFF,
                recipeToolsEnabled = { recipesEnabled && Prefs.isEnabled(Prefs.Keys.AGENT_SELF_AUTHOR_TOOLS) },
                memoryWritable = roleplayContext == null && !unattendedCheck,
                assistantStateWritable = allowStateWrites,
                soulWriteApproved = soulWriteIds::contains,
                approveRecipeStep = { name, assessment ->
                    approvalFailure(evaluateApproval(name, assessment, runController))
                },
                approvePatrolQuery = { command, assessment ->
                    val preview = ToolRiskClassifier.argumentsPreview(AgentModelClient.ToolCall(
                        "", "terminal", JSONObject().put("command", command).toString(),
                    ))
                    approvalFailure(evaluateApproval(
                        "recipe_shell", assessment, runController, argumentsPreview = preview, requireOnce = true,
                    ))
                },
                openVikingAllowed = remoteMemory != null,
                readOnlyOpenViking = origin.isProactive,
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
            )
            fun approveCall(
                call: AgentModelClient.ToolCall, controller: AgentRunController,
            ): Pair<ApprovalDecision, ToolRiskAssessment> {
                val actual = AgentToolGroupCatalog.target(call) ?: call
                val visibleTarget = try { executor.approvalTarget(actual) }
                catch (_: org.json.JSONException) { null }
                val mcpTool = mcpSnapshot.resolve(actual.name)
                val classified = ToolRiskClassifier.classify(actual, visibleTarget, mcpTool)
                val browserAction = if (unattendedCheck && actual.name == "browser_use") {
                    runCatching { JSONObject(actual.argumentsJson).optString("action").trim().lowercase() }.getOrNull()
                } else null
                val mayMutate = unattendedCheck &&
                    (mcpTool != null || browserAction in setOf("click", "type"))
                val guarded = if (mayMutate) {
                    ToolRiskAssessment.merge(classified, ToolRiskAssessment(
                        ToolRiskClass.REMOTE, "后台巡检无法验证此操作为只读", mcpTool?.modelName, rememberable = false,
                    ))
                } else classified
                val assessment = if (guarded.requiresHumanHandoff) {
                    guarded.copy(handoffHint = appContext.getString(R.string.assistant_approval_handoff_hint))
                } else guarded
                val decision = evaluateApproval(actual.name, assessment, controller,
                    handoffSessionKey = browserKey.takeIf { actual.name == "browser_use" },
                    argumentsPreview = ToolRiskClassifier.argumentsPreview(actual),
                    requireOnce = roleplayContext == null && actual.name == AgentStateToolCatalog.WRITE &&
                        assessment.target == "SOUL.md",
                ) {
                    if (scheduledRunContext?.capabilities?.guiTools != false && !unattendedCheck &&
                        (actual.name == "present_to_user" || guiControl.state.value.ownerRunId == request.runId &&
                            AgentToolRequirements.requiresGuiControl(actual.name))
                    ) {
                        executor.execute(AgentModelClient.ToolCall(actual.id, "present_to_user",
                            JSONObject().put("reason", assessment.handoffHint).toString(), actual.round))
                    }
                }
                return decision to assessment
            }

            val routingExecutor = RoutingToolExecutor(
                local = executor,
                mcp = McpToolExecutor(mcpSnapshot),
            )
            toolExecutor = routingExecutor
            toolsBinding = runController.register(routingExecutor::close)
            timing.preparationFinished(skillContext.installedSkills.size)
            // 手动压缩复用主会话工具目录以保持 Provider 前缀缓存，必须暴露与 OP_CHAT 一致的 conversation_history。
            val historyTool = if (supportsHistoryTool(request.operation)) {
                val id = conversationId
                if (id != null) {
                    ConversationHistoryTool {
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
                    ConversationHistoryTool { baseHistory + session.transcript }
                }
            } else null
            val subagentAllowed = {
                request.config.subagentTools && currentPermissions().subagentTools
            }
            val subagentExecutor = SubagentExecutor(
                conversationKey = browserKey,
                parentController = runController,
                configProvider = {
                    val rawSubagentConfig = runBlocking {
                        RuntimeConfigRepository.subagentRuntimeConfig(request.config)
                    }
                    AgentRuntimePolicy.constrain(rawSubagentConfig, currentPermissions())
                },
                capabilitiesProvider = capabilities,
                baseToolExecutor = routingExecutor,
                approveTool = { call, controller -> approvalFailure(approveCall(call, controller).first) },
                skillContext = skillContext,
                memoryContext = memoryContext,
                openVikingToolNames = remoteMemory?.toolNames.orEmpty(),
                mcpSnapshot = mcpSnapshot,
                mcpDeferred = mcpDeferred,
                toolLoadingMode = toolLoadingMode,
                onSessionChanged = runtimeState::saveSubagents,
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
            val scheduledToolExecutor = ScheduledTaskToolExecutor(
                context = appContext,
                activeRunContext = scheduledRunContext,
                manageReadOnly = unattendedCheck,
            )
            val imageGenEnabled = !unattendedCheck && runBlocking {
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
                subagentAllowed = subagentAllowed(),
                includeHistoryTool = historyTool != null,
                includeCharacterMemoryTools = characterMemoryTools != null && memoryEnabled,
                includeScheduledManageTool = scheduledRunContext == null &&
                    supportsHistoryTool(request.operation),
                scheduledManageReadOnly = unattendedCheck,
                includeScheduledSelfRunTools = scheduledRunContext != null,
                includeImageGenTool = imageGenEnabled,
            )
            val dispatchTool = AgentModelClient.ToolExecutor { call ->
                if (call.name == "ov_memory_store" && remoteMemory != null) {
                    remoteMemory.executeStore(call, routingExecutor)
                } else if (call.name in ImageGenToolCatalog.names) {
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
                    } else if (call.name == AgentSubagentToolCatalog.PROFILE_TOOL_NAME) {
                        subagentExecutor.executeProfileManagement(call)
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
                    if (call.name == "memory_write") {
                        runCatching { JSONObject(result.content) }.getOrNull()
                            ?.takeIf { it.optBoolean("ok") }
                            ?.let { ConversationMemoryPins.recordOwnWrite(conversationId, it.optString("revision")) }
                    }
                }
            }
            val runToolExecutor = AgentModelClient.ToolExecutor { incoming ->
                val call = AgentToolGroupCatalog.target(incoming) ?: incoming
                if (unattendedCheck && ProactiveReadOnlyGate.blocksLocalTool(call.name)) {
                    return@ToolExecutor AgentModelClient.ToolResult(
                        JSONObject().put("ok", false).put("code", "PATROL_READ_ONLY")
                            .put("message", "后台巡检不允许此工具").toString(),
                    )
                }
                val (decision, assessment) = approveCall(call, runController)
                approvalFailure(decision)?.let { return@ToolExecutor it }
                val soulAuthorized = decision == ApprovalDecision.ALLOW_ONCE && roleplayContext == null && call.name == AgentStateToolCatalog.WRITE &&
                    assessment.target == "SOUL.md"
                if (soulAuthorized) soulWriteIds.add(call.id)
                try { dispatchTool.execute(call) } finally { if (soulAuthorized) soulWriteIds.remove(call.id) }
            }
            val completedResponse = AgentModelClient.complete(
                config = request.config,
                sessionId = request.effectiveModelSessionId,
                operationId = request.runId,
                initialUserMessageId = inputId,
                initialInputIsJobNotice = isJobNotice,
                initialSupplementIndex = uiPayload?.lastSupplementIndex ?: 0,
                roleplayContext = roleplayContext,
                rewriteReply = request.operation == AgentRuntimeWire.OP_REWRITE_REPLY,
                compactOnly = request.operation == AgentRuntimeWire.OP_COMPACT,
                promptCustomization = PromptCustomizationStore.load(),
                frozenPrefix = runtimeState.restored?.frozenPrefix,
                onFrozenPrefix = runtimeState::saveFrozenPrefix,
                initialTokenBaseline = runtimeState.restored?.tokenBaseline,
                onContextSnapshot = { snapshot ->
                    val committed = snapshot.copy(operationId = request.runId)
                    AgentRunCheckpointStore.saveContext(appContext, request.runId, committed)
                    session.updateContext(committed)
                    runtimeState.saveTokenBaseline(snapshot.tokenBaseline)
                },
                onTranscript = { transcript ->
                    AgentRunCheckpointStore.saveTranscript(appContext, request.runId, transcript)
                    session.updateTranscript(transcript)
                },
                capabilitiesProvider = capabilities,
                prompt = request.prompt,
                assistantScreenContext = request.assistantScreenContext,
                extraSystemContext = listOfNotNull(scheduledRunContext?.buildSystemGuidance(),
                    AgentPromptBuilder.approvalPolicy).joinToString("\n\n"),
                assistantState = assistantState,
                assistantTurnGuidance = proactiveGuidance,
                stateToolAccess = if (allowStateWrites) AssistantStateToolAccess.WRITE
                    else AssistantStateToolAccess.READ,
                mcpProjection = mcpSnapshot,
                mcpDeferred = mcpDeferred,
                toolLoadingMode = toolLoadingMode,
                toolLoadingConversationId = conversationId,
                recipesEnabled = recipesEnabled,
                readOnlyFileTools = readOnlyFileTools,
                unattendedPatrol = unattendedCheck,
                recipeProjectionProvider = { executor.recipeSnapshot(it.rootAvailable) },
                toolFilter = scheduledRunContext?.toolFilter(),
                toolExecutor = runToolExecutor,
                images = request.images,
                history = request.history,
                runController = runController,
                skillContext = skillContext,
                memoryContext = memoryContext,
                requestContext = remoteMemory,
                openVikingToolNames = remoteMemory?.toolNames.orEmpty(),
                openVikingEnabled = remoteMemory != null,
                openVikingPrewarm = remoteMemory?.let { it::prewarm },
                openVikingPromptAfterCompaction = remoteMemory?.let { it::systemPromptAfterCompaction },
                additionalTools = runTools,
                executionContext = executor.terminalExecutionContext,
            ) { event ->
                remoteMemory?.accept(event)
                memoryLifecycle.accept(event)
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
                origin = origin.wireValue,
                reasoningContent = completedResponse.reasoningContent,
                transcript = completedResponse.transcript,
                contextSnapshot = completedResponse.contextSnapshot?.copy(operationId = request.runId),
                operation = request.operation,
                rewriteTargetMessageId = request.rewriteTargetMessageId,
            )
        } catch (throwable: Throwable) {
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
            runCatching { openViking?.close() }
            runCatching { toolsBinding?.close() }
            runCatching { toolExecutor?.close() }
            runCatching { guiRun?.close() }
            runCatching { browserBinding?.close() }
        }

        if (cancelled && session.isTerminal) {
            openViking?.finish(false)
            checkpointRecorder?.let { recorder ->
                runCatching { recorder.seal(cancelled = true) }
            }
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
        var publishedResult = result
        val committed = session.completePrepared(result) { candidate ->
            runCatching { checkpointRecorder?.seal(cancelled = cancelled) }
                .onFailure { throwable ->
                    AndroidAgentLogger.error(
                        "Agent runtime checkpoint seal failed: type=${throwable.safeLogType()}"
                    )
                }
            publishedResult = runCatching { persistArtifacts(completedRequest, candidate, snapshotArchivedEvents(archivedEvents)) }
                .getOrElse { throwable ->
                    AndroidAgentLogger.error(
                        "Agent runtime artifact persistence failed: type=${throwable.safeLogType()}"
                    )
                    candidate
                }
            openViking?.finish(publishedResult.ok && !runController.isCancelled, publishedResult.content)
            publishedResult
        }
        if (!committed) openViking?.finish(false)
        return Outcome(
            result = publishedResult,
            entrySurfaceGuard = entrySurfaceGuard,
            completedRequest = completedRequest.takeIf { committed },
            response = response.takeIf { committed },
            shouldUpdateHost = committed,
        )
    }

    private fun approvalFailure(decision: ApprovalDecision): AgentModelClient.ToolResult? {
        val code = when (decision) {
            ApprovalDecision.ALLOW_ONCE, ApprovalDecision.ALLOW_CONVERSATION, ApprovalDecision.ALLOW_ALWAYS -> return null
            ApprovalDecision.DENY -> "APPROVAL_DENIED"
            ApprovalDecision.TIMEOUT -> "APPROVAL_TIMEOUT"
            ApprovalDecision.HANDOFF_CANCELLED -> "HANDOFF_CANCELLED"
            ApprovalDecision.HANDOFF_COMPLETED -> "HANDOFF_COMPLETED"
        }
        val completed = decision == ApprovalDecision.HANDOFF_COMPLETED
        return AgentModelClient.ToolResult(JSONObject().put("ok", completed).put("code", code)
            .put("message", if (completed) "用户已完成接管。重新观察现场，禁止重放原操作。"
                else "用户拒绝、取消或未及时批准，本次操作未执行。不要重试或绕过，请如实告知用户。")
            .put("retryable", false).toString())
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

    companion object {
        internal fun supportsHistoryTool(operation: String): Boolean =
            operation == AgentRuntimeWire.OP_CHAT || operation == AgentRuntimeWire.OP_COMPACT

        internal fun buildRunTools(
            mcpTools: JSONArray = JSONArray(),
            subagentAllowed: Boolean,
            includeHistoryTool: Boolean,
            includeCharacterMemoryTools: Boolean,
            isToolEnabled: (String) -> Boolean = Prefs::isToolEnabled,
            includeScheduledManageTool: Boolean = false,
            includeScheduledSelfRunTools: Boolean = false,
            includeImageGenTool: Boolean = false,
            scheduledManageReadOnly: Boolean = false,
        ): JSONArray = JSONArray(mcpTools.toString()).also { tools ->
            if (subagentAllowed) AgentSubagentToolCatalog.appendSchemas(tools)
            if (includeHistoryTool) tools.put(AgentConversationToolCatalog.schema())
            if (includeScheduledManageTool) ScheduledTaskToolCatalog.appendManageTool(tools, scheduledManageReadOnly)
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
