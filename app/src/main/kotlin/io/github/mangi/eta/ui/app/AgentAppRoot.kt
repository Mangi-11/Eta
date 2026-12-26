package io.github.mangi.eta.ui.app

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastRoundToInt
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.mangi.eta.EtaApp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.device.BoundedRootCommandExecutor
import io.github.mangi.eta.agent.device.DeviceLocationProvider
import io.github.mangi.eta.agent.device.RootAccess
import io.github.mangi.eta.agent.terminal.shellQuote
import io.github.mangi.eta.ui.screens.scheduled.ScheduledTaskDetailScreen
import io.github.mangi.eta.ui.screens.scheduled.ScheduledTaskEditorScreen
import io.github.mangi.eta.ui.screens.scheduled.ScheduledTasksScreen
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.data.model.Project
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import io.github.mangi.eta.ui.screens.settings.AppearanceSettingsScreen
import io.github.mangi.eta.ui.IncomingShareRequest
import io.github.mangi.eta.ui.screens.settings.SettingsScreen
import io.github.mangi.eta.ui.components.ChatImagePreviewHost
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.LocalChatImagePreviewer
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.components.pane.rememberConversationPaneState
import io.github.mangi.eta.ui.layout.DockedConversationPaneMinWidth
import io.github.mangi.eta.ui.layout.DualPaneDividerWidth
import io.github.mangi.eta.ui.layout.DualPaneMinWidth
import io.github.mangi.eta.ui.layout.calculateDualPaneMasterWidth
import io.github.mangi.eta.ui.layout.horizontalCutoutPadding
import io.github.mangi.eta.ui.layout.rememberHorizontalSafeInsets
import io.github.mangi.eta.ui.layout.rememberWindowWidthDp
import io.github.mangi.eta.ui.model.AgentHomeAction
import io.github.mangi.eta.ui.model.AgentMemoryAction
import io.github.mangi.eta.ui.model.AgentSkillsAction
import io.github.mangi.eta.ui.model.AgentSystemEnhanceAction
import io.github.mangi.eta.ui.model.AgentMessageUi
import io.github.mangi.eta.ui.model.AgentToolsAction
import io.github.mangi.eta.ui.model.ConversationSummaryUi
import io.github.mangi.eta.ui.model.LOCAL_NETWORK_PERMISSION_ITEM_ID
import io.github.mangi.eta.ui.model.PermissionHealthAction
import io.github.mangi.eta.ui.model.PermissionStatusUi
import io.github.mangi.eta.ui.model.roleplayChatUi
import io.github.mangi.eta.ui.navigation.AgentNavigator
import io.github.mangi.eta.ui.navigation.AppRoute
import io.github.mangi.eta.ui.screens.providers.CommunityCatalogProviderScreen
import io.github.mangi.eta.ui.screens.providers.CommunityCatalogScreen
import io.github.mangi.eta.ui.screens.providers.ModelProviderDetailScreen
import io.github.mangi.eta.ui.screens.providers.ModelProviderListScreen
import io.github.mangi.eta.ui.screens.providers.ProviderModelEditScreen
import io.github.mangi.eta.ui.screens.backup.DataBackupScreen
import io.github.mangi.eta.ui.screens.browser.AgentBrowserActivity
import io.github.mangi.eta.agent.browser.BrowserSessionRegistry
import io.github.mangi.eta.ui.screens.characters.CharacterDetailScreen
import io.github.mangi.eta.ui.screens.characters.CharacterEditorScreen
import io.github.mangi.eta.ui.screens.characters.CharacterLibraryScreen
import io.github.mangi.eta.ui.screens.characters.CharacterMemoryScreen
import io.github.mangi.eta.ui.screens.characters.CharacterPersonaScreen
import io.github.mangi.eta.ui.screens.enhance.SystemEnhanceScreen
import io.github.mangi.eta.ui.screens.home.AgentHomeScreen
import io.github.mangi.eta.ui.screens.mcp.McpServerDetailScreen
import io.github.mangi.eta.ui.screens.mcp.McpServerCallsScreen
import io.github.mangi.eta.ui.screens.mcp.McpServerHostScreen
import io.github.mangi.eta.ui.screens.mcp.McpServersScreen
import io.github.mangi.eta.ui.screens.memory.AgentMemoryScreen
import io.github.mangi.eta.ui.screens.permissions.PermissionHealthScreen
import io.github.mangi.eta.ui.screens.projects.MoveToProjectSheet
import io.github.mangi.eta.ui.screens.projects.ProjectEditorSheet
import io.github.mangi.eta.ui.screens.projects.ProjectEmptyChatState
import io.github.mangi.eta.ui.screens.settings.AssistantOverlaySettingsScreen
import io.github.mangi.eta.ui.screens.settings.ConversationTitleSettingsScreen
import io.github.mangi.eta.ui.screens.skills.AgentSkillsScreen
import io.github.mangi.eta.ui.screens.subagent.SubagentSettingsScreen
import io.github.mangi.eta.ui.screens.terminal.LinuxEnvironmentScreen
import io.github.mangi.eta.ui.screens.terminal.LinuxFilesScreen
import io.github.mangi.eta.ui.screens.terminal.LocalMagpieScreen
import io.github.mangi.eta.ui.screens.terminal.SharedFoldersScreen
import io.github.mangi.eta.ui.screens.terminal.TerminalEntryScreen
import io.github.mangi.eta.ui.screens.terminal.WorkspaceScreen
import io.github.mangi.eta.ui.screens.imagegen.ImageGenGalleryScreen
import io.github.mangi.eta.ui.screens.imagegen.ImageGenSettingsScreen
import io.github.mangi.eta.ui.screens.tools.AgentToolsScreen
import io.github.mangi.eta.ui.screens.tools.WebToolsSettingsScreen
import io.github.mangi.eta.ui.screens.voice.SpeechOssScreen
import io.github.mangi.eta.ui.screens.voice.SpeechRecognitionScreen
import io.github.mangi.eta.ui.screens.voice.SpeechSettingsScreen
import io.github.mangi.eta.ui.screens.voice.SpeechSynthesisScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassDialogButton
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.glass.GlassTextField
import top.yukonga.miuix.kmp.nav.core.NavDisplay
import top.yukonga.miuix.kmp.nav.core.NavDisplayEffects
import top.yukonga.miuix.kmp.nav.core.NavEntryBuilder
import top.yukonga.miuix.kmp.nav.core.NavKey
import top.yukonga.miuix.kmp.nav.core.rememberNavBackStack
import top.yukonga.miuix.kmp.nav.core.rememberNavSystemCornerRadius
import top.yukonga.miuix.kmp.nav.transition.NavMotion
import top.yukonga.miuix.kmp.nav.transition.NavSettleSpec
import top.yukonga.miuix.kmp.nav.transition.NavSwipeDirection
import top.yukonga.miuix.kmp.nav.transition.NavTransition
import top.yukonga.miuix.kmp.nav.transition.NavTransitions
import top.yukonga.miuix.kmp.nav.transition.navGraphicsTransition
import top.yukonga.miuix.kmp.theme.MiuixTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import io.github.mangi.eta.ui.state.TerminalProjectTarget
import io.github.mangi.eta.ui.state.AgentAppState
import io.github.mangi.eta.ui.state.ArchivedConversationRequest
import io.github.mangi.eta.ui.state.CharacterLibraryViewModel
import io.github.mangi.eta.ui.state.CommunityCatalogViewModel
import io.github.mangi.eta.ui.state.ConversationMarkdownExporter
import io.github.mangi.eta.ui.state.buildToolsState

/**
 * Agent App 根组件：持有本地导航栈，并把 Screen actions 交给 [AgentAppState]。
 */
@Composable
fun AgentAppRoot(
    assistantConversationKey: String? = null,
    requestedConversationId: String? = null,
    onRequestedConversationOpened: () -> Unit = {},
    requestedArchivedConversation: ArchivedConversationRequest? = null,
    onArchivedConversationOpened: () -> Unit = {},
    requestedScheduledTaskId: String? = null,
    onScheduledTaskOpened: () -> Unit = {},
    sharedContent: IncomingShareRequest? = null,
    onSharedContentAccepted: () -> Unit = {},
    openSpeechSettings: Boolean = false,
    openTerminal: Boolean = false,
    openMcpServerHost: Boolean = false,
    onTerminalOpened: () -> Unit = {},
    onSpeechSettingsOpened: () -> Unit = {},
    onMcpServerHostOpened: () -> Unit = {},
    onAssistantConversationOpened: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val uiScope = rememberCoroutineScope()
    val backStack = rememberNavBackStack<AppRoute>(AppRoute.Home)
    val settingsDetailStack = rememberNavBackStack<AppRoute>()
    val navigator = remember(backStack) { AgentNavigator(backStack) }
    val detailNavigator = remember(settingsDetailStack) { AgentNavigator(settingsDetailStack) }
    val windowWidthDp = rememberWindowWidthDp()
    val isHomeDockedMode = windowWidthDp >= DockedConversationPaneMinWidth
    val safeInsets = rememberHorizontalSafeInsets()
    val isSettingsDualPane = (windowWidthDp - safeInsets.start - safeInsets.end) >= DualPaneMinWidth
    var suppressNavTransition by remember { mutableStateOf(false) }
    var suppressDetailTransition by remember { mutableStateOf(false) }
    LaunchedEffect(suppressNavTransition) {
        if (suppressNavTransition) {
            withFrameNanos { }
            withFrameNanos { }
            suppressNavTransition = false
        }
    }
    LaunchedEffect(suppressDetailTransition) {
        if (suppressDetailTransition) {
            withFrameNanos { }
            withFrameNanos { }
            suppressDetailTransition = false
        }
    }
    // 窗口宽度跨越设置双栏阈值时，在根栈与右栏栈之间无闪烁双向迁移详情路径。
    LaunchedEffect(isSettingsDualPane, backStack.size, backStack.lastOrNull()) {
        val settingsIndex = backStack.indexOfLast { it == AppRoute.Settings }
        if (isSettingsDualPane) {
            if (settingsIndex >= 0 && settingsIndex < backStack.lastIndex) {
                val trailing = backStack.subList(settingsIndex + 1, backStack.size)
                    .mapNotNull { it as? AppRoute }
                val trailingCount = backStack.size - settingsIndex - 1
                if (trailing.size == trailingCount && trailing.all(AppRoute::isSettingsDetailRoute)) {
                    suppressNavTransition = true
                    suppressDetailTransition = true
                    settingsDetailStack.clear()
                    settingsDetailStack.addAll(trailing)
                    while (backStack.lastIndex > settingsIndex) {
                        backStack.removeLastOrNull()
                    }
                }
            }
        } else if (settingsIndex >= 0 && settingsDetailStack.isNotEmpty()) {
            val detailRoutes = settingsDetailStack.mapNotNull { it as? AppRoute }
                .filterNot { it in backStack }
            suppressNavTransition = true
            settingsDetailStack.clear()
            if (detailRoutes.isNotEmpty()) {
                backStack.addAll(settingsIndex + 1, detailRoutes)
            }
        }
    }
    LaunchedEffect(openSpeechSettings) {
        if (openSpeechSettings) {
            if (isSettingsDualPane && backStack.lastOrNull() == AppRoute.Settings) {
                suppressDetailTransition = false
                detailNavigator.push(AppRoute.SpeechSettings)
            } else if (backStack.lastOrNull() != AppRoute.SpeechSettings) {
                suppressNavTransition = false
                backStack.add(AppRoute.SpeechSettings)
            }
            onSpeechSettingsOpened()
        }
    }
    LaunchedEffect(openTerminal) {
        if (openTerminal) {
            if (backStack.lastOrNull() != AppRoute.Terminal) {
                suppressNavTransition = false
                backStack.add(AppRoute.Terminal)
            }
            onTerminalOpened()
        }
    }
    LaunchedEffect(openMcpServerHost) {
        if (openMcpServerHost) {
            if (isSettingsDualPane && backStack.lastOrNull() == AppRoute.Settings) {
                suppressDetailTransition = false
                detailNavigator.push(AppRoute.McpServerHost)
            } else if (backStack.lastOrNull() != AppRoute.McpServerHost) {
                suppressNavTransition = false
                backStack.add(AppRoute.McpServerHost)
            }
            onMcpServerHostOpened()
        }
    }
    var navigationResetKey by rememberSaveable { mutableIntStateOf(0) }
    val appViewModel = viewModel<AgentAppViewModel>(factory = AgentAppViewModel.Factory)
    val agentState = appViewModel.state
    val skills = appViewModel.skills
    val memory = appViewModel.memory
    val permissionHealth = appViewModel.permissionHealth
    val configuration = LocalConfiguration.current
    val toolsState = remember(configuration) { buildToolsState(context) }
    val characterStore = viewModel<CharacterLibraryViewModel>().store
    val communityCatalogStore = viewModel<CommunityCatalogViewModel>().store
    val requestExecutionNotifications = rememberExecutionNotificationRequest()
    val requestLocalNetworkPermission = rememberLocalNetworkPermissionRequest(permissionHealth::refreshPermissionHealth)
    var runtimePermissionAttempt by remember { mutableStateOf<Pair<List<String>, Boolean>?>(null) }
    val runtimePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val attempt = runtimePermissionAttempt
        runtimePermissionAttempt = null
        permissionHealth.refreshPermissionHealth()
        if (attempt != null) {
            val (requested, hadRationaleBefore) = attempt
            val stillDenied = requested.any { results[it] != true }
            val activity = context.findActivity()
            val hasRationaleAfter = activity != null &&
                requested.any { activity.shouldShowRequestPermissionRationale(it) }
            // 系统未弹出授权框（已勾选“不再询问”/永久拒绝）时直接跳转应用详情页。
            if (stillDenied && !hadRationaleBefore && !hasRationaleAfter) {
                openAppDetailsSettings(context)
            }
        }
    }
    val requestOrOpenRuntimePermissions: (Array<String>, Boolean) -> Unit = { permissions, alreadyGranted ->
        if (alreadyGranted) {
            openAppDetailsSettings(context)
        } else {
            val activity = context.findActivity()
            val hadRationaleBefore = activity != null &&
                permissions.any { activity.shouldShowRequestPermissionRationale(it) }
            runtimePermissionAttempt = permissions.toList() to hadRationaleBefore
            runtimePermissionLauncher.launch(permissions)
        }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                RootAccess.refresh(context)
                permissionHealth.refreshPermissionHealth()
                agentState.refreshRuntimeResults()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val conversationPaneController = rememberConversationPaneState()
    var dockedPaneExpanded by rememberSaveable { mutableStateOf(true) }
    var conversationRenameTarget by remember { mutableStateOf<ConversationSummaryUi?>(null) }
    var conversationDeleteTarget by remember { mutableStateOf<ConversationSummaryUi?>(null) }
    var conversationBatchDeleteTarget by remember { mutableStateOf<BatchConversationDeleteRequest?>(null) }
    var conversationExportTarget by remember { mutableStateOf<ConversationSummaryUi?>(null) }
    var projectEditorRequest by remember { mutableStateOf<ProjectEditorRequest?>(null) }
    var moveToProjectRequest by remember { mutableStateOf<MoveToProjectRequest?>(null) }
    var projectDeleteTarget by remember { mutableStateOf<Project?>(null) }
    var messageDeleteTarget by remember { mutableStateOf<MessageMutationTarget?>(null) }
    var messageRegenerateTarget by remember { mutableStateOf<MessageMutationTarget?>(null) }
    val conversationExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/markdown"),
    ) { uri ->
        val target = conversationExportTarget
        conversationExportTarget = null
        if (uri == null || target == null) return@rememberLauncherForActivityResult
        uiScope.launch {
            try {
                val markdown = agentState.exportConversationMarkdown(target.id)
                    ?: error(resources.getString(R.string.conversation_export_failed))
                val output = context.contentResolver.openOutputStream(uri)
                    ?: error(resources.getString(R.string.conversation_export_failed))
                withContext(Dispatchers.IO) {
                    output.use { it.write(markdown.toByteArray(Charsets.UTF_8)) }
                }
                Toast.makeText(
                    context,
                    resources.getString(R.string.conversation_exported),
                    Toast.LENGTH_SHORT,
                ).show()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                Toast.makeText(
                    context,
                    resources.getString(R.string.conversation_export_failed),
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }
    val focusManager = LocalFocusManager.current

    LaunchedEffect(Unit) {
        RuntimeConfigRepository.ensureDefaults(EtaApp.serviceInstance)
    }

    fun closeConversationPane(animate: Boolean = false) {
        uiScope.launch {
            if (animate && !isHomeDockedMode) {
                conversationPaneController.close()
            } else {
                conversationPaneController.snapTo(false)
            }
        }
    }

    LaunchedEffect(requestedArchivedConversation) {
        val request = requestedArchivedConversation ?: return@LaunchedEffect
        // 外部入口的结果要先导入归档才有会话；找不到时停在当前界面，不切到无关的会话。
        if (agentState.openArchivedConversation(request.source, request.conversationKey)) {
            closeConversationPane(animate = false)
            settingsDetailStack.clear()
            navigator.popToHome()
        }
        onArchivedConversationOpened()
    }

    LaunchedEffect(requestedScheduledTaskId) {
        val taskId = requestedScheduledTaskId ?: return@LaunchedEffect
        closeConversationPane(animate = false)
        if (isSettingsDualPane && backStack.lastOrNull() == AppRoute.Settings) {
            suppressDetailTransition = false
            detailNavigator.push(AppRoute.ScheduledTaskDetail(taskId))
        } else {
            suppressNavTransition = false
            navigator.push(AppRoute.ScheduledTaskDetail(taskId))
        }
        onScheduledTaskOpened()
    }

    LaunchedEffect(assistantConversationKey) {
        val conversationKey = assistantConversationKey ?: return@LaunchedEffect
        val opened = agentState.openAssistantConversation(conversationKey)
        if (opened) {
            closeConversationPane(animate = false)
            settingsDetailStack.clear()
            // 接管落到主聊天舞台：与主界面同一页面、同一侧边对话列表，不再开独立对话页。
            navigator.popToHome()
        }
        onAssistantConversationOpened(opened)
    }

    LaunchedEffect(sharedContent) {
        val request = sharedContent ?: return@LaunchedEffect
        focusManager.clearFocus()
        closeConversationPane(animate = false)
        settingsDetailStack.clear()
        if (backStack.lastOrNull() != AppRoute.Home) {
            navigator.popToHome()
            navigationResetKey++
        }
        agentState.acceptSharedContent(request)
        onSharedContentAccepted()
    }

    fun pushRoute(route: AppRoute) {
        suppressNavTransition = false
        if (route == AppRoute.Settings && AppRoute.Settings !in backStack) {
            settingsDetailStack.clear()
        }
        navigator.push(route)
    }

    /** 从项目进入终端时新会话落在项目目录并复用该项目的会话；无项目入口只清除项目上下文。 */
    fun openTerminal(project: Project?) {
        val target = project?.let { TerminalProjectTarget.of(context, it) }
        appViewModel.terminalStore.focusProject(target)
        appViewModel.consoleStore.focusProject(target)
        pushRoute(AppRoute.Terminal)
    }

    fun popRoute() {
        suppressNavTransition = false
        if (!navigator.pop()) {
            (context as? Activity)?.finish()
        }
    }

    fun selectConversation(conversationId: String) {
        val onHome = backStack.lastOrNull() == AppRoute.Home
        focusManager.clearFocus()
        agentState.selectConversation(conversationId)
        settingsDetailStack.clear()
        navigator.popToHome()
        closeConversationPane(animate = onHome)
    }

    LaunchedEffect(requestedConversationId) {
        val conversationId = requestedConversationId ?: return@LaunchedEffect
        selectConversation(conversationId)
        onRequestedConversationOpened()
    }

    fun createConversation(projectId: String? = null) {
        val onHome = backStack.lastOrNull() == AppRoute.Home
        focusManager.clearFocus()
        agentState.createConversation(projectId = projectId)
        settingsDetailStack.clear()
        navigator.popToHome()
        closeConversationPane(animate = onHome)
    }

    fun removeConversationFromProject(conversation: ConversationSummaryUi) {
        agentState.moveConversationsToProject(listOf(conversation.id), null)
        Toast.makeText(
            context,
            resources.getString(R.string.project_removed_toast),
            Toast.LENGTH_SHORT,
        ).show()
    }

    fun openConversationBrowser() {
        focusManager.clearFocus()
        val sessionKey = agentState.conversationPaneState.selectedConversationId
            ?: BrowserSessionRegistry.MANUAL_SESSION_KEY
        context.startActivity(AgentBrowserActivity.createIntent(context, sessionKey))
    }

    fun copyConversationId(conversationId: String) {
        val id = conversationId.trim()
        if (id.isEmpty()) return
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText("conversation_id", id))
        Toast.makeText(
            context,
            resources.getString(R.string.toast_conversation_id_copied),
            Toast.LENGTH_SHORT,
        ).show()
    }

    SideEffect {
        agentState.composerHostBridge = AgentAppState.ComposerHostBridge(
            onOpenTerminal = { openTerminal(agentState.currentConversationProject) },
            onOpenBrowser = { openConversationBrowser() },
            onExportCurrentConversation = {
                val currentId = agentState.conversationPaneState.selectedConversationId
                    ?: return@ComposerHostBridge
                val conversation = agentState.conversationPaneState.conversations
                    .firstOrNull { it.id == currentId } ?: return@ComposerHostBridge
                conversationExportTarget = conversation
                conversationExportLauncher.launch(
                    ConversationMarkdownExporter.defaultFileName(
                        title = conversation.title.ifBlank { conversation.preview },
                        fallback = resources.getString(R.string.conversation_export_default_name),
                    ),
                )
            },
        )
    }
    DisposableEffect(agentState) {
        onDispose { agentState.composerHostBridge = AgentAppState.ComposerHostBridge() }
    }

    @Composable
    fun RoutedShell(
        route: AppRoute,
        applyShellPadding: Boolean = true,
        content: @Composable (androidx.compose.foundation.layout.PaddingValues) -> Unit,
    ) {
        val isHome = route is AppRoute.Home
        val currentProject = if (isHome) agentState.currentConversationProject else null
        val hasPermissionAttention = permissionHealth.permissionHealthState.items.any { item ->
            item.id in CorePermissionAttentionIds &&
                (item.status == PermissionStatusUi.Missing || item.status == PermissionStatusUi.Warning)
        }
        AgentAppShell(
            currentRoute = route,
            isCurrentRoute = backStack.lastOrNull() == route,
            conversationPaneState = agentState.conversationPaneState,
            conversationPaneController = conversationPaneController,
            onBack = { popRoute() },
            onSearchConversations = { query -> agentState.updateSearchQuery(query) },
            onNewConversation = { createConversation() },
            onOpenTerminal = { openTerminal(currentProject) },
            onOpenBrowser = { openConversationBrowser() },
            onSelectConversation = { conversationId -> selectConversation(conversationId) },
            onConversationTogglePin = { conversation ->
                agentState.toggleConversationPin(conversation.id)
            },
            onConversationRename = { conversation ->
                conversationRenameTarget = conversation
            },
            onConversationExport = { conversation ->
                conversationExportTarget = conversation
                conversationExportLauncher.launch(
                    ConversationMarkdownExporter.defaultFileName(
                        title = conversation.title.ifBlank { conversation.preview },
                        fallback = resources.getString(R.string.conversation_export_default_name),
                    ),
                )
            },
            onConversationCopyId = { conversation ->
                copyConversationId(conversation.id)
            },
            onConversationDelete = { conversation ->
                conversationDeleteTarget = conversation
            },
            onConversationsDelete = { conversations, onConfirmed ->
                if (conversations.isNotEmpty()) {
                    conversationBatchDeleteTarget = BatchConversationDeleteRequest(
                        conversations = conversations,
                        onConfirmed = onConfirmed,
                    )
                }
            },
            onCreateProject = {
                projectEditorRequest = ProjectEditorRequest(
                    editingProject = null,
                    openAfterCreate = true,
                )
            },
            onProjectNewConversation = { projectId -> createConversation(projectId = projectId) },
            onProjectEdit = { projectId ->
                agentState.projects.firstOrNull { it.id == projectId }?.let { project ->
                    projectEditorRequest = ProjectEditorRequest(
                        editingProject = project,
                        openAfterCreate = false,
                    )
                }
            },
            onProjectDelete = { projectId ->
                agentState.projects.firstOrNull { it.id == projectId }?.let { project ->
                    projectDeleteTarget = project
                }
            },
            onOpenWorkspaceFiles = { pushRoute(AppRoute.Workspace) },
            onConversationMoveToProject = { conversation ->
                moveToProjectRequest = MoveToProjectRequest(
                    conversations = listOf(conversation),
                    onCompleted = {},
                )
            },
            onConversationRemoveFromProject = { conversation ->
                removeConversationFromProject(conversation)
            },
            onConversationsMoveToProject = { conversations, onCompleted ->
                if (conversations.isNotEmpty()) {
                    moveToProjectRequest = MoveToProjectRequest(
                        conversations = conversations,
                        onCompleted = onCompleted,
                    )
                }
            },
            onOpenScheduledTasks = { pushRoute(AppRoute.ScheduledTasks) },
            onOpenPermissions = { pushRoute(AppRoute.Permissions) },
            onOpenSettings = { pushRoute(AppRoute.Settings) },
            onOpenModelProviders = { pushRoute(AppRoute.ModelProviders) },
            homeTitle = if (isHome) agentState.currentConversationTitle else null,
            homeCharacter = if (isHome) agentState.homeState.roleplayChatUi() else null,
            homeModelPickerState = if (isHome) agentState.modelPickerState else null,
            isHomeStreaming = isHome && agentState.homeState.isStreaming,
            hasPermissionAttention = isHome && hasPermissionAttention,
            onHomeModelSelected = agentState::selectModel,
            onOpenCharacter = {
                agentState.homeState.roleplay?.let { pushRoute(AppRoute.CharacterDetail(it.characterId)) }
            },
            onHomeNewConversationInContext = if (isHome) {
                { createConversation(projectId = currentProject?.id) }
            } else null,
            onEditCurrentProject = currentProject?.let { project ->
                {
                    projectEditorRequest = ProjectEditorRequest(
                        editingProject = project,
                        openAfterCreate = false,
                    )
                }
            },
            isDockedPaneExpanded = dockedPaneExpanded,
            onToggleDockedPane = { dockedPaneExpanded = !dockedPaneExpanded },
        ) { padding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        if (applyShellPadding) {
                            Modifier
                                .padding(padding)
                                .consumeWindowInsets(padding)
                        } else {
                            Modifier
                        },
                    )
            ) {
                content(padding)
            }
        }
    }

    fun NavEntryBuilder.registerSecondaryEntries(
        swipeDismiss: NavSwipeDirection?,
        currentRoute: () -> NavKey?,
        onPush: (AppRoute) -> Unit,
        onPop: () -> Unit,
        onReplace: (AppRoute) -> Unit,
        showTopBarBackButton: (AppRoute) -> Boolean = { true },
    ) {
        secondaryEntry<AppRoute.Tools>(swipeDismiss, showTopBarBackButton) {
            AgentToolsScreen(
                state = toolsState,
                onAction = { action ->
                    when (action) {
                        AgentToolsAction.NavigateBack -> onPop()
                        AgentToolsAction.OpenBrowser -> openConversationBrowser()
                        AgentToolsAction.OpenWebToolsSettings -> onPush(AppRoute.WebToolsSettings)
                        AgentToolsAction.OpenImageGenSettings -> onPush(AppRoute.ImageGenSettings)
                        AgentToolsAction.OpenEnhancements -> onPush(AppRoute.SystemEnhance)
                        AgentToolsAction.OpenPermissions -> onPush(AppRoute.Permissions)
                    }
                },
            )
        }
        secondaryEntry<AppRoute.WebToolsSettings>(swipeDismiss, showTopBarBackButton) {
            WebToolsSettingsScreen(onBack = onPop)
        }
        secondaryEntry<AppRoute.ImageGenSettings>(swipeDismiss, showTopBarBackButton) {
            ImageGenSettingsScreen(
                onBack = onPop,
                onOpenGallery = { onPush(AppRoute.ImageGenGallery) },
            )
        }
        secondaryEntry<AppRoute.ImageGenGallery>(swipeDismiss, showTopBarBackButton) {
            ImageGenGalleryScreen(onBack = onPop)
        }
        secondaryEntry<AppRoute.Subagents>(swipeDismiss, showTopBarBackButton) {
            SubagentSettingsScreen(onBack = onPop)
        }
        secondaryEntry<AppRoute.ConversationTitleSettings>(swipeDismiss, showTopBarBackButton) {
            ConversationTitleSettingsScreen(onBack = onPop)
        }
        secondaryEntry<AppRoute.AssistantOverlaySettings>(swipeDismiss, showTopBarBackButton) {
            AssistantOverlaySettingsScreen(onBack = onPop)
        }
        secondaryEntry<AppRoute.Skills>(swipeDismiss, showTopBarBackButton) {
            LaunchedEffect(Unit) {
                skills.refreshSkills()
            }
            AgentSkillsScreen(
                state = skills.skillsState,
                onAction = { action ->
                    when (action) {
                        AgentSkillsAction.NavigateBack -> onPop()
                        is AgentSkillsAction.ImportZip -> skills.importSkillZip(action.uri)
                        AgentSkillsAction.ConfirmZipReplacement -> skills.confirmSkillZipReplacement()
                        AgentSkillsAction.CancelZipReplacement -> skills.cancelSkillZipReplacement()
                        AgentSkillsAction.DismissNotice -> skills.dismissSkillNotice()
                        is AgentSkillsAction.ToggleSkill -> skills.toggleSkill(action.skillId, action.enabled)
                        is AgentSkillsAction.DeleteSkill -> skills.deleteSkill(action.skillId)
                        is AgentSkillsAction.ReinstallBuiltin -> skills.reinstallBuiltin(action.skillId)
                    }
                },
            )
        }
        secondaryEntry<AppRoute.Characters>(swipeDismiss, showTopBarBackButton) {
            LaunchedEffect(Unit) {
                characterStore.loadLibrary()
            }
            CharacterLibraryScreen(
                characterStore,
                { if (currentRoute() == AppRoute.Characters) onPush(it) },
                onPop,
            )
        }
        secondaryEntry<AppRoute.CharacterDetail>(swipeDismiss, showTopBarBackButton) { route ->
            LaunchedEffect(route.characterId) {
                characterStore.loadDetail(route.characterId)
            }
            CharacterDetailScreen(
                route.characterId,
                characterStore,
                { if (currentRoute() == route) onPush(it) },
                onPop,
            ) { binding, greeting ->
                if (currentRoute() == route) {
                    agentState.startCharacterConversation(binding, greeting)
                    closeConversationPane(animate = false)
                    settingsDetailStack.clear()
                    navigator.popToHome()
                    // 开始新故事直接呈现首页；重置导航呈现态，避免多层退栈扫过角色列表。
                    navigationResetKey++
                }
            }
        }
        secondaryEntry<AppRoute.CharacterEditor>(swipeDismiss, showTopBarBackButton) { route ->
            LaunchedEffect(route.characterId) {
                characterStore.loadEditor(route.characterId)
            }
            CharacterEditorScreen(route.characterId, characterStore, onPop) { id ->
                if (currentRoute() == route) onReplace(AppRoute.CharacterDetail(id))
            }
        }
        secondaryEntry<AppRoute.CharacterPersona>(swipeDismiss, showTopBarBackButton) {
            LaunchedEffect(Unit) {
                characterStore.loadPersona()
            }
            CharacterPersonaScreen(characterStore) {
                if (currentRoute() == AppRoute.CharacterPersona) onPop()
            }
        }
        secondaryEntry<AppRoute.CharacterMemory>(swipeDismiss, showTopBarBackButton) { route ->
            LaunchedEffect(route.characterId) {
                characterStore.loadMemory(route.characterId)
            }
            CharacterMemoryScreen(route.characterId, characterStore, onPop)
        }
        secondaryEntry<AppRoute.Permissions>(swipeDismiss, showTopBarBackButton) {
            LaunchedEffect(Unit) {
                permissionHealth.refreshPermissionHealth()
            }
            PermissionHealthScreen(
                state = permissionHealth.permissionHealthState,
                onAction = { action ->
                    when (action) {
                        PermissionHealthAction.NavigateBack -> onPop()
                        is PermissionHealthAction.OpenItemAction -> {
                            when (action.itemId) {
                                LOCAL_NETWORK_PERMISSION_ITEM_ID -> requestLocalNetworkPermission()
                                "all_files" -> {
                                    val opened = startActivityIfAvailable(
                                        context,
                                        Intent(
                                            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                            Uri.parse("package:${context.packageName}"),
                                        ),
                                    )
                                    if (!opened && !startActivityIfAvailable(
                                            context,
                                            Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
                                        )
                                    ) {
                                        openAppDetailsSettings(context)
                                    }
                                }
                                "exact_alarm" -> {
                                    if (!startActivityIfAvailable(
                                            context,
                                            Intent(
                                                Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                                Uri.parse("package:${context.packageName}"),
                                            ),
                                        )
                                    ) {
                                        openAppDetailsSettings(context)
                                    }
                                }
                                "microphone" -> {
                                    val granted = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                                        PackageManager.PERMISSION_GRANTED
                                    requestOrOpenRuntimePermissions(
                                        arrayOf(Manifest.permission.RECORD_AUDIO),
                                        granted,
                                    )
                                }
                                "calendar" -> {
                                    val granted = io.github.mangi.eta.agent.device.CalendarPermissions.granted(context, true)
                                    requestOrOpenRuntimePermissions(
                                        io.github.mangi.eta.agent.device.CalendarPermissions.requested,
                                        granted,
                                    )
                                }
                                "notification_policy" -> context.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                                "accessibility" -> {
                                    runCatching {
                                        context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                                    }
                                }
                                "overlay" -> {
                                    runCatching {
                                        context.startActivity(
                                            Intent(
                                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                                Uri.parse("package:${context.packageName}")
                                            )
                                        )
                                    }
                                }
                                "background" -> {
                                    if (RootAccess.isGranted && Build.MANUFACTURER.lowercase() in setOf("oppo", "realme", "oneplus")) {
                                        uiScope.launch(Dispatchers.IO) {
                                            val title = shellQuote(resources.getString(R.string.app_name))
                                            val pkgName = shellQuote(context.packageName)
                                            BoundedRootCommandExecutor(AndroidAgentLogger).use {
                                                it.execute(
                                                    "am start --user current -n " +
                                                        "com.oplus.battery/com.oplus.powermanager.fuelgaue.PowerControlActivity " +
                                                        "--es title $title --es pkgName $pkgName --es drainType APP",
                                                )
                                            }
                                        }
                                    } else {
                                        runCatching {
                                            context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                                        }
                                    }
                                }
                                "app_list" -> {
                                    runCatching {
                                        context.startActivity(
                                            Intent(
                                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                                Uri.parse("package:${context.packageName}")
                                            )
                                        )
                                    }
                                }
                                "location" -> {
                                    when (DeviceLocationProvider.accessState(context)) {
                                        DeviceLocationProvider.AccessState.DENIED -> {
                                            requestOrOpenRuntimePermissions(
                                                arrayOf(
                                                    Manifest.permission.ACCESS_COARSE_LOCATION,
                                                    Manifest.permission.ACCESS_FINE_LOCATION,
                                                ),
                                                false,
                                            )
                                        }
                                        DeviceLocationProvider.AccessState.FOREGROUND_ONLY -> {
                                            runCatching {
                                                context.startActivity(
                                                    Intent(
                                                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                                        Uri.parse("package:${context.packageName}")
                                                    )
                                                )
                                            }
                                        }
                                        DeviceLocationProvider.AccessState.DISABLED -> {
                                            runCatching {
                                                context.startActivity(
                                                    Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                                                )
                                            }
                                        }
                                        DeviceLocationProvider.AccessState.AVAILABLE -> {
                                            permissionHealth.refreshPermissionHealth()
                                        }
                                    }
                                }
                                "notification_history" -> {
                                    runCatching {
                                        context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                                    }
                                }
                                "usage_access" -> {
                                    runCatching {
                                        context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                                    }
                                }
                                "notifications" -> {
                                    context.startActivity(
                                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                                    )
                                }
                                "root" -> onPush(AppRoute.SystemEnhance)
                            }
                        }
                    }
                },
            )
        }
        secondaryEntry<AppRoute.SystemEnhance>(swipeDismiss, showTopBarBackButton) {
            SystemEnhanceScreen(
                onAction = { action ->
                    when (action) {
                        AgentSystemEnhanceAction.NavigateBack -> onPop()
                        AgentSystemEnhanceAction.RequestRoot -> { RootAccess.request(context) }
                        AgentSystemEnhanceAction.RefreshRoot -> { RootAccess.refresh(context) }
                    }
                },
            )
        }
        secondaryEntry<AppRoute.SpeechSettings>(swipeDismiss, showTopBarBackButton) {
            SpeechSettingsScreen(
                onBack = onPop,
                onNavigate = onPush,
            )
        }
        secondaryEntry<AppRoute.SpeechRecognition>(swipeDismiss, showTopBarBackButton) {
            SpeechRecognitionScreen(
                onBack = onPop,
                onOpenOss = { onPush(AppRoute.SpeechOss) },
            )
        }
        secondaryEntry<AppRoute.SpeechSynthesis>(swipeDismiss, showTopBarBackButton) {
            SpeechSynthesisScreen(onBack = onPop)
        }
        secondaryEntry<AppRoute.SpeechOss>(swipeDismiss, showTopBarBackButton) {
            SpeechOssScreen(onBack = onPop)
        }
        secondaryEntry<AppRoute.AppearanceSettings>(swipeDismiss, showTopBarBackButton) {
            AppearanceSettingsScreen(onBack = onPop)
        }
        secondaryEntry<AppRoute.DataBackup>(swipeDismiss, showTopBarBackButton) {
            DataBackupScreen(
                context = context,
                onBack = onPop,
                onExport = agentState::exportBackup,
                onImport = agentState::importBackup,
            )
        }
        secondaryEntry<AppRoute.Memory>(swipeDismiss, showTopBarBackButton) {
            LaunchedEffect(Unit) {
                memory.refreshMemory()
            }
            AgentMemoryScreen(
                state = memory.memoryState,
                onAction = { action ->
                    when (action) {
                        AgentMemoryAction.NavigateBack -> onPop()
                        is AgentMemoryAction.ToggleEnabled -> memory.setMemoryEnabled(action.enabled)
                        is AgentMemoryAction.DraftChanged -> memory.updateMemoryDraft(action.content)
                        AgentMemoryAction.Save -> memory.saveMemory()
                        AgentMemoryAction.Clear -> memory.clearMemory()
                        AgentMemoryAction.DismissNotice -> memory.dismissMemoryNotice()
                    }
                },
            )
        }
        secondaryEntry<AppRoute.LinuxEnvironment>(swipeDismiss, showTopBarBackButton) {
            LinuxEnvironmentScreen(
                context = context,
                onNavigate = onPush,
                onBack = onPop,
            )
        }
        secondaryEntry<AppRoute.LocalMagpie>(swipeDismiss, showTopBarBackButton) {
            LocalMagpieScreen(
                context = context,
                onNavigate = onPush,
                onBack = onPop,
            )
        }
        secondaryEntry<AppRoute.SharedFolders>(swipeDismiss, showTopBarBackButton) {
            SharedFoldersScreen(
                context = context,
                onBack = onPop,
            )
        }
        secondaryEntry<AppRoute.LinuxFiles>(swipeDismiss, showTopBarBackButton) { route ->
            LinuxFilesScreen(
                context = context,
                distribution = route.distribution,
                onBack = onPop,
            )
        }
        secondaryEntry<AppRoute.ModelProviders>(swipeDismiss, showTopBarBackButton) {
            ModelProviderListScreen(
                onNavigate = onPush,
                onBack = onPop,
            )
        }
        secondaryEntry<AppRoute.CommunityCatalog>(swipeDismiss, showTopBarBackButton) {
            CommunityCatalogScreen(
                store = communityCatalogStore,
                onNavigate = onPush,
                onBack = onPop,
            )
        }
        secondaryEntry<AppRoute.CommunityCatalogProvider>(swipeDismiss, showTopBarBackButton) { route ->
            CommunityCatalogProviderScreen(
                catalogId = route.catalogId,
                store = communityCatalogStore,
                onImported = { providerId -> onReplace(AppRoute.ModelProviderDetail(providerId)) },
                onBack = onPop,
            )
        }
        secondaryEntry<AppRoute.McpServers>(swipeDismiss, showTopBarBackButton) {
            McpServersScreen(
                onNavigate = onPush,
                onBack = onPop,
            )
        }
        secondaryEntry<AppRoute.McpServerHost>(swipeDismiss, showTopBarBackButton) {
            McpServerHostScreen(
                onNavigate = onPush,
                onBack = onPop,
            )
        }
        secondaryEntry<AppRoute.McpServerCalls>(swipeDismiss, showTopBarBackButton) {
            McpServerCallsScreen(onBack = onPop)
        }
        secondaryEntry<AppRoute.McpServerDetail>(swipeDismiss, showTopBarBackButton) { route ->
            McpServerDetailScreen(
                serverId = route.serverId,
                onBack = onPop,
            )
        }
        secondaryEntry<AppRoute.ScheduledTasks>(swipeDismiss, showTopBarBackButton) {
            ScheduledTasksScreen(
                onNavigate = onPush,
                onBack = onPop,
            )
        }
        secondaryEntry<AppRoute.ScheduledTaskDetail>(swipeDismiss, showTopBarBackButton) { route ->
            ScheduledTaskDetailScreen(
                taskId = route.taskId,
                onNavigate = onPush,
                onOpenRun = { run, task, isLive ->
                    val archiveKey = run.archiveConversationKey?.takeIf { it.isNotBlank() }
                        ?: return@ScheduledTaskDetailScreen
                    uiScope.launch {
                        val opened = agentState.openScheduledTaskRun(
                            runId = run.id,
                            archiveConversationKey = archiveKey,
                            taskTitle = task.name,
                            taskPrompt = task.prompt,
                            isRunning = isLive,
                        )
                        if (opened) {
                            focusManager.clearFocus()
                            closeConversationPane(animate = false)
                            settingsDetailStack.clear()
                            navigator.popToHome()
                            navigationResetKey++
                        } else {
                            Toast.makeText(
                                context,
                                resources.getString(R.string.ui_misc_scheduled_run_no_conversation),
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    }
                },
                onBack = onPop,
            )
        }
        secondaryEntry<AppRoute.ScheduledTaskEditor>(swipeDismiss, showTopBarBackButton) { route ->
            ScheduledTaskEditorScreen(
                taskId = route.taskId,
                presetId = route.presetId,
                onSaved = { savedId ->
                    if (route.taskId.isNullOrBlank()) {
                        onReplace(AppRoute.ScheduledTaskDetail(savedId))
                    } else {
                        onPop()
                    }
                },
                onBack = onPop,
            )
        }
        secondaryEntry<AppRoute.ModelProviderDetail>(swipeDismiss, showTopBarBackButton) { route ->
            ModelProviderDetailScreen(
                providerId = route.providerId,
                onNavigate = onPush,
                onBack = onPop,
            )
        }
        secondaryEntry<AppRoute.ModelProviderNew>(swipeDismiss, showTopBarBackButton) { route ->
            ModelProviderDetailScreen(
                newType = route.providerType,
                onNavigate = onPush,
                onBack = onPop,
            )
        }
        secondaryEntry<AppRoute.ModelEditor>(swipeDismiss, showTopBarBackButton) { route ->
            ProviderModelEditScreen(
                providerId = route.providerId,
                modelId = route.modelId,
                onBack = onPop,
            )
        }
    }

    val swipeBackDirection = if (LocalLayoutDirection.current == LayoutDirection.Rtl) {
        NavSwipeDirection.RightToLeft
    } else {
        NavSwipeDirection.LeftToRight
    }
    ChatImagePreviewHost {
        val previewer = LocalChatImagePreviewer.current
        LaunchedEffect(previewer, navigationResetKey) {
            snapshotFlow { backStack.lastOrNull() to settingsDetailStack.lastOrNull() }.collect {
                if (previewer?.request != null) {
                    previewer.closeImmediately()
                }
            }
        }
        key(navigationResetKey) {
            val activeSwipeDismiss = LocalAppearanceSettings.current.swipeDismissEnabled
                .let { enabled -> swipeBackDirection.takeIf { enabled } }
            val systemCornerRadius = rememberNavSystemCornerRadius()
            val rootNavTransition = if (suppressNavTransition) InstantNavTransition else RootOpaqueSlideTransition
            val rootNavEffects = if (suppressNavTransition) {
                NavDisplayEffects.None
            } else {
                NavDisplayEffects(
                    cornerClipRadius = systemCornerRadius,
                    backdropColor = MiuixTheme.colorScheme.surface,
                )
            }
            val settingsEntrySwipeDismiss = if (isSettingsDualPane && settingsDetailStack.size > 1) {
                NavSwipeDirection.None
            } else {
                activeSwipeDismiss
            }
            NavDisplay(
                backStack = backStack,
                onBack = { popRoute() },
                transition = rootNavTransition,
                effects = rootNavEffects,
            ) {
                    val handleChatAction: (AgentHomeAction) -> Unit = { action ->
                        when (action) {
                            is AgentHomeAction.ReasoningEffortChanged ->
                                agentState.updateReasoningEffort(action.effort)
                            AgentHomeAction.CompactContext -> agentState.compactCurrentContext()
                            AgentHomeAction.LoadEarlierMessages -> agentState.loadEarlierMessages()
                            is AgentHomeAction.HistoryViewportChanged -> agentState.updateHistoryViewport(action.atLatest)
                            AgentHomeAction.RetryConversationLoad -> agentState.retryConversationLoad()
                            is AgentHomeAction.ModelSelected -> agentState.selectModel(action.modelId)
                            is AgentHomeAction.SubmitMessage -> { requestExecutionNotifications(); agentState.sendCurrentMessage(action.text) }
                            is AgentHomeAction.InterruptAndSubmitMessage -> { requestExecutionNotifications(); agentState.interruptAndSendCurrentMessage(action.text) }
                            is AgentHomeAction.SteerQueuedMessage -> { requestExecutionNotifications(); agentState.steerQueuedMessage(action.id) }
                            is AgentHomeAction.RecallQueuedMessage -> agentState.recallQueuedMessage(action.id, action.currentDraftText)
                            is AgentHomeAction.RemoveQueuedMessage -> agentState.removeQueuedMessage(action.id)
                            AgentHomeAction.StopRun -> agentState.stopCurrentRun()
                            is AgentHomeAction.ImageAttached -> agentState.attachImage(action.uri)
                            is AgentHomeAction.RemoveImage -> agentState.removePendingImage(action.id)
                            is AgentHomeAction.FilesAttached -> agentState.attachFiles(action.uris)
                            is AgentHomeAction.FolderAttached -> agentState.attachFolder(action.uri)
                            is AgentHomeAction.FilePathAttached -> agentState.attachFilePath(action.path)
                            is AgentHomeAction.RemoveFileReference ->
                                agentState.removePendingFileReference(action.id)
                            is AgentHomeAction.EditMessage -> agentState.beginMessageEdit(action.id)
                            AgentHomeAction.CancelMessageEdit -> agentState.cancelMessageEdit()
                            is AgentHomeAction.DeleteMessage -> {
                                agentState.messageRevisionImpact(action.id)?.let { impact ->
                                    messageDeleteTarget = MessageMutationTarget(action.id, impact.laterTurnCount)
                                }
                            }
                            is AgentHomeAction.RegenerateMessage -> {
                                val impact = agentState.messageRevisionImpact(action.id)
                                val isRoleplayRewrite = agentState.homeState.roleplay != null &&
                                    agentState.homeState.messages.any { it.id == action.id && it is AgentMessageUi }
                                if (isRoleplayRewrite || impact?.laterTurnCount == 0) {
                                    agentState.regenerateMessage(action.id)
                                } else if (impact != null) {
                                    messageRegenerateTarget = MessageMutationTarget(action.id, impact.laterTurnCount)
                                }
                            }
                            is AgentHomeAction.BranchConversation ->
                                agentState.branchConversation(action.conversationId, action.messageId)
                            is AgentHomeAction.SelectReplyCandidate -> agentState.selectReplyCandidate(action.id, action.index)
                            AgentHomeAction.OpenTools -> pushRoute(AppRoute.Tools)
                            AgentHomeAction.OpenSkills -> pushRoute(AppRoute.Skills)
                            AgentHomeAction.OpenPermissions -> pushRoute(AppRoute.Permissions)
                            AgentHomeAction.OpenSystemEnhance -> pushRoute(AppRoute.SystemEnhance)
                            AgentHomeAction.OpenSettings -> pushRoute(AppRoute.Settings)
                            AgentHomeAction.OpenBrowser -> openConversationBrowser()
                            AgentHomeAction.ExpandRunTrace -> Unit
                        }
                    }
                    entry<AppRoute.Home>(swipeDismiss = activeSwipeDismiss) {
                        HomeChatTheme {
                            RoutedShell(route = AppRoute.Home, applyShellPadding = false) { shellPadding ->
                                val activeProject = agentState.currentConversationProject
                                val isBlankProjectDraft = activeProject != null &&
                                    agentState.homeState.messages.isEmpty() &&
                                    !agentState.homeState.hasEarlierMessages
                                // 平板常驻侧栏与聊天舞台并排同时可交互，不能复用窄屏模态抽屉状态抑制聊天区输入法避让。
                                AgentHomeScreen(
                                    state = agentState.homeState,
                                    modelPickerState = agentState.modelPickerState,
                                    isBranching = agentState.isBranchingCurrentConversation,
                                    conversationKey = agentState.conversationPaneState.selectedConversationId,
                                    topInset = shellPadding.calculateTopPadding(),
                                    onAction = handleChatAction,
                                    isLoadingConversation = agentState.isLoadingConversation,
                                    conversationLoadFailed = agentState.conversationLoadFailed,
                                    historyLoadState = agentState.historyLoadState,
                                    isDrawerOpen = !isHomeDockedMode &&
                                        (conversationPaneController.isOpen || conversationPaneController.isRevealed),
                                    onBrowserCompanionVisibilityChanged = { visible ->
                                        // 840–1180dp 宽屏打开伴随浏览器时自动礼让折叠左侧会话栏，避免三栏过度挤压聊天区。
                                        if (visible && isHomeDockedMode && windowWidthDp < 1180.dp) {
                                            dockedPaneExpanded = false
                                        }
                                    },
                                    emptyContent = activeProject?.let { project ->
                                        { emptyModifier ->
                                            ProjectEmptyChatState(
                                                project = project,
                                                onEditProject = {
                                                    projectEditorRequest = ProjectEditorRequest(
                                                        editingProject = project,
                                                        openAfterCreate = false,
                                                    )
                                                },
                                                onOpenWorkspaceFiles = { pushRoute(AppRoute.Workspace) },
                                                onOpenTerminal = { openTerminal(project) },
                                                modifier = emptyModifier,
                                            )
                                        }
                                    },
                                    inputPlaceholderOverride = if (isBlankProjectDraft) {
                                        stringResource(R.string.project_hub_input_placeholder, activeProject.name)
                                    } else null,
                                )
                            }
                        }
                    }
                    entry<AppRoute.Browser> { route ->
                        // 保留已保存路由的恢复入口；新打开操作直接进入原生浏览器窗口。
                        LaunchedEffect(route) {
                            context.startActivity(AgentBrowserActivity.createIntent(context, route.sessionKey))
                            backStack.remove(route)
                            if (backStack.isEmpty()) backStack.add(AppRoute.Home)
                        }
                    }
                    entry<AppRoute.Terminal>(swipeDismiss = activeSwipeDismiss) {
                        LaunchedEffect(Unit) { requestExecutionNotifications() }
                        RoutedShell(route = AppRoute.Terminal) {
                            TerminalEntryScreen(
                                terminalStore = appViewModel.terminalStore,
                                consoleStore = appViewModel.consoleStore,
                                onOpenEnvironment = { pushRoute(AppRoute.LinuxEnvironment) },
                            )
                        }
                    }
                    entry<AppRoute.Workspace>(swipeDismiss = activeSwipeDismiss) {
                        WorkspaceScreen(onBack = ::popRoute)
                    }
                    entry<AppRoute.Settings>(swipeDismiss = settingsEntrySwipeDismiss) {
                        // 待设置页退栈转场彻底卸载后再清空右栏栈，避免滑出动画期间闪回占位态。
                        DisposableEffect(Unit) {
                            onDispose {
                                if (AppRoute.Settings !in backStack) {
                                    settingsDetailStack.clear()
                                }
                            }
                        }
                        val navigateFromSettings: (AppRoute) -> Unit = { route ->
                            if (isSettingsDualPane && route.isSettingsDetailRoute()) {
                                if (settingsDetailStack.size != 1 || settingsDetailStack.firstOrNull() != route) {
                                    suppressDetailTransition = true
                                    settingsDetailStack.clear()
                                    settingsDetailStack.add(route)
                                }
                            } else {
                                pushRoute(route)
                            }
                        }
                        if (isSettingsDualPane) {
                            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                                val paneSafeInsets = rememberHorizontalSafeInsets()
                                val availableWidth = (maxWidth - paneSafeInsets.start - paneSafeInsets.end)
                                    .coerceAtLeast(0.dp)
                                val masterPaneWidth = calculateDualPaneMasterWidth(availableWidth) + paneSafeInsets.start
                                val activeDetailDepth = settingsDetailStack.size
                                val activeDetailRoute = settingsDetailStack.lastOrNull() as? AppRoute
                                Row(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(MiuixTheme.colorScheme.surface),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .width(masterPaneWidth)
                                            .fillMaxHeight()
                                            .clipToBounds(),
                                    ) {
                                        CompositionLocalProvider(
                                            LocalHorizontalCutoutSides provides WindowInsetsSides.Start,
                                            LocalShowTopBarBackButton provides true,
                                        ) {
                                            SettingsScreen(
                                                context = context,
                                                selectedRoute = activeDetailRoute,
                                                onNavigate = navigateFromSettings,
                                                onBack = ::popRoute,
                                            )
                                        }
                                    }
                                    Box(
                                        modifier = Modifier
                                            .width(DualPaneDividerWidth)
                                            .fillMaxHeight()
                                            .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
                                    )
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .fillMaxHeight()
                                            .clipToBounds(),
                                    ) {
                                        CompositionLocalProvider(
                                            LocalHorizontalCutoutSides provides WindowInsetsSides.End,
                                            LocalShowTopBarBackButton provides (activeDetailDepth > 1),
                                        ) {
                                            if (settingsDetailStack.isEmpty()) {
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxSize()
                                                        .horizontalCutoutPadding(),
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    Text(
                                                        text = stringResource(R.string.settings_select_item_hint),
                                                        style = MiuixTheme.textStyles.body2,
                                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                                    )
                                                }
                                            } else {
                                                val detailTransition = if (suppressDetailTransition) {
                                                    InstantNavTransition
                                                } else {
                                                    NavTransitions.MiuixDefault
                                                }
                                                val detailEffects = if (suppressDetailTransition) {
                                                    NavDisplayEffects.None
                                                } else {
                                                    NavDisplayEffects(cornerClipRadius = 0.dp)
                                                }
                                                val detailSwipeDismiss = if (activeDetailDepth > 1) {
                                                    activeSwipeDismiss
                                                } else {
                                                    NavSwipeDirection.None
                                                }
                                                val onDetailPush: (AppRoute) -> Unit = { target ->
                                                    if (target.isSettingsDetailRoute()) {
                                                        suppressDetailTransition = false
                                                        detailNavigator.push(target)
                                                    } else {
                                                        pushRoute(target)
                                                    }
                                                }
                                                val onDetailPop: () -> Unit = {
                                                    suppressDetailTransition = false
                                                    if (!detailNavigator.pop()) {
                                                        popRoute()
                                                    }
                                                }
                                                val onDetailReplace: (AppRoute) -> Unit = { target ->
                                                    if (target.isSettingsDetailRoute()) {
                                                        suppressDetailTransition = false
                                                        detailNavigator.replace(target)
                                                    } else {
                                                        suppressNavTransition = false
                                                        navigator.replace(target)
                                                    }
                                                }
                                                NavDisplay(
                                                    backStack = settingsDetailStack,
                                                    onBack = onDetailPop,
                                                    transition = detailTransition,
                                                    effects = detailEffects,
                                                ) {
                                                    registerSecondaryEntries(
                                                        swipeDismiss = detailSwipeDismiss,
                                                        currentRoute = detailNavigator::current,
                                                        onPush = onDetailPush,
                                                        onPop = onDetailPop,
                                                        onReplace = onDetailReplace,
                                                        // 按具体路由层级决定返回按钮，避免三级页推入/退出动画中根详情页顶栏跳变。
                                                        showTopBarBackButton = { route ->
                                                            settingsDetailStack.firstOrNull() != route
                                                        },
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            SettingsScreen(
                                context = context,
                                onNavigate = navigateFromSettings,
                                onBack = ::popRoute,
                            )
                        }
                    }
                    registerSecondaryEntries(
                        swipeDismiss = activeSwipeDismiss,
                        currentRoute = navigator::current,
                        onPush = { route -> pushRoute(route) },
                        onPop = ::popRoute,
                        onReplace = { route ->
                            suppressNavTransition = false
                            navigator.replace(route)
                        },
                    )
            }
        }
    }

    val sceneBackdrop = currentGlassOverlayBackdrop()
    var retainedNotice by remember { mutableStateOf<String?>(null) }
    characterStore.notice?.let { retainedNotice = it }
    GlassDialog(
        show = characterStore.notice != null,
        backdrop = sceneBackdrop,
        title = stringResource(R.string.conversation_dock_characters),
        summary = retainedNotice,
        onDismissRequest = characterStore::dismissNotice,
        onDismissFinished = { if (characterStore.notice == null) retainedNotice = null },
    ) {
        GlassDialogButton(
            onClick = characterStore::dismissNotice,
            role = GlassDialogButtonRole.Normal,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = stringResource(R.string.ui_misc_got_it),
                style = MiuixTheme.textStyles.button,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }

    var retainedRename by remember { mutableStateOf<ConversationSummaryUi?>(null) }
    conversationRenameTarget?.let { retainedRename = it }
    val renameInputState = remember(retainedRename?.id) {
        TextFieldState(retainedRename?.title.orEmpty())
    }
    GlassDialog(
        show = conversationRenameTarget != null,
        backdrop = sceneBackdrop,
        title = stringResource(R.string.conversation_rename_title),
        onDismissRequest = { conversationRenameTarget = null },
        onDismissFinished = { if (conversationRenameTarget == null) retainedRename = null },
    ) {
        Column {
            GlassTextField(
                state = renameInputState,
                lineLimits = TextFieldLineLimits.SingleLine,
                label = stringResource(R.string.conversation_rename_hint),
                modifier = Modifier.fillMaxWidth(),
            )
            DialogActions(
                confirmText = stringResource(R.string.action_save),
                confirmEnabled = renameInputState.text.isNotBlank() && retainedRename != null,
                onCancel = { conversationRenameTarget = null },
                onConfirm = {
                    retainedRename?.let { conversation ->
                        agentState.renameConversation(conversation.id, renameInputState.text.toString())
                    }
                    conversationRenameTarget = null
                },
                modifier = Modifier.padding(top = 16.dp),
            )
        }
    }

    var retainedDelete by remember { mutableStateOf<ConversationSummaryUi?>(null) }
    conversationDeleteTarget?.let { retainedDelete = it }
    val deleteMessage = stringResource(
        if (retainedDelete?.isActiveRun == true) {
            R.string.conversation_stop_and_delete_message
        } else {
            R.string.conversation_delete_message
        },
    )
    val deleteConfirmText = stringResource(
        if (retainedDelete?.isActiveRun == true) {
            R.string.conversation_stop_and_delete
        } else {
            R.string.action_delete
        },
    )
    GlassDialog(
        show = conversationDeleteTarget != null,
        backdrop = sceneBackdrop,
        title = stringResource(R.string.conversation_delete_title),
        summary = deleteMessage,
        onDismissRequest = { conversationDeleteTarget = null },
        onDismissFinished = { if (conversationDeleteTarget == null) retainedDelete = null },
    ) {
        DialogActions(
            confirmText = deleteConfirmText,
            destructive = true,
            onCancel = { conversationDeleteTarget = null },
            onConfirm = {
                retainedDelete?.let { conversation ->
                    if ((backStack.lastOrNull() as? AppRoute.Browser)?.sessionKey == conversation.id) {
                        navigator.popToHome()
                    }
                    agentState.deleteConversation(conversation.id)
                }
                conversationDeleteTarget = null
            },
        )
    }

    var retainedBatchDelete by remember { mutableStateOf<BatchConversationDeleteRequest?>(null) }
    conversationBatchDeleteTarget?.let { retainedBatchDelete = it }
    val batchDeleteCount = retainedBatchDelete?.conversations?.size ?: 0
    val batchHasActiveRun = retainedBatchDelete?.conversations?.any { it.isActiveRun } == true
    val batchDeleteSummary = if (batchDeleteCount > 0) {
        pluralStringResource(
            if (batchHasActiveRun) {
                R.plurals.conversation_batch_delete_active_body
            } else {
                R.plurals.conversation_batch_delete_body
            },
            batchDeleteCount,
            batchDeleteCount,
        )
    } else {
        ""
    }
    GlassDialog(
        show = conversationBatchDeleteTarget != null,
        backdrop = sceneBackdrop,
        title = pluralStringResource(
            R.plurals.conversation_batch_delete_title,
            batchDeleteCount.coerceAtLeast(1),
            batchDeleteCount,
        ),
        summary = batchDeleteSummary,
        onDismissRequest = { conversationBatchDeleteTarget = null },
        onDismissFinished = { if (conversationBatchDeleteTarget == null) retainedBatchDelete = null },
    ) {
        DialogActions(
            confirmText = stringResource(
                if (batchHasActiveRun) {
                    R.string.conversation_stop_and_delete
                } else {
                    R.string.action_delete
                },
            ),
            destructive = true,
            onCancel = { conversationBatchDeleteTarget = null },
            onConfirm = {
                retainedBatchDelete?.let { request ->
                    val ids = request.conversations.mapTo(linkedSetOf()) { it.id }
                    if ((backStack.lastOrNull() as? AppRoute.Browser)?.sessionKey in ids) {
                        navigator.popToHome()
                    }
                    agentState.deleteConversations(ids)
                    request.onConfirmed()
                }
                conversationBatchDeleteTarget = null
            },
        )
    }

    var retainedDeleteMessage by remember { mutableStateOf<MessageMutationTarget?>(null) }
    messageDeleteTarget?.let { retainedDeleteMessage = it }
    val deleteMessageSummary = retainedDeleteMessage?.let { target ->
        if (target.laterTurnCount == 0) {
            stringResource(R.string.conversation_delete_message_body)
        } else {
            pluralStringResource(
                R.plurals.conversation_delete_later_turns,
                target.laterTurnCount,
                target.laterTurnCount,
            )
        }
    }
    GlassDialog(
        show = messageDeleteTarget != null,
        backdrop = sceneBackdrop,
        title = stringResource(R.string.conversation_delete_message_title),
        summary = deleteMessageSummary,
        onDismissRequest = { messageDeleteTarget = null },
        onDismissFinished = { if (messageDeleteTarget == null) retainedDeleteMessage = null },
    ) {
        DialogActions(
            confirmText = stringResource(R.string.action_delete),
            destructive = true,
            onCancel = { messageDeleteTarget = null },
            onConfirm = {
                retainedDeleteMessage?.let { target ->
                    agentState.deleteMessageTurn(target.messageId)
                }
                messageDeleteTarget = null
            },
        )
    }

    var retainedRegenerate by remember { mutableStateOf<MessageMutationTarget?>(null) }
    messageRegenerateTarget?.let { retainedRegenerate = it }
    val regenerateSummary = retainedRegenerate?.let { target ->
        if (target.laterTurnCount == 0) {
            stringResource(R.string.conversation_regenerate_current_turn)
        } else {
            pluralStringResource(
                R.plurals.conversation_regenerate_later_turns,
                target.laterTurnCount,
                target.laterTurnCount,
            )
        }
    }
    GlassDialog(
        show = messageRegenerateTarget != null,
        backdrop = sceneBackdrop,
        title = stringResource(R.string.conversation_regenerate_title),
        summary = regenerateSummary,
        onDismissRequest = { messageRegenerateTarget = null },
        onDismissFinished = { if (messageRegenerateTarget == null) retainedRegenerate = null },
    ) {
        DialogActions(
            confirmText = stringResource(R.string.action_regenerate),
            destructive = true,
            onCancel = { messageRegenerateTarget = null },
            onConfirm = {
                retainedRegenerate?.let { target ->
                    agentState.regenerateMessage(target.messageId)
                }
                messageRegenerateTarget = null
            },
        )
    }

    val activeEditor = projectEditorRequest
    ProjectEditorSheet(
        show = activeEditor != null,
        editingProject = activeEditor?.editingProject,
        onDismiss = { projectEditorRequest = null },
        onSave = { draft ->
            val request = projectEditorRequest
            projectEditorRequest = null
            if (request == null) return@ProjectEditorSheet
            val editing = request.editingProject
            if (editing == null) {
                agentState.createProject(
                    name = draft.name,
                    workingDirKind = draft.workingDirKind,
                    workingDirPath = draft.workingDirPath,
                    createDirIfMissing = draft.createDirIfMissing,
                    openAfterCreate = request.openAfterCreate,
                    moveConversationIds = request.moveConversationIdsAfterCreate,
                    onCreated = { created ->
                        if (request.openAfterCreate) {
                            settingsDetailStack.clear()
                            navigator.popToHome()
                            closeConversationPane(animate = false)
                        }
                        if (request.moveConversationIdsAfterCreate.isNotEmpty()) {
                            Toast.makeText(
                                context,
                                resources.getString(R.string.project_moved_toast, created.name),
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                        request.onCompleted()
                    },
                )
            } else {
                agentState.updateProject(
                    project = editing.copy(
                        name = draft.name,
                        workingDirKind = draft.workingDirKind,
                        workingDirPath = draft.workingDirPath,
                    ),
                    createDirIfMissing = draft.createDirIfMissing,
                )
                request.onCompleted()
            }
        },
    )

    val activeMove = moveToProjectRequest
    val moveCurrentProjectId = activeMove?.conversations
        ?.map { it.projectId }
        ?.distinct()
        ?.singleOrNull()
    val moveCanRemove = activeMove?.conversations?.any { it.projectId != null } == true
    MoveToProjectSheet(
        show = activeMove != null,
        projects = agentState.conversationPaneState.projects,
        currentProjectId = moveCurrentProjectId,
        canRemoveFromProject = moveCanRemove,
        onDismiss = { moveToProjectRequest = null },
        onSelectProject = { targetProjectId ->
            val request = moveToProjectRequest
            moveToProjectRequest = null
            if (request == null) return@MoveToProjectSheet
            val ids = request.conversations.map { it.id }
            agentState.moveConversationsToProject(ids, targetProjectId)
            val targetName = agentState.projects.firstOrNull { it.id == targetProjectId }?.name
            if (!targetName.isNullOrBlank()) {
                Toast.makeText(
                    context,
                    resources.getString(R.string.project_moved_toast, targetName),
                    Toast.LENGTH_SHORT,
                ).show()
            }
            request.onCompleted()
        },
        onRemoveFromProject = {
            val request = moveToProjectRequest
            moveToProjectRequest = null
            if (request == null) return@MoveToProjectSheet
            val ids = request.conversations.map { it.id }
            agentState.moveConversationsToProject(ids, null)
            Toast.makeText(
                context,
                resources.getString(R.string.project_removed_toast),
                Toast.LENGTH_SHORT,
            ).show()
            request.onCompleted()
        },
        onCreateProjectAndMove = {
            val request = moveToProjectRequest
            moveToProjectRequest = null
            if (request == null) return@MoveToProjectSheet
            projectEditorRequest = ProjectEditorRequest(
                editingProject = null,
                openAfterCreate = false,
                moveConversationIdsAfterCreate = request.conversations.map { it.id },
                onCompleted = request.onCompleted,
            )
        },
    )

    var retainedProjectDelete by remember { mutableStateOf<Project?>(null) }
    projectDeleteTarget?.let { retainedProjectDelete = it }
    GlassDialog(
        show = projectDeleteTarget != null,
        backdrop = sceneBackdrop,
        title = retainedProjectDelete?.let {
            stringResource(R.string.project_delete_confirm_title, it.name)
        }.orEmpty(),
        summary = stringResource(R.string.project_delete_confirm_message),
        onDismissRequest = { projectDeleteTarget = null },
        onDismissFinished = { if (projectDeleteTarget == null) retainedProjectDelete = null },
    ) {
        DialogActions(
            confirmText = stringResource(R.string.action_delete),
            destructive = true,
            onCancel = { projectDeleteTarget = null },
            onConfirm = {
                retainedProjectDelete?.let { project ->
                    agentState.deleteProject(project.id)
                }
                projectDeleteTarget = null
            },
        )
    }
}

private val CorePermissionAttentionIds = setOf(
    "background",
    "overlay",
    "accessibility",
    "notifications",
)

private fun startActivityIfAvailable(context: Context, intent: Intent): Boolean =
    try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    }

private fun openAppDetailsSettings(context: Context) {
    startActivityIfAvailable(
        context,
        Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${context.packageName}"),
        ),
    )
}

private fun Context.findActivity(): Activity? {
    var current: Context = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}

private data class BatchConversationDeleteRequest(
    val conversations: List<ConversationSummaryUi>,
    val onConfirmed: () -> Unit,
)

private data class ProjectEditorRequest(
    val editingProject: Project?,
    val openAfterCreate: Boolean = true,
    val moveConversationIdsAfterCreate: List<String> = emptyList(),
    val onCompleted: () -> Unit = {},
)

private data class MoveToProjectRequest(
    val conversations: List<ConversationSummaryUi>,
    val onCompleted: () -> Unit,
)

private data class MessageMutationTarget(
    val messageId: String,
    val laterTurnCount: Int,
)

// 保持根路由被覆盖页 alpha 恒为 1f（由 NavDisplayEffects.dimAmount 统一叠加黑幕压暗）：
// 若对含 LayerBackdrop + AGSL 渐进模糊的首页施加 0.9~1.0 alpha，转场结束拆除离屏层会导致深色侧栏颜色/亮度轻微闪跳。
private val RootOpaqueSlideTransition: NavTransition = navGraphicsTransition(opaqueDepth = 1f) { scope ->
    val width = scope.layoutSize.width.toFloat()
    val d = scope.relativeDepth
    val rtl = scope.layoutDirection == LayoutDirection.Rtl
    if (d <= 0f) {
        translationX = ((if (rtl) -1f else 1f) * (-d).coerceIn(0f, 1f) * width).fastRoundToInt().toFloat()
    } else {
        translationX = (if (rtl) 1f else -1f) * d.coerceIn(0f, 1f) * width * 0.25f
    }
}

private val InstantNavTransition: NavTransition = navGraphicsTransition(
    opaqueDepth = 1f,
    dismissDirection = NavSwipeDirection.None,
    motion = NavMotion(
        programmatic = NavSettleSpec.Tween(durationMillis = 0, easing = LinearEasing),
    ),
) {}

private inline fun <reified T : AppRoute> NavEntryBuilder.secondaryEntry(
    swipeDismiss: NavSwipeDirection?,
    noinline showTopBarBackButton: (AppRoute) -> Boolean,
    noinline content: @Composable (T) -> Unit,
) {
    entry<T>(swipeDismiss = swipeDismiss) { route ->
        CompositionLocalProvider(
            LocalShowTopBarBackButton provides showTopBarBackButton(route),
        ) {
            content(route)
        }
    }
}

internal fun AppRoute.isSettingsDetailRoute(): Boolean = when (this) {
    AppRoute.Home,
    is AppRoute.Browser,
    AppRoute.Terminal,
    AppRoute.Workspace,
    AppRoute.Settings,
    -> false

    AppRoute.Tools,
    AppRoute.WebToolsSettings,
    AppRoute.ImageGenSettings,
    AppRoute.ImageGenGallery,
    AppRoute.Skills,
    AppRoute.ScheduledTasks,
    is AppRoute.ScheduledTaskDetail,
    is AppRoute.ScheduledTaskEditor,
    AppRoute.Subagents,
    AppRoute.ConversationTitleSettings,
    AppRoute.AssistantOverlaySettings,
    AppRoute.Characters,
    is AppRoute.CharacterDetail,
    is AppRoute.CharacterEditor,
    AppRoute.CharacterPersona,
    is AppRoute.CharacterMemory,
    AppRoute.Permissions,
    AppRoute.SystemEnhance,
    AppRoute.AppearanceSettings,
    AppRoute.SpeechSettings,
    AppRoute.SpeechRecognition,
    AppRoute.SpeechSynthesis,
    AppRoute.SpeechOss,
    AppRoute.DataBackup,
    AppRoute.Memory,
    AppRoute.LinuxEnvironment,
    AppRoute.LocalMagpie,
    AppRoute.SharedFolders,
    is AppRoute.LinuxFiles,
    AppRoute.ModelProviders,
    AppRoute.CommunityCatalog,
    is AppRoute.CommunityCatalogProvider,
    AppRoute.McpServers,
    is AppRoute.McpServerDetail,
    AppRoute.McpServerHost,
    AppRoute.McpServerCalls,
    is AppRoute.ModelProviderDetail,
    is AppRoute.ModelProviderNew,
    is AppRoute.ModelEditor,
    -> true
}
