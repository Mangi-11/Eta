package io.github.mangi.eta.ui.screens.providers

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import io.github.mangi.eta.EtaApp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.magpie.MagpieGatewayHost
import io.github.mangi.eta.agent.magpie.MagpieRunState
import io.github.mangi.eta.data.model.ProviderSetting
import io.github.mangi.eta.data.provider.BuiltinProviders
import io.github.mangi.eta.data.provider.effectiveProtocol
import io.github.mangi.eta.data.provider.hasModelProtocolOverrides
import io.github.mangi.eta.data.repository.ProviderRepository
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.PreferenceGroupItem
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.TopBarActionButton
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.navigation.AppRoute
import io.github.mangi.eta.ui.navigation.NewProviderType
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.InputField
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.CollapseList
import top.yukonga.miuix.kmp.icon.symbol.ExpandList
import top.yukonga.miuix.kmp.icon.symbol.GlobalVpn
import top.yukonga.miuix.kmp.icon.symbol.ListView
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.icon.symbol.Sort1
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

// 顶部 header_controls (index 0) 与 primary_title (index 1) 在排序期间始终常驻，保证首行索引稳定。
private const val REORDER_FIRST_ITEM_INDEX = 2
private const val ReorderMotionMillis = 280
private val ReorderEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

private fun <T> reorderMotion() = tween<T>(ReorderMotionMillis, easing = ReorderEasing)

private fun reorderFade(delayMillis: Int = 0) =
    tween<Float>(ReorderMotionMillis / 2, delayMillis = delayMillis, easing = LinearEasing)

private fun providerRowKey(id: String): String = "provider:$id"

internal fun <T> moveListItem(items: List<T>, fromIndex: Int, toIndex: Int): List<T> {
    if (fromIndex == toIndex || fromIndex !in items.indices || toIndex !in items.indices) return items
    return items.toMutableList().apply {
        add(toIndex, removeAt(fromIndex))
    }
}

/**
 * 以视口绝对 Y 坐标判定换位，并要求 LazyColumn 已完成上一次交换的布局（index 与状态一致），
 * 避免高刷屏同帧连续触控基于旧 offset 重复交换导致回弹闪烁。
 */
private fun trySwapDraggedProvider(
    activeId: String,
    targetViewportY: Float,
    currentOrder: List<ProviderSetting>,
    listState: LazyListState,
    onReorder: (List<ProviderSetting>) -> Unit,
    onSwapped: () -> Unit,
): Boolean {
    val currentIndex = currentOrder.indexOfFirst { it.id == activeId }
    if (currentIndex == -1) return false
    val visible = listState.layoutInfo.visibleItemsInfo
    val currentInfo = visible.firstOrNull { it.key == providerRowKey(activeId) } ?: return false
    if (currentInfo.index != REORDER_FIRST_ITEM_INDEX + currentIndex) return false

    val offsetDelta = targetViewportY - currentInfo.offset
    val draggedCenter = targetViewportY + currentInfo.size / 2f
    val targetIndex = when {
        offsetDelta > 0f && currentIndex < currentOrder.lastIndex -> {
            val nextInfo = visible.firstOrNull { it.key == providerRowKey(currentOrder[currentIndex + 1].id) }
            if (nextInfo != null && draggedCenter > nextInfo.offset + nextInfo.size / 2f) currentIndex + 1 else null
        }
        offsetDelta < 0f && currentIndex > 0 -> {
            val prevInfo = visible.firstOrNull { it.key == providerRowKey(currentOrder[currentIndex - 1].id) }
            if (prevInfo != null && draggedCenter < prevInfo.offset + prevInfo.size / 2f) currentIndex - 1 else null
        }
        else -> null
    } ?: return false

    val anchorIndex = listState.firstVisibleItemIndex
    val anchorOffset = listState.firstVisibleItemScrollOffset
    onReorder(moveListItem(currentOrder, currentIndex, targetIndex))
    // 保持当前首可见项坐标锚定，防止交换顶部条目时列表跟随该 key 一起滚动。
    listState.requestScrollToItem(anchorIndex, anchorOffset)
    onSwapped()
    return true
}

@Composable
internal fun ModelProviderListScreen(
    onNavigate: (AppRoute) -> Unit,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val listState = rememberLazyListState()
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val providers by ProviderRepository.providersFlow().collectAsStateWithLifecycle(initialValue = emptyList())
    val selectedProviderId by RuntimeConfigRepository.selectedProviderIdFlow().collectAsStateWithLifecycle(initialValue = null)
    val magpieSnapshot by MagpieGatewayHost.snapshot.collectAsStateWithLifecycle()
    var searchQuery by remember { mutableStateOf("") }
    var showDisabled by rememberSaveable { mutableStateOf(false) }
    var reordering by remember { mutableStateOf(false) }
    var animateReorderPlacements by remember { mutableStateOf(false) }
    var orderedProviders by remember { mutableStateOf<List<ProviderSetting>>(emptyList()) }
    var draggedId by remember { mutableStateOf<String?>(null) }
    var draggedTargetViewportY by remember { mutableFloatStateOf(0f) }
    var settlingId by remember { mutableStateOf<String?>(null) }
    val settleOffset = remember { Animatable(0f) }
    var settleJob by remember { mutableStateOf<Job?>(null) }
    val latestOrderedProviders by rememberUpdatedState(orderedProviders)
    var providerToDelete by remember { mutableStateOf<ProviderSetting?>(null) }
    var retainedProviderToDelete by remember { mutableStateOf<ProviderSetting?>(null) }
    if (providerToDelete != null) retainedProviderToDelete = providerToDelete

    val enabledProviders = remember(providers) { providers.filter(ProviderSetting::isEnabled) }
    val disabledProviders = remember(providers) { providers.filterNot(ProviderSetting::isEnabled) }
    val isSearching = searchQuery.isNotBlank()
    val disabledExpanded = showDisabled || enabledProviders.isEmpty()

    LaunchedEffect(Unit) {
        RuntimeConfigRepository.ensureDefaults(EtaApp.serviceInstance)
        MagpieGatewayHost.refresh(context)
    }
    LaunchedEffect(reordering) {
        if (reordering) {
            withFrameNanos { }
            animateReorderPlacements = true
        } else {
            animateReorderPlacements = false
            settleJob?.cancel()
            settlingId = null
            settleOffset.snapTo(0f)
            draggedId = null
        }
    }
    LaunchedEffect(providers, reordering, draggedId) {
        if (!reordering || draggedId != null) return@LaunchedEffect
        val byId = providers.associateBy(ProviderSetting::id)
        val kept = orderedProviders.mapNotNull { byId[it.id] }
        if (kept.size <= 1) {
            reordering = false
        } else if (kept != orderedProviders) {
            orderedProviders = kept
        }
    }
    LaunchedEffect(draggedId) {
        val activeId = draggedId ?: return@LaunchedEffect
        val thresholdPx = with(density) { 64.dp.toPx() }
        val maxStepPx = with(density) { 14.dp.toPx() }
        while (draggedId == activeId) {
            val layoutInfo = listState.layoutInfo
            val itemInfo = layoutInfo.visibleItemsInfo.firstOrNull { it.key == providerRowKey(activeId) }
            if (itemInfo != null) {
                val itemTop = draggedTargetViewportY
                val itemBottom = itemTop + itemInfo.size
                val topEdge = layoutInfo.viewportStartOffset + thresholdPx
                val bottomEdge = layoutInfo.viewportEndOffset - thresholdPx
                val delta = when {
                    itemBottom > bottomEdge && listState.canScrollForward ->
                        ((itemBottom - bottomEdge) / thresholdPx).coerceIn(0.2f, 1f) * maxStepPx
                    itemTop < topEdge && listState.canScrollBackward ->
                        -((topEdge - itemTop) / thresholdPx).coerceIn(0.2f, 1f) * maxStepPx
                    else -> 0f
                }
                if (delta != 0f && listState.scrollBy(delta) != 0f) {
                    trySwapDraggedProvider(
                        activeId = activeId,
                        targetViewportY = draggedTargetViewportY,
                        currentOrder = latestOrderedProviders,
                        listState = listState,
                        onReorder = { orderedProviders = it },
                        onSwapped = { haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove) },
                    )
                }
            }
            withFrameNanos { }
        }
    }

    val persistOrder: (List<ProviderSetting>) -> Unit = { next ->
        val ids = next.map(ProviderSetting::id)
        scope.launch {
            ProviderRepository.reorderProviders(ids)
        }
    }
    val finishDrag: (String) -> Unit = { id ->
        if (draggedId == id) {
            val currentOffset = listState.layoutInfo.visibleItemsInfo
                .firstOrNull { it.key == providerRowKey(id) }
                ?.offset
            val remaining = if (currentOffset != null) draggedTargetViewportY - currentOffset else 0f
            draggedId = null
            settlingId = id
            settleJob?.cancel()
            settleJob = scope.launch {
                settleOffset.snapTo(remaining)
                settleOffset.animateTo(
                    targetValue = 0f,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMedium,
                    ),
                )
                if (settlingId == id) settlingId = null
            }
            persistOrder(latestOrderedProviders)
        }
    }
    val enterReorder: () -> Unit = {
        val target = if (enabledProviders.size > 1 && !showDisabled) {
            enabledProviders
        } else {
            enabledProviders + disabledProviders
        }
        if (target.size > 1) {
            orderedProviders = target
            reordering = true
        }
    }
    val exitReorder: () -> Unit = {
        if (draggedId != null) {
            draggedId = null
            persistOrder(latestOrderedProviders)
        }
        reordering = false
    }
    val reorderBackState = rememberNavigationEventState(NavigationEventInfo.None)
    NavigationBackHandler(
        state = reorderBackState,
        isBackEnabled = reordering,
        onBackCompleted = exitReorder,
    )
    val stepMove: (Int, Int) -> Unit = { from, to ->
        val next = moveListItem(orderedProviders, from, to)
        if (next !== orderedProviders) {
            val anchorIndex = listState.firstVisibleItemIndex
            val anchorOffset = listState.firstVisibleItemScrollOffset
            orderedProviders = next
            listState.requestScrollToItem(anchorIndex, anchorOffset)
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            persistOrder(next)
        }
    }

    val displayNames = providers.associate { provider ->
        val nameRes = BuiltinProviders.defaultNameRes(provider.id, provider.name)
        provider.id to (if (nameRes != null) stringResource(nameRes) else provider.name)
    }
    val filteredProviders = remember(providers, searchQuery, displayNames) {
        val query = searchQuery.trim()
        providers.filter { provider ->
            val localizedName = displayNames[provider.id] ?: provider.name
            val protocol = provider.effectiveProtocol()
            query.isBlank() ||
                provider.name.contains(query, ignoreCase = true) ||
                localizedName.contains(query, ignoreCase = true) ||
                provider.baseUrl.contains(query, ignoreCase = true) ||
                protocol.displayName.contains(query, ignoreCase = true) ||
                protocol.listLabel.contains(query, ignoreCase = true) ||
                protocol.shortLabel.contains(query, ignoreCase = true)
        }
    }
    val showReorderButton = providers.size > 1 && (reordering || !isSearching)
    val primaryProviders = when {
        reordering -> orderedProviders
        isSearching -> filteredProviders
        else -> enabledProviders
    }
    val showDisabledSection = !reordering && !isSearching && disabledProviders.isNotEmpty()

    val activeDeleteTarget = providerToDelete ?: retainedProviderToDelete
    val activeDeleteName = activeDeleteTarget?.let { target ->
        displayNames[target.id] ?: target.name
    }.orEmpty()
    val onConfirmDelete: () -> Unit = {
        scope.launch {
            activeDeleteTarget?.let { provider ->
                ProviderRepository.deleteProvider(provider.id)
                RuntimeConfigRepository.syncToRemotePreferences(EtaApp.serviceInstance)
            }
            providerToDelete = null
        }
    }
    val onSelectProvider: (ProviderSetting) -> Unit = { provider ->
        scope.launch {
            RuntimeConfigRepository.setSelectedProviderId(provider.id)
            RuntimeConfigRepository.syncToRemotePreferences(EtaApp.serviceInstance)
        }
    }

    ScaffoldPage(
        title = stringResource(R.string.ui_model_provider_e8c7f5),
        onBack = {
            if (reordering) exitReorder() else onBack()
        },
        listState = listState,
        actions = {
            if (showReorderButton) {
                TopBarActionButton(
                    icon = if (reordering) MiuixIcons.Symbol.Ok else MiuixIcons.Symbol.Sort1,
                    contentDescription = stringResource(
                        if (reordering) R.string.provider_i18n_reorder_done else R.string.provider_i18n_reorder,
                    ),
                    onClick = { if (reordering) exitReorder() else enterReorder() },
                )
            }
        },
    ) {
        item(key = "header_controls", contentType = "header") {
            AnimatedVisibility(
                visible = !reordering,
                enter = expandVertically(reorderMotion(), expandFrom = Alignment.Top) +
                    fadeIn(reorderFade(delayMillis = ReorderMotionMillis / 3)),
                exit = shrinkVertically(reorderMotion(), shrinkTowards = Alignment.Top) +
                    fadeOut(reorderFade()),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    InputField(
                        query = searchQuery,
                        onQueryChange = { searchQuery = it },
                        onSearch = {},
                        expanded = false,
                        onExpandedChange = {},
                        label = stringResource(R.string.ui_search_provider_74e049),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp)
                            .padding(top = 8.dp, bottom = 4.dp),
                    )
                    ProviderSection(title = stringResource(R.string.ui_add_new_provider_74df54)) {
                        ArrowPreference(
                            title = stringResource(R.string.provider_i18n_add_custom),
                            summary = stringResource(R.string.provider_i18n_add_custom_summary),
                            startAction = {
                                Box(
                                    modifier = Modifier
                                        .padding(end = 8.dp)
                                        .size(24.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        painter = rememberSymbolPainter(MiuixIcons.Symbol.Add),
                                        contentDescription = null,
                                        modifier = Modifier.size(22.dp),
                                        tint = MiuixTheme.colorScheme.primary,
                                    )
                                }
                            },
                            onClick = { onNavigate(AppRoute.ModelProviderNew(NewProviderType.Custom)) },
                        )
                        ArrowPreference(
                            title = stringResource(R.string.catalog_i18n_title),
                            summary = stringResource(R.string.catalog_i18n_entry_summary),
                            startAction = {
                                Box(
                                    modifier = Modifier
                                        .padding(end = 8.dp)
                                        .size(24.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        painter = rememberSymbolPainter(MiuixIcons.Symbol.GlobalVpn),
                                        contentDescription = null,
                                        modifier = Modifier.size(22.dp),
                                        tint = MiuixTheme.colorScheme.primary,
                                    )
                                }
                            },
                            onClick = { onNavigate(AppRoute.CommunityCatalog) },
                        )
                        val magpieShortcutSummary = when {
                            magpieSnapshot.runState == MagpieRunState.RUNNING_MANAGED ||
                                magpieSnapshot.runState == MagpieRunState.RUNNING_EXTERNAL ->
                                stringResource(R.string.magpie_provider_shortcut_summary_running)
                            magpieSnapshot.installed ->
                                stringResource(R.string.magpie_provider_shortcut_summary_stopped)
                            else ->
                                stringResource(R.string.magpie_provider_shortcut_summary_idle)
                        }
                        ArrowPreference(
                            title = stringResource(R.string.magpie_provider_shortcut_title),
                            summary = magpieShortcutSummary,
                            startAction = {
                                Box(
                                    modifier = Modifier
                                        .padding(end = 8.dp)
                                        .size(24.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_magpie),
                                        contentDescription = null,
                                        modifier = Modifier.size(22.dp),
                                        tint = MiuixTheme.colorScheme.primary,
                                    )
                                }
                            },
                            onClick = { onNavigate(AppRoute.LocalMagpie) },
                        )
                    }
                }
            }
        }

        if (!reordering && (isSearching || providers.isEmpty()) && filteredProviders.isEmpty()) {
            item(key = "list_empty", contentType = "empty") {
                ProviderSection(
                    title = pluralStringResource(R.plurals.provider_configured_count, 0, 0),
                ) {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = if (providers.isEmpty()) {
                                stringResource(R.string.provider_empty)
                            } else {
                                stringResource(R.string.provider_no_matches)
                            },
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
            }
            return@ScaffoldPage
        }

        if (reordering || primaryProviders.isNotEmpty()) {
            item(key = "primary_title", contentType = "section_title") {
                val titleText = when {
                    reordering -> stringResource(R.string.provider_i18n_reorder_hint)
                    isSearching -> pluralStringResource(
                        R.plurals.provider_configured_count,
                        primaryProviders.size,
                        primaryProviders.size,
                    )
                    else -> stringResource(R.string.provider_i18n_enabled_count, primaryProviders.size)
                }
                AnimatedContent(
                    targetState = titleText,
                    transitionSpec = { fadeIn(reorderFade(delayMillis = 40)) togetherWith fadeOut(reorderFade()) },
                    label = "provider_primary_title",
                ) { text ->
                    SmallTitle(text = text)
                }
            }
            itemsIndexed(
                items = primaryProviders,
                key = { _, provider -> providerRowKey(provider.id) },
                contentType = { _, _ -> "provider" },
            ) { index, provider ->
                val rowKey = providerRowKey(provider.id)
                val isDragged = reordering && draggedId == provider.id
                val isSettling = reordering && settlingId == provider.id
                val dragScale by animateFloatAsState(
                    targetValue = if (isDragged) 1.02f else 1f,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
                    label = "provider_drag_scale",
                )
                val placementSpec = if (reordering && animateReorderPlacements && !isDragged && !isSettling) {
                    spring<IntOffset>(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow,
                    )
                } else {
                    null
                }
                Box(
                    modifier = Modifier
                        .zIndex(if (isDragged || isSettling) 1f else 0f)
                        .animateItem(
                            fadeInSpec = null,
                            fadeOutSpec = null,
                            placementSpec = placementSpec,
                        )
                        .graphicsLayer {
                            // 在绘制阶段按当前布局偏移反推位移，交换帧与自动滚动期间始终贴合手指。
                            when {
                                isDragged -> {
                                    val currentOffset = listState.layoutInfo.visibleItemsInfo
                                        .firstOrNull { it.key == rowKey }
                                        ?.offset
                                    if (currentOffset != null) {
                                        translationY = draggedTargetViewportY - currentOffset
                                    }
                                }
                                isSettling -> translationY = settleOffset.value
                            }
                            scaleX = dragScale
                            scaleY = dragScale
                        },
                ) {
                    PreferenceGroupItem(
                        isFirst = index == 0,
                        isLast = index == primaryProviders.lastIndex,
                    ) {
                        ProviderRow(
                            provider = provider,
                            displayName = displayNames[provider.id] ?: provider.name,
                            isSelected = provider.id == selectedProviderId,
                            reordering = reordering,
                            canMoveUp = index > 0,
                            canMoveDown = index < primaryProviders.lastIndex,
                            onOpen = { onNavigate(AppRoute.ModelProviderDetail(provider.id)) },
                            onDelete = if (!provider.isBuiltIn) ({ providerToDelete = provider }) else null,
                            onSelect = { onSelectProvider(provider) },
                            onMoveUp = { stepMove(index, index - 1) },
                            onMoveDown = { stepMove(index, index + 1) },
                            dragHandleModifier = Modifier.pointerInput(provider.id) {
                                detectDragGestures(
                                    onDragStart = {
                                        val startOffset = listState.layoutInfo.visibleItemsInfo
                                            .firstOrNull { it.key == rowKey }
                                            ?.offset
                                            ?: return@detectDragGestures
                                        settleJob?.cancel()
                                        settlingId = null
                                        draggedId = provider.id
                                        draggedTargetViewportY = startOffset.toFloat()
                                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    },
                                    onDrag = { change, dragAmount ->
                                        if (draggedId != provider.id) return@detectDragGestures
                                        change.consume()
                                        draggedTargetViewportY += dragAmount.y
                                        trySwapDraggedProvider(
                                            activeId = provider.id,
                                            targetViewportY = draggedTargetViewportY,
                                            currentOrder = latestOrderedProviders,
                                            listState = listState,
                                            onReorder = { orderedProviders = it },
                                            onSwapped = {
                                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            },
                                        )
                                    },
                                    onDragEnd = { finishDrag(provider.id) },
                                    onDragCancel = { finishDrag(provider.id) },
                                )
                            },
                        )
                    }
                }
            }
        }

        if (disabledProviders.isNotEmpty() && !isSearching) {
            item(key = "disabled_title", contentType = "section_title") {
                AnimatedVisibility(
                    visible = showDisabledSection,
                    enter = expandVertically(reorderMotion(), expandFrom = Alignment.Top) + fadeIn(reorderFade()),
                    exit = shrinkVertically(reorderMotion(), shrinkTowards = Alignment.Top) + fadeOut(reorderFade()),
                ) {
                    CollapsibleSectionHeader(
                        text = stringResource(R.string.provider_i18n_disabled_count, disabledProviders.size),
                        collapsible = enabledProviders.isNotEmpty(),
                        expanded = disabledExpanded,
                        onToggle = { showDisabled = !showDisabled },
                        modifier = Modifier.padding(top = if (enabledProviders.isNotEmpty()) 10.dp else 0.dp),
                    )
                }
            }
            if (showDisabledSection && disabledExpanded) {
                itemsIndexed(
                    items = disabledProviders,
                    key = { _, provider -> providerRowKey(provider.id) },
                    contentType = { _, _ -> "provider" },
                ) { index, provider ->
                    Box(
                        modifier = Modifier.animateItem(
                            fadeInSpec = tween(durationMillis = 160),
                            fadeOutSpec = tween(durationMillis = 120),
                            placementSpec = null,
                        ),
                    ) {
                        PreferenceGroupItem(
                            isFirst = index == 0,
                            isLast = index == disabledProviders.lastIndex,
                        ) {
                            ProviderRow(
                                provider = provider,
                                displayName = displayNames[provider.id] ?: provider.name,
                                isSelected = provider.id == selectedProviderId,
                                reordering = false,
                                canMoveUp = false,
                                canMoveDown = false,
                                onOpen = { onNavigate(AppRoute.ModelProviderDetail(provider.id)) },
                                onDelete = if (!provider.isBuiltIn) ({ providerToDelete = provider }) else null,
                                onSelect = { onSelectProvider(provider) },
                                onMoveUp = {},
                                onMoveDown = {},
                                dragHandleModifier = Modifier,
                            )
                        }
                    }
                }
            }
        }
    }

    GlassDialog(
        show = providerToDelete != null,
        backdrop = currentGlassOverlayBackdrop(),
        title = stringResource(R.string.ui_remove_provider_9f848f),
        summary = stringResource(R.string.provider_delete_summary, activeDeleteName),
        onDismissRequest = { providerToDelete = null },
        onDismissFinished = { if (providerToDelete == null) retainedProviderToDelete = null },
    ) {
        DialogActions(
            confirmText = stringResource(R.string.ui_delete_3755f5),
            destructive = true,
            onCancel = { providerToDelete = null },
            onConfirm = onConfirmDelete,
        )
    }
}

@Composable
private fun CollapsibleSectionHeader(
    text: String,
    collapsible: Boolean,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 0f else -90f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "disabled_providers_chevron",
    )
    val labelColor = MiuixTheme.colorScheme.onBackgroundVariant
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (collapsible) {
                    Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClick = onToggle,
                    )
                } else {
                    Modifier
                },
            )
            .padding(horizontal = 28.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            style = MiuixTheme.textStyles.subtitle,
            color = labelColor,
        )
        if (collapsible) {
            Spacer(modifier = Modifier.width(4.dp))
            Icon(
                painter = rememberSymbolPainter(MiuixIcons.Symbol.ExpandList),
                contentDescription = stringResource(
                    if (expanded) R.string.ui_misc_collapse_description else R.string.ui_misc_expand_description,
                ),
                modifier = Modifier
                    .size(14.dp)
                    .graphicsLayer { rotationZ = chevronRotation },
                tint = labelColor.copy(alpha = 0.85f),
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ProviderRow(
    provider: ProviderSetting,
    displayName: String,
    isSelected: Boolean,
    reordering: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onOpen: () -> Unit,
    onDelete: (() -> Unit)?,
    onSelect: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    dragHandleModifier: Modifier,
) {
    val opacity = if (provider.isEnabled) 1f else 0.6f
    val protocolLabel = provider.effectiveProtocol().listLabel
    val fullSubtitle = listOfNotNull(
        protocolLabel,
        stringResource(R.string.provider_i18n_multi_protocol).takeIf { provider.hasModelProtocolOverrides() },
        pluralStringResource(R.plurals.provider_models_count, provider.models.size, provider.models.size),
        stringResource(R.string.ui_built_in_09ceea).takeIf { provider.isBuiltIn },
        stringResource(R.string.ui_disabled_0fe5a9).takeIf { !provider.isEnabled },
    ).joinToString(" · ")
    val dragDescription = stringResource(R.string.provider_i18n_drag_handle)

    BasicComponent(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (reordering) {
                    Modifier
                } else {
                    Modifier.combinedClickable(onClick = onOpen, onLongClick = onDelete)
                },
            )
            .graphicsLayer { alpha = opacity },
        startAction = { ProviderIcon(provider) },
        endActions = {
            AnimatedContent(
                targetState = reordering,
                transitionSpec = {
                    (fadeIn(reorderFade(delayMillis = 60)) + scaleIn(initialScale = 0.92f, animationSpec = reorderMotion()))
                        .togetherWith(fadeOut(reorderFade()))
                },
                label = "provider_row_end_actions",
            ) { isReorder ->
                if (isReorder) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = onMoveUp, enabled = canMoveUp) {
                            Icon(
                                painter = rememberSymbolPainter(MiuixIcons.Symbol.CollapseList),
                                contentDescription = stringResource(R.string.provider_i18n_move_up),
                                modifier = Modifier.size(20.dp),
                                tint = if (canMoveUp) {
                                    MiuixTheme.colorScheme.onSurfaceVariantActions
                                } else {
                                    MiuixTheme.colorScheme.disabledOnSecondaryVariant
                                },
                            )
                        }
                        IconButton(onClick = onMoveDown, enabled = canMoveDown) {
                            Icon(
                                painter = rememberSymbolPainter(MiuixIcons.Symbol.ExpandList),
                                contentDescription = stringResource(R.string.provider_i18n_move_down),
                                modifier = Modifier.size(20.dp),
                                tint = if (canMoveDown) {
                                    MiuixTheme.colorScheme.onSurfaceVariantActions
                                } else {
                                    MiuixTheme.colorScheme.disabledOnSecondaryVariant
                                },
                            )
                        }
                        Box(
                            modifier = dragHandleModifier
                                .size(40.dp)
                                .semantics { contentDescription = dragDescription },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                painter = rememberSymbolPainter(MiuixIcons.Symbol.ListView),
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                                tint = MiuixTheme.colorScheme.onSurfaceVariantActions,
                            )
                        }
                    }
                } else {
                    Checkbox(
                        checked = isSelected,
                        onCheckedChange = if (provider.isEnabled) {
                            { onSelect() }
                        } else {
                            null
                        },
                        enabled = provider.isEnabled,
                    )
                }
            }
        },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = displayName,
                fontSize = MiuixTheme.textStyles.headline1.fontSize,
                fontWeight = FontWeight.Medium,
                color = if (!reordering && isSelected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            AnimatedVisibility(
                visible = !reordering && isSelected,
                enter = expandHorizontally(reorderMotion()) + fadeIn(reorderFade(delayMillis = 40)),
                exit = shrinkHorizontally(reorderMotion()) + fadeOut(reorderFade()),
            ) {
                Row {
                    Spacer(modifier = Modifier.width(6.dp))
                    TagChip(text = stringResource(R.string.ui_current_25e74d), tone = TagChipTone.Emphasized)
                }
            }
        }
        AnimatedVisibility(
            visible = !reordering,
            enter = expandVertically(reorderMotion(), expandFrom = Alignment.Top) + fadeIn(reorderFade(delayMillis = 40)),
            exit = shrinkVertically(reorderMotion(), shrinkTowards = Alignment.Top) + fadeOut(reorderFade()),
        ) {
            Text(
                text = provider.baseUrl,
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Text(
            text = if (reordering) protocolLabel else fullSubtitle,
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = if (reordering) 2.dp else 4.dp),
        )
    }
}
