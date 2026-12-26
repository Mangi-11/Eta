package io.github.mangi.eta.ui.components.chat.composer

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import io.github.mangi.eta.ui.components.EtaMonospace
import io.github.mangi.eta.ui.components.pane.rememberGlassShadowOutsets
import io.github.mangi.eta.ui.components.rememberDrawPhasePulse
import io.github.mangi.eta.ui.model.ComposerBreadcrumb
import io.github.mangi.eta.ui.model.ComposerCallbacks
import io.github.mangi.eta.ui.model.ComposerItemIcon
import io.github.mangi.eta.ui.model.ComposerItemKind
import io.github.mangi.eta.ui.model.ComposerPopupPage
import io.github.mangi.eta.ui.model.ComposerPopupStatus
import io.github.mangi.eta.ui.model.ComposerPopupUiState
import io.github.mangi.eta.ui.model.ComposerSuggestionItem
import io.github.mangi.eta.ui.model.ComposerTriggerKind
import top.yukonga.miuix.kmp.anim.folmeSpring
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.glass.GlassPopupDefaults
import top.yukonga.miuix.kmp.glass.glassPanel
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.AiScan
import top.yukonga.miuix.kmp.icon.symbol.Annotation
import top.yukonga.miuix.kmp.icon.symbol.ChevronBackward
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.Compress
import top.yukonga.miuix.kmp.icon.symbol.Computer
import top.yukonga.miuix.kmp.icon.symbol.Document
import top.yukonga.miuix.kmp.icon.symbol.File
import top.yukonga.miuix.kmp.icon.symbol.Folder
import top.yukonga.miuix.kmp.icon.symbol.GlobalVpn
import top.yukonga.miuix.kmp.icon.symbol.MemoryFunction
import top.yukonga.miuix.kmp.icon.symbol.MoreConnections
import top.yukonga.miuix.kmp.icon.symbol.Notes
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.icon.symbol.Share
import top.yukonga.miuix.kmp.icon.symbol.Widget
import top.yukonga.miuix.kmp.material.GlassDefaults
import top.yukonga.miuix.kmp.material.GlassShadows
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.symbol.SymbolWeights
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.MiuixIndication
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

private val ComposerPanelMaxHeight = 276.dp
private val ComposerPanelCornerRadius = 24.dp
private val ComposerItemRowRadius = 15.dp
private val ComposerItemMinHeight = 44.dp
private val ComposerBreadcrumbHeight = 32.dp

/**
 * 聊天输入框上方的 `/` 命令与 `@` 引用玻璃候选浮层：
 * - 与下方输入胶囊共用 `GlassShape(24.dp)`、实时 `chatBackdrop` 采样、`GlassShadows.Regular` 与无 Shader 降级；
 * - 透明度与几何解耦：`folmeSpring(0.84f, 0.28f)` + `tween(80ms)` 呼出，`folmeSpring(0.95f, 0.20f)` + `tween(120ms)` 收起；
 * - 列表项不抢焦点，保证点选期间软键盘不闪烁；挂接 `NavigationBackHandler`，首按返回仅关面板不收键盘。
 */
@Composable
internal fun ComposerPopupOverlay(
    state: ComposerPopupUiState,
    callbacks: ComposerCallbacks,
    backdrop: Backdrop?,
    modifier: Modifier = Modifier,
) {
    val visible = state.isVisible
    var retainedState by remember { mutableStateOf(state) }
    if (visible) {
        retainedState = state
    }

    val motionProgress by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = if (visible) {
            folmeSpring(damping = 0.84f, response = 0.28f, visibilityThreshold = 0.001f)
        } else {
            folmeSpring(damping = 0.95f, response = 0.20f, visibilityThreshold = 0.001f)
        },
        label = "composer_popup_geometry",
    )
    val contentAlpha by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(
            durationMillis = if (visible) 80 else 120,
            easing = LinearEasing,
        ),
        label = "composer_popup_alpha",
    )

    NavigationBackHandler(
        state = rememberNavigationEventState(currentInfo = NavigationEventInfo.None),
        isBackEnabled = visible,
        onBackCompleted = {
            if (state.page != ComposerPopupPage.Root) {
                callbacks.onNavigateBackSubpage()
            } else {
                callbacks.onDismissPopup()
            }
        },
    )

    if (!visible && motionProgress <= 0.002f && contentAlpha <= 0.002f) {
        return
    }

    val displayState = if (visible) state else retainedState
    val colors = MiuixTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val panelShape = remember { GlassShape(ComposerPanelCornerRadius) }
    val shadow = GlassShadows.Regular
    val shadowOutsets = rememberGlassShadowOutsets(shadow)
    val panelMaterial = GlassPopupDefaults.material()
    val panelStroke = GlassPopupDefaults.stroke()

    Box(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                val p = motionProgress.coerceAtLeast(0f)
                alpha = contentAlpha.coerceIn(0f, 1f)
                transformOrigin = TransformOrigin(0.5f, 1f)
                if (visible) {
                    scaleX = 0.96f + 0.04f * p
                    scaleY = 0.92f + 0.08f * p
                    translationY = (1f - p) * 12.dp.toPx()
                } else {
                    val s = 0.95f + 0.05f * p
                    scaleX = s
                    scaleY = s
                    translationY = (1f - p) * 8.dp.toPx()
                }
                outsets = shadowOutsets
            }
            .glassPanel(
                backdrop = backdrop,
                shape = panelShape,
                style = GlassDefaults.style(isDark),
                alpha = 1f,
                material = panelMaterial,
                stroke = panelStroke,
                shadow = shadow,
                shading = false,
                fallback = Modifier
                    .squircleSurface(
                        color = colors.surfaceContainer,
                        cornerRadius = ComposerPanelCornerRadius,
                    )
                    .squircleBorder(
                        width = 0.5.dp,
                        color = colors.outline.copy(alpha = 0.45f),
                        cornerRadius = ComposerPanelCornerRadius,
                    ),
            )
            .animateContentSize(
                animationSpec = folmeSpring(damping = 0.92f, response = 0.22f),
            )
            .heightIn(max = ComposerPanelMaxHeight),
    ) {
        AnimatedContent(
            targetState = displayState.page,
            transitionSpec = {
                val goingBackToRoot = targetState is ComposerPopupPage.Root && initialState !is ComposerPopupPage.Root
                if (goingBackToRoot) {
                    (slideInHorizontally(tween(140)) { -it / 5 } + fadeIn(tween(120)))
                        .togetherWith(slideOutHorizontally(tween(110)) { it / 5 } + fadeOut(tween(90)))
                } else {
                    (slideInHorizontally(tween(140)) { it / 5 } + fadeIn(tween(120)))
                        .togetherWith(slideOutHorizontally(tween(110)) { -it / 5 } + fadeOut(tween(90)))
                }
            },
            contentKey = { page ->
                when (page) {
                    is ComposerPopupPage.Root -> "root"
                    is ComposerPopupPage.McpTools -> "mcp:${page.serverId}"
                    is ComposerPopupPage.DirectoryBrowse -> "dir:${page.currentPath}"
                }
            },
            label = "composer_popup_subpage",
        ) { page ->
            Column(modifier = Modifier.fillMaxWidth()) {
                when (page) {
                    is ComposerPopupPage.McpTools -> {
                        ComposerSubpageHeader(
                            title = page.serverName,
                            interactive = visible,
                            onBack = callbacks.onNavigateBackSubpage,
                        )
                    }
                    is ComposerPopupPage.DirectoryBrowse -> {
                        ComposerBreadcrumbBar(
                            breadcrumbs = page.breadcrumbs,
                            interactive = visible,
                            onBack = callbacks.onNavigateBackSubpage,
                            onSelectBreadcrumb = callbacks.onNavigateBreadcrumb,
                        )
                    }
                    ComposerPopupPage.Root -> Unit
                }

                ComposerPopupBody(
                    state = displayState,
                    interactive = visible,
                    callbacks = callbacks,
                )
            }
        }
    }
}

@Composable
private fun ComposerSubpageHeader(
    title: String,
    interactive: Boolean,
    onBack: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(ComposerBreadcrumbHeight + 6.dp)
            .padding(start = 10.dp, end = 16.dp, top = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .clickable(enabled = interactive, role = Role.Button, onClick = onBack)
                .padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = rememberSymbolPainter(MiuixIcons.Symbol.ChevronBackward),
                contentDescription = "返回",
                modifier = Modifier.size(16.dp),
                tint = colors.onSurfaceVariantActions,
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = title,
                style = MiuixTheme.textStyles.footnote1.copy(
                    fontWeight = FontWeight.Medium,
                ),
                color = colors.onSurfaceContainer,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ComposerBreadcrumbBar(
    breadcrumbs: List<ComposerBreadcrumb>,
    interactive: Boolean,
    onBack: () -> Unit,
    onSelectBreadcrumb: (ComposerBreadcrumb) -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val rowState = rememberLazyListState()
    LaunchedEffect(breadcrumbs.size, breadcrumbs.lastOrNull()?.path) {
        if (breadcrumbs.isNotEmpty()) {
            rowState.animateScrollToItem(breadcrumbs.lastIndex)
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(ComposerBreadcrumbHeight + 6.dp)
            .padding(start = 10.dp, end = 12.dp, top = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(RoundedCornerShape(8.dp))
                .clickable(enabled = interactive, role = Role.Button, onClick = onBack),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = rememberSymbolPainter(MiuixIcons.Symbol.ChevronBackward),
                contentDescription = "返回上级",
                modifier = Modifier.size(15.dp),
                tint = colors.onSurfaceVariantActions,
            )
        }
        LazyRow(
            state = rowState,
            modifier = Modifier
                .weight(1f)
                .height(ComposerBreadcrumbHeight)
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    // 右侧柔和渐隐，提示长路径可横向滑动。
                    drawRect(
                        brush = Brush.horizontalGradient(
                            0.84f to Color.Black,
                            1.0f to Color.Transparent,
                        ),
                        blendMode = BlendMode.DstIn,
                    )
                },
            verticalAlignment = Alignment.CenterVertically,
            contentPadding = PaddingValues(start = 2.dp, end = 18.dp),
        ) {
            itemsIndexed(
                items = breadcrumbs,
                key = { index, crumb -> "${index}_${crumb.path}" },
            ) { index, crumb ->
                val isCurrent = index == breadcrumbs.lastIndex
                if (index > 0) {
                    Icon(
                        painter = rememberSymbolPainter(MiuixIcons.Symbol.ChevronForward),
                        contentDescription = null,
                        modifier = Modifier
                            .padding(horizontal = 2.dp)
                            .size(12.dp),
                        tint = colors.onSurfaceVariantActions.copy(alpha = 0.65f),
                    )
                }
                Text(
                    text = crumb.label,
                    style = MiuixTheme.textStyles.footnote1.copy(
                        fontFamily = if (index > 0) EtaMonospace else null,
                        fontSize = 12.5.sp,
                        fontWeight = if (isCurrent) FontWeight.Medium else FontWeight.Normal,
                    ),
                    color = if (isCurrent) colors.onSurfaceContainer else colors.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(enabled = interactive && !isCurrent, role = Role.Button) {
                            onSelectBreadcrumb(crumb)
                        }
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                )
            }
        }
    }
}

private sealed interface ComposerListEntry {
    val key: String

    data class GroupHeader(
        override val key: String,
        val title: String,
        val isFirst: Boolean,
    ) : ComposerListEntry

    data class Item(
        override val key: String,
        val item: ComposerSuggestionItem,
    ) : ComposerListEntry
}

@Composable
private fun ComposerPopupBody(
    state: ComposerPopupUiState,
    interactive: Boolean,
    callbacks: ComposerCallbacks,
) {
    val entries = remember(state.groups, state.isFiltered) {
        buildList {
            state.groups.forEachIndexed { groupIndex, group ->
                if (group.items.isEmpty()) return@forEachIndexed
                if (!state.isFiltered && group.title.isNotBlank()) {
                    add(
                        ComposerListEntry.GroupHeader(
                            key = "hdr:${group.id}",
                            title = group.title,
                            isFirst = groupIndex == 0,
                        ),
                    )
                }
                group.items.forEach { item ->
                    add(ComposerListEntry.Item(key = "item:${item.id}", item = item))
                }
            }
        }
    }

    if (entries.isEmpty()) {
        when {
            state.showSkeleton -> ComposerSkeletonRows()
            state.status == ComposerPopupStatus.EMPTY -> ComposerEmptyHint(state.triggerKind)
            else -> Spacer(modifier = Modifier.height(8.dp))
        }
        return
    }

    val listState = rememberLazyListState()
    LaunchedEffect(state.query, state.page) {
        if (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0) {
            listState.scrollToItem(0)
        }
    }
    LaunchedEffect(state.highlightedItemId, entries.size) {
        val targetId = state.highlightedItemId ?: return@LaunchedEffect
        val targetIndex = entries.indexOfFirst { it is ComposerListEntry.Item && it.item.id == targetId }
        if (targetIndex < 0) return@LaunchedEffect
        val visible = listState.layoutInfo.visibleItemsInfo
        if (visible.isNotEmpty() && visible.none { it.index == targetIndex }) {
            listState.animateScrollToItem(targetIndex)
        }
    }

    val haptic = LocalHapticFeedback.current
    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxWidth()
            .overScrollVertical()
            .scrollEndHaptic(HapticFeedbackType.TextHandleMove),
        contentPadding = PaddingValues(vertical = 8.dp),
    ) {
        itemsIndexed(
            items = entries,
            key = { _, entry -> entry.key },
            contentType = { _, entry ->
                when (entry) {
                    is ComposerListEntry.GroupHeader -> "header"
                    is ComposerListEntry.Item -> "item"
                }
            },
        ) { _, entry ->
            when (entry) {
                is ComposerListEntry.GroupHeader -> {
                    Text(
                        text = entry.title,
                        style = MiuixTheme.textStyles.footnote2.copy(
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                        color = MiuixTheme.colorScheme.onSurfaceVariantActions,
                        maxLines = 1,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                start = 20.dp,
                                end = 20.dp,
                                top = if (entry.isFirst) 2.dp else 10.dp,
                                bottom = 4.dp,
                            ),
                    )
                }
                is ComposerListEntry.Item -> {
                    ComposerSuggestionRow(
                        item = entry.item,
                        highlighted = entry.item.id == state.highlightedItemId,
                        interactive = interactive,
                        onSelect = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            callbacks.onSelectSuggestion(entry.item)
                        },
                        onDrill = if (entry.item.drillable) {
                            {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                callbacks.onDrillItem(entry.item)
                            }
                        } else {
                            null
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ComposerSuggestionRow(
    item: ComposerSuggestionItem,
    highlighted: Boolean,
    interactive: Boolean,
    onSelect: () -> Unit,
    onDrill: (() -> Unit)?,
) {
    val colors = MiuixTheme.colorScheme
    val isDark = colors.background.luminance() < 0.5f
    val pressedColor = GlassPopupDefaults.itemPressedColor()
    val interactionSource = remember { MutableInteractionSource() }
    val itemIndication = remember(pressedColor) {
        MiuixIndication(
            color = pressedColor.copy(alpha = 1f),
            pressAlpha = pressedColor.alpha,
        )
    }
    val highlightBg = if (highlighted) {
        if (isDark) Color.White.copy(alpha = 0.09f) else Color.Black.copy(alpha = 0.06f)
    } else {
        Color.Transparent
    }
    val titleColor = when {
        !item.enabled -> colors.onSurfaceContainer.copy(alpha = 0.38f)
        item.selected -> colors.primary
        else -> colors.onSurfaceContainer
    }
    val iconTint = when {
        !item.enabled -> colors.onSurfaceContainer.copy(alpha = 0.34f)
        item.selected || item.drillable -> colors.primary
        else -> colors.onSurfaceContainer.copy(alpha = 0.80f)
    }
    val subtitleColor = if (item.enabled) {
        colors.onSurfaceVariantSummary
    } else {
        colors.onSurfaceVariantSummary.copy(alpha = 0.5f)
    }

    val highlightedTitle = remember(item.title, item.matchRanges, colors.primary) {
        buildMatchedTitle(
            title = item.title,
            matchRanges = item.matchRanges,
            highlightColor = colors.primary,
        )
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ComposerItemMinHeight)
            .padding(horizontal = 7.dp)
            .squircleSurface(
                color = highlightBg,
                cornerRadius = ComposerItemRowRadius,
            )
            .clickable(
                interactionSource = interactionSource,
                indication = itemIndication,
                enabled = interactive && item.enabled,
                role = Role.Button,
                onClick = onSelect,
            )
            .padding(
                start = 13.dp,
                end = if (onDrill != null) 4.dp else 13.dp,
                top = 8.dp,
                bottom = 8.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ComposerLeadingIcon(
            icon = item.icon,
            tint = iconTint,
            modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = highlightedTitle,
                style = MiuixTheme.textStyles.body1.copy(
                    fontSize = 15.sp,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.Medium,
                    fontFamily = if (item.useMonospaceTitle) EtaMonospace else null,
                ),
                color = titleColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!item.subtitle.isNullOrBlank()) {
                Text(
                    text = item.subtitle,
                    style = MiuixTheme.textStyles.footnote1.copy(
                        fontSize = 12.5.sp,
                        lineHeight = 16.sp,
                    ),
                    color = subtitleColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // 右侧严格只放单一弱提示（互斥）：已选勾选 > 目录可下钻 > 无框弱文字尾标。
        when {
            item.selected -> {
                Icon(
                    painter = rememberSymbolPainter(MiuixIcons.Symbol.Ok, weight = SymbolWeights.Max),
                    contentDescription = null,
                    modifier = Modifier
                        .padding(start = 8.dp)
                        .size(16.dp),
                    tint = colors.primary,
                )
            }
            onDrill != null -> {
                Box(
                    modifier = Modifier
                        .size(width = 40.dp, height = 36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(enabled = interactive && item.enabled, role = Role.Button, onClick = onDrill),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = rememberSymbolPainter(MiuixIcons.Symbol.ChevronForward),
                        contentDescription = if (item.kind == ComposerItemKind.MCP_SERVER) "查看工具" else "进入目录",
                        modifier = Modifier.size(14.dp),
                        tint = colors.onSurfaceVariantActions,
                    )
                }
            }
            !item.sourceTag.isNullOrBlank() -> {
                Text(
                    text = item.sourceTag,
                    style = MiuixTheme.textStyles.footnote2.copy(fontSize = 12.sp),
                    color = colors.onSurfaceVariantActions,
                    maxLines = 1,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun ComposerLeadingIcon(
    icon: ComposerItemIcon,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Icon(
        painter = rememberSymbolPainter(icon.toMiuixSymbol()),
        contentDescription = null,
        modifier = modifier,
        tint = tint,
    )
}

private fun ComposerItemIcon.toMiuixSymbol(): VariableSymbol = when (this) {
    ComposerItemIcon.COMPACT -> MiuixIcons.Symbol.Compress
    ComposerItemIcon.STOP -> MiuixIcons.Symbol.Close1
    ComposerItemIcon.TERMINAL -> MiuixIcons.Symbol.Computer
    ComposerItemIcon.BROWSER -> MiuixIcons.Symbol.GlobalVpn
    ComposerItemIcon.EXPORT -> MiuixIcons.Symbol.Share
    ComposerItemIcon.MCP -> MiuixIcons.Symbol.MoreConnections
    ComposerItemIcon.SKILL -> MiuixIcons.Symbol.Widget
    ComposerItemIcon.FOLDER -> MiuixIcons.Symbol.Folder
    ComposerItemIcon.FILE -> MiuixIcons.Symbol.File
    ComposerItemIcon.MEMORY -> MiuixIcons.Symbol.MemoryFunction
    ComposerItemIcon.FOCUS -> MiuixIcons.Symbol.AiScan
    ComposerItemIcon.RAPPORT -> MiuixIcons.Symbol.Notes
    ComposerItemIcon.BRIEF -> MiuixIcons.Symbol.Document
    ComposerItemIcon.CHAT -> MiuixIcons.Symbol.Annotation
}

private fun buildMatchedTitle(
    title: String,
    matchRanges: List<IntRange>,
    highlightColor: Color,
): AnnotatedString {
    if (matchRanges.isEmpty() || title.isEmpty()) return AnnotatedString(title)
    return buildAnnotatedString {
        append(title)
        matchRanges.forEach { range ->
            val start = range.first.coerceIn(0, title.length)
            val end = (range.last + 1).coerceIn(start, title.length)
            if (end > start) {
                addStyle(
                    style = SpanStyle(
                        color = highlightColor,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    start = start,
                    end = end,
                )
            }
        }
    }
}

@Composable
private fun ComposerSkeletonRows() {
    val pulseAlpha = rememberDrawPhasePulse(
        active = true,
        minAlpha = 0.45f,
        periodMs = 1_600,
    )
    val placeholderColor = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        repeat(2) { index ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(28.dp)
                    .graphicsLayer { alpha = pulseAlpha?.value ?: 1f },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(18.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(placeholderColor),
                )
                Box(
                    modifier = Modifier
                        .width(if (index == 0) 136.dp else 104.dp)
                        .height(13.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(placeholderColor),
                )
            }
        }
    }
}

@Composable
private fun ComposerEmptyHint(triggerKind: ComposerTriggerKind?) {
    val text = when (triggerKind) {
        ComposerTriggerKind.SLASH -> "没有匹配的命令或技能"
        ComposerTriggerKind.AT -> "没有匹配的上下文引用"
        null -> "没有匹配结果"
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            maxLines = 1,
        )
    }
}
