package io.github.mangi.eta.ui.components.pane

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.AnchoredDraggableDefaults
import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.anchoredDraggable
import androidx.compose.foundation.gestures.animateTo
import androidx.compose.foundation.gestures.snapTo
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastCoerceIn
import androidx.compose.ui.util.fastRoundToInt
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import io.github.mangi.eta.R
import io.github.mangi.eta.ui.app.LocalHorizontalCutoutSides
import io.github.mangi.eta.ui.app.LocalPlatformDensity
import io.github.mangi.eta.ui.app.LocalTopLayer
import io.github.mangi.eta.ui.layout.DockedConversationPaneMinWidth
import io.github.mangi.eta.ui.model.ConversationPaneUiState
import io.github.mangi.eta.ui.model.ConversationSummaryUi
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.theme.MiuixTheme
import io.github.mangi.eta.ui.components.TopLayerHost
import io.github.mangi.eta.ui.components.TopLayerState
import androidx.compose.runtime.getValue

private object ConversationPaneMetrics {
    val PaneMaxWidth = 340.dp
    val PaneWidthFraction = 0.84f
    val DockedPaneMinWidth = 280.dp
    val DockedPaneMaxWidth = 320.dp
    const val DockedPaneWidthFraction = 0.28f
    val DockedDividerWidth = 1.dp
    const val DockedDividerMaxAlpha = 0.65f
    const val DockedDampingRatio = 0.94f
    const val DockedStiffness = 380f
    const val ChatScrimAlpha = 0.16f
    const val ChatScrimDarkAlpha = 0.34f
    const val SettleDampingRatio = 1f
    const val SettleStiffness = 146f
    const val SettleVisibilityThresholdPx = 0.5f
    const val SettlePositionThresholdFraction = 0.5f
}

@Composable
fun ConversationSidePaneScaffold(
    state: ConversationPaneUiState,
    visible: Boolean,
    backHandlerEnabled: Boolean,
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
    onSearchChange: (String) -> Unit,
    onNewConversation: () -> Unit = {},
    onConversationSelected: (String) -> Unit,
    onConversationTogglePin: (ConversationSummaryUi) -> Unit,
    onConversationRename: (ConversationSummaryUi) -> Unit,
    onConversationExport: (ConversationSummaryUi) -> Unit,
    onConversationDelete: (ConversationSummaryUi) -> Unit,
    onConversationsDelete: (List<ConversationSummaryUi>, () -> Unit) -> Unit = { _, _ -> },
    onCreateProject: () -> Unit = {},
    onProjectNewConversation: (String) -> Unit = {},
    onProjectEdit: (String) -> Unit = {},
    onProjectDelete: (String) -> Unit = {},
    onOpenWorkspaceFiles: () -> Unit = {},
    onOpenTerminal: () -> Unit = {},
    onConversationMoveToProject: (ConversationSummaryUi) -> Unit = {},
    onConversationRemoveFromProject: (ConversationSummaryUi) -> Unit = {},
    onConversationsMoveToProject: (List<ConversationSummaryUi>, () -> Unit) -> Unit = { _, _ -> },
    onOpenSettings: () -> Unit,
    onOpenModelProviders: () -> Unit,
    onOpenTools: () -> Unit,
    onOpenSkills: () -> Unit,
    onOpenScheduledTasks: () -> Unit = {},
    onOpenCharacters: () -> Unit,
    onOpenPermissions: () -> Unit,
    modifier: Modifier = Modifier,
    activeModelLabel: String? = null,
    hasPermissionAttention: Boolean = false,
    dockedExpanded: Boolean = true,
    onToggleDocked: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    // 直接观察当前场景生命周期状态本身，需在进入 CREATED/STOPPED 时仍能收到变更，故不使用 collectAsStateWithLifecycle。
    val sceneLifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val navigationEventState = rememberNavigationEventState(NavigationEventInfo.None)
    val existingTopLayer = LocalTopLayer.current
    val fallbackTopLayer = if (existingTopLayer == null) remember { TopLayerState() } else null
    val activeTopLayer = existingTopLayer ?: fallbackTopLayer!!
    val parentHorizontalCutoutSides = LocalHorizontalCutoutSides.current

    CompositionLocalProvider(LocalTopLayer provides activeTopLayer) {
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val platformDensity = LocalPlatformDensity.current ?: density
        val isDocked = with(platformDensity) { constraints.maxWidth.toDp() } >= DockedConversationPaneMinWidth
        val paneWidth = if (isDocked) {
            (maxWidth * ConversationPaneMetrics.DockedPaneWidthFraction)
                .coerceIn(ConversationPaneMetrics.DockedPaneMinWidth, ConversationPaneMetrics.DockedPaneMaxWidth)
        } else {
            minOf(maxWidth * ConversationPaneMetrics.PaneWidthFraction, ConversationPaneMetrics.PaneMaxWidth)
        }
        val paneWidthPx = with(density) { paneWidth.toPx() }
        // 停靠动画进度仅在布局/绘制阶段逐帧读取；组合层只观察离散展开态，避免聊天树在伸缩期间逐帧重组。
        val dockedProgressState = animateFloatAsState(
            targetValue = if (dockedExpanded) 1f else 0f,
            animationSpec = spring(
                dampingRatio = ConversationPaneMetrics.DockedDampingRatio,
                stiffness = ConversationPaneMetrics.DockedStiffness,
            ),
            label = "DockedConversationPaneProgress",
        )
        val anchors = remember(paneWidthPx) {
            DraggableAnchors {
                ConversationPaneAnchor.Closed at 0f
                ConversationPaneAnchor.Open at paneWidthPx
            }
        }
        val paneDragState = remember {
            AnchoredDraggableState(
                initialValue = if (visible) ConversationPaneAnchor.Open else ConversationPaneAnchor.Closed,
                anchors = anchors,
            )
        }
        val settleAnimation = remember {
            spring<Float>(
                dampingRatio = ConversationPaneMetrics.SettleDampingRatio,
                stiffness = ConversationPaneMetrics.SettleStiffness,
                visibilityThreshold = ConversationPaneMetrics.SettleVisibilityThresholdPx,
            )
        }
        val flingBehavior = AnchoredDraggableDefaults.flingBehavior(
            state = paneDragState,
            positionalThreshold = { distance ->
                distance * ConversationPaneMetrics.SettlePositionThresholdFraction
            },
            animationSpec = settleAnimation,
        )
        val currentVisible by rememberUpdatedState(visible)
        val currentOnOpen by rememberUpdatedState(onOpen)
        val currentOnDismiss by rememberUpdatedState(onDismiss)
        val currentOnToggleDocked by rememberUpdatedState(onToggleDocked)
        val dragInteractions = remember { MutableInteractionSource() }
        val isDragging by dragInteractions.collectIsDraggedAsState()
        val isDrawerRevealed by remember(paneDragState) {
            derivedStateOf {
                val offset = paneDragState.offset
                !offset.isNaN() && offset > 0.5f
            }
        }
        val isDockedRevealed by remember(isDocked, paneWidthPx) {
            derivedStateOf {
                isDocked && (paneWidthPx * dockedProgressState.value.fastCoerceIn(0f, 1f)) > 1f
            }
        }
        val isPanelRevealed = if (isDocked) isDockedRevealed else isDrawerRevealed
        val blockChatForDrawer = !isDocked && isDrawerRevealed
        val panelListState = rememberLazyListState()
        val scope = rememberCoroutineScope()
        val focusManager = LocalFocusManager.current
        val keyboard = LocalSoftwareKeyboardController.current
        val closePane: () -> Unit = {
            if (isDocked) {
                currentOnToggleDocked?.invoke()
            } else {
                focusManager.clearFocus()
                keyboard?.hide()
                if (currentVisible) {
                    currentOnDismiss()
                } else {
                    scope.launch { paneDragState.animateTo(ConversationPaneAnchor.Closed, settleAnimation) }
                }
            }
        }
        LaunchedEffect(isDocked, isDrawerRevealed) {
            if (!isDocked && isDrawerRevealed) {
                focusManager.clearFocus()
                keyboard?.hide()
            }
        }

        SideEffect {
            paneDragState.updateAnchors(anchors)
        }

        LaunchedEffect(isDocked, visible, paneWidthPx) {
            val target = if (visible) ConversationPaneAnchor.Open else ConversationPaneAnchor.Closed
            if (isDocked) {
                // 停靠分栏模式下静默同步抽屉锚点，不清理焦点也不收起输入法，保证旋回窄屏时状态衔接一致。
                if (paneDragState.currentValue != target || paneDragState.settledValue != target) {
                    paneDragState.snapTo(target)
                }
                return@LaunchedEffect
            }
            if (!visible && isDrawerRevealed) {
                focusManager.clearFocus()
                keyboard?.hide()
            }
            if (paneDragState.targetValue != target || paneDragState.settledValue != target) {
                paneDragState.animateTo(target, settleAnimation)
            }
        }

        LaunchedEffect(isDocked, paneDragState) {
            if (isDocked) return@LaunchedEffect
            conversationPaneSettledValues(paneDragState) { isDragging }.collectLatest { settledValue ->
                val settledOpen = settledValue == ConversationPaneAnchor.Open
                if (settledOpen != currentVisible) {
                    if (settledOpen) {
                        currentOnOpen()
                    } else {
                        focusManager.clearFocus()
                        keyboard?.hide()
                        currentOnDismiss()
                    }
                }
            }
        }

        // NavDisplay 的退出条目在转场期间仍会保留组合；仅允许已稳定显示的窄屏抽屉
        // 处理侧栏返回，停靠分栏模式下不拦截系统返回键。
        NavigationBackHandler(
            state = navigationEventState,
            isBackEnabled = blockChatForDrawer &&
                backHandlerEnabled &&
                sceneLifecycleState == Lifecycle.State.RESUMED,
            onBackCompleted = closePane,
        )

        val dividerBaseColor = MiuixTheme.colorScheme.dividerLine
        val chatCanvasColor = MiuixTheme.colorScheme.surface
        val isDark = chatCanvasColor.luminance() < 0.5f
        val contentHorizontalCutoutSides = if (isDockedRevealed) {
            WindowInsetsSides.End
        } else {
            parentHorizontalCutoutSides
        }

        Box(
            modifier = Modifier.fillMaxSize()
                .clipToBounds()
                .background(conversationPaneContainerColor())
                // 仅窄屏抽屉启用全容器横向拖拽；停靠分栏模式放行主舞台内的代码块与表格横向滚动手势。
                .anchoredDraggable(
                    state = paneDragState,
                    reverseDirection = false,
                    orientation = Orientation.Horizontal,
                    enabled = !isDocked && backHandlerEnabled && sceneLifecycleState == Lifecycle.State.RESUMED,
                    flingBehavior = flingBehavior,
                    interactionSource = dragInteractions,
                ),
            contentAlignment = AbsoluteAlignment.TopLeft,
        ) {
            // 窄屏下两个槽位按同一位移推移；平板停靠模式下右侧主舞台随侧栏伸缩实时重测宽度并排重排。
            Layout(
                modifier = Modifier.fillMaxSize(),
                content = {
                    ConversationPanePanel(
                        state = state,
                        width = paneWidth,
                        listState = panelListState,
                        isRevealed = isPanelRevealed,
                        activeModelLabel = activeModelLabel,
                        hasPermissionAttention = hasPermissionAttention,
                        onSearchChange = onSearchChange,
                        onNewConversation = onNewConversation,
                        onConversationSelected = onConversationSelected,
                        onConversationTogglePin = onConversationTogglePin,
                        onConversationRename = onConversationRename,
                        onConversationExport = onConversationExport,
                        onConversationDelete = onConversationDelete,
                        onConversationsDelete = onConversationsDelete,
                        onCreateProject = onCreateProject,
                        onProjectNewConversation = onProjectNewConversation,
                        onProjectEdit = onProjectEdit,
                        onProjectDelete = onProjectDelete,
                        onOpenWorkspaceFiles = onOpenWorkspaceFiles,
                        onOpenTerminal = onOpenTerminal,
                        onConversationMoveToProject = onConversationMoveToProject,
                        onConversationRemoveFromProject = onConversationRemoveFromProject,
                        onConversationsMoveToProject = onConversationsMoveToProject,
                        onOpenSettings = onOpenSettings,
                        onOpenModelProviders = onOpenModelProviders,
                        onOpenTools = onOpenTools,
                        onOpenSkills = onOpenSkills,
                        onOpenScheduledTasks = onOpenScheduledTasks,
                        onOpenCharacters = onOpenCharacters,
                        onOpenPermissions = onOpenPermissions,
                        showEdgeBorder = !isDocked,
                        modifier = Modifier
                            .focusProperties { onEnter = { if (!isPanelRevealed) cancelFocusChange() } }
                            .focusGroup()
                            .then(if (!isPanelRevealed) Modifier.clearAndSetSemantics {} else Modifier),
                    )
                    Box(
                        modifier = Modifier.fillMaxSize()
                            .drawWithContent {
                                drawContent()
                                if (isDocked) {
                                    val progress = dockedProgressState.value.fastCoerceIn(0f, 1f)
                                    val offsetPx = paneWidthPx * progress
                                    if (offsetPx > 1f) {
                                        drawRect(
                                            color = dividerBaseColor.copy(
                                                alpha = ConversationPaneMetrics.DockedDividerMaxAlpha * progress,
                                            ),
                                            topLeft = Offset.Zero,
                                            size = Size(ConversationPaneMetrics.DockedDividerWidth.toPx(), size.height),
                                        )
                                    }
                                } else {
                                    val progress = conversationPaneMotion(paneDragState.offset, paneWidthPx).progress
                                    val scrimAlpha = if (isDark) {
                                        ConversationPaneMetrics.ChatScrimDarkAlpha
                                    } else {
                                        ConversationPaneMetrics.ChatScrimAlpha
                                    }
                                    drawRect(Color.Black, alpha = scrimAlpha * progress)
                                }
                            }
                            .background(chatCanvasColor),
                    ) {
                        Box(
                            modifier = Modifier
                                .focusProperties {
                                    onEnter = { if (blockChatForDrawer) cancelFocusChange() }
                                }
                                .focusGroup()
                                .then(if (blockChatForDrawer) Modifier.clearAndSetSemantics {} else Modifier),
                        ) {
                            CompositionLocalProvider(
                                LocalHorizontalCutoutSides provides contentHorizontalCutoutSides,
                            ) {
                                content()
                            }
                        }
                        if (blockChatForDrawer) {
                            Box(
                                modifier = Modifier.fillMaxSize().clickable(
                                    interactionSource = null,
                                    indication = null,
                                    onClickLabel = stringResource(R.string.action_close),
                                    onClick = closePane,
                                ),
                            )
                        }
                    }
                },
            ) { measurables, constraints ->
                val panelWidthInt = paneWidthPx.fastRoundToInt().coerceAtLeast(1)
                val panel = measurables[0].measure(
                    Constraints.fixed(panelWidthInt, constraints.maxHeight),
                )
                if (isDocked) {
                    val progress = dockedProgressState.value.fastCoerceIn(0f, 1f)
                    val offsetPx = (panelWidthInt * progress).fastRoundToInt().coerceIn(0, constraints.maxWidth)
                    val pageWidth = (constraints.maxWidth - offsetPx).coerceAtLeast(1)
                    val page = measurables[1].measure(
                        Constraints.fixed(pageWidth, constraints.maxHeight),
                    )
                    layout(constraints.maxWidth, constraints.maxHeight) {
                        // 物理左侧固定为会话栏，主舞台从 offsetPx 起按剩余宽度并排重排。
                        panel.placeWithLayer(offsetPx - panel.width, 0)
                        page.placeWithLayer(offsetPx, 0)
                    }
                } else {
                    val page = measurables[1].measure(
                        Constraints.fixed(constraints.maxWidth, constraints.maxHeight),
                    )
                    layout(constraints.maxWidth, constraints.maxHeight) {
                        // 物理左侧是会话区；不随 RTL 改变两个槽位的关系。
                        val motion = conversationPaneMotion(paneDragState.offset, paneWidthPx)
                        val offset = motion.foregroundOffset.fastRoundToInt()
                        panel.placeWithLayer(offset - panel.width, 0)
                        page.placeWithLayer(offset, 0)
                    }
                }
            }
        }
        if (fallbackTopLayer != null) {
            TopLayerHost(fallbackTopLayer)
        }
    }
    }
}
