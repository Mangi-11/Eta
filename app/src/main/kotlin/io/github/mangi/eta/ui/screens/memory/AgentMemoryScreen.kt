package io.github.mangi.eta.ui.screens.memory

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.R
import io.github.mangi.eta.data.mind.MindMarkdownStructuredCodec
import io.github.mangi.eta.data.mind.MindVolume
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.FooterHint
import io.github.mangi.eta.ui.components.PageBottomSpacer
import io.github.mangi.eta.ui.components.PageScaffold
import io.github.mangi.eta.ui.components.PreferenceGroupItem
import io.github.mangi.eta.ui.components.TopLayer
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.components.rememberDraftTextFieldState
import io.github.mangi.eta.ui.components.rememberSymbolVector
import io.github.mangi.eta.ui.layout.MaxPageContentWidth
import io.github.mangi.eta.ui.layout.horizontalCutoutPadding
import io.github.mangi.eta.ui.markdown.ANSWER_LINE_HEIGHT_SP
import io.github.mangi.eta.ui.markdown.MarkdownTone
import io.github.mangi.eta.ui.markdown.StaticMarkdown
import io.github.mangi.eta.ui.markdown.rememberMarkdownStyle
import io.github.mangi.eta.ui.markdown.staticMarkdownDocumentCache
import io.github.mangi.eta.ui.model.AgentMemoryAction
import io.github.mangi.eta.ui.model.AgentMemoryUiState
import io.github.mangi.eta.ui.model.MindBriefSummaryUi
import io.github.mangi.eta.ui.model.MindPulseUiState
import io.github.mangi.eta.ui.model.MindStructuredItemUi
import io.github.mangi.eta.ui.model.MindVolumeUiState
import io.github.mangi.eta.ui.state.AgentMemoryStore
import java.text.NumberFormat
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.rememberTopAppBarState
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassDialogButton
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.glass.GlassDropdownPopup
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.glass.GlassPopupDefaults
import top.yukonga.miuix.kmp.glass.GlassPopupItem
import top.yukonga.miuix.kmp.glass.GlassSegmentedTabRow
import top.yukonga.miuix.kmp.glass.GlassTopAppBarDefaults
import top.yukonga.miuix.kmp.glass.GlassTransformPopup
import top.yukonga.miuix.kmp.glass.glassPopupAnchor
import top.yukonga.miuix.kmp.glass.glassPopupAnchorContent
import top.yukonga.miuix.kmp.glass.rememberGlassPopupAnchor
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.icon.symbol.Copy
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.icon.symbol.Document
import top.yukonga.miuix.kmp.icon.symbol.Edit
import top.yukonga.miuix.kmp.icon.symbol.ListView
import top.yukonga.miuix.kmp.icon.symbol.More
import top.yukonga.miuix.kmp.icon.symbol.Notes
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.icon.symbol.Refresh
import top.yukonga.miuix.kmp.icon.symbol.RotateLeft
import top.yukonga.miuix.kmp.icon.symbol.Tune
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import top.yukonga.miuix.kmp.utils.springAnimateToPage

private val StudioTabsOrder = listOf(
    MindVolume.FOCUS,
    MindVolume.MEMORY,
    MindVolume.RAPPORT,
)

private val FADE_TAG_SUFFIX_REGEX =
    Regex("""\s*[\[【]至\s*([0-9]{2,4}-[0-9]{1,2}(?:-[0-9]{1,2})?)[\]】]\s*$""")

private data class PendingItemEditorRequest(
    val volume: MindVolume,
    val sectionTitle: String,
    val existingItem: MindStructuredItemUi? = null,
)

private data class ActiveItemContextMenu(
    val volume: MindVolume,
    val sectionTitle: String,
    val item: MindStructuredItemUi,
    val anchorBounds: Rect,
)

@Composable
internal fun AgentMemoryScreen(
    state: AgentMemoryUiState,
    onAction: (AgentMemoryAction) -> Unit,
) {
    val coroutineScope = rememberCoroutineScope()
    @Suppress("DEPRECATION")
    val clipboardManager = LocalClipboardManager.current
    val initialTabIndex = remember(state.activeVolume) {
        StudioTabsOrder.indexOf(state.activeVolume).coerceAtLeast(0)
    }
    val pagerState = rememberPagerState(
        initialPage = initialTabIndex,
        pageCount = { StudioTabsOrder.size },
    )
    var animatingToPage by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(state.activeVolume, state.isRawMarkdownMode, state.isLoading) {
        if (state.isLoading || state.isRawMarkdownMode) return@LaunchedEffect
        val targetIndex = StudioTabsOrder.indexOf(state.activeVolume).coerceAtLeast(0)
        if (animatingToPage != targetIndex &&
            pagerState.currentPage != targetIndex &&
            !pagerState.isScrollInProgress
        ) {
            pagerState.scrollToPage(targetIndex)
        }
    }

    val focusListState = rememberLazyListState()
    val memoryListState = rememberLazyListState()
    val rapportListState = rememberLazyListState()
    val focusTopBarState = rememberTopAppBarState()
    val memoryTopBarState = rememberTopAppBarState()
    val rapportTopBarState = rememberTopAppBarState()
    val rawTopBarState = rememberTopAppBarState()
    val currentPage by remember { derivedStateOf { pagerState.currentPage } }
    val activeListState = when (currentPage) {
        0 -> focusListState
        1 -> memoryListState
        else -> rapportListState
    }
    val activeTopBarState = if (state.isRawMarkdownMode) {
        rawTopBarState
    } else {
        when (currentPage) {
            0 -> focusTopBarState
            1 -> memoryTopBarState
            else -> rapportTopBarState
        }
    }
    val scrollBehavior = MiuixScrollBehavior(state = activeTopBarState)
    val isContentScrolled by remember(activeListState, state.isRawMarkdownMode) {
        derivedStateOf { !state.isRawMarkdownMode && activeListState.canScrollBackward }
    }
    val contentUnderTopBar by remember(activeListState, scrollBehavior, state.isRawMarkdownMode) {
        derivedStateOf {
            (!state.isRawMarkdownMode && activeListState.canScrollBackward) ||
                scrollBehavior.state.overscrollOffset < -1f
        }
    }

    val activeVolume = state.activeVolume
    val activeVolumeState = remember(state, activeVolume) {
        resolveVolumeUiState(state, activeVolume)
    }

    var showMoreMenu by remember { mutableStateOf(false) }
    var showClearDialog by remember { mutableStateOf(false) }
    var showHistorySheet by remember { mutableStateOf(false) }
    var showScopeSheet by remember { mutableStateOf(false) }
    var selectedBrief by remember { mutableStateOf<MindBriefSummaryUi?>(null) }
    var itemEditorRequest by remember { mutableStateOf<PendingItemEditorRequest?>(null) }
    var retainedEditorRequest by remember { mutableStateOf<PendingItemEditorRequest?>(null) }
    var editorSessionId by remember { mutableStateOf(0) }
    fun openItemEditor(request: PendingItemEditorRequest) {
        editorSessionId += 1
        retainedEditorRequest = request
        itemEditorRequest = request
    }
    var activeItemMenu by remember { mutableStateOf<ActiveItemContextMenu?>(null) }
    var retainedItemMenu by remember { mutableStateOf<ActiveItemContextMenu?>(null) }
    if (activeItemMenu != null) retainedItemMenu = activeItemMenu
    var pendingForgetTarget by remember { mutableStateOf<Pair<MindVolume, MindStructuredItemUi>?>(null) }
    var retainedNotice by remember { mutableStateOf(state.notice) }
    if (state.notice != null) retainedNotice = state.notice

    // 仅展示当前会话内正在运行或刚刚完成的整理状态，避免冷启动打开页面时旧完成横幅常驻占位。
    val initialCompletedTimestamp = remember {
        (state.pulseState as? MindPulseUiState.Completed)?.timestampMs
    }
    var dismissedCompletedTimestamp by remember {
        mutableStateOf(initialCompletedTimestamp)
    }
    LaunchedEffect(state.pulseState) {
        val current = state.pulseState
        if (current is MindPulseUiState.Completed && current.timestampMs != dismissedCompletedTimestamp) {
            delay(3_500L)
            dismissedCompletedTimestamp = current.timestampMs
        }
    }
    val visiblePulseState = when (val current = state.pulseState) {
        MindPulseUiState.Idle -> null
        is MindPulseUiState.Running -> current
        is MindPulseUiState.Completed -> {
            if (current.timestampMs != dismissedCompletedTimestamp) current else null
        }
    }

    val moreAnchor = rememberGlassPopupAnchor()
    val tabFocusLabel = stringResource(R.string.mind_tab_focus)
    val tabMemoryLabel = stringResource(R.string.mind_tab_memory)
    val tabRapportLabel = stringResource(R.string.mind_tab_rapport)
    val tabTitles = remember(tabFocusLabel, tabMemoryLabel, tabRapportLabel) {
        listOf(tabFocusLabel, tabMemoryLabel, tabRapportLabel)
    }
    val activeVolumeLabel = when (activeVolume) {
        MindVolume.FOCUS -> tabFocusLabel
        MindVolume.MEMORY -> tabMemoryLabel
        MindVolume.RAPPORT -> tabRapportLabel
    }
    val isPulsing = state.pulseState is MindPulseUiState.Running
    val canClear = !state.isLoading && !state.isSaving && activeVolumeState.draft.isNotEmpty()
    val pulseActionLabel = stringResource(R.string.mind_action_pulse_now)

    PageScaffold(
        title = stringResource(R.string.mind_studio_title),
        onBack = { onAction(AgentMemoryAction.NavigateBack) },
        scrollBehavior = scrollBehavior,
        isContentScrolled = isContentScrolled,
        actions = {
            GlassIconButton(
                onClick = {
                    if (!isPulsing && !state.isLoading) {
                        state.callbacks.onTriggerManualPulse()
                    }
                },
                modifier = if (isPulsing || state.isLoading) {
                    Modifier.semantics {
                        contentDescription = pulseActionLabel
                        disabled()
                    }
                } else {
                    Modifier
                },
            ) {
                if (isPulsing) {
                    InfiniteProgressIndicator(size = 20.dp)
                } else {
                    Icon(
                        painter = rememberSymbolPainter(MiuixIcons.Symbol.Refresh),
                        contentDescription = pulseActionLabel,
                        modifier = Modifier.size(28.dp),
                        tint = if (!state.isLoading) {
                            MiuixTheme.colorScheme.onSurface
                        } else {
                            MiuixTheme.colorScheme.disabledOnSecondaryVariant
                        },
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            GlassIconButton(
                onClick = { showMoreMenu = true },
                modifier = Modifier.glassPopupAnchor(
                    anchor = moreAnchor,
                    cornerRadius = GlassTopAppBarDefaults.ButtonSize / 2,
                    floating = true,
                ),
            ) {
                Icon(
                    painter = rememberSymbolPainter(MiuixIcons.Symbol.More),
                    contentDescription = stringResource(R.string.action_more),
                    modifier = Modifier
                        .size(28.dp)
                        .glassPopupAnchorContent(moreAnchor),
                    tint = MiuixTheme.colorScheme.onSurface,
                )
            }
        },
        topBarBottomContent = { backdrop ->
            val fallbackBackdrop = rememberLayerBackdrop()
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                GlassSegmentedTabRow(
                    tabs = tabTitles,
                    selectedIndex = StudioTabsOrder.indexOf(activeVolume).coerceAtLeast(0),
                    onSelect = { index ->
                        val targetVolume = StudioTabsOrder.getOrNull(index) ?: return@GlassSegmentedTabRow
                        state.callbacks.onSelectVolume(targetVolume)
                        if (!state.isRawMarkdownMode) {
                            animatingToPage = index
                            coroutineScope.launch {
                                try {
                                    pagerState.springAnimateToPage(index)
                                } finally {
                                    if (animatingToPage == index) {
                                        animatingToPage = null
                                    }
                                }
                            }
                        }
                    },
                    backdrop = backdrop ?: fallbackBackdrop,
                    surfaceAlpha = if (backdrop != null && contentUnderTopBar) 1f else 0f,
                    modifier = Modifier
                        .widthIn(max = MaxPageContentWidth)
                        .fillMaxWidth()
                        .padding(horizontal = GlassTopAppBarDefaults.HorizontalPadding)
                        .padding(top = 6.dp, bottom = 12.dp),
                )
            }
        },
        overlay = {
            val overlayBackdrop = currentGlassOverlayBackdrop()

            TopLayer {
                GlassTransformPopup(
                    show = showMoreMenu,
                    onDismissRequest = { showMoreMenu = false },
                    anchor = moreAnchor,
                    backdrop = overlayBackdrop,
                    anchorContent = {
                        Icon(
                            painter = rememberSymbolPainter(MiuixIcons.Symbol.More),
                            contentDescription = null,
                            modifier = Modifier.size(28.dp),
                            tint = MiuixTheme.colorScheme.onSurface,
                        )
                    },
                ) {
                    GlassPopupItem(
                        text = stringResource(
                            if (state.isRawMarkdownMode) {
                                R.string.mind_menu_structured_view
                            } else {
                                R.string.mind_menu_raw_markdown
                            },
                        ),
                        icon = rememberSymbolVector(
                            if (state.isRawMarkdownMode) {
                                MiuixIcons.Symbol.ListView
                            } else {
                                MiuixIcons.Symbol.Edit
                            },
                        ),
                        onClick = {
                            showMoreMenu = false
                            state.callbacks.onToggleRawMarkdownMode()
                        },
                    )
                    GlassPopupItem(
                        text = stringResource(R.string.mind_action_history),
                        icon = rememberSymbolVector(MiuixIcons.Symbol.RotateLeft),
                        enabled = !state.isLoading,
                        onClick = {
                            showMoreMenu = false
                            state.callbacks.onRefreshHistory(activeVolume)
                            showHistorySheet = true
                        },
                    )
                    GlassPopupItem(
                        text = stringResource(R.string.mind_menu_scope_settings),
                        icon = rememberSymbolVector(MiuixIcons.Symbol.Tune),
                        onClick = {
                            showMoreMenu = false
                            showScopeSheet = true
                        },
                    )
                    if (canClear) {
                        HorizontalDivider(
                            modifier = Modifier.padding(
                                horizontal = GlassPopupDefaults.DividerPaddingHorizontal,
                                vertical = GlassPopupDefaults.DividerPaddingVertical,
                            ),
                            thickness = GlassPopupDefaults.DividerThickness,
                        )
                        GlassPopupItem(
                            text = stringResource(R.string.mind_menu_clear_volume),
                            icon = rememberSymbolVector(MiuixIcons.Symbol.Delete),
                            contentColor = MiuixTheme.colorScheme.error,
                            onClick = {
                                showMoreMenu = false
                                showClearDialog = true
                            },
                        )
                    }
                }

                val menuTarget = activeItemMenu ?: retainedItemMenu
                if (menuTarget != null && menuTarget.anchorBounds != Rect.Zero) {
                    GlassDropdownPopup(
                        show = activeItemMenu != null,
                        onDismissRequest = { activeItemMenu = null },
                        anchorBounds = menuTarget.anchorBounds,
                        backdrop = overlayBackdrop,
                    ) {
                        GlassPopupItem(
                            text = stringResource(R.string.mind_item_edit_title),
                            icon = rememberSymbolVector(MiuixIcons.Symbol.Edit),
                            onClick = {
                                val target = menuTarget
                                activeItemMenu = null
                                openItemEditor(
                                    PendingItemEditorRequest(
                                        volume = target.volume,
                                        sectionTitle = target.sectionTitle,
                                        existingItem = target.item,
                                    ),
                                )
                            },
                        )
                        GlassPopupItem(
                            text = stringResource(R.string.ui_copy_4edd1d),
                            icon = rememberSymbolVector(MiuixIcons.Symbol.Copy),
                            onClick = {
                                val text = menuTarget.item.text
                                activeItemMenu = null
                                @Suppress("DEPRECATION")
                                clipboardManager.setText(AnnotatedString(text))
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
                            text = stringResource(R.string.mind_item_forget_action),
                            icon = rememberSymbolVector(MiuixIcons.Symbol.Delete),
                            contentColor = MiuixTheme.colorScheme.error,
                            onClick = {
                                val target = menuTarget
                                activeItemMenu = null
                                pendingForgetTarget = target.volume to target.item
                            },
                        )
                    }
                }
            }

            GlassDialog(
                show = showClearDialog,
                backdrop = overlayBackdrop,
                title = stringResource(R.string.mind_clear_volume_title, activeVolumeLabel),
                summary = stringResource(R.string.mind_clear_volume_summary, activeVolume.fileName),
                onDismissRequest = { showClearDialog = false },
            ) {
                DialogActions(
                    confirmText = stringResource(R.string.memory_clear),
                    destructive = true,
                    confirmEnabled = !state.isSaving,
                    onCancel = { showClearDialog = false },
                    onConfirm = {
                        showClearDialog = false
                        onAction(AgentMemoryAction.Clear)
                    },
                )
            }

            val displayEditor = itemEditorRequest ?: retainedEditorRequest
            MindItemEditorDialog(
                show = itemEditorRequest != null,
                sessionKey = editorSessionId,
                title = when {
                    displayEditor == null -> ""
                    displayEditor.existingItem != null -> stringResource(R.string.mind_item_edit_title)
                    else -> stringResource(
                        R.string.mind_item_add_title,
                        localizedSectionTitle(displayEditor.sectionTitle),
                    )
                },
                initialText = displayEditor?.existingItem?.text.orEmpty(),
                backdrop = overlayBackdrop,
                onRequestForget = displayEditor?.existingItem?.let { existing ->
                    {
                        val vol = displayEditor.volume
                        itemEditorRequest = null
                        pendingForgetTarget = vol to existing
                    }
                },
                onDismiss = { itemEditorRequest = null },
                onDismissFinished = { if (itemEditorRequest == null) retainedEditorRequest = null },
                onConfirm = { text ->
                    val req = itemEditorRequest
                    itemEditorRequest = null
                    if (req != null) {
                        if (req.existingItem != null) {
                            state.callbacks.onEditItem(req.volume, req.existingItem, text)
                        } else {
                            state.callbacks.onAddItem(req.volume, req.sectionTitle, text)
                        }
                    }
                },
            )

            MindForgetItemDialog(
                item = pendingForgetTarget?.second,
                backdrop = overlayBackdrop,
                onDismiss = { pendingForgetTarget = null },
                onConfirm = { targetItem ->
                    val volume = pendingForgetTarget?.first ?: activeVolume
                    pendingForgetTarget = null
                    state.callbacks.onForgetItem(volume, targetItem)
                },
            )

            MindConflictDialog(
                show = activeVolumeState.hasConflict,
                volumeLabel = activeVolume.fileName,
                backdrop = overlayBackdrop,
                onKeepDraft = { state.callbacks.onDismissConflict(activeVolume) },
                onReloadLatest = { state.callbacks.onReloadLatestAfterConflict(activeVolume) },
            )

            MindBriefDetailSheet(
                briefSummary = selectedBrief,
                readBrief = state.callbacks.onReadBrief,
                onExportBrief = state.callbacks.onExportBrief,
                onDeleteBrief = state.callbacks.onDeleteBrief,
                onDismiss = { selectedBrief = null },
            )

            MindHistorySheet(
                show = showHistorySheet,
                volume = activeVolume,
                volumeLabel = activeVolumeLabel,
                entries = state.historyEntries,
                readHistoryContent = state.callbacks.onReadHistoryContent,
                onRollback = state.callbacks.onRollbackHistory,
                onDismiss = { showHistorySheet = false },
            )

            MindScopeSettingsSheet(
                show = showScopeSheet,
                memoryEnabled = state.enabled,
                mindSettings = state.mindSettings,
                onSetMemoryEnabled = { onAction(AgentMemoryAction.ToggleEnabled(it)) },
                onSetMindEnabled = state.callbacks.onSetMindEnabled,
                onSetMultiSourceEnabled = state.callbacks.onSetMultiSourceEnabled,
                onSetProactiveNotificationsEnabled = state.callbacks.onSetProactiveNotificationsEnabled,
                onUpdateExcludedPackages = state.callbacks.onUpdateExcludedPackages,
                onDismiss = { showScopeSheet = false },
            )

            val activeNotice = state.notice ?: retainedNotice
            GlassDialog(
                show = state.notice != null,
                backdrop = overlayBackdrop,
                title = stringResource(R.string.mind_studio_title),
                summary = activeNotice,
                onDismissRequest = { onAction(AgentMemoryAction.DismissNotice) },
                onDismissFinished = { if (state.notice == null) retainedNotice = null },
            ) {
                GlassDialogButton(
                    onClick = { onAction(AgentMemoryAction.DismissNotice) },
                    role = GlassDialogButtonRole.Normal,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = stringResource(R.string.ui_knew_cb63c6),
                        style = MiuixTheme.textStyles.button,
                    )
                }
            }
        },
    ) { paddingValues, activeScrollBehavior, sidePadding ->
        if (state.isLoading) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = paddingValues.calculateTopPadding()),
                contentAlignment = Alignment.Center,
            ) {
                InfiniteProgressIndicator(size = 24.dp)
            }
        } else if (state.isRawMarkdownMode) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .horizontalCutoutPadding()
                    .padding(top = paddingValues.calculateTopPadding())
                    .padding(horizontal = sidePadding)
                    .nestedScroll(activeScrollBehavior.nestedScrollConnection)
                    .imePadding()
                    .navigationBarsPadding(),
            ) {
                androidx.compose.runtime.key(activeVolumeState.volume) {
                    MemoryRawDocumentCard(
                        volumeState = activeVolumeState,
                        isSaving = state.isSaving,
                        onDraftChange = { onAction(AgentMemoryAction.DraftChanged(it)) },
                        onSwitchToStructured = state.callbacks.onToggleRawMarkdownMode,
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
                MemorySaveBar(
                    volumeState = activeVolumeState,
                    isSaving = state.isSaving,
                    canSave = state.canSave,
                    onDiscard = { onAction(AgentMemoryAction.DraftChanged(activeVolumeState.savedContent)) },
                    onSave = { onAction(AgentMemoryAction.Save) },
                )
                Spacer(Modifier.height(12.dp))
            }
        } else {
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize(),
                userScrollEnabled = false,
                beyondViewportPageCount = 1,
                key = { StudioTabsOrder[it].wireName },
            ) { pageIndex ->
                val pageVolume = StudioTabsOrder[pageIndex]
                val pageVolumeState = remember(state, pageVolume) {
                    resolveVolumeUiState(state, pageVolume)
                }
                val pageListState = when (pageIndex) {
                    0 -> focusListState
                    1 -> memoryListState
                    else -> rapportListState
                }
                val scrollState = activeScrollBehavior.state
                val onOverscrollChanged: (Float) -> Unit = remember(scrollState, pageIndex, currentPage) {
                    { offset ->
                        if (pageIndex == currentPage) {
                            scrollState.overscrollOffset = offset
                        }
                    }
                }
                val isMemoryCompletelyEmpty = pageVolume == MindVolume.MEMORY &&
                    pageVolumeState.sections.all { it.items.isEmpty() }

                LazyColumn(
                    state = pageListState,
                    modifier = Modifier
                        .fillMaxSize()
                        .horizontalCutoutPadding()
                        .scrollEndHaptic()
                        .overScrollVertical(onOffsetChanged = onOverscrollChanged)
                        .nestedScroll(activeScrollBehavior.nestedScrollConnection),
                    contentPadding = PaddingValues(
                        start = sidePadding,
                        top = paddingValues.calculateTopPadding(),
                        end = sidePadding,
                    ),
                ) {
                    item(key = "${pageVolume.wireName}_pulse_strip") {
                        MindPulseStatusStrip(
                            pulseState = visiblePulseState,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp),
                        )
                    }

                    if (isMemoryCompletelyEmpty) {
                        item(key = "memory_markdown_empty") {
                            SectionHeaderWithAdd(
                                title = localizedSectionTitle(MindMarkdownStructuredCodec.MEMORY_SECTION_CORE),
                                enabled = !state.isSaving,
                                onAddClick = {
                                    openItemEditor(
                                        PendingItemEditorRequest(
                                            volume = MindVolume.MEMORY,
                                            sectionTitle = MindMarkdownStructuredCodec.MEMORY_SECTION_CORE,
                                            existingItem = null,
                                        ),
                                    )
                                },
                            )
                            MemoryMarkdownEmptyCard(
                                onStartEditing = {
                                    openItemEditor(
                                        PendingItemEditorRequest(
                                            volume = MindVolume.MEMORY,
                                            sectionTitle = MindMarkdownStructuredCodec.MEMORY_SECTION_CORE,
                                            existingItem = null,
                                        ),
                                    )
                                },
                            )
                        }
                    } else {
                        pageVolumeState.sections.forEach { section ->
                            item(key = "${pageVolume.wireName}_header_${section.title}") {
                                SectionHeaderWithAdd(
                                    title = localizedSectionTitle(section.title),
                                    enabled = !state.isSaving,
                                    onAddClick = {
                                        openItemEditor(
                                            PendingItemEditorRequest(
                                                volume = pageVolume,
                                                sectionTitle = section.title,
                                                existingItem = null,
                                            ),
                                        )
                                    },
                                )
                            }
                            val sectionItems = section.items
                            if (sectionItems.isEmpty()) {
                                item(key = "${pageVolume.wireName}_empty_${section.title}") {
                                    PreferenceGroupItem(
                                        isFirst = true,
                                        isLast = true,
                                    ) {
                                        EmptySectionPlaceholderRow(
                                            sectionTitle = section.title,
                                            enabled = !state.isSaving,
                                            onClick = {
                                                openItemEditor(
                                                    PendingItemEditorRequest(
                                                        volume = pageVolume,
                                                        sectionTitle = section.title,
                                                        existingItem = null,
                                                    ),
                                                )
                                            },
                                        )
                                    }
                                }
                            } else {
                                sectionItems.forEachIndexed { idx, item ->
                                    item(key = item.key) {
                                        PreferenceGroupItem(
                                            isFirst = idx == 0,
                                            isLast = idx == sectionItems.lastIndex,
                                        ) {
                                            StructuredItemRow(
                                                item = item,
                                                enabled = !state.isSaving,
                                                onEdit = {
                                                    openItemEditor(
                                                        PendingItemEditorRequest(
                                                            volume = pageVolume,
                                                            sectionTitle = section.title,
                                                            existingItem = item,
                                                        ),
                                                    )
                                                },
                                                onOpenMenu = { bounds ->
                                                    activeItemMenu = ActiveItemContextMenu(
                                                        volume = pageVolume,
                                                        sectionTitle = section.title,
                                                        item = item,
                                                        anchorBounds = bounds,
                                                    )
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        if (pageVolume == MindVolume.FOCUS) {
                            item(key = "focus_briefs_header") {
                                SmallTitle(stringResource(R.string.mind_section_briefs_title))
                            }
                            if (state.briefs.isEmpty()) {
                                item(key = "focus_briefs_empty") {
                                    PreferenceGroupItem(isFirst = true, isLast = true) {
                                        Text(
                                            text = stringResource(R.string.mind_section_briefs_empty),
                                            style = MiuixTheme.textStyles.footnote1.copy(lineHeight = 19.sp),
                                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                                        )
                                    }
                                }
                            } else {
                                state.briefs.forEachIndexed { idx, brief ->
                                    item(key = "brief_${brief.slug}") {
                                        PreferenceGroupItem(
                                            isFirst = idx == 0,
                                            isLast = idx == state.briefs.lastIndex,
                                        ) {
                                            BriefSummaryRow(
                                                brief = brief,
                                                onClick = { selectedBrief = brief },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    item(key = "${pageVolume.wireName}_footer_hint") {
                        Spacer(Modifier.height(4.dp))
                        FooterHint(
                            text = when (pageVolume) {
                                MindVolume.FOCUS -> stringResource(R.string.mind_focus_intro)
                                MindVolume.MEMORY -> stringResource(
                                    R.string.mind_memory_intro,
                                    formatStudioNumber(state.coreBudgetChars),
                                )
                                MindVolume.RAPPORT -> stringResource(R.string.mind_rapport_intro)
                            },
                        )
                    }

                    item(key = "${pageVolume.wireName}_bottom_spacer") {
                        PageBottomSpacer()
                    }
                }
            }
        }
    }
}

@Composable
private fun MindPulseStatusStrip(
    pulseState: MindPulseUiState?,
    modifier: Modifier = Modifier,
) {
    var retainedState by remember { mutableStateOf(pulseState) }
    if (pulseState != null) retainedState = pulseState
    val displayState = pulseState ?: retainedState

    AnimatedVisibility(
        visible = pulseState != null,
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically(),
        modifier = modifier,
    ) {
        val colors = MiuixTheme.colorScheme
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp, bottom = 6.dp)
                .squircleSurface(
                    color = colors.surfaceContainer,
                    cornerRadius = CardDefaults.CornerRadius,
                )
                .padding(horizontal = 16.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when (displayState) {
                is MindPulseUiState.Running -> {
                    InfiniteProgressIndicator(size = 15.dp)
                    val stage = displayState.stageLabel.trim().ifEmpty {
                        stringResource(R.string.mind_pulse_running_default)
                    }
                    Text(
                        text = stringResource(R.string.mind_pulse_running_prefix, stage),
                        style = MiuixTheme.textStyles.footnote1,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                is MindPulseUiState.Completed -> {
                    Icon(
                        painter = rememberSymbolPainter(MiuixIcons.Symbol.Ok),
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                        tint = colors.primary,
                    )
                    Text(
                        text = displayState.summary.trim().ifEmpty {
                            stringResource(R.string.mind_pulse_completed_default)
                        },
                        style = MiuixTheme.textStyles.footnote1,
                        color = colors.onSurfaceVariantSummary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                MindPulseUiState.Idle, null -> Unit
            }
        }
    }
}

@Composable
private fun MemoryMarkdownEmptyCard(
    onStartEditing: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .padding(bottom = 12.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClick = onStartEditing)
                .padding(horizontal = 20.dp, vertical = 26.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = stringResource(R.string.mind_memory_empty_title),
                style = MiuixTheme.textStyles.body1.copy(fontWeight = FontWeight.Medium),
                color = colors.onSurface,
            )
            Text(
                text = stringResource(R.string.mind_memory_empty_hint),
                style = MiuixTheme.textStyles.footnote1,
                color = colors.onSurfaceVariantSummary,
            )
        }
    }
}

@Composable
private fun localizedSectionTitle(rawTitle: String): String =
    when (MindMarkdownStructuredCodec.canonicalizeSectionTitle(rawTitle)) {
        MindMarkdownStructuredCodec.FOCUS_SECTION_ACTIVE -> stringResource(R.string.mind_section_active)
        MindMarkdownStructuredCodec.FOCUS_SECTION_CONTEXT -> stringResource(R.string.mind_section_recent)
        MindMarkdownStructuredCodec.FOCUS_SECTION_SEEDS -> stringResource(R.string.mind_section_seeds)
        MindMarkdownStructuredCodec.MEMORY_SECTION_CORE -> stringResource(R.string.mind_section_core_memory)
        MindMarkdownStructuredCodec.RAPPORT_SECTION_BOUNDARIES -> stringResource(R.string.mind_section_boundaries)
        MindMarkdownStructuredCodec.RAPPORT_SECTION_STYLE -> stringResource(R.string.mind_section_style)
        MindMarkdownStructuredCodec.RAPPORT_SECTION_CALIBRATION -> stringResource(R.string.mind_section_calibration)
        else -> rawTitle
    }

@Composable
private fun SectionHeaderWithAdd(
    title: String,
    enabled: Boolean,
    onAddClick: () -> Unit,
) {
    val addLabel = stringResource(R.string.mind_item_add_to_section_desc, title)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(end = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.weight(1f)) {
            SmallTitle(title)
        }
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .clickable(
                    enabled = enabled,
                    role = Role.Button,
                    onClickLabel = addLabel,
                    onClick = onAddClick,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = rememberSymbolPainter(MiuixIcons.Symbol.Add),
                contentDescription = addLabel,
                modifier = Modifier.size(16.dp),
                tint = if (enabled) {
                    MiuixTheme.colorScheme.onSurfaceVariantActions
                } else {
                    MiuixTheme.colorScheme.disabledOnSecondaryVariant
                },
            )
        }
    }
}

@Composable
private fun EmptySectionPlaceholderRow(
    sectionTitle: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val emptyText = when (sectionTitle) {
        MindMarkdownStructuredCodec.FOCUS_SECTION_ACTIVE -> stringResource(R.string.mind_section_empty_active)
        MindMarkdownStructuredCodec.FOCUS_SECTION_CONTEXT -> stringResource(R.string.mind_section_empty_recent)
        MindMarkdownStructuredCodec.FOCUS_SECTION_SEEDS -> stringResource(R.string.mind_section_empty_seeds)
        else -> stringResource(R.string.mind_section_empty_hint)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = emptyText,
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun StructuredItemRow(
    item: MindStructuredItemUi,
    enabled: Boolean,
    onEdit: () -> Unit,
    onOpenMenu: (Rect) -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    var rowBounds by remember { mutableStateOf(Rect.Zero) }
    val (bodyText, fadeUntil) = remember(item.text) {
        splitItemFadeTag(item.text)
    }
    val firstLineBoxHeight = with(density) { ANSWER_LINE_HEIGHT_SP.sp.toDp() }
    val bulletDotColor = colors.onSurface.copy(alpha = if (isDark) 0.50f else 0.40f)
    val markdownStyle = rememberMarkdownStyle(MarkdownTone.Answer)
    val syncParsedDoc = remember(bodyText, markdownStyle.inline) {
        staticMarkdownDocumentCache.get(bodyText, markdownStyle.inline)
            ?: if (bodyText.length <= 1_024) {
                staticMarkdownDocumentCache.parse(bodyText, markdownStyle.inline)
            } else {
                null
            }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .onGloballyPositioned { rowBounds = it.boundsInWindow() }
            .combinedClickable(
                enabled = enabled,
                role = Role.Button,
                onClick = onEdit,
                onLongClick = {
                    if (rowBounds != Rect.Zero) {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onOpenMenu(rowBounds)
                    }
                },
            )
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.Top,
    ) {
        if (item.isBullet) {
            Box(
                modifier = Modifier
                    .height(firstLineBoxHeight)
                    .padding(end = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(5.dp)
                        .clip(CircleShape)
                        .background(bulletDotColor),
                )
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            StaticMarkdown(
                content = bodyText,
                tone = MarkdownTone.Answer,
                parsed = syncParsedDoc,
                modifier = Modifier.fillMaxWidth(),
            )
            if (fadeUntil != null) {
                Text(
                    text = stringResource(R.string.mind_item_fade_until, fadeUntil),
                    style = MiuixTheme.textStyles.footnote2.copy(fontFeatureSettings = "tnum"),
                    color = colors.onSurfaceVariantSummary,
                )
            }
        }
    }
}

private fun splitItemFadeTag(raw: String): Pair<String, String?> {
    val match = FADE_TAG_SUFFIX_REGEX.find(raw) ?: return raw to null
    val cleaned = raw.removeRange(match.range).trim()
    return if (cleaned.isNotEmpty()) {
        cleaned to match.groupValues[1]
    } else {
        raw to null
    }
}

@Composable
private fun BriefSummaryRow(
    brief: MindBriefSummaryUi,
    onClick: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            painter = rememberSymbolPainter(MiuixIcons.Symbol.Document),
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = colors.primary,
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = brief.title,
                style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.Medium),
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (brief.summary.isNotBlank()) {
                Text(
                    text = brief.summary,
                    style = MiuixTheme.textStyles.footnote2,
                    color = colors.onSurfaceVariantSummary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Icon(
            painter = rememberSymbolPainter(MiuixIcons.Symbol.ChevronForward),
            contentDescription = null,
            modifier = Modifier.size(14.dp),
            tint = colors.onSurfaceVariantActions,
        )
    }
}

@Composable
private fun MemoryRawDocumentCard(
    volumeState: MindVolumeUiState,
    isSaving: Boolean,
    onDraftChange: (String) -> Unit,
    onSwitchToStructured: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MiuixTheme.colorScheme
    val overLimit = volumeState.draftBytes > volumeState.maxBytes
    val focusRequester = remember { FocusRequester() }

    Card(modifier = modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = rememberSymbolPainter(MiuixIcons.Symbol.Notes),
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = colors.primary,
            )
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = volumeState.volume.fileName,
                    style = MiuixTheme.textStyles.body2,
                    fontWeight = FontWeight.Medium,
                    color = colors.onSurface,
                )
                Text(
                    text = "${formatStudioBytes(volumeState.draftBytes)} / ${formatStudioBytes(volumeState.maxBytes)}",
                    style = MiuixTheme.textStyles.footnote2,
                    color = if (overLimit) colors.error else colors.onSurfaceVariantSummary,
                )
            }
            TextButton(
                text = stringResource(R.string.mind_menu_structured_view),
                onClick = onSwitchToStructured,
                minHeight = 32.dp,
                insideMargin = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(0.5.dp)
                .background(colors.dividerLine.copy(alpha = 0.45f)),
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clickable(interactionSource = null, indication = null) { focusRequester.requestFocus() }
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            if (volumeState.draft.isEmpty()) {
                val placeholderRes = when (volumeState.volume) {
                    MindVolume.FOCUS -> R.string.mind_raw_placeholder_focus
                    MindVolume.MEMORY -> R.string.ui_core_memory_user_name_long_term_preferences_aa6ff9
                    MindVolume.RAPPORT -> R.string.mind_raw_placeholder_rapport
                }
                Text(
                    text = stringResource(placeholderRes),
                    style = MiuixTheme.textStyles.body2.copy(lineHeight = 22.sp),
                    color = colors.onSurfaceVariantSummary,
                )
            }
            BasicTextField(
                state = rememberDraftTextFieldState(volumeState.draft, onDraftChange),
                enabled = !isSaving,
                textStyle = MiuixTheme.textStyles.body2.copy(
                    lineHeight = 22.sp,
                    color = colors.onSurface,
                ),
                cursorBrush = SolidColor(colors.primary),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester),
            )
        }
    }
}

@Composable
private fun MemorySaveBar(
    volumeState: MindVolumeUiState,
    isSaving: Boolean,
    canSave: Boolean,
    onDiscard: () -> Unit,
    onSave: () -> Unit,
) {
    val overLimit = volumeState.draftBytes > volumeState.maxBytes
    AnimatedVisibility(
        visible = volumeState.hasUnsavedChanges || isSaving,
        enter = fadeIn() + expandVertically(expandFrom = Alignment.Top),
        exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Top),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .padding(top = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .background(
                            if (overLimit) MiuixTheme.colorScheme.error else MiuixTheme.colorScheme.primary,
                            CircleShape,
                        ),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(if (overLimit) R.string.memory_over_limit else R.string.memory_unsaved_changes),
                    style = MiuixTheme.textStyles.footnote1,
                    color = if (overLimit) MiuixTheme.colorScheme.error else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 2,
                )
            }
            TextButton(
                text = stringResource(R.string.memory_discard),
                enabled = !isSaving,
                onClick = onDiscard,
                minHeight = 36.dp,
                insideMargin = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            )
            TextButton(
                text = stringResource(if (isSaving) R.string.memory_saving else R.string.memory_save),
                enabled = canSave,
                onClick = onSave,
                minHeight = 36.dp,
                insideMargin = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
                colors = ButtonDefaults.textButtonColorsPrimary(),
            )
        }
    }
}

private fun resolveVolumeUiState(
    state: AgentMemoryUiState,
    volume: MindVolume,
): MindVolumeUiState {
    state.volumes[volume]?.let { return it }
    val fallbackContent = if (volume == state.activeVolume) state.savedContent else ""
    val fallbackDraft = if (volume == state.activeVolume) state.draft else ""
    val sections = AgentMemoryStore.projectStructuredSections(volume, fallbackContent)
    return MindVolumeUiState(
        volume = volume,
        draft = fallbackDraft,
        savedContent = fallbackContent,
        draftBytes = fallbackDraft.toByteArray(Charsets.UTF_8).size,
        maxBytes = if (volume == state.activeVolume) state.maxBytes else volume.maxBytes,
        sections = sections,
    )
}

private fun formatStudioNumber(value: Int): String = NumberFormat.getIntegerInstance().format(value)
