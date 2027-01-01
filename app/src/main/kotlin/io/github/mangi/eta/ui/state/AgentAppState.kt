package io.github.mangi.eta.ui.state

import io.github.mangi.eta.agent.model.AgentContextSnapshot

import android.content.Context
import android.content.SharedPreferences
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import io.github.mangi.eta.EtaApp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.device.RootAccess
import io.github.mangi.eta.agent.model.AgentComposerDirectives
import io.github.mangi.eta.agent.model.AgentComposerMessageCodec
import io.github.mangi.eta.agent.model.AgentContextReference
import io.github.mangi.eta.agent.model.AgentExplicitSkillInvocation
import io.github.mangi.eta.agent.model.AgentFileReference
import io.github.mangi.eta.agent.model.AgentFileReferencePolicy
import io.github.mangi.eta.agent.model.AgentFileReferencePromptCodec
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.ConversationTitleGenerator
import io.github.mangi.eta.agent.roleplay.CharacterCardCodec
import io.github.mangi.eta.agent.roleplay.CharacterMacros
import io.github.mangi.eta.agent.roleplay.CharacterProfile
import io.github.mangi.eta.agent.roleplay.RoleplayBinding
import io.github.mangi.eta.agent.roleplay.RoleplayMessageLink
import io.github.mangi.eta.agent.roleplay.RoleplayMessageState
import io.github.mangi.eta.data.repository.ConversationBranchUnavailable
import io.github.mangi.eta.data.repository.CharacterRepository
import io.github.mangi.eta.agent.runtime.ipc.AgentEvent
import io.github.mangi.eta.agent.runtime.AgentConversationIdentity
import io.github.mangi.eta.agent.runtime.AgentConversationIdentity.archiveConversationId
import io.github.mangi.eta.agent.browser.BrowserSessionRegistry
import io.github.mangi.eta.agent.mind.MindPulseCoordinator
import io.github.mangi.eta.agent.runtime.AgentExecutionService
import io.github.mangi.eta.agent.runtime.AgentRuntimeService
import io.github.mangi.eta.agent.runtime.archive.AgentExternalArchivePayload
import io.github.mangi.eta.agent.runtime.archive.AgentRunArchiveStore
import io.github.mangi.eta.agent.runtime.archive.AgentRunCheckpointStore
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeClient
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeWire
import io.github.mangi.eta.agent.runtime.ipc.AgentUiHandoffPayload
import io.github.mangi.eta.agent.scheduler.ScheduledTaskRunContext
import io.github.mangi.eta.data.datastore.SettingsDataStore
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.db.MindProactiveDispatchEntity
import io.github.mangi.eta.data.mind.MindMarkdownStructuredCodec
import io.github.mangi.eta.data.mind.MindSettings
import io.github.mangi.eta.data.mind.MindVaultRepository
import io.github.mangi.eta.data.mind.MindVolume
import io.github.mangi.eta.data.mind.PendingActionProposal
import io.github.mangi.eta.data.mind.ProactiveDispatchStatus
import io.github.mangi.eta.data.model.ScheduledTaskSessionMode
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import io.github.mangi.eta.data.model.ModelReasoningCapabilities
import io.github.mangi.eta.data.model.Project
import io.github.mangi.eta.data.model.ProjectWorkingDirKind
import io.github.mangi.eta.data.model.ProviderSetting
import io.github.mangi.eta.data.model.ReasoningEffort
import io.github.mangi.eta.data.model.enabledModel
import io.github.mangi.eta.data.repository.ProjectRepository
import io.github.mangi.eta.data.repository.backup.EtaBackupRepository
import io.github.mangi.eta.data.repository.backup.EtaBackupSummary
import io.github.mangi.eta.data.repository.ProviderRepository
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import io.github.mangi.eta.ui.IncomingShareRequest
import io.github.mangi.eta.ui.model.AgentChatHomeUiState
import io.github.mangi.eta.ui.model.AgentChatMessageUi
import io.github.mangi.eta.ui.model.AgentMessageUi
import io.github.mangi.eta.ui.model.AgentModelPickerProjector
import io.github.mangi.eta.ui.model.AgentModelPickerUiState
import io.github.mangi.eta.ui.model.ComposerCallbacks
import io.github.mangi.eta.ui.model.ComposerUiState
import io.github.mangi.eta.ui.model.ConversationPaneUiState
import io.github.mangi.eta.ui.model.ConversationHistoryLoadState
import io.github.mangi.eta.ui.model.MessageEditUiState
import io.github.mangi.eta.ui.model.MindBriefReaderUi
import io.github.mangi.eta.ui.model.MindBriefSummaryUi
import io.github.mangi.eta.ui.model.PendingFileReferenceUi
import io.github.mangi.eta.ui.model.PendingImageUi
import io.github.mangi.eta.ui.model.ProactiveConversationLeadUi
import io.github.mangi.eta.ui.model.ProactiveDispatchUi
import io.github.mangi.eta.ui.model.ProactiveHomeCallbacks
import io.github.mangi.eta.ui.model.ProactivePendingActionUi
import io.github.mangi.eta.ui.model.ProjectSummaryUi
import io.github.mangi.eta.ui.model.QueuedMessageUi
import io.github.mangi.eta.ui.model.QuietDeskFocusOverviewUi
import io.github.mangi.eta.ui.model.SystemNoticeCode
import io.github.mangi.eta.ui.model.SystemNoticeMessageUi
import io.github.mangi.eta.ui.model.UserMessageUi
import io.github.mangi.eta.ui.state.composer.ComposerAutocompleteController
import io.github.mangi.eta.ui.state.composer.ComposerBuiltinCommandIds
import io.github.mangi.eta.ui.state.composer.ComposerDirectCommandIntent
import io.github.mangi.eta.ui.state.composer.ComposerQueryContext
import io.github.mangi.eta.ui.state.composer.ComposerSubmissionResolver
import io.github.mangi.eta.ui.state.composer.ComposerSuggestionRegistry
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class AgentAppState(
    context: Context,
    private val scope: CoroutineScope,
    initialConversations: AgentConversationStore.Snapshot = AgentConversationStore.load(context),
    private val titleGenerator: ConversationTitleGenerator = ConversationTitleGenerator(),
) {
    private val appContext = context.applicationContext
    private val runMessageProjector = AgentRunMessageProjector()
    private val runStore = AgentRunStore(scope) { runId, event -> applyRunEvent(runId, event) }
    private val pendingConversationDeletes = mutableSetOf<String>()
    private val persistenceLock = Any()
    private var persistenceJob: Job? = null
    // 导入期间暂停保存：旧状态的增量保存会删除刚导入的会话；导入成功后整体重载，失败时数据库已回滚。
    private var persistencePaused = false
    private val runtimeRecoveryInProgress = AtomicBoolean(false)
    private val runtimeRecoveryPending = AtomicBoolean(false)
    @Volatile
    private var conversationPersistence = AgentConversationPersistence(initialConversations)
    private var currentReasoningCapabilities: ModelReasoningCapabilities? = null
    private var currentDraftReasoningCustomized = false
    private var localPrefsListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private var providers: List<ProviderSetting> = emptyList()
    private var defaultModelId: String? = null
    private var defaultProviderId: String? = null
    private val attachmentController = AgentAttachmentController(
        appContext = appContext,
        scope = scope,
        currentHomeState = { homeState },
        selectedConversationId = { selectedConversationId },
        createConversation = { createConversation() },
        updateCurrentConversation = { next, updateTimestamp ->
            updateCurrentConversation(next, updateTimestamp = updateTimestamp)
        },
    )
    private val summaryProjector = ConversationSummaryProjector(
        appContext = appContext,
        noticeText = ::noticeText,
        guiStatus = runStore::guiStatus,
    )
    private val conversationLoadMutex = Mutex()
    private val conversationContentPins = mutableMapOf<String, Int>()
    private var conversationSelectionJob: Job? = null
    private var conversationSelectionVersion = 0L
    private var historyPageJob: Job? = null
    private var historyPageVersion = 0L
    private var historyPageReleasesEarlier = false
    private var conversationSearchJob: Job? = null
    private var persistedSearchMatches: Set<String> = emptySet()
    private val pendingAutoTitleFallbacks = mutableMapOf<String, String>()
    private val autoTitleAttemptedIds = mutableSetOf<String>()
    private val autoGeneratedTitleIds = mutableSetOf<String>()
    private val manuallyRenamedConversationIds = mutableSetOf<String>()
    private val titleGenerationJobs = mutableMapOf<String, Job>()

    private var branchingConversationId by mutableStateOf<String?>(null)
    val isBranchingCurrentConversation: Boolean
        get() = branchingConversationId != null && branchingConversationId == selectedConversationId

    var isLoadingConversation by mutableStateOf(false)
        private set
    var conversationLoadFailed by mutableStateOf(false)
        private set
    var historyLoadState by mutableStateOf(ConversationHistoryLoadState.Idle)
        private set
    val isLoadingEarlierMessages: Boolean get() = historyLoadState == ConversationHistoryLoadState.Loading

    private var selectedConversationId: String? = initialConversations.selectedConversationId
    private var conversationsById: Map<String, AgentChatHomeUiState> = initialConversations.conversationsById
    private var conversationTitles: Map<String, String> = initialConversations.titles
    private var conversationUpdatedAt: Map<String, Long> = initialConversations.updatedAt
    private var conversationPinnedIds: Set<String> = initialConversations.pinnedIds
    private var conversationProjectIds: Map<String, String> = initialConversations.projectIds

    var projects by mutableStateOf<List<Project>>(initialConversations.projects)
        private set

    /** 尚未落盘的新建对话所归属的项目 ID（来自项目行新建按钮或项目内新建对话）。 */
    private var draftProjectId by mutableStateOf<String?>(null)

    private var latestUnreadProactiveDispatches: List<ProactiveDispatchUi> = emptyList()
    private var latestFocusOverview: QuietDeskFocusOverviewUi = QuietDeskFocusOverviewUi()
    private var mindDispatchesById: Map<String, MindProactiveDispatchEntity> = emptyMap()
    private var mindDispatchesByConversationId: Map<String, MindProactiveDispatchEntity> = emptyMap()
    private var busyPendingActionDispatchIds: Set<String> = emptySet()
    private var pendingActionResultMessages: Map<String, String> = emptyMap()
    private var locallyDismissedDispatchIds: Set<String> = emptySet()

    private val proactiveHomeCallbacks = ProactiveHomeCallbacks(
        onOpenDispatch = ::openProactiveDispatch,
        onDismissDispatch = ::dismissProactiveDispatch,
        onMuteDispatchTopic = ::muteProactiveDispatchTopic,
        onApprovePendingAction = ::approveProactivePendingAction,
        onRejectPendingAction = ::rejectProactivePendingAction,
        onLoadBrief = ::loadProactiveBrief,
        onExportBriefToWorkspace = ::exportProactiveBriefToWorkspace,
    )
    private val onOpenProactiveDispatchFromPane: (ProactiveDispatchUi) -> Unit = { item ->
        openProactiveDispatch(item.id)
    }
    private val onDismissProactiveDispatchFromPane: (String) -> Unit = { dispatchId ->
        dismissProactiveDispatch(dispatchId)
    }

    val currentConversationProject: Project?
        get() {
            val projectId = selectedConversationId?.let(conversationProjectIds::get) ?: draftProjectId
            return projectId?.let { id -> projects.firstOrNull { it.id == id } }
        }

    /** 供壳层（`AgentAppRoot`）注册页面级跳转回调，供 `/` 指令无缝触发。 */
    internal data class ComposerHostBridge(
        val onOpenTerminal: () -> Unit = {},
        val onOpenBrowser: () -> Unit = {},
        val onExportCurrentConversation: () -> Unit = {},
    )

    var composerHostBridge: ComposerHostBridge = ComposerHostBridge()

    var composerUiState by mutableStateOf(ComposerUiState())
        private set

    private val composerController: ComposerAutocompleteController by lazy(LazyThreadSafetyMode.NONE) {
        ComposerAutocompleteController(
            scope = scope,
            registry = ComposerSuggestionRegistry.createDefault(
                appContext = appContext,
                currentProjectProvider = { currentConversationProject },
            ),
            queryContextProvider = ::buildComposerQueryContext,
            onExecuteBuiltinCommand = ::executeComposerBuiltinCommand,
            onStateChanged = { next -> composerUiState = next },
        )
    }

    val composerCallbacks: ComposerCallbacks
        get() = composerController.callbacks

    private val rawHomeState = mutableStateOf(
        decorateWithProactiveState(
            conversationId = selectedConversationId,
            state = selectedConversationId?.let(conversationsById::get)
                ?: emptyChatState(defaultReasoningEffort(null)),
        )
    )

    var homeState: AgentChatHomeUiState
        get() = rawHomeState.value.let { current ->
            val callbacks = composerCallbacks
            val state = composerUiState
            if (current.composerState === state && current.composerCallbacks === callbacks) {
                current
            } else {
                current.copy(
                    composerState = state,
                    composerCallbacks = callbacks,
                )
            }
        }
        private set(value) {
            rawHomeState.value = value
        }

    var modelPickerState by mutableStateOf(AgentModelPickerUiState())
        private set

    var conversationPaneState by mutableStateOf(
        ConversationPaneUiState(
            conversations = emptyList(),
            selectedConversationId = selectedConversationId,
            searchQuery = "",
            onOpenProactiveDispatch = onOpenProactiveDispatchFromPane,
            onDismissProactiveDispatch = onDismissProactiveDispatchFromPane,
        )
    )
        private set

    private fun buildComposerQueryContext(): ComposerQueryContext {
        val convId = selectedConversationId
        val project = currentConversationProject
        return ComposerQueryContext(
            isStreaming = homeState.isStreaming,
            isEditingMessage = homeState.messageEdit != null,
            isRoleplay = homeState.roleplay != null,
            hasMessages = homeState.messages.isNotEmpty() || homeState.hasEarlierMessages,
            canCompactContext = homeState.canCompactContext,
            currentConversationId = convId,
            currentProjectId = project?.id,
            conversations = conversationPaneState.conversations,
            attachedFilePaths = homeState.pendingFileReferences.mapTo(mutableSetOf()) { it.reference.absolutePath },
            workspaceRoot = ComposerSuggestionRegistry.resolveWorkspaceRoot(appContext, project),
        )
    }

    private fun executeComposerBuiltinCommand(commandId: String) {
        when (commandId) {
            ComposerBuiltinCommandIds.COMPACT -> compactCurrentContext()
            ComposerBuiltinCommandIds.STOP -> stopCurrentRun()
            ComposerBuiltinCommandIds.TERMINAL -> composerHostBridge.onOpenTerminal()
            ComposerBuiltinCommandIds.BROWSER -> composerHostBridge.onOpenBrowser()
            ComposerBuiltinCommandIds.EXPORT -> composerHostBridge.onExportCurrentConversation()
        }
    }

    val currentConversationTitle: String?
        get() {
            val state = homeState
            if (state.roleplay == null && state.messages.isEmpty() && !state.hasEarlierMessages) return null
            val id = conversationPaneState.selectedConversationId ?: return null
            return conversationTitles[id]?.takeIf(String::isNotBlank)
        }

    init {
        refreshConversationSummaries()
        observeRuntimeSelection()
        observeDefaultReasoningPreferences()
        observeCharacterUpdates()
        observeMindProactiveState()
        observeBackgroundWakeups()
        refreshRuntimeResults()
    }

    private fun observeBackgroundWakeups() {
        scope.launch(Dispatchers.IO) {
            AgentRuntimeService.backgroundWakeupStarted.collect {
                refreshRuntimeResults()
            }
        }
    }

    private fun observeRuntimeSelection() {
        scope.launch(Dispatchers.IO) {
            combine(
                RuntimeConfigRepository.selectedProviderIdFlow(),
                RuntimeConfigRepository.selectedModelIdFlow(),
                ProviderRepository.providersFlow(),
            ) { providerId, modelId, providers ->
                Triple(providerId, modelId, providers)
            }
                .distinctUntilChanged()
                .collectLatest { (providerId, modelId, providers) ->
                    withContext(Dispatchers.Main) {
                        this@AgentAppState.providers = providers
                        defaultProviderId = providerId
                        defaultModelId = modelId
                        refreshConversationModel()
                    }
                }
        }
    }

    private fun observeCharacterUpdates() {
        scope.launch(Dispatchers.IO) {
            CharacterRepository.characterUpdates().collect { profile ->
                val cardJson = CharacterCardCodec.encodeJson(profile.card)
                withContext(Dispatchers.Main.immediate) {
                    syncCharacterProfile(profile, cardJson)
                }
            }
        }
    }

    private fun syncCharacterProfile(profile: CharacterProfile, cardJson: String) {
        val newName = profile.card.name
        val newAvatar = profile.avatarPath
        val updatedConversations = conversationsById.toMutableMap()
        val updatedTitles = conversationTitles.toMutableMap()
        val unloadedMatchedIds = mutableSetOf<String>()
        var changed = false

        for ((id, state) in conversationsById) {
            val loadedRoleplay = state.roleplay
            when {
                state.isConversationLoaded && loadedRoleplay?.characterId == profile.id -> {
                    val updatedBinding = loadedRoleplay.copy(
                        cardSnapshotJson = cardJson,
                        characterName = newName,
                        avatarPath = newAvatar,
                    )
                    if (updatedBinding != loadedRoleplay) {
                        updatedConversations[id] = state.copy(roleplay = updatedBinding)
                        changed = true
                    }
                    if (id !in manuallyRenamedConversationIds &&
                        updatedTitles[id] == loadedRoleplay.characterName &&
                        loadedRoleplay.characterName != newName
                    ) {
                        updatedTitles[id] = newName
                        if (pendingAutoTitleFallbacks[id] == loadedRoleplay.characterName) {
                            pendingAutoTitleFallbacks[id] = newName
                        }
                        changed = true
                    }
                }

                !state.isConversationLoaded && state.conversationCharacterId == profile.id -> {
                    unloadedMatchedIds += id
                    val oldName = state.conversationCharacterName
                    if (oldName != newName || state.conversationCharacterAvatarPath != newAvatar) {
                        updatedConversations[id] = state.copy(
                            conversationCharacterName = newName,
                            conversationCharacterAvatarPath = newAvatar,
                        )
                        changed = true
                    }
                    if (oldName != null &&
                        id !in manuallyRenamedConversationIds &&
                        updatedTitles[id] == oldName &&
                        oldName != newName
                    ) {
                        updatedTitles[id] = newName
                        changed = true
                    }
                }
            }
        }

        if (!changed && unloadedMatchedIds.isEmpty()) return
        if (changed) {
            conversationsById = updatedConversations
            conversationTitles = updatedTitles
            selectedConversationId?.let { id ->
                updatedConversations[id]?.let { homeState = it }
            }
            refreshConversationSummaries()
        }
        if (unloadedMatchedIds.isNotEmpty()) {
            synchronized(persistenceLock) {
                if (!persistencePaused) {
                    val previous = persistenceJob
                    persistenceJob = scope.launch(Dispatchers.IO) {
                        try {
                            previous?.join()
                            AgentConversationStore.syncCharacterBindings(
                                context = appContext,
                                conversationIds = unloadedMatchedIds,
                                characterId = profile.id,
                                cardSnapshotJson = cardJson,
                                characterName = newName,
                                avatarPath = newAvatar,
                            )
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Throwable) {
                            AndroidAgentLogger.error(
                                "Character conversation sync failed: type=${failure.safeLogType()}",
                            )
                        }
                    }
                }
            }
        }
        if (changed) {
            persistConversations()
        }
    }

    /**
     * 选择器、思考强度与上下文窗口统一投影自当前会话的有效模型：
     * 会话绑定的模型仍可用时用它，否则用默认模型。回落只影响显示与发送，不改写会话绑定，
     * 模型重新启用后会话自动回到原模型；真正发送后才把实际模型写入绑定。
     */
    private fun refreshConversationModel() {
        val bound = providers.enabledModel(homeState.modelId)
        val pickerState = if (bound != null) {
            AgentModelPickerProjector.project(providers, bound.provider.id, bound.model.id)
        } else {
            AgentModelPickerProjector.project(providers, defaultProviderId, defaultModelId)
        }
        modelPickerState = pickerState.copy(isChanging = modelPickerState.isChanging)
        val effective = bound ?: providers.enabledModel(pickerState.selectedModel?.id)
        currentReasoningCapabilities = effective?.let { (provider, model) ->
            RuntimeConfigRepository.reasoningCapabilities(provider, model)
        }
        if (!homeState.isConversationLoaded) return
        val resolved = if (isUnboundBlankDraft() && !currentDraftReasoningCustomized) {
            val effort = defaultReasoningEffort(currentReasoningCapabilities)
            homeState.copy(
                thinkingEnabled = effort.enablesReasoning,
                reasoningEffort = effort,
                availableReasoningEfforts = currentReasoningCapabilities?.selectableEfforts.orEmpty(),
            )
        } else {
            homeState.withCurrentReasoningCapabilities()
        }
        val conversationId = selectedConversationId
        if (conversationId == null) homeState = decorateWithProactiveState(null, resolved)
        else updateConversation(conversationId, resolved, updateTimestamp = false)
    }

    private fun isUnboundBlankDraft(): Boolean =
        selectedConversationId == null &&
            homeState.messages.isEmpty() &&
            !homeState.hasEarlierMessages

    private fun defaultReasoningEffort(
        capabilities: ModelReasoningCapabilities? = currentReasoningCapabilities,
    ): ReasoningEffort {
        val requested = Prefs.defaultReasoningEffort(Prefs.localAgentPreferences())
        return capabilities?.normalize(requested) ?: requested
    }

    private fun observeDefaultReasoningPreferences() {
        val prefs = Prefs.localAgentPreferences() ?: return
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key != Prefs.Keys.AGENT_DEFAULT_REASONING_EFFORT) {
                return@OnSharedPreferenceChangeListener
            }
            scope.launch(Dispatchers.Main.immediate) {
                syncUnboundDraftDefaultReasoning()
            }
        }
        localPrefsListener = listener
        prefs.registerOnSharedPreferenceChangeListener(listener)
        scope.coroutineContext[Job]?.invokeOnCompletion {
            prefs.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }

    private fun syncUnboundDraftDefaultReasoning() {
        if (!homeState.isConversationLoaded || !isUnboundBlankDraft() || currentDraftReasoningCustomized) return
        val effort = defaultReasoningEffort(currentReasoningCapabilities)
        homeState = homeState.copy(
            thinkingEnabled = effort.enablesReasoning,
            reasoningEffort = effort,
            availableReasoningEfforts = currentReasoningCapabilities?.selectableEfforts.orEmpty(),
        )
    }

    private fun AgentChatHomeUiState.withCurrentReasoningCapabilities(): AgentChatHomeUiState {
        val normalized = currentReasoningCapabilities?.normalize(reasoningEffort) ?: ReasoningEffort.OFF
        return copy(
            thinkingEnabled = normalized.enablesReasoning,
            reasoningEffort = normalized,
            availableReasoningEfforts = currentReasoningCapabilities?.selectableEfforts.orEmpty(),
        )
    }

    private val AgentChatHomeUiState.effectiveModelId: String?
        get() = providers.enabledModel(modelId)?.model?.id
            ?: AgentModelPickerProjector.project(providers, defaultProviderId, defaultModelId).selectedModel?.id

    fun refreshRuntimeResults() {
        if (!runtimeRecoveryInProgress.compareAndSet(false, true)) {
            runtimeRecoveryPending.set(true)
            return
        }
        scope.launch(Dispatchers.IO) {
            try {
                do {
                    runtimeRecoveryPending.set(false)
                    recoverRuntimeRuns()
                    importArchivedExternalRuns()
                } while (runtimeRecoveryPending.get())
            } finally {
                runtimeRecoveryInProgress.set(false)
                if (runtimeRecoveryPending.compareAndSet(true, false)) {
                    refreshRuntimeResults()
                }
            }
        }
    }

    suspend fun exportBackup(output: OutputStream): EtaBackupSummary =
        EtaBackupRepository.export(appContext, output)

    suspend fun importBackup(input: InputStream): EtaBackupSummary {
        val locallyBusy = withContext(Dispatchers.Main.immediate) {
            branchingConversationId != null || runStore.hasActiveRuns || conversationsById.values.any { it.isStreaming }
        }
        if (locallyBusy) {
            throw IllegalStateException(appContext.getString(R.string.ui_misc_backup_stop_active_runs))
        }

        val activeRunQuery = withContext(Dispatchers.IO) {
            AgentRuntimeClient(appContext, AndroidAgentLogger).queryActiveRuns()
        }
        when (val active = activeRunQuery) {
            is AgentRuntimeClient.ActiveRunsQuery.Known -> {
                if (active.runIds.isNotEmpty()) {
                    throw IllegalStateException(appContext.getString(R.string.ui_misc_backup_stop_active_runs))
                }
            }
            AgentRuntimeClient.ActiveRunsQuery.Unavailable -> {
                throw IllegalStateException(appContext.getString(R.string.ui_misc_backup_runtime_unavailable))
            }
        }

        val pendingPersistence = synchronized(persistenceLock) {
            check(!persistencePaused && branchingConversationId == null) {
                appContext.getString(R.string.ui_misc_backup_wait_persistence)
            }
            persistencePaused = true
            persistenceJob
        }
        var imported = false
        var reloaded = false
        try {
            pendingPersistence?.join()
            return conversationLoadMutex.withLock {
                try {
                    val summary = EtaBackupRepository.import(appContext, input, onCommitted = { imported = true })
                    reloadConversationsAfterBackup()
                    reloaded = true
                    summary
                } catch (failure: Throwable) {
                    if (imported && !reloaded) {
                        try {
                            withContext(NonCancellable) { reloadConversationsAfterBackup() }
                            reloaded = true
                        } catch (reloadFailure: Throwable) {
                            failure.addSuppressed(reloadFailure)
                        }
                    }
                    throw failure
                }
            }
        } finally {
            // 导入已提交但重载失败时内存仍是旧状态，继续暂停，避免覆盖导入结果；重启后按库内数据加载。
            if (!imported || reloaded) {
                synchronized(persistenceLock) { persistencePaused = false }
            }
            // 仅提交前失败才回写旧内存；提交后的清理失败或取消仍以导入数据为准。
            if (!imported) withContext(Dispatchers.Main.immediate + NonCancellable) { persistConversations() }
        }
    }

    private suspend fun reloadConversationsAfterBackup() {
        val snapshot = withContext(Dispatchers.IO) {
            AgentConversationStore.load(appContext)
        }
        withContext(Dispatchers.Main.immediate) {
            conversationSelectionVersion += 1
            cancelHistoryPageLoad()
            conversationSelectionJob?.cancel()
            isLoadingConversation = false
            conversationLoadFailed = false
            summaryProjector.clearCache()
            conversationSearchJob?.cancel()
            persistedSearchMatches = emptySet()
            titleGenerationJobs.values.forEach(Job::cancel)
            titleGenerationJobs.clear()
            pendingAutoTitleFallbacks.clear()
            autoTitleAttemptedIds.clear()
            autoGeneratedTitleIds.clear()
            manuallyRenamedConversationIds.clear()
            selectedConversationId = snapshot.selectedConversationId
            conversationsById = snapshot.conversationsById
            conversationTitles = snapshot.titles
            conversationUpdatedAt = snapshot.updatedAt
            conversationPinnedIds = snapshot.pinnedIds
            conversationProjectIds = snapshot.projectIds
            projects = snapshot.projects
            draftProjectId = null
            conversationPersistence = AgentConversationPersistence(snapshot)
            attachmentController.invalidatePendingOwner()
            currentDraftReasoningCustomized = false
            homeState = decorateWithProactiveState(
                conversationId = selectedConversationId,
                state = selectedConversationId
                    ?.let(conversationsById::get)
                    ?: emptyChatState(defaultReasoningEffort(null)),
            )
            refreshConversationModel()
            conversationPaneState = conversationPaneState.copy(
                selectedConversationId = selectedConversationId,
                searchQuery = "",
            )
            refreshConversationSummaries()
        }
    }

    /** 用 checkpoint、终态 outbox 与 active session 一次性对账，避免用进程存活推断 run 状态。 */
    private suspend fun recoverRuntimeRuns() {
        val client = AgentRuntimeClient(appContext, AndroidAgentLogger)
        val checkpoints = withContext(Dispatchers.IO) {
            AgentRunCheckpointStore.list(appContext)
        }
        val initialCompletedQuery = client.queryCompletedRuns()
        if (initialCompletedQuery is AgentRuntimeClient.CompletedRunsQuery.Unavailable) {
            AndroidAgentLogger.warnThrottled("agent_ui_drain_results_failed") {
                "Agent UI pending result recovery failed"
            }
        }
        val initialCompletedRuns =
            (initialCompletedQuery as? AgentRuntimeClient.CompletedRunsQuery.Known)
                ?.runs
                .orEmpty()
        val activeRunQuery = client.queryActiveRuns()
        val terminalRaceQuery = if (
            activeRunQuery is AgentRuntimeClient.ActiveRunsQuery.Known
        ) {
            client.queryCompletedRuns()
        } else {
            initialCompletedQuery
        }
        val terminalRaceCompletedRuns =
            (terminalRaceQuery as? AgentRuntimeClient.CompletedRunsQuery.Known)
                ?.runs
                .orEmpty()
        val directUiCompletedRuns = runCatching {
            AgentRunRecoveryCoordinator.loadPendingUiCompletedRuns(appContext)
        }.getOrDefault(emptyList())
        val completedRuns = (initialCompletedRuns + terminalRaceCompletedRuns + directUiCompletedRuns)
            .associateBy { completed ->
                completed.result.runId.ifBlank { completed.handoff.id }
            }
            .values
            .toList()
        val activeStateKnown = activeRunQuery is AgentRuntimeClient.ActiveRunsQuery.Known
        val terminalStateKnown = terminalRaceQuery is AgentRuntimeClient.CompletedRunsQuery.Known
        val activeRunIds = (activeRunQuery as? AgentRuntimeClient.ActiveRunsQuery.Known)?.runIds.orEmpty()
        val locallyObservedRunIds = withContext(Dispatchers.Main) { runStore.observedRunIds }
        val plan = AgentRunRecoveryCoordinator.plan(
            checkpoints = checkpoints,
            completedRuns = completedRuns,
            activeStateKnown = activeStateKnown,
            terminalStateKnown = terminalStateKnown,
            activeRunIds = activeRunIds,
            locallyObservedRunIds = locallyObservedRunIds,
        )
        val knownRunIds = checkpoints.mapTo(mutableSetOf()) { it.runId }.apply {
            addAll(completedRuns.map { it.result.runId.ifBlank { it.handoff.id } })
            addAll(locallyObservedRunIds)
        }
        val preparingRuns = (activeRunQuery as? AgentRuntimeClient.ActiveRunsQuery.Known)?.runs.orEmpty()
            .filter { it.handoffSource == AgentRuntimeWire.AGENT_UI_HANDOFF_SOURCE && it.runId !in knownRunIds }
        val recoveringConversationIds = buildSet {
            plan.completed.forEach { add(AgentUiHandoffPayload.from(it.result.handoff.payload).conversationId) }
            plan.interrupted.forEach { add(AgentUiHandoffPayload.from(it.handoff.payload).conversationId) }
            plan.reattach.forEach { add(AgentUiHandoffPayload.from(it.handoff.payload).conversationId) }
            preparingRuns.forEach { add(it.conversationId) }
        }
        withLoadedConversations(recoveringConversationIds) {
            val orphanRewrites = if (activeStateKnown && terminalStateKnown) withContext(Dispatchers.Main) {
                val observed = checkpoints.mapTo(mutableSetOf()) { it.runId }.apply {
                    addAll(completedRuns.map { it.result.runId })
                    addAll(activeRunIds)
                    addAll(runStore.observedRunIds)
                }
                conversationsById.flatMap { (id, state) ->
                    state.roleplayMessages.pendingRewrites.keys.filterNot { it in observed }.map { id to it }
                }
            } else emptyList()
            if (
                plan.completed.isEmpty() &&
                plan.interrupted.isEmpty() &&
                plan.reattach.isEmpty() && preparingRuns.isEmpty() && orphanRewrites.isEmpty()
            ) {
                return@withLoadedConversations
            }

            val acknowledgeAfterSave = mutableListOf<String>()
            val removeAfterSave = mutableListOf<String>()
            val changed = withContext(Dispatchers.Main) {
                var stateChanged = false
                plan.completed.forEach { recoveryPlan ->
                    val completedRun = recoveryPlan.result
                    val runId = completedRun.result.runId.ifBlank { completedRun.handoff.id }
                    val payload = AgentUiHandoffPayload.from(completedRun.handoff.payload)
                    val conversationId = payload.conversationId
                    val state = conversationsById[conversationId]
                    if (state == null) {
                        // App 请求先保存会话才启动；缺失会话的结果已被用户删除或备份替换，不能重新建会话。
                        acknowledgeAfterSave += runId
                        return@forEach
                    }
                    recoveryPlan.checkpoint?.let { checkpoint ->
                        stateChanged = restoreCheckpointTrace(
                            checkpoint = checkpoint,
                            interrupted = false,
                        ) || stateChanged
                    }
                    val result = completedRun.result
                    val recovery = AgentPendingResultRecovery.apply(
                        state = conversationsById[conversationId] ?: state,
                        runId = runId,
                        result = result,
                        promptSupplement = payload.promptSupplement,
                        supplements = payload.supplements,
                    )
                    if (recovery.alreadyApplied) {
                        acknowledgeAfterSave += runId
                        return@forEach
                    }
                    updateConversation(conversationId, recovery.state)
                    acknowledgeAfterSave += runId
                    stateChanged = true
                }

                plan.interrupted.forEach { checkpoint ->
                    removeAfterSave += checkpoint.runId
                    stateChanged = restoreCheckpointTrace(
                        checkpoint = checkpoint,
                        interrupted = true,
                    ) || stateChanged
                }
                orphanRewrites.forEach { (conversationId, runId) ->
                    conversationsById[conversationId]?.let { state ->
                        updateConversation(conversationId, RoleplayConversationReducer.applyRewrite(state, runId,
                            AgentRuntimeWire.RunResult(runId, false, "", appContext.getString(R.string.ui_misc_rewrite_interrupted),
                                operation = AgentRuntimeWire.OP_REWRITE_REPLY)))
                        stateChanged = true
                    }
                }
                if (stateChanged) refreshConversationSummaries()
                stateChanged || acknowledgeAfterSave.isNotEmpty() || removeAfterSave.isNotEmpty()
            }

            if (changed) {
                val saved = withContext(Dispatchers.Main) { persistConversations() }.await()
                if (saved) {
                    val acknowledged = acknowledgeAfterSave.filterTo(mutableSetOf(), client::ackResult)
                    removeAfterSave.forEach { runId ->
                        AgentRunCheckpointStore.remove(appContext, runId)
                    }
                    withContext(Dispatchers.Main) {
                        plan.completed.forEach { completed ->
                            val runId = completed.result.result.runId.ifBlank { completed.result.handoff.id }
                            val id = AgentUiHandoffPayload.from(completed.result.handoff.payload).conversationId
                            if (id in pendingConversationDeletes && runStore.activeRunId(id) == null) {
                                if (runId in acknowledged) deleteSettledConversation(id)
                                else abortPendingConversationDelete(id)
                            }
                        }
                        plan.interrupted.forEach { checkpoint ->
                            val id = AgentUiHandoffPayload.from(checkpoint.handoff.payload).conversationId
                            if (id in pendingConversationDeletes && runStore.activeRunId(id) == null) {
                                deleteSettledConversation(id)
                            }
                        }
                    }
                }
            }

            plan.reattach.forEach { checkpoint ->
                withContext(Dispatchers.Main) {
                    startReattachedRun(checkpoint.runId,
                        AgentUiHandoffPayload.from(checkpoint.handoff.payload).conversationId,
                        checkpoint.operation, checkpoint.rewriteTargetMessageId)
                }
            }
            preparingRuns.forEach { run ->
                withContext(Dispatchers.Main) { startReattachedRun(run.runId, run.conversationId, run.operation) }
            }
        }
    }

    /** 把安全事件恢复为 UI 轨迹；半截回复不进入模型 history，设备工具也不会重放。 */
    private fun restoreCheckpointTrace(
        checkpoint: AgentRunCheckpointStore.Checkpoint,
        interrupted: Boolean,
    ): Boolean {
        val runId = checkpoint.runId
        if (runId.isBlank()) return false
        val conversationId = AgentUiHandoffPayload
            .from(checkpoint.handoff.payload)
            .conversationId
        val existing = conversationsById[conversationId] ?: return false
        if (AgentRuntimeHistoryReducer.wasApplied(existing, runId)) return false
        if (checkpoint.operation == AgentRuntimeWire.OP_REWRITE_REPLY) {
            val restored = RoleplayConversationReducer.restorePendingRewrite(existing, runId, checkpoint.rewriteTargetMessageId)
            if (interrupted) updateConversation(conversationId, RoleplayConversationReducer.applyRewrite(
                restored, runId, AgentRuntimeWire.RunResult(runId, false, "", appContext.getString(R.string.ui_misc_rewrite_interrupted),
                    operation = AgentRuntimeWire.OP_REWRITE_REPLY, rewriteTargetMessageId = checkpoint.rewriteTargetMessageId),
            )) else updateConversation(conversationId, restored)
            return interrupted || restored != existing
        }

        if (!runStore.register(runId, conversationId, observed = false)) return false
        updateConversation(conversationId, existing.copy(isStreaming = true, isCompacting = checkpoint.operation == AgentRuntimeWire.OP_COMPACT))
        restoreRunEvents(runId, checkpoint.events, replayEpochMs = checkpoint.updatedAt)
        flushPendingRunDelta(runId)
        val pendingInterruptedUsage = conversationsById[conversationId]?.liveTurnUsage?.usage
        updateRunTrace(runId) { messages ->
            val finalizedThinking = runMessageProjector.finalizeThinking(runId, messages)
            val finalizedText = runMessageProjector.finalizeText(runId, finalizedThinking)
            if (interrupted) {
                val interruptedTools = runMessageProjector.interruptRunningTools(
                    reason = appContext.getString(R.string.system_notice_interrupted),
                    messages = runMessageProjector.finishContextCompaction(
                        runId,
                        finalizedText,
                        appContext.getString(R.string.ui_misc_compaction_interrupted),
                    ),
                )
                AgentRunMessageProjector.appendInterruptedNotice(
                    runId = runId,
                    messages = interruptedTools,
                    pendingUsage = pendingInterruptedUsage,
                )
            } else {
                runMessageProjector.finalizeRun(runId, finalizedText)
            }
        }
        if (interrupted && (checkpoint.contextSnapshot != null || checkpoint.transcript.isNotEmpty())) {
            applyConversationHistoryResult(runId, checkpoint.transcript, checkpoint.contextSnapshot, true)
        }
        conversationsById[conversationId]?.let { state ->
            updateConversation(conversationId, RoleplayConversationReducer.linkRun(state, runId))
        }
        setConversationStreaming(runId, false)
        runMessageProjector.clearRun(runId)
        runStore.remove(runId)
        conversationUpdatedAt = conversationUpdatedAt +
            (conversationId to checkpoint.updatedAt)
        return true
    }

    private fun startReattachedRun(
        runId: String,
        conversationId: String,
        operation: String,
        rewriteTargetMessageId: String? = null,
    ) {
        val existing = conversationsById[conversationId] ?: return
        if (AgentRuntimeHistoryReducer.wasApplied(existing, runId) ||
            !runStore.register(runId, conversationId)) return
        val restored = if (operation == AgentRuntimeWire.OP_REWRITE_REPLY) {
            RoleplayConversationReducer.restorePendingRewrite(existing, runId, rewriteTargetMessageId)
        } else existing
        updateConversation(conversationId, restored.copy(isStreaming = true, isCompacting = operation == AgentRuntimeWire.OP_COMPACT))
        refreshConversationSummaries()
        val observationJob = scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            val client = AgentRuntimeClient(appContext, AndroidAgentLogger)
            val outcome = runInterruptible {
                client.attachRun(
                    runId = runId,
                    onReplay = { events -> restoreRunEvents(runId, events, replayEpochMs = System.currentTimeMillis()) },
                    onEvent = { event -> enqueueRunEvent(runId, event) },
                )
            }
            when (outcome) {
                is AgentRuntimeClient.AttachOutcome.Completed -> {
                    withContext(Dispatchers.Main) {
                        applyRunResult(
                            runId = runId,
                            result = outcome.result,
                            acknowledgeRuntimeResult = true,
                        )
                    }
                    AgentRunArchiveStore.remove(appContext, runId)
                }
                AgentRuntimeClient.AttachOutcome.NotActive -> {
                    withContext(Dispatchers.Main) {
                        setConversationStreaming(runId, false)
                        runStore.remove(runId)
                    }
                    recoverRuntimeRuns()
                    withContext(Dispatchers.Main) {
                        if (runStore.activeRunId(conversationId) == null) abortPendingConversationDelete(conversationId)
                    }
                }
                AgentRuntimeClient.AttachOutcome.Unavailable -> withContext(Dispatchers.Main) {
                    setConversationStreaming(runId, false)
                    runStore.remove(runId)
                    abortPendingConversationDelete(conversationId)
                    refreshConversationSummaries()
                }
            }
        }
        runStore.observe(runId, observationJob)
        observationJob.start()
    }

    private suspend fun importArchivedExternalRuns(
        includeIsolatedScheduledKey: String? = null,
        includeMindConversationKey: String? = null,
    ) {
        val existingConversationIds = withContext(Dispatchers.Main.immediate) {
            conversationsById.keys.toSet()
        }
        val archivedRuns = withContext(Dispatchers.IO) {
            AgentRunArchiveStore.list(appContext)
                .filter { run ->
                    val payload = AgentExternalArchivePayload.from(run.handoff.payload) ?: return@filter false
                    when (run.handoff.source) {
                        AgentRuntimeWire.SCHEDULED_TASK_HANDOFF_SOURCE -> {
                            val scheduled = ScheduledTaskRunContext.fromAdapterPayload(payload.adapterPayload)
                            scheduled?.sessionMode == ScheduledTaskSessionMode.DEDICATED ||
                                (includeIsolatedScheduledKey != null && payload.conversationKey == includeIsolatedScheduledKey)
                        }
                        AgentRuntimeWire.ETA_MIND_PULSE_HANDOFF_SOURCE -> {
                            val targetId = archiveConversationId(run.handoff.source, payload.conversationKey)
                            targetId in existingConversationIds ||
                                (includeMindConversationKey != null && payload.conversationKey == includeMindConversationKey)
                        }
                        else -> true
                    }
                }
        }
        if (archivedRuns.isEmpty()) return

        for (archivedRun in archivedRuns) {
            val payload = AgentExternalArchivePayload.from(archivedRun.handoff.payload) ?: continue
            val conversationId = archiveConversationId(archivedRun.handoff.source, payload.conversationKey)
            val saved = withLoadedConversations(setOf(conversationId)) {
                val importedRunId = withContext(Dispatchers.Main) {
                    importExternalRun(archivedRun).also { refreshConversationSummaries() }
                } ?: return@withLoadedConversations true
                if (!withContext(Dispatchers.Main) { persistConversations() }.await()) return@withLoadedConversations false
                AgentRunArchiveStore.remove(appContext, importedRunId)
                true
            }
            if (!saved) break
        }
    }

    suspend fun openAssistantConversation(conversationKey: String): Boolean =
        openArchivedConversation(AgentRuntimeWire.ETA_VOICE_HANDOFF_SOURCE, conversationKey)

    /** 打开外部入口按 [source] 与 [conversationKey] 归档的会话；先导入尚未入库的归档结果。 */
    suspend fun openArchivedConversation(source: String, conversationKey: String): Boolean {
        if (source.isBlank() || conversationKey.isBlank()) return false
        val targetScheduledKey = if (source == AgentRuntimeWire.SCHEDULED_TASK_HANDOFF_SOURCE) {
            conversationKey
        } else {
            null
        }
        val targetMindKey = if (source == AgentRuntimeWire.ETA_MIND_PULSE_HANDOFF_SOURCE) {
            conversationKey
        } else {
            null
        }
        importArchivedExternalRuns(
            includeIsolatedScheduledKey = targetScheduledKey,
            includeMindConversationKey = targetMindKey,
        )
        val conversationId = archiveConversationId(
            source = source,
            conversationKey = conversationKey,
        )
        if (source == AgentRuntimeWire.ETA_MIND_PULSE_HANDOFF_SOURCE) {
            val dispatch = withContext(Dispatchers.IO) {
                runCatching {
                    val dao = EtaDatabase.get(appContext).mindDao()
                    dao.findByArchiveConversationKey(conversationKey)
                        ?: dao.findByConversationId(conversationId)
                }.getOrNull()
            }
            if (dispatch != null) {
                materializeOrSyncProactiveConversation(dispatch, conversationId)
                scope.launch(Dispatchers.IO) {
                    runCatching {
                        MindPulseCoordinator.markDispatchOpened(appContext, dispatch.id, conversationId)
                    }
                }
            }
        }
        val exists = withContext(Dispatchers.Main.immediate) { conversationsById[conversationId] != null }
        if (!exists) return false
        ensureConversationLoaded(conversationId)
        withContext(Dispatchers.Main.immediate) {
            selectConversation(conversationId)
        }
        return true
    }

    /**
     * 打开定时任务的某次运行：
     * - 若该次 run 正在后台运行，立即在主聊天中挂载实时事件流（回放已有轨迹 + 实时流式更新）；
     * - 若该次 run 已完成，按需导入归档并切到对应会话以供阅读和继续追问。
     */
    suspend fun openScheduledTaskRun(
        runId: String,
        archiveConversationKey: String,
        taskTitle: String,
        taskPrompt: String,
        isRunning: Boolean,
    ): Boolean {
        if (archiveConversationKey.isBlank()) return false
        importArchivedExternalRuns(includeIsolatedScheduledKey = archiveConversationKey)
        val conversationId = archiveConversationId(
            source = AgentRuntimeWire.SCHEDULED_TASK_HANDOFF_SOURCE,
            conversationKey = archiveConversationKey,
        )
        val shouldAttachLive = isRunning && runId.isNotBlank() && run {
            val active = withContext(Dispatchers.IO) {
                AgentRuntimeClient(appContext, AndroidAgentLogger).queryActiveRuns()
            }
            active is AgentRuntimeClient.ActiveRunsQuery.Known && runId in active.runIds
        }

        if (shouldAttachLive) {
            if (withContext(Dispatchers.Main.immediate) { conversationsById[conversationId] != null }) {
                ensureConversationLoaded(conversationId)
            }
            withContext(Dispatchers.Main.immediate) {
                val now = System.currentTimeMillis()
                val effort = defaultReasoningEffort(null)
                val existing = conversationsById[conversationId] ?: emptyChatState(effort)
                if (conversationTitles[conversationId].isNullOrBlank()) {
                    conversationTitles = conversationTitles + (conversationId to taskTitle.ifBlank {
                        appContext.getString(R.string.ui_misc_scheduled_task_default_title)
                    })
                }
                val alreadyHasRun = AgentRuntimeHistoryReducer.wasApplied(existing, runId) ||
                    runStore.activeRunId(conversationId) == runId ||
                    existing.messages.any { it.id == "assistant-$runId" || it.id.startsWith("assistant-$runId-") }
                if (!alreadyHasRun) {
                    updateConversation(
                        conversationId,
                        existing.copy(
                            input = "",
                            isStreaming = true,
                            messages = existing.messages +
                                UserMessageUi(
                                    id = "user-$runId",
                                    content = taskPrompt,
                                ) +
                                AgentMessageUi(
                                    id = "assistant-$runId",
                                    content = "",
                                    isStreaming = true,
                                    renderMarkdown = false,
                                ),
                        ),
                    )
                    conversationUpdatedAt = conversationUpdatedAt + (conversationId to now)
                    startReattachedRun(
                        runId = runId,
                        conversationId = conversationId,
                        operation = AgentRuntimeWire.OP_CHAT,
                    )
                } else {
                    if (conversationsById[conversationId] == null) {
                        updateConversation(conversationId, existing)
                    }
                    if (runStore.activeRunId(conversationId) != runId &&
                        !AgentRuntimeHistoryReducer.wasApplied(existing, runId)
                    ) {
                        startReattachedRun(
                            runId = runId,
                            conversationId = conversationId,
                            operation = AgentRuntimeWire.OP_CHAT,
                        )
                    }
                }
                refreshConversationSummaries()
                selectConversation(conversationId)
            }
            return true
        }

        // 若刚刚在查询活跃态瞬间结束，再补扫一次归档避免漏掉最后几十毫秒落盘的结果。
        importArchivedExternalRuns(includeIsolatedScheduledKey = archiveConversationKey)
        val exists = withContext(Dispatchers.Main.immediate) { conversationsById[conversationId] != null }
        if (!exists) return false
        ensureConversationLoaded(conversationId)
        withContext(Dispatchers.Main.immediate) {
            selectConversation(conversationId)
        }
        return true
    }

    private fun importExternalRun(archivedRun: AgentRunArchiveStore.ArchivedRun): String? {
        val runId = archivedRun.result.runId.ifBlank { archivedRun.handoff.id }
        if (runId.isBlank()) return null
        val payload = AgentExternalArchivePayload.from(archivedRun.handoff.payload) ?: return null
        val conversationId = archiveConversationId(
            source = archivedRun.handoff.source,
            conversationKey = payload.conversationKey,
        )
        val archivedEffort = payload.reasoningEffort
            ?: payload.thinkingEnabled?.let(ReasoningEffort::fromLegacy)
            ?: defaultReasoningEffort(null)
        val existingState = conversationsById[conversationId] ?: emptyChatState(
            archivedEffort.enablesReasoning
        ).copy(reasoningEffort = archivedEffort)
        val alreadyImported = AgentRuntimeHistoryReducer.wasApplied(existingState, runId) ||
            existingState.messages.any {
                it is AgentMessageUi &&
                    (it.id == "assistant-$runId" || it.id.startsWith("assistant-$runId-")) &&
                    !it.isStreaming
            }
        if (alreadyImported) return runId

        if (conversationTitles[conversationId].isNullOrBlank()) {
            conversationTitles = conversationTitles + (conversationId to payload.title)
        }
        if (runStore.activeRunId(conversationId) != null ||
            !runStore.register(runId, conversationId, observed = false)) return null
        val isAgentInitiated = payload.agentInitiated || (
            archivedRun.handoff.source == AgentRuntimeWire.ETA_MIND_PULSE_HANDOFF_SOURCE &&
                payload.userText.isBlank() &&
                archivedRun.userImagePreviews.isEmpty()
            )
        val importedProactiveLead = if (isAgentInitiated || payload.dispatchId != null) {
            buildProactiveLeadFromArchivePayload(payload, existingState.proactiveLead)
        } else {
            existingState.proactiveLead
        }
        val appendedMessages = buildList {
            if (!isAgentInitiated) {
                add(
                    UserMessageUi(
                        id = "user-$runId",
                        content = payload.userText,
                        images = archivedRun.userImagePreviews,
                    ),
                )
            }
            add(
                AgentMessageUi(
                    id = "assistant-$runId",
                    content = "",
                    isStreaming = true,
                    renderMarkdown = false,
                ),
            )
        }
        updateConversation(
            conversationId,
            existingState.copy(
                input = "",
                isStreaming = true,
                thinkingEnabled = archivedEffort.enablesReasoning,
                reasoningEffort = archivedEffort,
                pendingImages = emptyList(),
                proactiveLead = importedProactiveLead,
                messages = existingState.messages + appendedMessages,
            )
        )
        archivedRun.events.forEach { event -> applyRunEvent(runId, event) }
        applyRunResult(runId, archivedRun.result)
        if (isAgentInitiated) {
            conversationsById[conversationId]?.let { settled ->
                val cleanedMessages = settled.messages.filterNot {
                    it is AgentMessageUi && !it.isStreaming && it.content.isBlank()
                }
                if (cleanedMessages.size != settled.messages.size) {
                    updateConversation(
                        conversationId,
                        settled.copy(messages = cleanedMessages),
                        updateTimestamp = false,
                    )
                }
            }
        }
        conversationUpdatedAt = conversationUpdatedAt + (conversationId to archivedRun.createdAt)
        return runId
    }

    fun updateThinkingEnabled(enabled: Boolean) {
        updateReasoningEffort(ReasoningEffort.fromLegacy(enabled))
    }

    fun updateReasoningEffort(effort: ReasoningEffort) {
        if (!homeState.isConversationLoaded) return
        val normalized = currentReasoningCapabilities?.normalize(effort) ?: ReasoningEffort.OFF
        if (isUnboundBlankDraft()) {
            currentDraftReasoningCustomized = true
        }
        updateCurrentConversation(
            homeState.copy(
                thinkingEnabled = normalized.enablesReasoning,
                reasoningEffort = normalized,
            )
        )
        if (selectedConversationId != null) persistConversations()
    }

    /** 聊天内切换同时改当前会话绑定与默认模型；默认模型供新会话和系统助手入口使用。 */
    fun selectModel(modelId: String) {
        if (
            !homeState.isConversationLoaded ||
            homeState.isStreaming ||
            modelPickerState.isChanging ||
            modelPickerState.selectedModel?.id == modelId
        ) {
            return
        }
        updateCurrentConversation(homeState.copy(modelId = modelId))
        refreshConversationModel()
        if (selectedConversationId != null) persistConversations()
        modelPickerState = modelPickerState.copy(isChanging = true)
        scope.launch(Dispatchers.IO) {
            try {
                RuntimeConfigRepository.setSelectedModelId(modelId)
                RuntimeConfigRepository.syncToRemotePreferences(EtaApp.serviceInstance)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(appContext, appContext.getString(R.string.state_ui_model_switching_failed_please_try_again_later_4af439), Toast.LENGTH_SHORT).show()
                }
            } finally {
                withContext(Dispatchers.Main) {
                    modelPickerState = modelPickerState.copy(isChanging = false)
                }
            }
        }
    }

    fun updateSearchQuery(query: String) {
        conversationPaneState = conversationPaneState.copy(searchQuery = query)
        conversationSearchJob?.cancel()
        persistedSearchMatches = emptySet()
        summaryProjector.clearCache()
        refreshConversationSummaries()
        if (query.isBlank()) return
        conversationSearchJob = scope.launch {
            delay(200)
            try {
                persistedSearchMatches = AgentConversationStore.searchConversationIds(
                    appContext, query.trim(),
                    SystemNoticeCode.entries.filter { noticeText(it).contains(query.trim(), ignoreCase = true) },
                )
                refreshConversationSummaries()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                AndroidAgentLogger.warn("Agent conversation search failed: type=${failure.safeLogType()}")
            }
        }
    }

    fun selectConversation(conversationId: String) {
        if (homeState.messageEdit != null) cancelMessageEdit()
        val state = conversationsById[conversationId] ?: return
        if (conversationId == selectedConversationId &&
            draftProjectId == null &&
            state.isConversationLoaded &&
            !conversationLoadFailed &&
            rawHomeState.value === state
        ) {
            return
        }
        draftProjectId = null
        val selectionVersion = ++conversationSelectionVersion
        cancelHistoryPageLoad()
        conversationSelectionJob?.cancel()
        attachmentController.invalidatePendingOwner()
        composerController.reset(initialText = state.input)
        currentDraftReasoningCustomized = false
        selectedConversationId = conversationId
        homeState = state
        conversationLoadFailed = false
        isLoadingConversation = !state.isConversationLoaded
        conversationPaneState = conversationPaneState.copy(
            selectedConversationId = conversationId,
            activeProjectId = conversationProjectIds[conversationId],
        )
        conversationSelectionJob = scope.launch {
            try {
                if (!ensureConversationLoaded(conversationId)) {
                    if (conversationSelectionVersion == selectionVersion) conversationLoadFailed = true
                    return@launch
                }
                if (conversationSelectionVersion != selectionVersion) return@launch
                refreshConversationModel()
                if (homeState.roleplayMessages.pendingRewrites.isNotEmpty()) refreshRuntimeResults()
                if (homeState.modelId != null && providers.enabledModel(homeState.modelId) == null) {
                    modelPickerState.selectedModel?.let { fallback ->
                        Toast.makeText(appContext, appContext.getString(
                            R.string.conversation_model_unavailable, fallback.displayName,
                        ), Toast.LENGTH_SHORT).show()
                    }
                }
                persistConversations()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                AndroidAgentLogger.error("Agent conversation load failed: type=${failure.safeLogType()}")
                if (conversationSelectionVersion == selectionVersion) conversationLoadFailed = true
            } finally {
                if (conversationSelectionVersion == selectionVersion) isLoadingConversation = false
            }
        }
    }

    fun retryConversationLoad() {
        selectedConversationId?.let(::selectConversation)
    }

    private suspend fun ensureConversationLoaded(conversationId: String): Boolean =
        withContext(Dispatchers.Main.immediate) {
            conversationLoadMutex.withLock {
                val state = conversationsById[conversationId] ?: return@withLock false
                if (state.isConversationLoaded) return@withLock true
                synchronized(persistenceLock) { persistenceJob }?.join()
                var loaded = AgentConversationStore.loadConversation(appContext, conversationId)
                    ?: return@withLock false
                val current = conversationsById[conversationId] ?: return@withLock false
                if (current.conversationCharacterId != null &&
                    loaded.roleplay?.characterId == current.conversationCharacterId &&
                    (loaded.roleplay.characterName != current.conversationCharacterName ||
                        loaded.roleplay.avatarPath != current.conversationCharacterAvatarPath)
                ) {
                    synchronized(persistenceLock) { persistenceJob }?.join()
                    loaded = AgentConversationStore.loadConversation(appContext, conversationId)
                        ?: return@withLock false
                }
                val restored = loaded.copy(
                    input = current.input,
                    pendingImages = current.pendingImages,
                    pendingFileReferences = current.pendingFileReferences,
                )
                conversationPersistence.adoptConversation(
                    conversationId, restored, conversationTitles[conversationId].orEmpty(),
                    conversationUpdatedAt[conversationId] ?: 0L,
                    conversationId in conversationPinnedIds,
                )
                val latest = conversationsById[conversationId] ?: return@withLock false
                updateConversation(conversationId, restored.copy(
                    input = latest.input,
                    pendingImages = latest.pendingImages,
                    pendingFileReferences = latest.pendingFileReferences,
                ), updateTimestamp = false)
                refreshConversationSummaries()
                true
            }
        }

    private suspend fun <T> withLoadedConversations(ids: Set<String>, block: suspend () -> T): T {
        withContext(Dispatchers.Main.immediate) {
            ids.forEach { conversationContentPins[it] = (conversationContentPins[it] ?: 0) + 1 }
        }
        try {
            ids.forEach { id ->
                val loaded = ensureConversationLoaded(id)
                check(loaded || withContext(Dispatchers.Main.immediate) { id !in conversationsById }) {
                    "Conversation content unavailable"
                }
            }
            return block()
        } finally {
            withContext(Dispatchers.Main.immediate + NonCancellable) {
                ids.forEach { id ->
                    val count = (conversationContentPins[id] ?: 1) - 1
                    if (count == 0) conversationContentPins.remove(id) else conversationContentPins[id] = count
                }
                if (ids.isNotEmpty()) persistConversations()
            }
        }
    }

    fun loadEarlierMessages() {
        val conversationId = selectedConversationId ?: return
        if (historyPageJob?.isActive == true || !homeState.isConversationLoaded ||
            !homeState.hasEarlierMessages || homeState.messageEdit != null) return
        val snapshotStartIndex = homeState.messageStartIndex
        val hasRoleplay = homeState.roleplay != null
        val pageVersion = ++historyPageVersion
        historyPageReleasesEarlier = false
        historyLoadState = ConversationHistoryLoadState.Loading
        historyPageJob = scope.launch {
            try {
                conversationLoadMutex.withLock {
                    if (historyPageVersion != pageVersion || selectedConversationId != conversationId) return@withLock
                    // 角色扮演会话可能存在窗口外修订待写入，先等待已入队保存落盘后再读前缀。
                    if (hasRoleplay) awaitPendingPersistence()
                    if (historyPageVersion != pageVersion || selectedConversationId != conversationId) return@withLock
                    val page = AgentConversationStore.loadEarlierMessages(appContext, conversationId, snapshotStartIndex)
                    if (historyPageVersion != pageVersion || selectedConversationId != conversationId) return@withLock
                    val current = conversationsById[conversationId] ?: return@withLock
                    if (!current.canPrependMessageWindowAt(snapshotStartIndex)) return@withLock
                    val originalContents = if (current.roleplay != null) {
                        val preview = RoleplayConversationReducer.decorate(current.copy(
                            messages = page.messages + current.messages,
                            messageStartIndex = page.startIndex,
                            hasEarlierMessages = page.hasEarlierMessages,
                            earlierStatsPrefix = page.earlierStatsPrefix,
                        ))
                        AgentConversationStore.loadRoleplayMessageContents(
                            appContext, conversationId, RoleplayConversationReducer.requiredOriginalContentIds(preview),
                        )
                    } else {
                        emptyMap()
                    }
                    // 取消发生在最后一个挂起点之后时，不再提交已作废的旧窗口，避免回滚刚发起的下一次翻页。
                    if (historyPageVersion != pageVersion || selectedConversationId != conversationId) return@withLock
                    val latest = conversationsById[conversationId] ?: return@withLock
                    if (!latest.canPrependMessageWindowAt(snapshotStartIndex)) return@withLock
                    // 读取不可变前缀期间尾部可能继续收到流式事件，必须以 latest 为基座前插，绝不覆盖流式尾部。
                    val prepended = latest.copy(
                        messages = page.messages + latest.messages,
                        messageStartIndex = page.startIndex,
                        hasEarlierMessages = page.hasEarlierMessages,
                        earlierStatsPrefix = page.earlierStatsPrefix,
                    )
                    val merged = if (prepended.roleplay != null) {
                        RoleplayConversationReducer.decorate(prepended).copy(roleplayOriginalContents = originalContents)
                    } else {
                        prepended
                    }
                    updateConversation(conversationId, merged, updateTimestamp = false)
                    enqueuePersistenceBaselinePrepend(
                        conversationId = conversationId,
                        earlierMessages = page.messages,
                        expectedPreviousStartIndex = snapshotStartIndex,
                        newStartIndex = page.startIndex,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                AndroidAgentLogger.error("Agent message page load failed: type=${failure.safeLogType()}")
                if (historyPageVersion == pageVersion) {
                    historyLoadState = ConversationHistoryLoadState.Failed
                }
            } finally {
                if (historyPageVersion == pageVersion) {
                    historyPageReleasesEarlier = false
                    if (historyLoadState == ConversationHistoryLoadState.Loading) {
                        historyLoadState = ConversationHistoryLoadState.Idle
                    }
                }
            }
        }
    }

    fun updateHistoryViewport(atLatest: Boolean) {
        if (!atLatest) {
            if (historyPageReleasesEarlier) cancelHistoryPageLoad()
        } else if (AgentConversationStore.shouldReleaseEarlierMessages(homeState.messages.size)) {
            releaseEarlierMessages()
        }
    }

    private fun releaseEarlierMessages() {
        val conversationId = selectedConversationId ?: return
        if (historyPageJob?.isActive == true || !homeState.isConversationLoaded ||
            homeState.isStreaming || homeState.messageEdit != null) return
        val pageVersion = ++historyPageVersion
        historyPageReleasesEarlier = true
        historyLoadState = ConversationHistoryLoadState.Loading
        historyPageJob = scope.launch {
            try {
                conversationLoadMutex.withLock {
                    if (historyPageVersion != pageVersion) return@withLock
                    // 释放旧页前先提交当前窗口，避免覆盖编辑结果或丢弃未保存的记录。
                    val state = conversationsById[conversationId] ?: return@withLock
                    val title = conversationTitles[conversationId].orEmpty()
                    val updatedAt = conversationUpdatedAt[conversationId] ?: 0L
                    check(persistConversations().await()) { "Conversation persistence failed" }
                    if (historyPageVersion != pageVersion) return@withLock
                    val page = AgentConversationStore.loadRecentMessages(appContext, conversationId)
                    if (historyPageVersion != pageVersion) return@withLock
                    val current = conversationsById[conversationId] ?: return@withLock
                    if (!current.canReplaceMessageWindowOf(state)) return@withLock
                    var window = RoleplayConversationReducer.decorate(state.copy(
                        messages = page.messages,
                        messageStartIndex = page.startIndex,
                        hasEarlierMessages = page.hasEarlierMessages,
                        earlierStatsPrefix = page.earlierStatsPrefix,
                    ))
                    window = window.copy(roleplayOriginalContents = AgentConversationStore.loadRoleplayMessageContents(
                        appContext, conversationId, RoleplayConversationReducer.requiredOriginalContentIds(window),
                    ))
                    // 取消发生在最后一个挂起点之后时，不再提交已作废的旧窗口，避免回滚刚发起的下一次翻页。
                    if (historyPageVersion != pageVersion) return@withLock
                    conversationPersistence.adoptConversation(
                        conversationId, window, title, updatedAt,
                        conversationId in conversationPinnedIds,
                    )
                    val latest = conversationsById[conversationId] ?: return@withLock
                    if (historyPageVersion != pageVersion || !latest.canReplaceMessageWindowOf(state)) return@withLock
                    updateConversation(conversationId, latest.copy(
                        messages = window.messages,
                        messageStartIndex = window.messageStartIndex,
                        hasEarlierMessages = window.hasEarlierMessages,
                        earlierStatsPrefix = window.earlierStatsPrefix,
                        roleplayOriginalContents = window.roleplayOriginalContents,
                    ), updateTimestamp = false)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                AndroidAgentLogger.error("Agent message page release failed: type=${failure.safeLogType()}")
            } finally {
                if (historyPageVersion == pageVersion) {
                    historyPageReleasesEarlier = false
                    if (historyLoadState == ConversationHistoryLoadState.Loading) {
                        historyLoadState = ConversationHistoryLoadState.Idle
                    }
                }
            }
        }
    }

    private fun cancelHistoryPageLoad() {
        historyPageVersion += 1
        historyPageReleasesEarlier = false
        historyPageJob?.cancel()
        historyPageJob = null
        historyLoadState = ConversationHistoryLoadState.Idle
    }

    private suspend fun releaseInactiveConversations(saved: Map<String, AgentChatHomeUiState>) {
        conversationLoadMutex.withLock {
            for ((id, state) in saved) {
                // 较旧的排队保存可能在卸载后重新持有该会话基线，必须再次释放。
                if (conversationsById[id]?.isConversationLoaded != true) {
                    conversationPersistence.forgetConversation(id)
                    continue
                }
                if (!state.isConversationLoaded || id == selectedConversationId || id in conversationContentPins ||
                    state.isStreaming || runStore.activeRunId(id) != null ||
                    state.messageEdit != null || conversationsById[id] !== state) continue
                conversationPersistence.forgetConversation(id)
                if (id == selectedConversationId || id in conversationContentPins ||
                    runStore.activeRunId(id) != null || conversationsById[id] !== state) continue
                conversationsById = conversationsById + (id to AgentConversationStore.unloadConversation(state))
                summaryProjector.evict(id)
            }
        }
    }

    fun createConversation(projectId: String? = null) {
        val validProjectId = projectId?.takeIf { id -> projects.any { it.id == id } }
        conversationSelectionVersion += 1
        cancelHistoryPageLoad()
        conversationSelectionJob?.cancel()
        isLoadingConversation = false
        conversationLoadFailed = false
        if (homeState.messageEdit != null) cancelMessageEdit()
        attachmentController.invalidatePendingOwner()
        composerController.reset()
        currentDraftReasoningCustomized = false
        selectedConversationId = null
        draftProjectId = validProjectId
        homeState = decorateWithProactiveState(
            conversationId = null,
            state = emptyChatState(defaultReasoningEffort()),
        )
        refreshConversationModel()
        conversationPaneState = conversationPaneState.copy(
            selectedConversationId = null,
            activeProjectId = validProjectId,
            searchQuery = "",
        )
        refreshConversationSummaries()
        persistConversations()
    }

    fun createProject(
        name: String,
        instructions: String = "",
        workingDirKind: ProjectWorkingDirKind = ProjectWorkingDirKind.NONE,
        workingDirPath: String? = null,
        createDirIfMissing: Boolean = false,
        openAfterCreate: Boolean = true,
        moveConversationIds: Collection<String> = emptyList(),
        onCreated: (Project) -> Unit = {},
    ) {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return
        scope.launch {
            try {
                val created = ProjectRepository.create(
                    context = appContext,
                    name = cleanName,
                    instructions = instructions,
                    workingDirKind = workingDirKind,
                    workingDirPath = workingDirPath,
                    createDirIfMissing = createDirIfMissing,
                )
                withContext(Dispatchers.Main.immediate) {
                    projects = listOf(created) + projects.filterNot { it.id == created.id }
                    if (moveConversationIds.isNotEmpty()) {
                        moveConversationsToProject(moveConversationIds, created.id)
                    } else {
                        refreshConversationSummaries()
                    }
                    if (openAfterCreate) {
                        createConversation(projectId = created.id)
                    }
                    onCreated(created)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                AndroidAgentLogger.error("Create project failed: type=${failure.safeLogType()}")
                Toast.makeText(appContext, R.string.project_save_failed, Toast.LENGTH_LONG).show()
            }
        }
    }

    fun updateProject(
        project: Project,
        createDirIfMissing: Boolean = false,
    ) {
        if (project.name.trim().isEmpty()) return
        scope.launch {
            try {
                val updated = ProjectRepository.update(
                    context = appContext,
                    project = project,
                    createDirIfMissing = createDirIfMissing,
                )
                withContext(Dispatchers.Main.immediate) {
                    projects = (listOf(updated) + projects.filterNot { it.id == updated.id })
                        .sortedByDescending { it.updatedAt }
                    refreshConversationSummaries()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                AndroidAgentLogger.error("Update project failed: type=${failure.safeLogType()}")
                Toast.makeText(appContext, R.string.project_save_failed, Toast.LENGTH_LONG).show()
            }
        }
    }

    fun deleteProject(projectId: String) {
        if (projects.none { it.id == projectId }) return
        scope.launch {
            try {
                ProjectRepository.deleteAndDetach(appContext, projectId)
                withContext(Dispatchers.Main.immediate) {
                    projects = projects.filterNot { it.id == projectId }
                    conversationProjectIds = conversationProjectIds.filterValues { it != projectId }
                    if (draftProjectId == projectId) {
                        draftProjectId = null
                    }
                    refreshConversationSummaries()
                    persistConversations()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                AndroidAgentLogger.error("Delete project failed: type=${failure.safeLogType()}")
                Toast.makeText(appContext, R.string.project_delete_failed, Toast.LENGTH_LONG).show()
            }
        }
    }

    fun moveConversationsToProject(conversationIds: Collection<String>, projectId: String?) {
        val validTarget = projectId?.takeIf { id -> projects.any { it.id == id } }
        if (projectId != null && validTarget == null) return
        val targets = conversationIds.distinct().filter { it in conversationsById }
        if (targets.isEmpty()) return
        val updated = conversationProjectIds.toMutableMap()
        var changed = false
        targets.forEach { id ->
            val previous = updated[id]
            if (previous != validTarget) {
                if (validTarget == null) updated.remove(id) else updated[id] = validTarget
                changed = true
            }
        }
        if (!changed) return
        conversationProjectIds = updated
        if (validTarget != null) {
            val now = System.currentTimeMillis()
            projects = projects.map { if (it.id == validTarget) it.copy(updatedAt = now) else it }
                .sortedByDescending { it.updatedAt }
            scope.launch(Dispatchers.IO) {
                try {
                    ProjectRepository.touch(appContext, validTarget, now)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Throwable) {
                    AndroidAgentLogger.warn("Touch project failed: type=${failure.safeLogType()}")
                }
            }
        }
        refreshConversationSummaries()
        persistConversations()
    }

    fun branchConversation(conversationId: String, messageId: String, draftText: String = homeState.input) {
        if (selectedConversationId != conversationId || branchingConversationId != null || persistencePaused ||
            !homeState.isConversationLoaded || homeState.isStreaming || homeState.isCompacting ||
            homeState.messageEdit != null || homeState.roleplayMessages.pendingRewrites.isNotEmpty() ||
            runStore.activeRunId(conversationId) != null || conversationId in pendingConversationDeletes) return
        val selectionVersion = conversationSelectionVersion
        val branchId = newConversationId()
        val baseTitle = appContext.getString(R.string.conversation_branch_title,
            conversationTitles[conversationId].orEmpty().ifBlank { appContext.getString(R.string.conversation_unnamed) })
        val taken = conversationTitles.values.toSet()
        var title = baseTitle
        var number = 2
        while (title in taken) title = "$baseTitle ${number++}"
        branchingConversationId = conversationId
        updateCurrentConversation(homeState.copy(input = draftText), updateTimestamp = false)
        val sourceSaved = persistConversations()
        scope.launch {
            try {
                check(sourceSaved.await()) { "conversation_branch_source_save_failed" }
                // 事务提交后必须完成保存基线和 Main 状态的登记；页面销毁不能留下会被旧快照删除的分支。
                withContext(NonCancellable) {
                    val now = System.currentTimeMillis()
                    val created = synchronized(persistenceLock) {
                        check(!persistencePaused) { "conversation_branch_persistence_paused" }
                        val previous = persistenceJob
                        val persistence = conversationPersistence
                        async(Dispatchers.IO) {
                            previous?.join()
                            persistence.branch(
                                appContext,
                                conversationId,
                                messageId,
                                branchId,
                                title,
                                now,
                                projectId = conversationProjectIds[conversationId],
                            )
                        }.also { persistenceJob = it }
                    }.await()
                    withContext(Dispatchers.Main.immediate) {
                        conversationTitles = conversationTitles + (branchId to title)
                        conversationUpdatedAt = conversationUpdatedAt + (branchId to now)
                        conversationProjectIds[conversationId]?.let { projectId ->
                            conversationProjectIds = conversationProjectIds + (branchId to projectId)
                        }
                        updateConversation(branchId, created, updateTimestamp = false)
                        refreshConversationSummaries()
                        if (selectedConversationId == conversationId && conversationSelectionVersion == selectionVersion && !homeState.isStreaming) {
                            selectConversation(branchId)
                        }
                        persistConversations()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: ConversationBranchUnavailable) {
                Toast.makeText(appContext, R.string.conversation_branch_unavailable, Toast.LENGTH_LONG).show()
            } catch (failure: Exception) {
                AndroidAgentLogger.error("Conversation branch failed: type=${failure.safeLogType()}")
                Toast.makeText(appContext, R.string.conversation_branch_failed, Toast.LENGTH_LONG).show()
            } finally {
                branchingConversationId = null
            }
        }
    }

    fun startCharacterConversation(binding: RoleplayBinding, greeting: String) {
        createConversation()
        val id = newConversationId()
        val greetingId = "greeting-$id"
        val text = CharacterMacros.expand(
            text = greeting, card = CharacterCardCodec.decodeJson(binding.cardSnapshotJson),
            userName = binding.userName, userDescription = binding.userDescription,
        )
        val transcript = if (text.isBlank()) emptyList() else listOf(
            AgentModelClient.ConversationMessage(role = "assistant", content = text, messageId = greetingId),
        )
        currentDraftReasoningCustomized = false
        selectedConversationId = id
        homeState = emptyChatState(defaultReasoningEffort()).withCurrentReasoningCapabilities().copy(
            roleplay = binding,
            history = transcript,
            journal = transcript,
            messages = if (text.isBlank()) emptyList() else listOf(AgentMessageUi(greetingId, text, characterEditable = true)),
            roleplayMessages = RoleplayMessageState(links = if (text.isBlank()) emptyMap() else mapOf(
                greetingId to RoleplayMessageLink(greetingId),
            )),
        )
        conversationTitles = conversationTitles + (id to binding.characterName)
        updateConversation(id, homeState)
        conversationPaneState = conversationPaneState.copy(selectedConversationId = id, searchQuery = "")
        refreshConversationSummaries()
        persistConversations()
    }

    fun selectReplyCandidate(messageId: String, index: Int) {
        if (homeState.isStreaming || homeState.messageEdit != null || isBranchingCurrentConversation) return
        val updated = RoleplayConversationReducer.select(homeState, messageId, index) ?: return
        updateCurrentConversation(updated)
        refreshConversationSummaries()
        persistConversations()
    }

    fun deleteConversation(conversationId: String) {
        val runId = runStore.activeRunId(conversationId)
        if (runId != null) {
            pendingConversationDeletes.add(conversationId)
            stopRun(runId)
            return
        }
        deleteSettledConversation(conversationId)
    }

    fun deleteConversations(conversationIds: Collection<String>) {
        val uniqueIds = conversationIds.distinct().filter { it in conversationsById }
        if (uniqueIds.isEmpty()) return
        val settledIds = mutableListOf<String>()
        uniqueIds.forEach { conversationId ->
            val runId = runStore.activeRunId(conversationId)
            if (runId != null) {
                pendingConversationDeletes.add(conversationId)
                stopRun(runId)
            } else {
                settledIds += conversationId
            }
        }
        if (settledIds.isNotEmpty()) {
            deleteSettledConversations(settledIds)
        }
    }

    private fun deleteSettledConversation(conversationId: String) {
        deleteSettledConversations(listOf(conversationId))
    }

    private fun deleteSettledConversations(conversationIds: List<String>) {
        if (conversationIds.isEmpty()) return
        val idSet = conversationIds.toSet()
        idSet.forEach { conversationId ->
            pendingConversationDeletes.remove(conversationId)
            titleGenerationJobs.remove(conversationId)?.cancel()
            pendingAutoTitleFallbacks.remove(conversationId)
            autoTitleAttemptedIds.remove(conversationId)
            autoGeneratedTitleIds.remove(conversationId)
            manuallyRenamedConversationIds.remove(conversationId)
            BrowserSessionRegistry.requestRemove(conversationId)
            io.github.mangi.eta.agent.subagent.SubagentSessionStore.clearConversation(conversationId)
        }
        val wasSelected = selectedConversationId != null && selectedConversationId in idSet
        conversationsById = conversationsById - idSet
        conversationTitles = conversationTitles - idSet
        conversationUpdatedAt = conversationUpdatedAt - idSet
        conversationPinnedIds = conversationPinnedIds - idSet
        conversationProjectIds = conversationProjectIds - idSet
        if (wasSelected) {
            conversationSelectionVersion += 1
            cancelHistoryPageLoad()
            conversationSelectionJob?.cancel()
            isLoadingConversation = false
            conversationLoadFailed = false
            attachmentController.invalidatePendingOwner()
            val nextId = conversationsById.keys.firstOrNull()
            if (nextId != null) {
                selectedConversationId = nextId
                homeState = conversationsById.getValue(nextId)
            } else {
                currentDraftReasoningCustomized = false
                selectedConversationId = null
                homeState = emptyChatState(defaultReasoningEffort())
            }
            if (nextId != null) selectConversation(nextId) else refreshConversationModel()
        }
        conversationPaneState = conversationPaneState.copy(selectedConversationId = selectedConversationId)
        refreshConversationSummaries()
        persistConversations()
    }

    private fun abortPendingConversationDelete(conversationId: String) {
        if (pendingConversationDeletes.remove(conversationId)) {
            Toast.makeText(appContext, R.string.conversation_delete_save_failed, Toast.LENGTH_LONG).show()
        }
    }

    fun renameConversation(conversationId: String, title: String) {
        val trimmed = title.trim()
        if (trimmed.isBlank()) return
        titleGenerationJobs.remove(conversationId)?.cancel()
        pendingAutoTitleFallbacks.remove(conversationId)
        autoTitleAttemptedIds.remove(conversationId)
        autoGeneratedTitleIds.remove(conversationId)
        manuallyRenamedConversationIds.add(conversationId)
        conversationTitles = conversationTitles + (conversationId to trimmed)
        conversationUpdatedAt = conversationUpdatedAt + (conversationId to System.currentTimeMillis())
        refreshConversationSummaries()
        persistConversations()
    }

    fun toggleConversationPin(conversationId: String) {
        if (conversationId !in conversationsById) return
        conversationPinnedIds = if (conversationId in conversationPinnedIds) {
            conversationPinnedIds - conversationId
        } else {
            conversationPinnedIds + conversationId
        }
        refreshConversationSummaries()
        persistConversations()
    }

    suspend fun exportConversationMarkdown(conversationId: String): String? {
        if (conversationId !in conversationsById) return null
        if (!persistConversations().await()) error(appContext.getString(R.string.conversation_persistence_failed))
        val title = conversationTitles[conversationId]?.takeIf { it.isNotBlank() }
            ?: appContext.getString(R.string.conversation_unnamed)
        return withContext(Dispatchers.IO) { ConversationMarkdownExporter.export(
            title = title,
            messages = AgentConversationStore.loadAllMessages(appContext, conversationId),
            labels = ConversationMarkdownExporter.Labels(
                user = appContext.getString(R.string.conversation_export_user),
                assistant = appContext.getString(R.string.conversation_export_assistant),
                thinking = appContext.getString(R.string.conversation_export_thinking),
                toolLineFormat = appContext.getString(R.string.conversation_export_tool_line),
                toolsLineFormat = appContext.getString(R.string.conversation_export_tools_line),
                argumentsFormat = appContext.getString(R.string.conversation_export_tool_arguments),
                resultFormat = appContext.getString(R.string.conversation_export_tool_result),
                imagesFormat = appContext.getString(R.string.conversation_export_images),
                toolStatusRunning = appContext.getString(R.string.tool_status_running),
                toolStatusSuccess = appContext.getString(R.string.tool_status_success),
                toolStatusFailed = appContext.getString(R.string.tool_status_failed),
                toolStatusUnknown = appContext.getString(R.string.tool_status_unknown),
                noticeStopped = noticeText(SystemNoticeCode.Stopped),
                noticeEmptyResult = noticeText(SystemNoticeCode.EmptyResult),
                noticeModelRetry = noticeText(SystemNoticeCode.ModelRetry),
                noticeContextCompaction = noticeText(SystemNoticeCode.ContextCompaction),
                noticeRuntimeFailed = noticeText(SystemNoticeCode.RuntimeFailed),
                noticeInterrupted = noticeText(SystemNoticeCode.Interrupted),
            ),
        ) }
    }

    private fun noticeText(code: SystemNoticeCode): String = appContext.getString(
        when (code) {
            SystemNoticeCode.Stopped -> R.string.system_notice_stopped
            SystemNoticeCode.EmptyResult -> R.string.system_notice_empty_result
            SystemNoticeCode.ContextCompaction -> R.string.context_compaction
            SystemNoticeCode.ModelRetry -> R.string.system_notice_model_retry
            SystemNoticeCode.RuntimeFailed -> R.string.system_notice_runtime_failed
            SystemNoticeCode.Interrupted -> R.string.system_notice_interrupted
        },
    )

    fun sendCurrentMessage(submittedText: String? = null) {
        submitOrQueueCurrentMessage(submittedText = submittedText, immediateInterrupt = false)
    }

    fun interruptAndSendCurrentMessage(submittedText: String? = null) {
        submitOrQueueCurrentMessage(submittedText = submittedText, immediateInterrupt = true)
    }

    fun steerQueuedMessage(id: String) {
        if (!homeState.isConversationLoaded) return
        val target = homeState.queuedMessages.firstOrNull { it.id == id } ?: return
        if (homeState.isStreaming && !homeState.isCompacting) {
            if (!AgentMessageQueueReducer.canSteerInActiveRun(target)) {
                val headState = AgentMessageQueueReducer.promoteToQueueHead(homeState, id)
                if (headState !== homeState) {
                    updateCurrentConversation(headState, updateTimestamp = false)
                }
                Toast.makeText(
                    appContext,
                    appContext.getString(R.string.chat_queue_steer_images_deferred),
                    Toast.LENGTH_SHORT,
                ).show()
                return
            }
            val fileReferences = target.pendingFileReferences.map { it.reference }
            if (
                !AgentFileReferencePolicy.canSend(
                    references = fileReferences,
                    terminalToolsEnabled = agentBooleanForUi(Prefs.Keys.AGENT_TERMINAL_TOOLS) &&
                        (Prefs.isToolEnabled("read_file") || Prefs.isToolEnabled("terminal")),
                )
            ) {
                Toast.makeText(
                    appContext,
                    appContext.getString(R.string.state_ui_file_path_reference_requires_opening_the_termina_deca4c),
                    Toast.LENGTH_SHORT,
                ).show()
                return
            }
            val (nextState, promoted) = AgentMessageQueueReducer.promoteToInterrupt(homeState, id)
            if (promoted == null) return
            updateCurrentConversation(nextState, updateTimestamp = false)
            steerToActiveRun(selectedConversationId, promoted)
        } else if (!homeState.isStreaming) {
            val (nextState, promoted) = AgentMessageQueueReducer.promoteToInterrupt(homeState, id)
            if (promoted == null) return
            updateCurrentConversation(nextState, updateTimestamp = false)
            dispatchQueuedMessage(selectedConversationId, promoted)
        }
    }

    fun recallQueuedMessage(id: String, currentDraftText: String) {
        if (!homeState.isConversationLoaded) return
        val target = homeState.queuedMessages.firstOrNull { it.id == id } ?: return
        val currentInlineTokens = composerUiState.inlineTokens
        val nextState = AgentMessageQueueReducer.recallToDraft(
            state = homeState,
            currentInputText = currentDraftText,
            id = id,
        ) ?: return
        val (restoredText, restoredTokens) = ComposerSubmissionResolver.restoreFromQueued(
            currentDraftText = currentDraftText,
            currentInlineTokens = currentInlineTokens,
            queuedContent = target.content,
            explicitSkills = target.explicitSkills,
            contextReferences = target.contextReferences,
        )
        composerController.reset(initialTokens = restoredTokens, initialText = restoredText)
        updateCurrentConversation(nextState.copy(input = restoredText), updateTimestamp = false)
    }

    fun removeQueuedMessage(id: String) {
        if (!homeState.isConversationLoaded) return
        val nextState = AgentMessageQueueReducer.remove(homeState, id)
        if (nextState !== homeState) {
            updateCurrentConversation(nextState, updateTimestamp = false)
        }
    }

    private fun submitOrQueueCurrentMessage(
        submittedText: String?,
        immediateInterrupt: Boolean,
    ) {
        if (!homeState.isConversationLoaded || homeState.isCompacting ||
            selectedConversationId in pendingConversationDeletes) return
        val rawInput = (submittedText ?: homeState.input)
        val activeInlineTokens = composerUiState.inlineTokens

        // 直接键入本地斜杠控制指令时前置截断执行，绝不入队也不发往模型。
        val directCommand = ComposerSubmissionResolver.parseDirectSlashCommand(
            rawText = rawInput,
            inlineTokens = activeInlineTokens,
            isEditingMessage = homeState.messageEdit != null,
        )
        if (directCommand != null) {
            composerController.reset()
            when (directCommand) {
                is ComposerDirectCommandIntent.Builtin -> executeComposerBuiltinCommand(directCommand.commandId)
            }
            return
        }

        val pendingImages = homeState.pendingImages
        val pendingFileReferences = homeState.pendingFileReferences
        val resolved = ComposerSubmissionResolver.resolveSubmission(
            rawText = rawInput,
            inlineTokens = activeInlineTokens,
            pendingFileReferences = pendingFileReferences,
            conversationsById = conversationPaneState.conversations.associateBy { it.id },
            currentConversationId = selectedConversationId,
        )
        val prompt = resolved.requestText
        val mergedFileReferences = resolved.mergedFileReferences
        val explicitSkills = resolved.explicitSkills
        val directives = resolved.directives

        if (
            prompt.isBlank() &&
            pendingImages.isEmpty() &&
            mergedFileReferences.isEmpty() &&
            explicitSkills.isEmpty() &&
            !resolved.hasDirectives
        ) {
            return
        }
        if (!homeState.isStreaming) {
            homeState.messageEdit?.takeIf { it.preserveFollowingMessages }?.let { edit ->
                val updated = RoleplayConversationReducer.edit(homeState, edit.targetMessageId, prompt) ?: return
                composerController.reset(initialTokens = edit.previousInlineTokens, initialText = edit.previousInput)
                updateCurrentConversation(updated.copy(
                    input = edit.previousInput,
                    pendingImages = edit.previousImages,
                    pendingFileReferences = edit.previousFileReferences,
                    messageEdit = null,
                ))
                refreshConversationSummaries()
                persistConversations()
                return
            }
        }
        if (
            !AgentFileReferencePolicy.canSend(
                references = mergedFileReferences,
                terminalToolsEnabled = agentBooleanForUi(Prefs.Keys.AGENT_TERMINAL_TOOLS) &&
                    (Prefs.isToolEnabled("read_file") || Prefs.isToolEnabled("terminal")),
            )
        ) {
            Toast.makeText(
                appContext,
                appContext.getString(R.string.state_ui_file_path_reference_requires_opening_the_termina_deca4c),
                Toast.LENGTH_SHORT,
            ).show()
            return
        }

        // 将内联 `@文件` 与 `+` 附件条按绝对路径合并去重为统一的 `PendingFileReferenceUi` 列表。
        val existingByPath = pendingFileReferences.associateBy { it.reference.absolutePath }
        val mergedPendingFiles = mergedFileReferences.mapIndexed { idx, ref ->
            existingByPath[ref.absolutePath] ?: PendingFileReferenceUi(
                id = "inline-file-$idx-${UUID.randomUUID()}",
                reference = ref,
            )
        }

        if (homeState.isStreaming) {
            val candidateQueued = QueuedMessageUi(
                id = "queue-${UUID.randomUUID()}",
                content = prompt,
                pendingImages = pendingImages,
                pendingFileReferences = mergedPendingFiles,
                immediateInterrupt = false,
                explicitSkills = explicitSkills,
                contextReferences = directives.contextReferences,
            )
            val canSteerNow = AgentMessageQueueReducer.canSteerInActiveRun(candidateQueued)
            val queued = candidateQueued.copy(immediateInterrupt = immediateInterrupt && canSteerNow)
            composerController.reset()
            if (immediateInterrupt && !canSteerNow) {
                updateCurrentConversation(
                    state = AgentMessageQueueReducer.enqueueAtHead(homeState, queued),
                    updateTimestamp = false,
                )
                Toast.makeText(
                    appContext,
                    appContext.getString(R.string.chat_queue_steer_images_deferred),
                    Toast.LENGTH_SHORT,
                ).show()
                return
            }
            updateCurrentConversation(
                state = AgentMessageQueueReducer.enqueue(homeState, queued),
                updateTimestamp = false,
            )
            if (immediateInterrupt) {
                steerToActiveRun(selectedConversationId, queued)
            }
            return
        }

        val edit = homeState.messageEdit
        if (edit == null &&
            selectedConversationId?.isReadOnlyExternalArchiveConversation() == true &&
            !isProactiveMindConversation(selectedConversationId, homeState)
        ) {
            moveCurrentDraftToNewConversation()
        }

        val editBoundary = edit?.let {
            AgentConversationRevisionReducer.boundary(homeState, it.targetMessageId)
        }
        if (edit != null && editBoundary == null) {
            cancelMessageEdit()
            return
        }

        val conversationId = selectedConversationId ?: newConversationId().also { newId ->
            selectedConversationId = newId
            val assignedProjectId = draftProjectId
            if (assignedProjectId != null && projects.any { it.id == assignedProjectId }) {
                conversationProjectIds = conversationProjectIds + (newId to assignedProjectId)
                val now = System.currentTimeMillis()
                projects = projects.map { if (it.id == assignedProjectId) it.copy(updatedAt = now) else it }
                    .sortedByDescending { it.updatedAt }
                scope.launch(Dispatchers.IO) {
                    try {
                        ProjectRepository.touch(appContext, assignedProjectId, now)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Throwable) {
                        AndroidAgentLogger.warn("Touch project failed: type=${failure.safeLogType()}")
                    }
                }
            }
            draftProjectId = null
        }
        composerController.reset()
        dispatchMessageToConversation(
            conversationId = conversationId,
            state = homeState,
            prompt = prompt,
            pendingImages = pendingImages,
            pendingFileReferences = mergedPendingFiles,
            explicitSkills = explicitSkills,
            directives = directives,
            editBoundary = editBoundary,
        )
    }

    private fun steerToActiveRun(
        conversationId: String?,
        item: QueuedMessageUi,
    ) {
        val targetConversationId = conversationId ?: return
        fun demoteToQueueHead() {
            val current = conversationsById[targetConversationId] ?: return
            val demoted = AgentMessageQueueReducer.clearInterruptFlag(current, item.id)
            if (demoted !== current) {
                updateConversation(targetConversationId, demoted, updateTimestamp = false)
            }
        }
        val activeRunId = runStore.activeRunId(targetConversationId)
        val steerPrompt = AgentFileReferencePromptCodec.format(
            item.content,
            item.pendingFileReferences.map { it.reference },
        ).trim()
        if (activeRunId == null || steerPrompt.isBlank()) {
            demoteToQueueHead()
            return
        }
        scope.launch(Dispatchers.IO) {
            val outcome = AgentRuntimeClient(appContext, AndroidAgentLogger).steerRun(activeRunId, steerPrompt)
            withContext(Dispatchers.Main) {
                val current = conversationsById[targetConversationId] ?: return@withContext
                if (current.queuedMessages.none { it.id == item.id }) return@withContext
                when (outcome) {
                    is AgentRuntimeClient.SteerOutcome.Accepted -> {
                        val updated = AgentMessageQueueReducer.remove(current, item.id)
                        if (updated !== current) {
                            updateConversation(targetConversationId, updated, updateTimestamp = false)
                        }
                        if (outcome.supplementIndex > 0) {
                            insertSupplementMessage(
                                runId = activeRunId,
                                index = outcome.supplementIndex,
                                text = steerPrompt,
                                persist = true,
                            )
                        }
                    }
                    AgentRuntimeClient.SteerOutcome.Rejected,
                    AgentRuntimeClient.SteerOutcome.Unavailable,
                    -> demoteToQueueHead()
                }
            }
        }
    }

    private fun dispatchQueuedMessage(
        conversationId: String?,
        item: QueuedMessageUi,
    ) {
        val targetConversationId = conversationId ?: return
        if (targetConversationId in pendingConversationDeletes) return
        val state = conversationsById[targetConversationId] ?: return
        if (state.isStreaming || state.isCompacting) return
        val fileReferences = item.pendingFileReferences.map { it.reference }
        if (
            !AgentFileReferencePolicy.canSend(
                references = fileReferences,
                terminalToolsEnabled = agentBooleanForUi(Prefs.Keys.AGENT_TERMINAL_TOOLS) &&
                    (Prefs.isToolEnabled("read_file") || Prefs.isToolEnabled("terminal")),
            )
        ) {
            Toast.makeText(
                appContext,
                appContext.getString(R.string.state_ui_file_path_reference_requires_opening_the_termina_deca4c),
                Toast.LENGTH_SHORT,
            ).show()
            return
        }
        val queuedDirectives = AgentComposerDirectives(
            explicitSkillIds = item.explicitSkills.map { it.skillId },
            contextReferences = item.contextReferences,
        )
        dispatchMessageToConversation(
            conversationId = targetConversationId,
            state = state,
            prompt = item.content,
            pendingImages = item.pendingImages,
            pendingFileReferences = item.pendingFileReferences,
            explicitSkills = item.explicitSkills,
            directives = queuedDirectives,
            editBoundary = null,
            preserveCurrentDraft = true,
        )
    }

    private fun dispatchMessageToConversation(
        conversationId: String,
        state: AgentChatHomeUiState,
        prompt: String,
        pendingImages: List<PendingImageUi>,
        pendingFileReferences: List<PendingFileReferenceUi>,
        explicitSkills: List<AgentExplicitSkillInvocation> = emptyList(),
        directives: AgentComposerDirectives = AgentComposerDirectives.EMPTY,
        editBoundary: AgentConversationRevisionReducer.Boundary?,
        preserveCurrentDraft: Boolean = false,
    ) {
        val fileReferences = pendingFileReferences.map { it.reference }
        val runtimePrompt = AgentFileReferencePromptCodec.format(prompt, fileReferences)
        val persistedUserContent = AgentComposerMessageCodec.format(
            request = prompt,
            fileReferences = fileReferences,
            explicitSkills = explicitSkills,
        )
        val runId = "run-${UUID.randomUUID()}"
        val userMessage = UserMessageUi(
            id = editBoundary?.userMessage?.id ?: "user-$runId",
            content = persistedUserContent,
            images = pendingImages.map { it.dataUrl },
            isEdited = editBoundary != null,
        )
        val history = editBoundary?.historyPrefix ?: state.history
        val messages = if (editBoundary == null) {
            state.messages + userMessage
        } else {
            state.messages.take(editBoundary.userMessageIndex) + userMessage
        }
        val userHistoryMessage = AgentModelClient.buildUserHistoryMessage(
            text = runtimePrompt,
            images = pendingImages.toHistoryImages(),
        ).copy(messageId = userMessage.id)

        val currentTitle = conversationTitles[conversationId]
        val roleplay = state.roleplay
        val oldAutoTitle = editBoundary
            ?.takeIf { it.userMessageIndex == 0 }
            ?.userMessage
            ?.content
            ?.defaultConversationTitleFromMessage()
        val nextAutoTitle = defaultConversationTitle(prompt, fileReferences, explicitSkills, directives.contextReferences)
        val hasPriorUserMessages = state.hasEarlierMessages || state.messages.any { it is UserMessageUi }
        val isInitialTurn = editBoundary == null &&
            !conversationId.isReadOnlyExternalArchiveConversation() &&
            if (roleplay == null) {
                state.messages.isEmpty() && !state.hasEarlierMessages
            } else {
                // 角色会话在用户首次发言前可能已包含开场白，按是否存在用户消息判定首轮。
                !hasPriorUserMessages
            }
        val canAutoTitleInitialTurn = isInitialTurn &&
            conversationId !in manuallyRenamedConversationIds &&
            conversationId !in autoGeneratedTitleIds &&
            (currentTitle.isNullOrBlank() || (roleplay != null && currentTitle == roleplay.characterName))
        val isEditingFirstTurnWithAutoTitle = editBoundary?.userMessageIndex == 0 &&
            roleplay == null &&
            conversationId !in manuallyRenamedConversationIds &&
            (currentTitle == oldAutoTitle || currentTitle.isNullOrBlank() || conversationId in autoGeneratedTitleIds)
        val title = when {
            isEditingFirstTurnWithAutoTitle -> nextAutoTitle
            canAutoTitleInitialTurn -> nextAutoTitle.ifBlank { roleplay?.characterName.orEmpty() }
            else -> currentTitle?.takeIf(String::isNotBlank) ?: nextAutoTitle
        }
        if (canAutoTitleInitialTurn || isEditingFirstTurnWithAutoTitle) {
            titleGenerationJobs.remove(conversationId)?.cancel()
            autoTitleAttemptedIds.remove(conversationId)
            autoGeneratedTitleIds.remove(conversationId)
            pendingAutoTitleFallbacks[conversationId] = title
        } else {
            pendingAutoTitleFallbacks.remove(conversationId)
        }

        conversationTitles = conversationTitles + (conversationId to title)
        if (selectedConversationId == conversationId) {
            conversationPaneState = conversationPaneState.copy(selectedConversationId = conversationId)
        }
        launchConversationRun(
            conversationId = conversationId,
            runId = runId,
            prompt = runtimePrompt,
            images = pendingImages,
            history = history,
            userHistoryMessage = userHistoryMessage,
            messages = messages,
            state = if (preserveCurrentDraft) {
                state.copy(
                    history = history,
                    journal = editBoundary?.journalPrefix ?: state.journal,
                    messageEdit = null,
                )
            } else {
                state.copy(
                    history = history,
                    journal = editBoundary?.journalPrefix ?: state.journal,
                    input = "",
                    pendingImages = emptyList(),
                    pendingFileReferences = emptyList(),
                    messageEdit = null,
                )
            },
            reasoningEffort = state.reasoningEffort,
            directives = directives,
        )
    }

    fun beginMessageEdit(messageId: String) {
        if (homeState.isStreaming || homeState.messageEdit != null || isBranchingCurrentConversation) return
        val savedInlineTokens = composerUiState.inlineTokens
        if (homeState.roleplay != null) {
            if (messageId !in homeState.roleplayMessages.links) return
            val content = when (val message = homeState.messages.firstOrNull { it.id == messageId }) {
                is UserMessageUi -> message.content
                is AgentMessageUi -> message.content
                else -> return
            }
            composerController.reset(initialText = content)
            updateCurrentConversation(homeState.copy(
                input = content, pendingImages = emptyList(), pendingFileReferences = emptyList(),
                messageEdit = MessageEditUiState(
                    targetMessageId = messageId,
                    previousInput = homeState.input,
                    previousImages = homeState.pendingImages,
                    previousFileReferences = homeState.pendingFileReferences,
                    hasLaterTurns = false,
                    preserveFollowingMessages = true,
                    previousInlineTokens = savedInlineTokens,
                ),
            ))
            return
        }
        val boundary = revisionBoundary(messageId) ?: return
        val images = boundary.userMessage.images.mapIndexed { index, dataUrl ->
            PendingImageUi(
                id = "edit-${boundary.userMessage.id}-$index",
                uri = dataUrl,
                dataUrl = dataUrl,
                mimeType = dataUrl.imageMimeType(),
            )
        }
        val parsedPrompt = AgentComposerMessageCodec.parse(boundary.userMessage.content)
        val (restoredInput, restoredTokens) = ComposerSubmissionResolver.restoreForEdit(parsedPrompt)
        val fileReferences = parsedPrompt.fileReferences.mapIndexed { index, reference ->
            PendingFileReferenceUi(
                id = "edit-${boundary.userMessage.id}-file-$index",
                reference = reference,
            )
        }
        composerController.reset(initialTokens = restoredTokens, initialText = restoredInput)
        updateCurrentConversation(
            homeState.copy(
                input = restoredInput,
                pendingImages = images,
                pendingFileReferences = fileReferences,
                messageEdit = MessageEditUiState(
                    targetMessageId = boundary.userMessage.id,
                    previousInput = homeState.input,
                    previousImages = homeState.pendingImages,
                    previousFileReferences = homeState.pendingFileReferences,
                    hasLaterTurns = boundary.laterTurnCount > 0,
                    previousInlineTokens = savedInlineTokens,
                ),
            )
        )
        if (boundary.contextWasCompacted) showCompactedRevisionNotice()
    }

    fun cancelMessageEdit() {
        val edit = homeState.messageEdit ?: return
        composerController.reset(initialTokens = edit.previousInlineTokens, initialText = edit.previousInput)
        updateCurrentConversation(
            homeState.copy(
                input = edit.previousInput,
                pendingImages = edit.previousImages,
                pendingFileReferences = edit.previousFileReferences,
                messageEdit = null,
            )
        )
    }

    fun messageRevisionImpact(messageId: String): MessageRevisionImpact? =
        if (homeState.roleplay != null && messageId.startsWith("greeting-")) MessageRevisionImpact(0)
        else revisionBoundary(messageId)?.let { boundary ->
            MessageRevisionImpact(laterTurnCount = boundary.laterTurnCount)
        }

    private fun revisionBoundary(messageId: String): AgentConversationRevisionReducer.Boundary? =
        AgentConversationRevisionReducer.boundary(homeState, messageId).also { boundary ->
            if (boundary == null && homeState.hasEarlierMessages) {
                Toast.makeText(appContext, R.string.conversation_load_turn_start, Toast.LENGTH_SHORT).show()
            }
        }

    fun deleteMessageTurn(messageId: String) {
        if (homeState.isStreaming || homeState.messageEdit != null || isBranchingCurrentConversation) return
        val conversationId = selectedConversationId ?: return
        if (homeState.roleplay != null && messageId.startsWith("greeting-")) {
            val originalId = homeState.roleplayMessages.links[messageId]?.transcriptMessageId ?: return
            val updated = homeState.copy(
                messages = homeState.messages.filterNot { it.id == messageId },
                journal = homeState.journal.filterNot { it.messageId == originalId },
                history = homeState.history.filterNot { it.messageId == originalId || it.contextSummary },
                roleplayMessages = homeState.roleplayMessages.copy(
                    links = homeState.roleplayMessages.links - messageId,
                    revisions = homeState.roleplayMessages.revisions - messageId,
                ),
            )
            val history = RoleplayConversationReducer.projectJournal(updated) ?: return
            updateConversation(conversationId, updated.copy(history = history))
            refreshConversationSummaries()
            persistConversations()
            return
        }
        if (revisionBoundary(messageId) == null) return
        val removed = AgentConversationRevisionReducer.deleteFromTurn(homeState, messageId) ?: return
        val removedIds = homeState.messages.mapTo(mutableSetOf()) { it.id }.apply {
            removeAll(removed.messages.map { it.id }.toSet())
        }
        val revised = if (removed.roleplay == null) removed else removed.copy(roleplayMessages = removed.roleplayMessages.copy(
            links = removed.roleplayMessages.links.filterKeys { it !in removedIds },
            revisions = removed.roleplayMessages.revisions.filterKeys { it !in removedIds },
        ))
        if (revised.messages.isEmpty() && !revised.hasEarlierMessages) {
            titleGenerationJobs.remove(conversationId)?.cancel()
            pendingAutoTitleFallbacks.remove(conversationId)
            autoTitleAttemptedIds.remove(conversationId)
            autoGeneratedTitleIds.remove(conversationId)
            manuallyRenamedConversationIds.remove(conversationId)
            conversationsById = conversationsById - conversationId
            conversationTitles = conversationTitles - conversationId
            conversationUpdatedAt = conversationUpdatedAt - conversationId
            attachmentController.invalidatePendingOwner()
            currentDraftReasoningCustomized = false
            selectedConversationId = null
            homeState = emptyChatState(defaultReasoningEffort())
            refreshConversationModel()
            conversationPaneState = conversationPaneState.copy(selectedConversationId = null)
            refreshConversationSummaries()
            persistConversations()
            return
        }
        updateConversation(conversationId, revised)
        refreshConversationSummaries()
        persistConversations()
    }

    fun regenerateMessage(messageId: String) {
        if (homeState.isStreaming || homeState.messageEdit != null || isBranchingCurrentConversation) return
        val conversationId = selectedConversationId ?: return
        if (homeState.roleplay != null) {
            val target = homeState.messages.filterIsInstance<AgentMessageUi>().firstOrNull { it.id == messageId }
            if (target != null) {
                val prefix = RoleplayConversationReducer.rewriteHistory(homeState, messageId) ?: return
                val runId = "run-${UUID.randomUUID()}"
                launchConversationRun(
                    conversationId, runId, target.content, emptyList(), prefix, null, homeState.messages,
                    homeState.copy(roleplayMessages = homeState.roleplayMessages.copy(
                        pendingRewrites = homeState.roleplayMessages.pendingRewrites + (runId to messageId),
                    )), homeState.reasoningEffort, operation = AgentRuntimeWire.OP_REWRITE_REPLY,
                    rewriteTargetMessageId = messageId,
                )
                return
            }
        }
        val boundary = revisionBoundary(messageId) ?: return
        val images = boundary.userMessage.images.mapIndexed { index, dataUrl ->
            PendingImageUi(
                id = "regenerate-${boundary.userMessage.id}-$index",
                uri = dataUrl,
                dataUrl = dataUrl,
                mimeType = dataUrl.imageMimeType(),
            )
        }
        val runId = "run-${UUID.randomUUID()}"
        val userHistoryMessage = AgentModelClient.buildUserHistoryMessage(
            text = boundary.userMessage.content,
            images = images.toHistoryImages(),
        ).copy(messageId = boundary.userMessage.id)
        if (boundary.contextWasCompacted) showCompactedRevisionNotice()
        val keptMessages = homeState.messages.take(boundary.userMessageIndex + 1)
        val trimmedRoleplay = if (homeState.roleplay == null) {
            homeState.roleplayMessages
        } else {
            val keptIds = keptMessages.mapTo(HashSet()) { it.id }
            homeState.roleplayMessages.copy(
                links = homeState.roleplayMessages.links.filterKeys { it in keptIds },
                revisions = homeState.roleplayMessages.revisions.filterKeys { it in keptIds },
            )
        }
        launchConversationRun(
            conversationId = conversationId,
            runId = runId,
            prompt = boundary.userMessage.content,
            images = images,
            history = boundary.historyPrefix,
            userHistoryMessage = userHistoryMessage,
            messages = keptMessages,
            state = homeState.copy(
                history = boundary.historyPrefix,
                journal = boundary.journalPrefix,
                roleplayMessages = trimmedRoleplay,
            ),
            reasoningEffort = homeState.reasoningEffort,
        )
    }

    fun compactCurrentContext() {
        val conversationId = selectedConversationId ?: return
        if (isBranchingCurrentConversation || runStore.activeRunId(conversationId) != null || !homeState.canCompactContext || modelPickerState.isChanging) return
        launchConversationRun(
            conversationId = conversationId,
            runId = java.util.UUID.randomUUID().toString(),
            prompt = "", images = emptyList(), history = homeState.history,
            userHistoryMessage = null, messages = homeState.messages, state = homeState,
            reasoningEffort = homeState.reasoningEffort, operation = AgentRuntimeWire.OP_COMPACT,
        )
    }

    private fun launchConversationRun(
        conversationId: String,
        runId: String,
        prompt: String,
        images: List<PendingImageUi>,
        history: List<AgentModelClient.ConversationMessage>,
        userHistoryMessage: AgentModelClient.ConversationMessage?,
        messages: List<AgentChatMessageUi>,
        state: AgentChatHomeUiState,
        reasoningEffort: ReasoningEffort,
        operation: String = AgentRuntimeWire.OP_CHAT,
        rewriteTargetMessageId: String? = null,
        directives: AgentComposerDirectives = AgentComposerDirectives.EMPTY,
    ) {
        if (conversationId in pendingConversationDeletes || !runStore.register(runId, conversationId)) return
        // 发送即绑定：会话记住本轮实际使用的模型，回落到默认模型时也随之更新。
        val runModelId = state.effectiveModelId
        val runReasoningEffort = providers.enabledModel(runModelId)?.let { (provider, model) ->
            RuntimeConfigRepository.reasoningCapabilities(provider, model)?.normalize(reasoningEffort)
        } ?: ReasoningEffort.OFF

        updateConversation(
            conversationId,
            state.copy(
                modelId = runModelId,
                isStreaming = true,
                history = if (operation == AgentRuntimeWire.OP_REWRITE_REPLY) state.history else history + listOfNotNull(userHistoryMessage),
                journal = state.journal.ifEmpty { state.history } + listOfNotNull(userHistoryMessage),
                isCompacting = operation == AgentRuntimeWire.OP_COMPACT,
                messages = messages,
                liveTurnUsage = null,
                messageEdit = null,
            )
        )
        refreshConversationSummaries()
        val initialPersistence = persistConversations()

        val preparationJob = scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            // write-ahead：用户消息未提交前不把可能产生副作用的 run 交给 Runtime。
            if (!initialPersistence.await()) {
                withContext(Dispatchers.Main) {
                    applyRunResult(
                        runId,
                        AgentRuntimeWire.RunResult(
                            runId = runId,
                            ok = false,
                            content = "",
                            error = appContext.getString(R.string.conversation_persistence_failed),
                        )
                    )
                }
                return@launch
            }
            state.roleplay?.let { binding ->
                try {
                    CharacterRepository.initialize(appContext)
                    CharacterRepository.get(binding.characterId)?.let { profile ->
                        val updatedBinding = binding.copy(
                            cardSnapshotJson = CharacterCardCodec.encodeJson(profile.card),
                            characterName = profile.card.name, avatarPath = profile.avatarPath,
                        )
                        val saved = withContext(Dispatchers.Main) {
                            conversationsById[conversationId]?.let { current ->
                                updateConversation(conversationId, current.copy(roleplay = updatedBinding))
                            }
                            persistConversations()
                        }.await()
                        check(saved) { appContext.getString(R.string.ui_misc_character_save_failed) }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    AndroidAgentLogger.warnThrottled("character_run_prepare_failed") {
                        "Character preparation failed: type=${failure.safeLogType()}"
                    }
                    withContext(Dispatchers.Main) {
                        applyRunResult(runId, AgentRuntimeWire.RunResult(runId, false, "", appContext.getString(R.string.ui_misc_character_prepare_failed),
                            operation = operation, rewriteTargetMessageId = rewriteTargetMessageId))
                    }
                    return@launch
                }
            }
            val config = RuntimeConfigRepository.runtimeConfigFor(runModelId)?.copy(
                terminalTools = agentBooleanForUi(Prefs.Keys.AGENT_TERMINAL_TOOLS),
                browserTools = agentBooleanForUi(Prefs.Keys.AGENT_BROWSER_TOOLS),
                deviceDirectTools = agentBooleanForUi(Prefs.Keys.AGENT_DEVICE_DIRECT_TOOLS),
                deviceSensitiveReadTools =
                    agentBooleanForUi(Prefs.Keys.AGENT_DEVICE_SENSITIVE_READ_TOOLS),
                deviceSensitiveActionTools =
                    agentBooleanForUi(Prefs.Keys.AGENT_DEVICE_SENSITIVE_ACTION_TOOLS),
                subagentTools = agentBooleanForUi(Prefs.Keys.AGENT_SUBAGENT_ENABLED),
                thinkingEnabled = runReasoningEffort.enablesReasoning,
                reasoningEffort = runReasoningEffort,
            )
            if (config == null) {
                withContext(Dispatchers.Main) {
                    applyRunResult(
                        runId,
                        AgentRuntimeWire.RunResult(
                            runId = runId,
                            ok = false,
                            content = "",
                            error = appContext.getString(R.string.state_ui_please_configure_the_model_provider_and_model_fi_a36e15),
                        )
                    )
                }
                return@launch
            }
            val modelImages = images.map { p ->
                AgentModelClient.ModelImage(
                    reference = p.uri,
                    mimeType = p.mimeType,
                    bytes = 0,
                    source = "user_attach",
                )
            }
            if (withContext(Dispatchers.Main) { runStore.isStopRequested(runId) }) {
                withContext(Dispatchers.Main) {
                    applyRunResult(runId, AgentRuntimeWire.RunResult(runId, false, "", "已停止", operation = operation))
                }
                return@launch
            }
            val normalizedDirectives = directives.normalized()
            val handoffPayload = if (normalizedDirectives.isEmpty) {
                conversationId
            } else {
                AgentUiHandoffPayload(
                    conversationId = conversationId,
                    explicitSkillIds = normalizedDirectives.explicitSkillIds,
                    contextReferences = normalizedDirectives.contextReferences,
                ).toJson()
            }
            val outcome = runInterruptible {
                AgentRuntimeClient(appContext, AndroidAgentLogger).run(
                    request = AgentRuntimeWire.RunRequest(
                        operation = operation,
                        rewriteTargetMessageId = rewriteTargetMessageId,
                        runId = runId,
                        prompt = prompt,
                        config = config,
                        images = modelImages,
                        history = history,
                        handoff = AgentRuntimeWire.EntryHandoff(
                            id = runId,
                            source = AgentRuntimeWire.AGENT_UI_HANDOFF_SOURCE,
                            payload = handoffPayload,
                        ),
                        explicitSkillIds = normalizedDirectives.explicitSkillIds,
                        contextReferences = normalizedDirectives.contextReferences,
                    ),
                    onEvent = { event -> enqueueRunEvent(runId, event) },
                )
            }
            if (outcome is AgentRuntimeClient.RunOutcome.Completed) {
                withContext(Dispatchers.Main) {
                    applyRunResult(runId, outcome.result, acknowledgeRuntimeResult = true)
                }
            }
        }
        runStore.observe(runId, preparationJob)
        if (!RootAccess.isGranted) {
            val leaseId = "prepare:$runId"
            val acquired = AgentExecutionService.acquire(appContext, leaseId) {
                scope.launch(Dispatchers.Main.immediate) {
                    if (runId in runStore.observedRunIds) stopRun(runId)
                }
            }
            if (!acquired) {
                preparationJob.cancel()
                applyRunResult(runId, AgentRuntimeWire.RunResult(
                    runId = runId,
                    ok = false,
                    content = "",
                    error = appContext.getString(R.string.capability_background_failed),
                ))
                return
            }
            preparationJob.invokeOnCompletion { AgentExecutionService.release(leaseId) }
        }
        preparationJob.start()
    }

    private fun List<PendingImageUi>.toHistoryImages(): List<AgentModelClient.ModelImage> =
        map { image ->
            AgentModelClient.ModelImage(
                reference = image.dataUrl,
                mimeType = image.mimeType,
                bytes = image.dataUrl.length,
                source = image.uri,
            )
        }

    private fun String.imageMimeType(): String =
        takeIf { startsWith("data:") }
            ?.substringAfter("data:")
            ?.substringBefore(';')
            ?.takeIf { it.startsWith("image/") }
            ?: "image/jpeg"

    private fun String.defaultConversationTitle(): String =
        lineSequence().firstOrNull().orEmpty().trim().take(MAX_TITLE_CHARS)

    private fun defaultConversationTitle(
        request: String,
        references: List<AgentFileReference>,
        explicitSkills: List<AgentExplicitSkillInvocation> = emptyList(),
        contextReferences: List<AgentContextReference> = emptyList(),
    ): String = AgentComposerMessageCodec
        .titleSource(request, references, explicitSkills, contextReferences)
        .defaultConversationTitle()

    private fun String.defaultConversationTitleFromMessage(): String {
        val parsed = AgentComposerMessageCodec.parse(this)
        return defaultConversationTitle(parsed.request, parsed.fileReferences, parsed.explicitSkills)
    }

    private fun showCompactedRevisionNotice() {
        Toast.makeText(
            appContext,
            appContext.getString(R.string.state_ui_the_earlier_context_has_been_compressed_and_will_cf6c86),
            Toast.LENGTH_LONG,
        ).show()
    }

    fun attachImage(uri: String) = attachmentController.attachImage(uri)

    fun removePendingImage(id: String) = attachmentController.removePendingImage(id)

    fun attachFiles(uris: List<String>) = attachmentController.attachFiles(uris)

    fun attachFolder(uri: String) = attachmentController.attachFolder(uri)

    fun attachFilePath(path: String) = attachmentController.attachFilePath(path)

    fun removePendingFileReference(id: String) = attachmentController.removePendingFileReference(id)

    fun acceptSharedContent(request: IncomingShareRequest) {
        attachmentController.acceptSharedContent(request)
        runCatching {
            MindPulseCoordinator.notifySessionActivityTail(appContext, selectedConversationId)
        }
    }

    fun stopCurrentRun() {
        val runId = runStore.activeRunId(selectedConversationId) ?: return
        stopRun(runId)
    }

    private fun stopRun(runId: String) {
        conversationIdForRun(runId)?.let { id ->
            conversationsById[id]?.let { state ->
                val cleared = AgentMessageQueueReducer.clearInterruptFlags(state)
                if (cleared !== state) {
                    updateConversation(id, cleared, updateTimestamp = false)
                }
            }
        }
        requestCancelRun(runId, byUser = true)
    }

    private fun requestCancelRun(runId: String, byUser: Boolean = false) {
        if (!runStore.requestStop(runId, byUser)) return
        scope.launch(Dispatchers.IO) {
            AgentRuntimeClient(appContext, AndroidAgentLogger).cancelRun(runId)
        }
    }

    private fun isReplyRewrite(runId: String): Boolean =
        conversationsById[conversationIdForRun(runId)]?.roleplayMessages?.pendingRewrites?.containsKey(runId) == true

    private fun restoreRunEvents(
        runId: String,
        events: List<AgentEvent>,
        replayEpochMs: Long? = null,
    ) {
        if (isReplyRewrite(runId)) return
        // 恢复是完整快照：先清除同一 run 的旧投影，再一次发布，避免历史增量重复追加
        // 或中途的 Running 状态使已结束的思考重新展开、播放动画。
        Snapshot.withMutableSnapshot {
            flushPendingRunDelta(runId)
            conversationIdForRun(runId)?.let { conversationId ->
                conversationsById[conversationId]?.let { state ->
                    updateConversation(
                        conversationId = conversationId,
                        state = state.copy(
                            messages = runMessageProjector.resetForReplay(
                                runId = runId,
                                messages = state.messages,
                                replaySupplementIndexes = events.filterIsInstance<AgentEvent.UserSupplementReceived>()
                                    .filter { it.displayInUi }
                                    .mapTo(mutableSetOf()) { it.index },
                            ),
                            liveTurnUsage = null,
                        ),
                        updateTimestamp = false,
                    )
                }
            }
            events.forEach { event ->
                applyRunEvent(runId, event, persistSupplement = false, replayEpochMs = replayEpochMs)
            }
        }
    }

    private fun enqueueRunEvent(runId: String, event: AgentEvent) {
        runStore.enqueue(runId, event)
    }

    private fun flushPendingRunDelta(runId: String) {
        runStore.flush(runId)
    }

    private fun applyRunEvent(
        runId: String,
        event: AgentEvent,
        persistSupplement: Boolean = true,
        replayEpochMs: Long? = null,
    ) {
        if (isReplyRewrite(runId)) {
            if (event is AgentEvent.RunStarted && runStore.isStopRequested(runId)) scope.launch(Dispatchers.IO) {
                AgentRuntimeClient(appContext, AndroidAgentLogger).cancelRun(runId)
            }
            return
        }
        when (event) {
            is AgentEvent.GuiControlChanged -> {
                runStore.updateGuiStatus(runId, event.status)
                refreshConversationSummaries()
            }
            is AgentEvent.UserSupplementReceived -> if (event.displayInUi) {
                insertSupplementMessage(runId, event.index, event.text, persist = persistSupplement)
            }
            is AgentEvent.RunStarted -> if (runStore.isStopRequested(runId)) scope.launch(Dispatchers.IO) {
                AgentRuntimeClient(appContext, AndroidAgentLogger).cancelRun(runId)
            }
            // 流式增量、Subagent 过程快照与在途用量只刷新当前会话投影，不推进会话时间戳，也不重算侧栏摘要。
            is AgentEvent.AssistantBlockDelta,
            is AgentEvent.SubagentProgress,
            is AgentEvent.UsageReceived,
            -> projectRunEvent(runId, event, updateTimestamp = false, replayEpochMs = replayEpochMs)
            else -> projectRunEvent(runId, event, updateTimestamp = true, replayEpochMs = replayEpochMs)
        }
    }

    private fun projectRunEvent(
        runId: String,
        event: AgentEvent,
        updateTimestamp: Boolean,
        replayEpochMs: Long? = null,
    ) {
        val conversationId = conversationIdForRun(runId) ?: return
        val state = conversationsById[conversationId] ?: return
        val projected = runMessageProjector.projectEvent(
            runId = runId,
            event = event,
            messages = state.messages,
            liveTurnUsage = state.liveTurnUsage,
            replayEpochMs = replayEpochMs,
        )
        val messagesChanged = projected.messages !== state.messages
        val usageChanged = projected.liveTurnUsage != state.liveTurnUsage
        if (!messagesChanged && !usageChanged) return
        val effectiveTimestamp = updateTimestamp && messagesChanged
        updateConversation(
            conversationId = conversationId,
            state = state.copy(
                messages = projected.messages,
                liveTurnUsage = projected.liveTurnUsage,
            ),
            updateTimestamp = effectiveTimestamp,
        )
        if (effectiveTimestamp) refreshConversationSummaries()
    }

    private fun applyRunResult(
        runId: String,
        result: AgentRuntimeWire.RunResult,
        acknowledgeRuntimeResult: Boolean = false,
    ) {
        flushPendingRunDelta(runId)
        val completedConversationId = conversationIdForRun(runId) ?: return
        if (!runStore.beginSettlement(runId)) return
        val explicitlyStoppedByUser = runStore.wasStoppedByUser(runId)
        val rewriting = result.operation == AgentRuntimeWire.OP_REWRITE_REPLY || isReplyRewrite(runId)
        if (rewriting) {
            val conversationId = conversationIdForRun(runId)
            val existing = conversationsById[conversationId]
            if (conversationId != null && existing != null && result.contextSnapshotRef.isBlank()) {
                updateConversation(conversationId, RoleplayConversationReducer.applyRewrite(existing, runId, result).copy(isStreaming = true))
            }
            runMessageProjector.clearRun(runId)
            refreshConversationSummaries()
            persistRunResult(runId, completedConversationId, result, acknowledgeRuntimeResult,
                explicitlyStoppedByUser, resumeQueue = false)
            return
        }
        val compactionErrorDetail = if (isStoppedResultError(result.error)) {
            appContext.getString(R.string.ui_misc_compaction_stopped)
        } else {
            result.error
        }
        updateRunTrace(runId) { messages ->
            runMessageProjector.finishContextCompaction(
                runId = runId,
                messages = runMessageProjector.finalizeRun(runId, messages),
                detail = if (result.ok) {
                    appContext.getString(R.string.ui_misc_compaction_completed)
                } else {
                    compactionErrorDetail ?: appContext.getString(R.string.ui_misc_compaction_stopped)
                },
                failed = !result.ok,
            )
        }
        if (result.contextSnapshotRef.isBlank()) {
            applyConversationHistoryResult(runId, result.transcript, result.contextSnapshot, !result.ok || result.contextSnapshot != null)
        }
        val pendingTurnUsage = conversationsById[completedConversationId]?.liveTurnUsage?.usage
        when {
            result.operation == AgentRuntimeWire.OP_COMPACT ||
                conversationsById[conversationIdForRun(runId)]?.isCompacting == true -> {
                conversationIdForRun(runId)?.let { id ->
                    conversationsById[id]?.let { state ->
                        val nextMessages = AgentRunMessageProjector.mergeCompactionResultNotice(
                            runId = runId,
                            messages = state.messages,
                            ok = result.ok,
                            detail = if (result.ok) {
                                appContext.getString(R.string.ui_misc_compaction_completed)
                            } else {
                                compactionErrorDetail ?: appContext.getString(R.string.ui_misc_compaction_failed)
                            },
                        )
                        updateConversation(id, state.copy(messages = nextMessages, liveTurnUsage = null))
                    }
                }
            }
            else -> {
                val notice = when {
                    result.ok && result.content.isNotBlank() -> null
                    result.ok -> SystemNoticeCode.EmptyResult
                    isStoppedResultError(result.error) ->
                        SystemNoticeCode.Stopped
                    else -> SystemNoticeCode.RuntimeFailed
                }
                conversationIdForRun(runId)?.let { id ->
                    conversationsById[id]?.let { state ->
                        val nextMessages = AgentRunMessageProjector.applyResult(
                            runId = runId,
                            messages = state.messages,
                            content = result.content,
                            notice = notice,
                            detail = result.error.takeIf { notice == SystemNoticeCode.RuntimeFailed },
                            pendingUsage = pendingTurnUsage,
                        )
                        updateConversation(id, state.copy(messages = nextMessages, liveTurnUsage = null))
                    }
                }
            }
        }
        conversationIdForRun(runId)?.let { id -> conversationsById[id]?.let {
            updateConversation(id, RoleplayConversationReducer.linkRun(it, runId))
        } }
        runMessageProjector.clearRun(runId)
        refreshConversationSummaries()
        persistRunResult(runId, completedConversationId, result, acknowledgeRuntimeResult,
            explicitlyStoppedByUser, resumeQueue = true)
    }

    private fun isStoppedResultError(error: String?): Boolean {
        if (error.isNullOrBlank()) return false
        return error == LEGACY_STOPPED_ERROR ||
            error == SYNTHETIC_STATUS_STOPPED ||
            error == "Stopped" ||
            error == appContext.getString(R.string.runtime_err_stopped)
    }

    private fun persistRunResult(
        runId: String,
        conversationId: String,
        result: AgentRuntimeWire.RunResult,
        acknowledgeRuntimeResult: Boolean,
        explicitlyStoppedByUser: Boolean,
        resumeQueue: Boolean,
    ) {
        var acknowledged = !acknowledgeRuntimeResult
        val saved = persistConversations(
            onSaved = if (acknowledgeRuntimeResult && result.contextSnapshotRef.isBlank()) {
                {
                    acknowledged = AgentRuntimeClient(appContext, AndroidAgentLogger).ackResult(runId)
                }
            } else {
                null
            }
        )
        scope.launch {
            val resultSaved = saved.await() && result.contextSnapshotRef.isBlank()
            val stoppedDuringSettlement = runStore.wasStoppedByUser(runId)
            setConversationStreaming(runId, false)
            runStore.remove(runId)
            refreshConversationSummaries()
            if (conversationId in pendingConversationDeletes) {
                if (resultSaved && acknowledged) {
                    deleteSettledConversation(conversationId)
                } else {
                    abortPendingConversationDelete(conversationId)
                }
                return@launch
            }
            if (!resultSaved || !resumeQueue || runStore.activeRunId(conversationId) != null) return@launch
            if (acknowledgeRuntimeResult && result.operation == AgentRuntimeWire.OP_CHAT && result.ok) {
                if (result.content.isNotBlank()) {
                    maybeGenerateConversationTitle(conversationId, result.content)
                }
                if (conversationsById[conversationId]?.roleplay == null) {
                    runCatching {
                        MindPulseCoordinator.notifySessionActivityTail(appContext, conversationId)
                    }
                }
            }
            val finishedState = conversationsById[conversationId]
            if (finishedState != null && finishedState.queuedMessages.isNotEmpty()) {
                val stoppedByUser = explicitlyStoppedByUser || stoppedDuringSettlement ||
                    (!result.ok && isStoppedResultError(result.error))
                val (afterPopState, nextQueued) = AgentMessageQueueReducer.pollNextToSendAfterRun(
                    state = finishedState,
                    stoppedByUser = stoppedByUser,
                )
                updateConversation(conversationId, afterPopState, updateTimestamp = false)
                if (nextQueued != null) {
                    dispatchQueuedMessage(conversationId, nextQueued)
                }
            }
        }
    }

    internal fun maybeGenerateConversationTitle(
        conversationId: String,
        assistantReply: String,
    ) {
        if (conversationId in pendingConversationDeletes ||
            conversationId in manuallyRenamedConversationIds ||
            conversationId.isReadOnlyExternalArchiveConversation()
        ) {
            pendingAutoTitleFallbacks.remove(conversationId)
            return
        }
        val state = conversationsById[conversationId] ?: return
        // 消费首轮待生成标记，避免生成失败或关闭开关时在后续轮次反复触发改写。
        val pendingFallback = pendingAutoTitleFallbacks.remove(conversationId)
        val users = state.messages.filterIsInstance<UserMessageUi>()
        val expectedFallback = pendingFallback ?: run {
            if (state.hasEarlierMessages ||
                users.size != 1 ||
                conversationId in autoTitleAttemptedIds ||
                conversationId in autoGeneratedTitleIds
            ) {
                return@run null
            }
            users.first().content.defaultConversationTitleFromMessage()
                .ifBlank { state.roleplay?.characterName.orEmpty() }
        } ?: return
        val currentTitle = conversationTitles[conversationId].orEmpty()
        if (currentTitle != expectedFallback && currentTitle.isNotBlank()) return
        autoTitleAttemptedIds.add(conversationId)
        val firstUserPrompt = users.firstOrNull()?.content.orEmpty()
        val conversationModelId = state.modelId
        titleGenerationJobs.remove(conversationId)?.cancel()
        val job = scope.launch {
            val generatedTitle = try {
                titleGenerator.generate(
                    userPrompt = firstUserPrompt,
                    assistantReply = assistantReply,
                    conversationModelId = conversationModelId,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                AndroidAgentLogger.warnThrottled("auto_conversation_title_failed") {
                    "Auto conversation title generation failed: type=${failure.safeLogType()}"
                }
                null
            }
            if (generatedTitle.isNullOrBlank()) return@launch
            if (conversationId !in conversationsById ||
                conversationId in pendingConversationDeletes ||
                conversationId in manuallyRenamedConversationIds
            ) {
                return@launch
            }
            val latestTitle = conversationTitles[conversationId].orEmpty()
            if (latestTitle != expectedFallback && latestTitle.isNotBlank()) return@launch
            autoGeneratedTitleIds.add(conversationId)
            conversationTitles = conversationTitles + (conversationId to generatedTitle)
            refreshConversationSummaries()
            persistConversations()
        }
        titleGenerationJobs[conversationId] = job
        job.invokeOnCompletion {
            if (titleGenerationJobs[conversationId] === job) {
                titleGenerationJobs.remove(conversationId)
            }
        }
    }

    private fun updateRunTrace(
        runId: String,
        transform: (List<AgentChatMessageUi>) -> List<AgentChatMessageUi>,
    ) {
        if (updateMessages(runId, transform = transform)) refreshConversationSummaries()
    }

    private fun insertSupplementMessage(
        runId: String,
        index: Int,
        text: String,
        persist: Boolean = true,
    ) {
        val conversationId = conversationIdForRun(runId) ?: return
        val state = conversationsById[conversationId] ?: return
        val id = AgentPendingResultRecovery.supplementMessageId(runId, index)
        if (state.messages.none { it.id == id }) {
            val settled = runMessageProjector.settleBeforeSupplement(runId, state.messages, state.liveTurnUsage)
            updateConversation(
                conversationId = conversationId,
                state = state.copy(
                    messages = settled.messages + UserMessageUi(id = id, content = text),
                    liveTurnUsage = settled.liveTurnUsage,
                ),
            )
        }
        refreshConversationSummaries()
        if (persist) persistConversations()
    }

    private fun updateMessages(
        runId: String,
        updateTimestamp: Boolean = true,
        transform: (List<AgentChatMessageUi>) -> List<AgentChatMessageUi>,
    ): Boolean {
        val conversationId = conversationIdForRun(runId) ?: return false
        val state = conversationsById[conversationId] ?: return false
        val messages = transform(state.messages)
        // 投影对无可见变化的事件返回原列表；此时不推进会话时间戳，避免请求开始、轮次开始等事件改变排序。
        if (messages === state.messages) return false
        updateConversation(
            conversationId = conversationId,
            state = state.copy(messages = messages),
            updateTimestamp = updateTimestamp,
        )
        return true
    }

    private fun applyConversationHistoryResult(
        runId: String,
        additions: List<AgentModelClient.ConversationMessage>,
        snapshot: AgentContextSnapshot? = null,
        retainPendingSupplements: Boolean = snapshot != null,
    ) {
        val conversationId = conversationIdForRun(runId) ?: return
        val state = conversationsById[conversationId] ?: return
        val outcome = AgentRuntimeHistoryReducer.apply(state, runId, additions, snapshot, retainPendingSupplements)
        if (!outcome.alreadyApplied) updateConversation(conversationId, outcome.state)
    }

    private fun updateCurrentConversation(
        state: AgentChatHomeUiState,
        updateTimestamp: Boolean = true,
    ) {
        val conversationId = selectedConversationId
        if (conversationId == null) {
            homeState = decorateWithProactiveState(null, state)
        } else {
            updateConversation(conversationId, state, updateTimestamp = updateTimestamp)
        }
    }

    private fun moveCurrentDraftToNewConversation() {
        val draft = homeState
        selectedConversationId = null
        currentDraftReasoningCustomized = draft.reasoningEffort != defaultReasoningEffort()
        homeState = decorateWithProactiveState(
            conversationId = null,
            state = emptyChatState(defaultReasoningEffort()).copy(
                input = draft.input,
                thinkingEnabled = draft.reasoningEffort.enablesReasoning,
                reasoningEffort = draft.reasoningEffort,
                availableReasoningEfforts = currentReasoningCapabilities?.selectableEfforts.orEmpty(),
                pendingImages = draft.pendingImages,
                pendingFileReferences = draft.pendingFileReferences,
                modelId = draft.modelId,
            ),
        )
        conversationPaneState = conversationPaneState.copy(selectedConversationId = null)
    }

    private fun updateConversation(
        conversationId: String,
        state: AgentChatHomeUiState,
        updateTimestamp: Boolean = true,
    ) {
        val decorated = decorateWithProactiveState(conversationId, state)
        conversationsById = conversationsById + (conversationId to decorated)
        if (updateTimestamp) {
            conversationUpdatedAt = conversationUpdatedAt + (conversationId to System.currentTimeMillis())
        }
        if (conversationId == selectedConversationId) {
            homeState = decorated
        }
    }

    private fun setConversationStreaming(runId: String, isStreaming: Boolean) {
        val conversationId = conversationIdForRun(runId) ?: return
        val state = conversationsById[conversationId] ?: return
        updateConversation(
            conversationId,
            state.copy(
                isStreaming = isStreaming,
                isCompacting = state.isCompacting && isStreaming,
                liveTurnUsage = if (isStreaming) state.liveTurnUsage else null,
            ),
        )
    }

    private fun conversationIdForRun(runId: String): String? = runStore.conversationId(runId)

    private fun conversationStateForRun(runId: String): AgentChatHomeUiState {
        val conversationId = conversationIdForRun(runId) ?: return emptyChatState(defaultReasoningEffort())
        return conversationsById[conversationId] ?: emptyChatState(defaultReasoningEffort())
    }

    private fun refreshConversationSummaries() {
        val projectNames = projects.associate { it.id to it.name }
        val conversationCounts = conversationProjectIds.values.groupingBy { it }.eachCount()
        val projectSummaries = projects.map { project ->
            ProjectSummaryUi(
                id = project.id,
                name = project.name,
                workingDirLabel = project.displayWorkingDirLabel(),
                hasInstructions = project.instructions.isNotBlank(),
                conversationCount = conversationCounts[project.id] ?: 0,
            )
        }
        conversationPaneState = conversationPaneState.copy(
            selectedConversationId = selectedConversationId,
            activeProjectId = currentConversationProject?.id,
            projects = projectSummaries,
            proactiveDispatches = latestUnreadProactiveDispatches.take(3),
            onOpenProactiveDispatch = onOpenProactiveDispatchFromPane,
            onDismissProactiveDispatch = onDismissProactiveDispatchFromPane,
            conversations = summaryProjector.project(
                conversationsById = conversationsById,
                titles = conversationTitles,
                updatedAt = conversationUpdatedAt,
                pinnedIds = conversationPinnedIds,
                searchQuery = conversationPaneState.searchQuery,
                persistedSearchMatches = persistedSearchMatches,
                projectIds = conversationProjectIds,
                projectNames = projectNames,
            ),
        )
    }

    private fun observeMindProactiveState() {
        scope.launch(Dispatchers.IO) {
            runCatching {
                SettingsDataStore.init(appContext)
                MindPulseCoordinator.initialize(appContext)
            }.onFailure { throwable ->
                AndroidAgentLogger.warnThrottled("mind_ui_init_failed") {
                    "Mind proactive UI init failed: type=${throwable.safeLogType()}"
                }
            }
            val dao = runCatching { EtaDatabase.get(appContext).mindDao() }.getOrNull() ?: return@launch
            val settingsFlow = runCatching { SettingsDataStore.mindSettingsFlow() }.getOrNull() ?: return@launch
            combine(
                settingsFlow,
                dao.observeUnreadDispatches(limit = 10),
                dao.observeRecentDispatches(limit = 60),
                MindVaultRepository.pulseRunState,
            ) { settings, unreadEntities, recentEntities, _ ->
                projectMindProactiveSnapshot(settings, unreadEntities, recentEntities)
            }.collectLatest { snapshot ->
                withContext(Dispatchers.Main.immediate) {
                    applyMindProactiveSnapshot(snapshot)
                }
            }
        }
    }

    private data class MindProactiveSnapshot(
        val unreadDispatches: List<ProactiveDispatchUi>,
        val focusOverview: QuietDeskFocusOverviewUi,
        val dispatchesById: Map<String, MindProactiveDispatchEntity>,
        val dispatchesByConversationId: Map<String, MindProactiveDispatchEntity>,
    )

    private fun projectMindProactiveSnapshot(
        settings: MindSettings,
        unreadEntities: List<MindProactiveDispatchEntity>,
        recentEntities: List<MindProactiveDispatchEntity>,
    ): MindProactiveSnapshot {
        val byId = LinkedHashMap<String, MindProactiveDispatchEntity>()
        val byConvId = LinkedHashMap<String, MindProactiveDispatchEntity>()
        recentEntities.forEach { entity ->
            byId[entity.id] = entity
            resolveDispatchTargetConversationId(entity)?.let { convId ->
                byConvId.putIfAbsent(convId, entity)
            }
            entity.conversationId?.takeIf { it.isNotBlank() }?.let { convId ->
                byConvId.putIfAbsent(convId, entity)
            }
        }
        if (!settings.enabled) {
            return MindProactiveSnapshot(
                unreadDispatches = emptyList(),
                focusOverview = QuietDeskFocusOverviewUi(),
                dispatchesById = byId,
                dispatchesByConversationId = byConvId,
            )
        }
        val unreadUi = unreadEntities.map { entity ->
            ProactiveDispatchUi(
                id = entity.id,
                topicKey = entity.topicKey,
                title = entity.title,
                preview = entity.preview,
                originSummary = entity.originSummary,
                briefSlug = entity.briefSlug?.takeIf { it.isNotBlank() },
                targetConversationId = resolveDispatchTargetConversationId(entity),
                createdAtMs = entity.createdAt,
            )
        }
        val activeTopics = runCatching {
            val focusSnap = MindVaultRepository.snapshot(appContext, MindVolume.FOCUS)
            val doc = MindMarkdownStructuredCodec.parse(focusSnap.content)
            doc.findSection(MindMarkdownStructuredCodec.FOCUS_SECTION_ACTIVE)
                ?.items
                ?.mapNotNull { item -> item.text.trim().takeIf { it.isNotEmpty() } }
                .orEmpty()
        }.getOrDefault(emptyList())
        val recentBriefs = runCatching {
            MindVaultRepository.listBriefs(appContext, limit = 5).map { brief ->
                MindBriefSummaryUi(
                    slug = brief.slug,
                    title = brief.title,
                    summary = brief.summary,
                    byteSize = brief.byteSize,
                    updatedAtMs = brief.updatedAtMs,
                    topicKey = brief.topicKey,
                )
            }
        }.getOrDefault(emptyList())
        return MindProactiveSnapshot(
            unreadDispatches = unreadUi,
            focusOverview = QuietDeskFocusOverviewUi(
                activeCount = activeTopics.size,
                activeItems = activeTopics.take(8),
                recentBriefs = recentBriefs,
            ),
            dispatchesById = byId,
            dispatchesByConversationId = byConvId,
        )
    }

    private fun applyMindProactiveSnapshot(snapshot: MindProactiveSnapshot) {
        mindDispatchesById = snapshot.dispatchesById
        mindDispatchesByConversationId = snapshot.dispatchesByConversationId
        latestUnreadProactiveDispatches = snapshot.unreadDispatches.filterNot {
            it.id in locallyDismissedDispatchIds
        }
        latestFocusOverview = snapshot.focusOverview
        syncActiveProactiveState()
        conversationPaneState = conversationPaneState.copy(
            proactiveDispatches = latestUnreadProactiveDispatches.take(3),
            onOpenProactiveDispatch = onOpenProactiveDispatchFromPane,
            onDismissProactiveDispatch = onDismissProactiveDispatchFromPane,
        )
    }

    private fun syncActiveProactiveState() {
        val currentId = selectedConversationId
        if (currentId == null) {
            homeState = decorateWithProactiveState(null, homeState)
            return
        }
        val currentState = conversationsById[currentId] ?: homeState
        val decorated = decorateWithProactiveState(currentId, currentState)
        if (decorated != currentState) {
            conversationsById = conversationsById + (currentId to decorated)
        }
        homeState = decorated
    }

    private fun resolveDispatchTargetConversationId(entity: MindProactiveDispatchEntity): String? =
        entity.conversationId?.takeIf { it.isNotBlank() }
            ?: entity.archiveConversationKey?.takeIf { it.isNotBlank() }?.let { key ->
                archiveConversationId(AgentRuntimeWire.ETA_MIND_PULSE_HANDOFF_SOURCE, key)
            }

    private fun isProactiveMindConversation(
        conversationId: String?,
        state: AgentChatHomeUiState,
    ): Boolean {
        if (state.proactiveLead != null) return true
        if (conversationId != null && conversationId in mindDispatchesByConversationId) return true
        if (state.appliedRuntimeRunIds.any { it.startsWith("pulse-") }) return true
        return state.roleplay == null && state.journal.firstOrNull()?.role == "assistant"
    }

    private fun decorateWithProactiveState(
        conversationId: String?,
        state: AgentChatHomeUiState,
    ): AgentChatHomeUiState {
        val resolvedLead = resolveProactiveLead(conversationId, state.proactiveLead)
        val quietDesk = latestUnreadProactiveDispatches.take(2)
        val overview = latestFocusOverview
        if (state.proactiveLead == resolvedLead &&
            state.quietDeskDispatches == quietDesk &&
            state.focusOverview == overview &&
            state.proactiveCallbacks === proactiveHomeCallbacks
        ) {
            return state
        }
        return state.copy(
            proactiveLead = resolvedLead,
            quietDeskDispatches = quietDesk,
            focusOverview = overview,
            proactiveCallbacks = proactiveHomeCallbacks,
        )
    }

    private fun resolveProactiveLead(
        conversationId: String?,
        existing: ProactiveConversationLeadUi?,
    ): ProactiveConversationLeadUi? {
        val entity = existing?.dispatchId?.let(mindDispatchesById::get)
            ?: conversationId?.let(mindDispatchesByConversationId::get)
        if (entity == null && existing == null) return null
        val dispatchId = entity?.id ?: existing?.dispatchId
        val dismissed = (dispatchId != null && dispatchId in locallyDismissedDispatchIds) ||
            entity?.status == ProactiveDispatchStatus.DISMISSED.wireValue ||
            existing?.isDismissed == true
        val proposal = entity?.pendingActionJson?.let(PendingActionProposal::decodeOrNull)
        val pendingActionUi = when {
            proposal != null -> ProactivePendingActionUi(
                id = proposal.id,
                title = proposal.title,
                summary = proposal.summary,
                toolName = proposal.toolName,
                evidenceBriefSlug = proposal.evidenceBriefSlug?.takeIf { it.isNotBlank() },
                status = proposal.status,
                isBusy = dispatchId != null && dispatchId in busyPendingActionDispatchIds,
                resultMessage = dispatchId?.let(pendingActionResultMessages::get),
            )
            existing?.pendingAction != null -> existing.pendingAction.copy(
                isBusy = dispatchId != null && dispatchId in busyPendingActionDispatchIds,
                resultMessage = dispatchId?.let(pendingActionResultMessages::get)
                    ?: existing.pendingAction.resultMessage,
            )
            else -> null
        }
        return ProactiveConversationLeadUi(
            dispatchId = dispatchId,
            originSummary = entity?.originSummary?.takeIf { it.isNotBlank() }
                ?: existing?.originSummary.orEmpty(),
            briefSlug = entity?.briefSlug?.takeIf { it.isNotBlank() }
                ?: existing?.briefSlug?.takeIf { it.isNotBlank() },
            isDismissed = dismissed,
            pendingAction = pendingActionUi,
        )
    }

    private fun buildProactiveLeadFromArchivePayload(
        payload: AgentExternalArchivePayload,
        fallback: ProactiveConversationLeadUi?,
    ): ProactiveConversationLeadUi {
        val proposal = PendingActionProposal.decodeOrNull(payload.pendingActionJson)
        return ProactiveConversationLeadUi(
            dispatchId = payload.dispatchId ?: fallback?.dispatchId,
            originSummary = payload.originSummary?.takeIf { it.isNotBlank() }
                ?: fallback?.originSummary.orEmpty(),
            briefSlug = payload.briefSlug?.takeIf { it.isNotBlank() }
                ?: fallback?.briefSlug,
            isDismissed = fallback?.isDismissed == true,
            pendingAction = proposal?.let {
                ProactivePendingActionUi(
                    id = it.id,
                    title = it.title,
                    summary = it.summary,
                    toolName = it.toolName,
                    evidenceBriefSlug = it.evidenceBriefSlug?.takeIf { slug -> slug.isNotBlank() },
                    status = it.status,
                )
            } ?: fallback?.pendingAction,
        )
    }

    private suspend fun materializeOrSyncProactiveConversation(
        entity: MindProactiveDispatchEntity,
        conversationId: String,
    ) {
        withContext(Dispatchers.Main.immediate) {
            mindDispatchesById = mindDispatchesById + (entity.id to entity)
            mindDispatchesByConversationId = mindDispatchesByConversationId + (conversationId to entity)
            val existing = conversationsById[conversationId]
            if (existing == null) {
                val body = entity.preview.ifBlank { entity.title }
                val messageId = "assistant-mind-${entity.id}"
                val transcript = listOf(
                    AgentModelClient.ConversationMessage(
                        role = "assistant",
                        content = body,
                        messageId = messageId,
                    ),
                )
                val created = emptyChatState(defaultReasoningEffort()).withCurrentReasoningCapabilities().copy(
                    messages = listOf(AgentMessageUi(id = messageId, content = body)),
                    history = transcript,
                    journal = transcript,
                )
                conversationTitles = conversationTitles + (conversationId to entity.title)
                conversationUpdatedAt = conversationUpdatedAt + (conversationId to entity.createdAt)
                updateConversation(conversationId, created, updateTimestamp = false)
                refreshConversationSummaries()
                persistConversations()
            } else {
                updateConversation(conversationId, existing, updateTimestamp = false)
            }
        }
    }

    fun openProactiveDispatch(dispatchId: String) {
        if (dispatchId.isBlank()) return
        scope.launch {
            val entity = withContext(Dispatchers.IO) {
                runCatching { EtaDatabase.get(appContext).mindDao().getDispatch(dispatchId) }.getOrNull()
            } ?: withContext(Dispatchers.Main.immediate) { mindDispatchesById[dispatchId] } ?: return@launch
            val archiveKey = entity.archiveConversationKey?.takeIf { it.isNotBlank() }
            if (archiveKey != null) {
                importArchivedExternalRuns(includeMindConversationKey = archiveKey)
            }
            val conversationId = resolveDispatchTargetConversationId(entity)
                ?: archiveConversationId(AgentRuntimeWire.ETA_MIND_PULSE_HANDOFF_SOURCE, "mind_dispatch:${entity.id}")
            materializeOrSyncProactiveConversation(entity, conversationId)
            ensureConversationLoaded(conversationId)
            withContext(Dispatchers.Main.immediate) {
                selectConversation(conversationId)
            }
            withContext(Dispatchers.IO) {
                runCatching {
                    MindPulseCoordinator.markDispatchOpened(appContext, entity.id, conversationId)
                }
            }
        }
    }

    fun dismissProactiveDispatch(dispatchId: String) {
        if (dispatchId.isBlank()) return
        locallyDismissedDispatchIds = locallyDismissedDispatchIds + dispatchId
        latestUnreadProactiveDispatches = latestUnreadProactiveDispatches.filterNot { it.id == dispatchId }
        conversationPaneState = conversationPaneState.copy(
            proactiveDispatches = latestUnreadProactiveDispatches.take(3),
        )
        syncActiveProactiveState()
        scope.launch(Dispatchers.IO) {
            runCatching {
                MindPulseCoordinator.dismissDispatch(appContext, dispatchId)
            }.onFailure { throwable ->
                AndroidAgentLogger.warnThrottled("mind_dispatch_dismiss_failed") {
                    "Mind proactive dispatch dismiss failed: type=${throwable.safeLogType()}"
                }
            }
        }
    }

    private fun muteProactiveDispatchTopic(dispatchId: String) {
        if (dispatchId.isBlank()) return
        locallyDismissedDispatchIds = locallyDismissedDispatchIds + dispatchId
        latestUnreadProactiveDispatches = latestUnreadProactiveDispatches.filterNot { it.id == dispatchId }
        conversationPaneState = conversationPaneState.copy(
            proactiveDispatches = latestUnreadProactiveDispatches.take(3),
        )
        syncActiveProactiveState()
        scope.launch(Dispatchers.IO) {
            runCatching {
                MindPulseCoordinator.muteDispatchTopic(appContext, dispatchId)
            }.onFailure { throwable ->
                AndroidAgentLogger.warnThrottled("mind_dispatch_mute_failed") {
                    "Mind proactive dispatch mute failed: type=${throwable.safeLogType()}"
                }
            }
        }
    }

    private fun approveProactivePendingAction(dispatchId: String) {
        if (dispatchId.isBlank() || dispatchId in busyPendingActionDispatchIds) return
        busyPendingActionDispatchIds = busyPendingActionDispatchIds + dispatchId
        syncActiveProactiveState()
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching { MindPulseCoordinator.approvePendingAction(appContext, dispatchId) }
                    .getOrElse { Result.failure(it) }
            }
            val updatedEntity = withContext(Dispatchers.IO) {
                runCatching { EtaDatabase.get(appContext).mindDao().getDispatch(dispatchId) }.getOrNull()
            }
            withContext(Dispatchers.Main.immediate) {
                busyPendingActionDispatchIds = busyPendingActionDispatchIds - dispatchId
                if (updatedEntity != null) {
                    mindDispatchesById = mindDispatchesById + (dispatchId to updatedEntity)
                    resolveDispatchTargetConversationId(updatedEntity)?.let { convId ->
                        mindDispatchesByConversationId = mindDispatchesByConversationId + (convId to updatedEntity)
                    }
                }
                val latestStatus = updatedEntity?.pendingActionJson
                    ?.let(PendingActionProposal::decodeOrNull)
                    ?.status
                val feedback = outcome.fold(
                    onSuccess = { summary ->
                        summary.trim().ifEmpty {
                            appContext.getString(R.string.mind_proactive_pending_executed)
                        }
                    },
                    onFailure = { throwable ->
                        AndroidAgentLogger.warnThrottled("mind_pending_action_approve_failed") {
                            "Mind pending action approve failed: type=${throwable.safeLogType()}"
                        }
                        if (latestStatus == PendingActionProposal.STATUS_EXPIRED) {
                            appContext.getString(R.string.mind_proactive_pending_expired)
                        } else {
                            appContext.getString(R.string.mind_proactive_pending_failed)
                        }
                    },
                )
                pendingActionResultMessages = pendingActionResultMessages + (dispatchId to feedback)
                syncActiveProactiveState()
            }
        }
    }

    private fun rejectProactivePendingAction(dispatchId: String) {
        if (dispatchId.isBlank() || dispatchId in busyPendingActionDispatchIds) return
        busyPendingActionDispatchIds = busyPendingActionDispatchIds + dispatchId
        syncActiveProactiveState()
        scope.launch {
            withContext(Dispatchers.IO) {
                runCatching { MindPulseCoordinator.rejectPendingAction(appContext, dispatchId) }
                    .onFailure { throwable ->
                        AndroidAgentLogger.warnThrottled("mind_pending_action_reject_failed") {
                            "Mind pending action reject failed: type=${throwable.safeLogType()}"
                        }
                    }
            }
            val updatedEntity = withContext(Dispatchers.IO) {
                runCatching { EtaDatabase.get(appContext).mindDao().getDispatch(dispatchId) }.getOrNull()
            }
            withContext(Dispatchers.Main.immediate) {
                busyPendingActionDispatchIds = busyPendingActionDispatchIds - dispatchId
                if (updatedEntity != null) {
                    mindDispatchesById = mindDispatchesById + (dispatchId to updatedEntity)
                    resolveDispatchTargetConversationId(updatedEntity)?.let { convId ->
                        mindDispatchesByConversationId = mindDispatchesByConversationId + (convId to updatedEntity)
                    }
                }
                syncActiveProactiveState()
            }
        }
    }

    private suspend fun loadProactiveBrief(slug: String): MindBriefReaderUi? = withContext(Dispatchers.IO) {
        runCatching {
            MindVaultRepository.readBrief(appContext, slug)?.let { doc ->
                MindBriefReaderUi(
                    slug = doc.slug,
                    title = doc.title,
                    summary = doc.summary,
                    content = doc.content,
                    updatedAtMs = doc.updatedAtMs,
                )
            }
        }.getOrNull()
    }

    private suspend fun exportProactiveBriefToWorkspace(slug: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            MindVaultRepository.exportBriefToWorkspace(appContext, slug)
            slug
        }.getOrNull()
    }

    private suspend fun awaitPendingPersistence() {
        val current = synchronized(persistenceLock) { persistenceJob }
        current?.join()
    }

    private fun enqueuePersistenceBaselinePrepend(
        conversationId: String,
        earlierMessages: List<AgentChatMessageUi>,
        expectedPreviousStartIndex: Int,
        newStartIndex: Int,
    ) {
        synchronized(persistenceLock) {
            if (persistencePaused) return
            val previous = persistenceJob
            val persistence = conversationPersistence
            persistenceJob = scope.launch(Dispatchers.IO) {
                previous?.join()
                persistence.prependEarlierMessages(
                    id = conversationId,
                    earlierMessages = earlierMessages,
                    expectedPreviousStartIndex = expectedPreviousStartIndex,
                    newStartIndex = newStartIndex,
                )
            }
        }
    }

    private fun persistConversations(onSaved: (() -> Unit)? = null): Deferred<Boolean> {
        val selected = selectedConversationId
        val conversations = conversationsById
        val titles = conversationTitles
        val timestamps = conversationUpdatedAt
        val pinned = conversationPinnedIds
        val projectIds = conversationProjectIds
        return synchronized(persistenceLock) {
            // 未保存会阻止结果回执和 write-ahead 运行，由导入后的重载或失败后的补写收尾。
            if (persistencePaused) return CompletableDeferred(false)
            val previous = persistenceJob
            val persistence = conversationPersistence
            scope.async(Dispatchers.IO) {
                try {
                    previous?.join()
                    persistence.save(
                        appContext,
                        AgentConversationStore.Snapshot(selected, conversations, titles, timestamps, pinned, projectIds),
                    )
                    onSaved?.invoke()
                    scope.launch(Dispatchers.Main.immediate) { releaseInactiveConversations(conversations) }
                    true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (throwable: Throwable) {
                    AndroidAgentLogger.error(
                        "Agent conversation persistence failed: type=${throwable.safeLogType()}"
                    )
                    false
                }
            }.also { persistenceJob = it }
        }
    }

    private companion object {
        const val MAX_TITLE_CHARS = 24
        const val LEGACY_STOPPED_ERROR = "已停止"
        const val SYNTHETIC_STATUS_STOPPED = "eta_status:stopped"

        fun emptyChatState(thinkingEnabled: Boolean): AgentChatHomeUiState =
            emptyChatState(ReasoningEffort.fromLegacy(thinkingEnabled))

        fun emptyChatState(reasoningEffort: ReasoningEffort): AgentChatHomeUiState =
            AgentChatHomeUiState(
                messages = emptyList(),
                history = emptyList(),
                journal = emptyList(),
                input = "",
                isStreaming = false,
                thinkingEnabled = reasoningEffort.enablesReasoning,
                reasoningEffort = reasoningEffort,
            )

        fun newConversationId(): String = "conv-${UUID.randomUUID()}"
    }
}

internal data class MessageRevisionImpact(
    val laterTurnCount: Int,
)

private fun AgentChatHomeUiState.canPrependMessageWindowAt(expectedStartIndex: Int): Boolean =
    isConversationLoaded && messageEdit == null && messageStartIndex == expectedStartIndex

private fun AgentChatHomeUiState.canReplaceMessageWindowOf(saved: AgentChatHomeUiState): Boolean =
    isConversationLoaded && !isStreaming && messageEdit == null &&
        messages === saved.messages && messageStartIndex == saved.messageStartIndex &&
        history === saved.history && journal === saved.journal && roleplayMessages == saved.roleplayMessages

private fun String.isReadOnlyExternalArchiveConversation(): Boolean =
    startsWith(AgentConversationIdentity.EXTERNAL_ARCHIVE_PREFIX)

private fun agentBooleanForUi(key: String): Boolean {
    return Prefs.isEnabled(key)
}
