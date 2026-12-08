package io.github.mangi.eta.ui.components.pane

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.fastRoundToInt
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import io.github.mangi.eta.R
import io.github.mangi.eta.ui.model.ConversationPaneUiState
import io.github.mangi.eta.ui.model.ConversationSummaryUi
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.glass.GlassPopup
import top.yukonga.miuix.kmp.glass.GlassPopupDefaults
import top.yukonga.miuix.kmp.glass.GlassPopupItem
import top.yukonga.miuix.kmp.glass.GlassTransformPopup
import top.yukonga.miuix.kmp.glass.glassPopupAnchor
import top.yukonga.miuix.kmp.glass.glassPopupAnchorContent
import top.yukonga.miuix.kmp.glass.glassPress
import top.yukonga.miuix.kmp.glass.rememberGlassPopupAnchor
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Bookmark
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.icon.symbol.Download
import top.yukonga.miuix.kmp.icon.symbol.Edit
import top.yukonga.miuix.kmp.icon.symbol.ExpandList
import top.yukonga.miuix.kmp.icon.symbol.More
import top.yukonga.miuix.kmp.icon.symbol.MultiSelect
import top.yukonga.miuix.kmp.icon.symbol.Processor
import top.yukonga.miuix.kmp.icon.symbol.Search
import top.yukonga.miuix.kmp.icon.symbol.Waiting
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import io.github.mangi.eta.ui.components.BarBackdropOverhang
import io.github.mangi.eta.ui.components.rememberSymbolVector
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import io.github.mangi.eta.ui.components.CharacterAvatar
import io.github.mangi.eta.ui.components.TopLayer
import io.github.mangi.eta.ui.components.captureGlassBackdrop
import io.github.mangi.eta.ui.components.color
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.components.label
import io.github.mangi.eta.ui.components.rememberGlassBackdrop
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

@Stable
private class PaneBarInsets {
    var top by mutableStateOf(0.dp)
    var bottom by mutableStateOf(0.dp)
}

@Composable
internal fun ConversationPanePanel(
    state: ConversationPaneUiState,
    width: Dp,
    listState: LazyListState,
    isRevealed: Boolean,
    activeModelLabel: String?,
    hasPermissionAttention: Boolean,
    onSearchChange: (String) -> Unit,
    onNewConversation: () -> Unit,
    onConversationSelected: (String) -> Unit,
    onConversationTogglePin: (ConversationSummaryUi) -> Unit,
    onConversationRename: (ConversationSummaryUi) -> Unit,
    onConversationExport: (ConversationSummaryUi) -> Unit,
    onConversationDelete: (ConversationSummaryUi) -> Unit,
    onConversationsDelete: (List<ConversationSummaryUi>, () -> Unit) -> Unit = { _, _ -> },
    onOpenSettings: () -> Unit,
    onOpenModelProviders: () -> Unit,
    onOpenTools: () -> Unit,
    onOpenSkills: () -> Unit,
    onOpenScheduledTasks: () -> Unit = {},
    onOpenCharacters: () -> Unit,
    onOpenPermissions: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // 兼容上层接口保留的跳转参数；角色、工具与 Skills 统一收口到设置页。
    @Suppress("UNUSED_VARIABLE")
    val unusedEntries = activeModelLabel to (onOpenCharacters to (onOpenTools to onOpenSkills))
    // state.conversations 已由 AgentAppState 按标题、预览与消息内容过滤。
    val query = state.searchQuery.trim()
    val isSearching = query.isNotBlank()
    val groups = remember(state.conversations) { state.conversations.groupForDrawer() }
    val containerColor = conversationPaneContainerColor()
    val paneBackdrop = rememberGlassBackdrop(containerColor)
    val barInsets = remember { PaneBarInsets() }
    val keyboard = LocalSoftwareKeyboardController.current

    var pinnedExpanded by rememberSaveable { mutableStateOf(true) }
    var selectionMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    // 动画值仅通过 lambda 在布局/绘制阶段读取，避免进出多选期间整个 LazyColumn 逐帧重组。
    val selectionProgressState = animateFloatAsState(
        targetValue = if (selectionMode) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.92f, stiffness = 420f),
        label = "PaneSelectionProgress",
    )
    val isSelectionTransitionActive by remember {
        derivedStateOf { selectionMode || selectionProgressState.value > 0.005f }
    }
    val selectionProgressProvider: () -> Float = { selectionProgressState.value }
    val visibleConversationIds = remember(state.conversations) {
        state.conversations.mapTo(linkedSetOf()) { it.id }
    }
    LaunchedEffect(isRevealed) {
        if (!isRevealed && selectionMode) {
            selectionMode = false
        }
    }
    // 等退场弹簧完全落定后再清空已选集合，避免退场首帧触发 Checkbox 内部取消勾选跳变。
    LaunchedEffect(isSelectionTransitionActive) {
        if (!isSelectionTransitionActive && selectedIds.isNotEmpty()) {
            selectedIds = emptySet()
        }
    }
    LaunchedEffect(visibleConversationIds, selectionMode) {
        if (!selectionMode) return@LaunchedEffect
        val kept = selectedIds.intersect(visibleConversationIds)
        if (kept != selectedIds) selectedIds = kept
        if (visibleConversationIds.isEmpty()) {
            selectionMode = false
        }
    }
    val exitSelectionMode: () -> Unit = {
        selectionMode = false
    }
    val allSelected = visibleConversationIds.isNotEmpty() && selectedIds.size == visibleConversationIds.size
    val toggleSelectAll: () -> Unit = {
        selectedIds = if (allSelected) emptySet() else visibleConversationIds
    }
    val requestBatchDelete: () -> Unit = {
        val targets = state.conversations.filter { it.id in selectedIds }
        if (targets.isNotEmpty()) {
            onConversationsDelete(targets, exitSelectionMode)
        }
    }
    val selectionBackState = rememberNavigationEventState(NavigationEventInfo.None)
    NavigationBackHandler(
        state = selectionBackState,
        isBackEnabled = isRevealed && selectionMode,
        onBackCompleted = exitSelectionMode,
    )

    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress) keyboard?.hide()
    }
    val bodyCaptureModifier = if (isRevealed && paneBackdrop != null) {
        Modifier.captureGlassBackdrop(paneBackdrop)
    } else {
        Modifier
    }
    val listScrollModifier = Modifier
        .scrollEndHaptic()
        .overScrollVertical()
    val flingBehavior = androidx.compose.foundation.gestures.ScrollableDefaults.flingBehavior()

    Box(
        modifier = modifier
            .width(width)
            .fillMaxHeight()
            .background(containerColor),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            // 测量顶栏与底栏真实高度（含安全区与 IME），同步给滚动画布的 contentPadding，
            // 并预留超过渐进模糊外延（BarBackdropOverhang）的间距，确保静止在顶/底时不被误模糊。
            Layout(
                modifier = Modifier.fillMaxSize(),
                content = {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(containerColor)
                            .then(bodyCaptureModifier),
                    ) {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier
                                .fillMaxSize()
                                .clipToBounds()
                                .windowInsetsPadding(
                                    WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal),
                                )
                                .then(listScrollModifier),
                            contentPadding = PaddingValues(
                                top = barInsets.top + BarBackdropOverhang + 2.dp,
                                bottom = barInsets.bottom + BarBackdropOverhang + 2.dp,
                            ),
                            verticalArrangement = Arrangement.spacedBy(ConversationPanelMetrics.RowGap),
                            flingBehavior = flingBehavior,
                            overscrollEffect = null,
                        ) {
                            if (!isSearching) {
                                // 多选期间保留快捷入口占位并柔和降权，避免 LazyColumn 首项删插引发滚动锚点跳动。
                                item(key = "pane_shortcuts") {
                                    PaneShortcutsSection(
                                        enabled = !selectionMode,
                                        selectionProgress = selectionProgressProvider,
                                        onOpenModelProviders = onOpenModelProviders,
                                        onOpenScheduledTasks = onOpenScheduledTasks,
                                    )
                                }
                            }

                            if (state.conversations.isEmpty()) {
                                item(key = "pane_empty_conversations") {
                                    EmptyConversations(isSearching = isSearching)
                                }
                            } else {
                                groups.forEachIndexed { groupIndex, group ->
                                    val isPinnedGroup = group.section is ConversationDrawerSection.Pinned
                                    val showGroupItems = !isPinnedGroup || pinnedExpanded || selectionMode
                                    item(key = "section-${group.section}") {
                                        ConversationSectionHeader(
                                            group = group,
                                            isFirstSection = groupIndex == 0,
                                            hasShortcutsAbove = !isSearching,
                                            collapsible = isPinnedGroup && !selectionMode,
                                            expanded = showGroupItems,
                                            onToggleExpand = { pinnedExpanded = !pinnedExpanded },
                                        )
                                    }
                                    if (showGroupItems) {
                                        items(
                                            items = group.items,
                                            key = { it.id },
                                        ) { conversation ->
                                            val isChecked = conversation.id in selectedIds
                                            ConversationHistoryRow(
                                                conversation = conversation,
                                                isCurrentConversation = conversation.id == state.selectedConversationId,
                                                selectionMode = selectionMode,
                                                keepSelectionSlot = isSelectionTransitionActive,
                                                selectionProgress = selectionProgressProvider,
                                                checked = isChecked,
                                                backdrop = paneBackdrop,
                                                onClick = {
                                                    if (selectionMode) {
                                                        selectedIds = if (isChecked) {
                                                            selectedIds - conversation.id
                                                        } else {
                                                            selectedIds + conversation.id
                                                        }
                                                    } else {
                                                        onConversationSelected(conversation.id)
                                                    }
                                                },
                                                onTogglePin = { onConversationTogglePin(conversation) },
                                                onRename = { onConversationRename(conversation) },
                                                onExport = { onConversationExport(conversation) },
                                                onEnterSelectionMode = {
                                                    selectionMode = true
                                                    selectedIds = setOf(conversation.id)
                                                },
                                                onDelete = { onConversationDelete(conversation) },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    ConversationPaneTopBar(
                        containerColor = containerColor,
                        backdrop = paneBackdrop,
                        onNewConversation = onNewConversation,
                        selectionMode = selectionMode,
                        keepBothBarsMounted = isSelectionTransitionActive,
                        selectionProgress = selectionProgressProvider,
                        selectedCount = selectedIds.size,
                        allSelected = allSelected,
                        onCancelSelection = exitSelectionMode,
                        onToggleSelectAll = toggleSelectAll,
                    )
                    ConversationPaneBottomDock(
                        query = state.searchQuery,
                        isRevealed = isRevealed,
                        hasPermissionAttention = hasPermissionAttention,
                        containerColor = containerColor,
                        backdrop = paneBackdrop,
                        onSearchChange = onSearchChange,
                        onOpenPermissions = onOpenPermissions,
                        onOpenSettings = onOpenSettings,
                        selectionMode = selectionMode,
                        keepBothBarsMounted = isSelectionTransitionActive,
                        selectionProgress = selectionProgressProvider,
                        selectedCount = selectedIds.size,
                        onBatchDelete = requestBatchDelete,
                    )
                },
            ) { measurables, constraints ->
                val looseConstraints = constraints.copy(minWidth = 0, minHeight = 0)
                val topBar = measurables[1].measure(looseConstraints)
                val bottomDock = measurables[2].measure(looseConstraints)
                val topDp = topBar.height.toDp()
                val bottomDp = bottomDock.height.toDp()
                if (barInsets.top != topDp) barInsets.top = topDp
                if (barInsets.bottom != bottomDp) barInsets.bottom = bottomDp
                val body = measurables[0].measure(constraints)
                layout(constraints.maxWidth, constraints.maxHeight) {
                    body.placeRelative(0, 0)
                    topBar.placeRelative(0, 0)
                    bottomDock.placeRelative(0, constraints.maxHeight - bottomDock.height)
                }
            }

            // 侧栏物理右侧细微收边，保证浅/深/纯黑模式下与右侧聊天舞台始终保持利落边界。
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .width(0.5.dp)
                    .background(conversationPaneEdgeBorderColor()),
            )
        }
    }
}

private data class PaneShortcutEntry(
    val icon: VariableSymbol,
    val title: String,
    val onClick: () -> Unit,
)

@Composable
private fun PaneShortcutsSection(
    enabled: Boolean,
    selectionProgress: () -> Float,
    onOpenModelProviders: () -> Unit,
    onOpenScheduledTasks: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val entries = listOf(
        PaneShortcutEntry(
            icon = MiuixIcons.Symbol.Processor,
            title = stringResource(R.string.conversation_dock_models),
            onClick = onOpenModelProviders,
        ),
        PaneShortcutEntry(
            icon = MiuixIcons.Symbol.Waiting,
            title = stringResource(R.string.route_scheduled_tasks),
            onClick = onOpenScheduledTasks,
        ),
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ConversationPanelMetrics.PaneHorizontalPadding)
            .graphicsLayer {
                alpha = 1f - 0.58f * selectionProgress()
            },
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        entries.forEach { entry ->
            val interactionSource = remember { MutableInteractionSource() }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(ConversationPanelMetrics.ShortcutRowHeight)
                    .glassPress(interactionSource, enabled = enabled)
                    .squircleSurface(
                        color = Color.Transparent,
                        cornerRadius = ConversationPanelMetrics.RowCornerRadius,
                    )
                    .clickable(
                        interactionSource = interactionSource,
                        indication = null,
                        enabled = enabled,
                        role = Role.Button,
                        onClick = entry.onClick,
                    )
                    .padding(horizontal = ConversationPanelMetrics.RowHorizontalPadding),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    painter = rememberSymbolPainter(entry.icon),
                    contentDescription = null,
                    modifier = Modifier.size(ConversationPanelMetrics.ShortcutIconSize),
                    tint = colors.onSurface.copy(alpha = 0.88f),
                )
                Spacer(Modifier.width(ConversationPanelMetrics.ShortcutIconGap))
                Text(
                    text = entry.title,
                    style = MiuixTheme.textStyles.body1.copy(fontSize = 15.5.sp),
                    fontWeight = FontWeight.Normal,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ConversationSectionHeader(
    group: ConversationDrawerGroup,
    isFirstSection: Boolean,
    hasShortcutsAbove: Boolean,
    collapsible: Boolean = false,
    expanded: Boolean = true,
    onToggleExpand: () -> Unit = {},
) {
    val label = group.localizedLabel()
    val topPadding = when {
        isFirstSection && hasShortcutsAbove -> ConversationPanelMetrics.FirstSectionTopPadding
        isFirstSection -> 4.dp
        else -> ConversationPanelMetrics.SectionTopPadding
    }
    val horizontalInset = ConversationPanelMetrics.PaneHorizontalPadding +
        ConversationPanelMetrics.RowHorizontalPadding
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 0f else -90f,
        animationSpec = spring(dampingRatio = 0.9f, stiffness = 460f),
        label = "PinnedChevronRotation",
    )
    val headerColor = MiuixTheme.colorScheme.onSurfaceVariantSummary

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = horizontalInset,
                top = topPadding,
                end = horizontalInset,
                bottom = ConversationPanelMetrics.SectionBottomPadding,
            )
            .then(
                if (collapsible) {
                    Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClick = onToggleExpand,
                    )
                } else {
                    Modifier
                },
            )
            .semantics { heading() },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote1.copy(fontSize = 13.sp),
            fontWeight = FontWeight.Medium,
            color = headerColor,
        )
        if (collapsible) {
            Spacer(Modifier.width(4.dp))
            Icon(
                painter = rememberSymbolPainter(MiuixIcons.Symbol.ExpandList),
                contentDescription = null,
                modifier = Modifier
                    .size(13.dp)
                    .graphicsLayer { rotationZ = chevronRotation },
                tint = headerColor.copy(alpha = 0.85f),
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ConversationHistoryRow(
    conversation: ConversationSummaryUi,
    isCurrentConversation: Boolean,
    selectionMode: Boolean,
    keepSelectionSlot: Boolean,
    selectionProgress: () -> Float,
    checked: Boolean,
    backdrop: Backdrop?,
    onClick: () -> Unit,
    onTogglePin: () -> Unit,
    onRename: () -> Unit,
    onExport: () -> Unit,
    onEnterSelectionMode: () -> Unit,
    onDelete: () -> Unit,
) {
    var showActionMenu by remember { mutableStateOf(false) }
    var rowBounds by remember { mutableStateOf(Rect.Zero) }
    val hapticFeedback = LocalHapticFeedback.current
    val moreAnchor = rememberGlassPopupAnchor()
    val colors = MiuixTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val selected = !selectionMode && isCurrentConversation

    val targetBackground = when {
        selectionMode && checked -> colors.primary.copy(alpha = if (isDark) 0.16f else 0.085f)
        selected -> if (isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.05f)
        else -> Color.Transparent
    }
    val rowBackground by animateColorAsState(
        targetValue = targetBackground,
        animationSpec = tween(150),
        label = "PaneRowBackground",
    )
    val rowModifier = Modifier.squircleSurface(
        color = rowBackground,
        cornerRadius = ConversationPanelMetrics.RowCornerRadius,
    )

    val titleColor = colors.onSurface
    val summaryColor = colors.onSurfaceVariantSummary
    val accentColor = colors.primary
    val avatarBorderColor = if (isDark) {
        Color.White.copy(alpha = 0.14f)
    } else {
        Color.Black.copy(alpha = 0.08f)
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ConversationPanelMetrics.PaneHorizontalPadding),
    ) {
        // 纵向内边距只放在文本列上，保证 Checkbox(26dp) 与更多按钮(28dp) 进出时行高恒定为 46dp，彻底消除列表抖动。
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = ConversationPanelMetrics.RowMinHeight)
                .onGloballyPositioned { rowBounds = it.boundsInWindow() }
                .then(rowModifier)
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = if (selectionMode) {
                        null
                    } else {
                        {
                            hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                            showActionMenu = true
                        }
                    },
                )
                .padding(
                    start = ConversationPanelMetrics.RowHorizontalPadding,
                    end = if (isCurrentConversation) 8.dp else ConversationPanelMetrics.RowHorizontalPadding,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (keepSelectionSlot) {
                Box(
                    modifier = Modifier.layout { measurable, constraints ->
                        val p = selectionProgress().coerceIn(0f, 1f)
                        val placeable = measurable.measure(constraints.copy(minWidth = 0))
                        val slotWidth = ((placeable.width + 11.dp.roundToPx()) * p).fastRoundToInt()
                        layout(slotWidth, placeable.height) {
                            placeable.placeRelativeWithLayer(0, 0) {
                                alpha = p
                                val scale = 0.72f + 0.28f * p
                                scaleX = scale
                                scaleY = scale
                            }
                        }
                    },
                ) {
                    Checkbox(
                        state = ToggleableState(checked),
                        onClick = null,
                    )
                }
            }

            if (conversation.characterName != null) {
                CharacterAvatar(
                    name = conversation.characterName,
                    avatarPath = conversation.characterAvatarPath,
                    size = ConversationPanelMetrics.CharacterAvatarSize,
                    shape = CircleShape,
                    borderWidth = 0.5.dp,
                    borderColor = avatarBorderColor,
                )
                Spacer(Modifier.width(ConversationPanelMetrics.CharacterAvatarGap))
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = ConversationPanelMetrics.RowVerticalPadding),
            ) {
                val title = conversation.title.ifBlank { conversation.preview }
                Text(
                    text = title,
                    color = titleColor,
                    style = MiuixTheme.textStyles.body1.copy(fontSize = 15.5.sp),
                    fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                // 标题与角色名相同（如尚未发起首轮对话的角色会话）时不再重复第二行。
                conversation.characterName?.takeIf { it != title }?.let { name ->
                    Text(
                        text = name,
                        style = MiuixTheme.textStyles.footnote1.copy(fontSize = 12.sp),
                        color = summaryColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                conversation.runStatus?.let { status ->
                    Text(
                        text = status,
                        style = MiuixTheme.textStyles.footnote1.copy(fontSize = 12.sp),
                        color = accentColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }

            if (conversation.isActiveRun) {
                Box(
                    modifier = Modifier
                        .padding(start = ConversationPanelMetrics.ActiveDotGap)
                        .size(ConversationPanelMetrics.ActiveDotSize)
                        .clip(CircleShape)
                        .background(accentColor),
                )
            }

            if (isCurrentConversation) {
                val moreLabel = stringResource(R.string.action_more)
                Box(
                    modifier = Modifier
                        .then(if (selectionMode) Modifier.clearAndSetSemantics {} else Modifier)
                        .layout { measurable, constraints ->
                            val p = (1f - selectionProgress()).coerceIn(0f, 1f)
                            val placeable = measurable.measure(constraints.copy(minWidth = 0))
                            val slotWidth = ((placeable.width + 4.dp.roundToPx()) * p).fastRoundToInt()
                            layout(slotWidth, placeable.height) {
                                placeable.placeRelativeWithLayer(slotWidth - placeable.width, 0) {
                                    alpha = p
                                    val scale = 0.75f + 0.25f * p
                                    scaleX = scale
                                    scaleY = scale
                                }
                            }
                        }
                        .glassPopupAnchor(
                            anchor = moreAnchor,
                            cornerRadius = 14.dp,
                        )
                        .size(28.dp)
                        .clip(CircleShape)
                        .clickable(
                            enabled = !selectionMode,
                            role = Role.Button,
                            onClickLabel = moreLabel,
                        ) {
                            showActionMenu = true
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = rememberSymbolPainter(MiuixIcons.Symbol.More),
                        contentDescription = moreLabel,
                        modifier = Modifier
                            .size(20.dp)
                            .glassPopupAnchorContent(moreAnchor),
                        tint = summaryColor,
                    )
                }
            }
        }

        val pinText = stringResource(
            if (conversation.isPinned) {
                R.string.action_unpin_conversation
            } else {
                R.string.action_pin_conversation
            },
        )
        val renameText = stringResource(R.string.action_rename)
        val exportText = stringResource(R.string.action_export)
        val multiSelectText = stringResource(R.string.action_multi_select)
        val deleteText = stringResource(R.string.action_delete)
        val overlayBackdrop = currentGlassOverlayBackdrop() ?: backdrop
        val menuContent: @Composable ColumnScope.() -> Unit = {
            GlassPopupItem(
                text = pinText,
                icon = rememberSymbolVector(MiuixIcons.Symbol.Bookmark),
                onClick = {
                    showActionMenu = false
                    onTogglePin()
                },
            )
            GlassPopupItem(
                text = renameText,
                icon = rememberSymbolVector(MiuixIcons.Symbol.Edit),
                onClick = {
                    showActionMenu = false
                    onRename()
                },
            )
            GlassPopupItem(
                text = exportText,
                icon = rememberSymbolVector(MiuixIcons.Symbol.Download),
                onClick = {
                    showActionMenu = false
                    onExport()
                },
            )
            GlassPopupItem(
                text = multiSelectText,
                icon = rememberSymbolVector(MiuixIcons.Symbol.MultiSelect),
                onClick = {
                    showActionMenu = false
                    onEnterSelectionMode()
                },
            )
            HorizontalDivider(
                modifier = Modifier.padding(
                    horizontal = GlassPopupDefaults.DividerPaddingHorizontal,
                    vertical = GlassPopupDefaults.DividerPaddingVertical,
                ),
                thickness = GlassPopupDefaults.DividerThickness,
            )
            GlassPopupItem(
                text = deleteText,
                icon = rememberSymbolVector(MiuixIcons.Symbol.Delete),
                contentColor = MiuixTheme.colorScheme.error,
                onClick = {
                    showActionMenu = false
                    onDelete()
                },
            )
        }
        TopLayer {
            if (selected && !selectionMode) {
                GlassTransformPopup(
                    show = showActionMenu,
                    onDismissRequest = { showActionMenu = false },
                    anchor = moreAnchor,
                    backdrop = overlayBackdrop,
                    anchorContent = {
                        Icon(
                            painter = rememberSymbolPainter(MiuixIcons.Symbol.More),
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                            tint = summaryColor,
                        )
                    },
                    content = menuContent,
                )
            } else {
                GlassPopup(
                    show = showActionMenu && !selectionMode,
                    onDismissRequest = { showActionMenu = false },
                    anchorBounds = rowBounds,
                    backdrop = overlayBackdrop,
                    content = menuContent,
                )
            }
        }
    }
}

@Composable
private fun EmptyConversations(isSearching: Boolean) {
    val primaryTextColor = MiuixTheme.colorScheme.onSurfaceVariantSummary
    val badgeBg = conversationPaneCardColor()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                horizontal = ConversationPanelMetrics.PaneHorizontalPadding + 12.dp,
                vertical = ConversationPanelMetrics.EmptyVerticalPadding,
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .squircleSurface(color = badgeBg, cornerRadius = 14.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (isSearching) {
                Icon(
                    painter = rememberSymbolPainter(MiuixIcons.Symbol.Search),
                    contentDescription = null,
                    modifier = Modifier.size(24.dp),
                    tint = primaryTextColor.copy(alpha = 0.72f),
                )
            } else {
                Icon(
                    imageVector = ConversationPaneIcons.BrandEta,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = primaryTextColor.copy(alpha = 0.72f),
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(
            text = stringResource(
                if (isSearching) R.string.conversation_no_results else R.string.conversation_empty,
            ),
            color = primaryTextColor,
            style = MiuixTheme.textStyles.body2,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
        )
        if (!isSearching) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.conversation_empty_hint),
                color = primaryTextColor.copy(alpha = 0.75f),
                style = MiuixTheme.textStyles.footnote1.copy(fontSize = 12.sp),
                textAlign = TextAlign.Center,
            )
        }
    }
}

private data class ConversationDrawerGroup(
    val section: ConversationDrawerSection,
    val items: List<ConversationSummaryUi>,
)

private sealed interface ConversationDrawerSection {
    data object Pinned : ConversationDrawerSection
    data object History : ConversationDrawerSection
}

@Composable
private fun ConversationDrawerGroup.localizedLabel(): String = when (section) {
    ConversationDrawerSection.Pinned -> stringResource(R.string.conversation_section_pinned)
    ConversationDrawerSection.History -> stringResource(R.string.conversation_section_history)
}

private fun List<ConversationSummaryUi>.groupForDrawer(): List<ConversationDrawerGroup> {
    if (isEmpty()) return emptyList()
    val pinned = filter { it.isPinned }
    val history = filterNot { it.isPinned }
    return buildList {
        if (pinned.isNotEmpty()) {
            add(ConversationDrawerGroup(section = ConversationDrawerSection.Pinned, items = pinned))
        }
        if (history.isNotEmpty()) {
            add(ConversationDrawerGroup(section = ConversationDrawerSection.History, items = history))
        }
    }
}
