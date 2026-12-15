package io.github.mangi.eta.ui.components.browser

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.browser.AgentBrowserSession
import io.github.mangi.eta.agent.browser.BrowserSessionSnapshot
import io.github.mangi.eta.agent.browser.BrowserViewportMode
import io.github.mangi.eta.ui.components.StatusRunning
import io.github.mangi.eta.ui.components.StatusSuccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.ArrowDown
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.Computer
import top.yukonga.miuix.kmp.icon.symbol.ExpandLess
import top.yukonga.miuix.kmp.icon.symbol.Phone
import top.yukonga.miuix.kmp.icon.symbol.SmallWindow
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal enum class BrowserDockMode {
    Hidden,
    MicroCapsule,
    ExpandedStage,
}

internal enum class BrowserDockUserPreference {
    Auto,
    Expanded,
    Collapsed,
    Dismissed,
}

/**
 * 手机竖屏输入框上方浏览器舞台的纯函数状态机。
 *
 * 原则：AI 活跃操控时自动平滑展开画廊舞台；一旦出现软键盘、排队消息或待发附件，
 * 或本轮浏览结束后静默收敛，自动礼让为 48dp 微缩胶囊，不挤压聊天输入区。
 */
internal fun resolveBrowserDockMode(
    snapshot: BrowserSessionSnapshot,
    userPreference: BrowserDockUserPreference,
    recentlyActive: Boolean,
    isKeyboardVisible: Boolean,
    hasInputDeckConflict: Boolean,
    suppressedByCompanionPane: Boolean,
): BrowserDockMode {
    if (!snapshot.available || suppressedByCompanionPane) return BrowserDockMode.Hidden
    if (userPreference == BrowserDockUserPreference.Dismissed && !snapshot.isAgentActive && !snapshot.needsUserAttention) {
        return BrowserDockMode.Hidden
    }
    if (isKeyboardVisible || hasInputDeckConflict) {
        return BrowserDockMode.MicroCapsule
    }
    return when (userPreference) {
        BrowserDockUserPreference.Expanded -> BrowserDockMode.ExpandedStage
        BrowserDockUserPreference.Collapsed -> BrowserDockMode.MicroCapsule
        BrowserDockUserPreference.Dismissed -> BrowserDockMode.MicroCapsule
        BrowserDockUserPreference.Auto -> {
            if (snapshot.isAgentActive || snapshot.needsUserAttention || recentlyActive) {
                BrowserDockMode.ExpandedStage
            } else {
                BrowserDockMode.MicroCapsule
            }
        }
    }
}

/**
 * 手机端锚定在聊天输入框正上方的灵动浏览器舞台（48dp 微缩胶囊 ↔ ~208dp 画廊装裱舞台 ↔ 全屏接管）。
 */
@Composable
internal fun ChatBrowserDockStage(
    session: AgentBrowserSession,
    snapshot: BrowserSessionSnapshot,
    isKeyboardVisible: Boolean,
    hasInputDeckConflict: Boolean,
    suppressedByCompanionPane: Boolean,
    onOpenFullBrowser: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current

    var userPreference by rememberSaveable(session.hashCode()) {
        mutableStateOf(BrowserDockUserPreference.Auto)
    }
    var recentlyActive by remember(session) { mutableStateOf(false) }

    // AI 新发起浏览器操作时唤醒舞台；结束后保留 2.5s 余韵再平滑收敛为微缩胶囊。
    LaunchedEffect(snapshot.isAgentActive, snapshot.lastAgentToolCallId, snapshot.needsUserAttention) {
        if (snapshot.isAgentActive || snapshot.needsUserAttention) {
            recentlyActive = true
            if (userPreference == BrowserDockUserPreference.Dismissed) {
                userPreference = BrowserDockUserPreference.Auto
            }
        } else if (recentlyActive) {
            delay(IDLE_COLLAPSE_DELAY_MS)
            recentlyActive = false
        }
    }

    val mode = resolveBrowserDockMode(
        snapshot = snapshot,
        userPreference = userPreference,
        recentlyActive = recentlyActive,
        isKeyboardVisible = isKeyboardVisible,
        hasInputDeckConflict = hasInputDeckConflict,
        suppressedByCompanionPane = suppressedByCompanionPane,
    )

    AnimatedVisibility(
        visible = mode != BrowserDockMode.Hidden,
        enter = fadeIn(tween(180)) + expandVertically(
            animationSpec = spring(dampingRatio = 0.86f, stiffness = 420f),
            expandFrom = Alignment.Bottom,
        ),
        exit = fadeOut(tween(140)) + shrinkVertically(
            animationSpec = spring(dampingRatio = 0.92f, stiffness = 480f),
            shrinkTowards = Alignment.Bottom,
        ),
        modifier = modifier,
    ) {
        val isExpanded = mode == BrowserDockMode.ExpandedStage
        val containerCorner by animateDpAsState(
            targetValue = if (isExpanded) 22.dp else 18.dp,
            animationSpec = spring(dampingRatio = 0.86f, stiffness = 420f),
            label = "browser_dock_corner",
        )
        val dragOffsetY = remember { Animatable(0f) }
        val collapseThresholdPx = with(density) { 36.dp.toPx() }
        val colors = MiuixTheme.colorScheme
        val borderColor = when {
            snapshot.needsUserAttention -> colors.primary.copy(alpha = 0.55f)
            snapshot.isAgentActive -> colors.primary.copy(alpha = 0.28f)
            else -> colors.outline.copy(alpha = 0.26f)
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 8.dp)
                .graphicsLayer { translationY = dragOffsetY.value }
                .squircleSurface(
                    color = colors.surfaceContainerHigh,
                    cornerRadius = containerCorner,
                )
                .squircleBorder(
                    width = if (snapshot.needsUserAttention) 1.dp else 0.75.dp,
                    color = borderColor,
                    cornerRadius = containerCorner,
                )
                .pointerInput(isExpanded) {
                    detectVerticalDragGestures(
                        onVerticalDrag = { _, dragAmount ->
                            val clamped = (dragOffsetY.value + dragAmount * 0.55f).coerceIn(-36f, 72f)
                            scope.launch { dragOffsetY.snapTo(clamped) }
                        },
                        onDragEnd = {
                            val current = dragOffsetY.value
                            scope.launch {
                                dragOffsetY.animateTo(
                                    0f,
                                    spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = 460f),
                                )
                            }
                            if (isExpanded && current > collapseThresholdPx) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                userPreference = BrowserDockUserPreference.Collapsed
                            } else if (!isExpanded && current < -collapseThresholdPx * 0.7f) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                userPreference = BrowserDockUserPreference.Expanded
                            } else if (isExpanded && current < -collapseThresholdPx) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onOpenFullBrowser()
                            }
                        },
                        onDragCancel = {
                            scope.launch { dragOffsetY.animateTo(0f, spring(stiffness = 460f)) }
                        },
                    )
                },
        ) {
            AnimatedContent(
                targetState = isExpanded,
                transitionSpec = {
                    fadeIn(tween(170)) togetherWith fadeOut(tween(120))
                },
                label = "browser_dock_content",
            ) { expanded ->
                if (expanded) {
                    ExpandedBrowserStageContent(
                        session = session,
                        snapshot = snapshot,
                        onCollapse = { userPreference = BrowserDockUserPreference.Collapsed },
                        onOpenFullBrowser = onOpenFullBrowser,
                        onToggleViewportMode = {
                            val next = if (snapshot.viewportMode == BrowserViewportMode.DESKTOP) {
                                BrowserViewportMode.MOBILE
                            } else {
                                BrowserViewportMode.DESKTOP
                            }
                            scope.launch(Dispatchers.IO) {
                                session.setViewportModeFromUser(context.applicationContext, next)
                            }
                        },
                        onResolveDialog = { accept ->
                            scope.launch(Dispatchers.IO) {
                                session.resolvePendingDialogFromUser(accept = accept)
                            }
                        },
                    )
                } else {
                    MicroBrowserCapsuleContent(
                        session = session,
                        snapshot = snapshot,
                        onExpand = { userPreference = BrowserDockUserPreference.Expanded },
                        onOpenFullBrowser = onOpenFullBrowser,
                        onDismiss = { userPreference = BrowserDockUserPreference.Dismissed },
                    )
                }
            }
        }
    }
}

@Composable
private fun MicroBrowserCapsuleContent(
    session: AgentBrowserSession,
    snapshot: BrowserSessionSnapshot,
    onExpand: () -> Unit,
    onOpenFullBrowser: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val statusText = resolveStageStatusLine(snapshot)
    val subText = snapshot.host.ifBlank { snapshot.displayUrl.take(40) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onExpand)
            .padding(start = 10.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BrowserMicroLens(session = session, snapshot = snapshot)
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(
                            when {
                                snapshot.isAgentActive || snapshot.isLoading -> StatusRunning
                                else -> StatusSuccess
                            },
                        ),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = statusText,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (subText.isNotBlank()) {
                Text(
                    text = subText,
                    style = MiuixTheme.textStyles.footnote2,
                    color = colors.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        BrowserStageActionPill(
            label = stringResource(R.string.browser_stage_takeover),
            highlighted = snapshot.needsUserAttention,
            onClick = onOpenFullBrowser,
        )
        IconButton(
            onClick = onExpand,
            minWidth = 30.dp,
            minHeight = 30.dp,
        ) {
            Icon(
                painter = rememberSymbolPainter(MiuixIcons.Symbol.ExpandLess),
                contentDescription = stringResource(R.string.browser_stage_expand),
                modifier = Modifier.size(16.dp),
                tint = colors.onSurfaceVariantActions,
            )
        }
        if (!snapshot.isAgentActive) {
            IconButton(
                onClick = onDismiss,
                minWidth = 28.dp,
                minHeight = 28.dp,
            ) {
                Icon(
                    painter = rememberSymbolPainter(MiuixIcons.Symbol.Close1),
                    contentDescription = stringResource(R.string.browser_stage_dismiss),
                    modifier = Modifier.size(14.dp),
                    tint = colors.onSurfaceVariantActions,
                )
            }
        }
    }
}

@Composable
private fun ExpandedBrowserStageContent(
    session: AgentBrowserSession,
    snapshot: BrowserSessionSnapshot,
    onCollapse: () -> Unit,
    onOpenFullBrowser: () -> Unit,
    onToggleViewportMode: () -> Unit,
    onResolveDialog: (Boolean) -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val isDesktop = snapshot.viewportMode == BrowserViewportMode.DESKTOP

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // 顶部柔和拖拽指示条
        Box(
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .size(width = 30.dp, height = 3.5.dp)
                .clip(CircleShape)
                .background(colors.onSurface.copy(alpha = 0.16f)),
        )

        // 画廊装裱内衬活体画布（同心 14dp 圆角，外框 22dp - 8dp 留白）
        BrowserLiveCanvas(
            session = session,
            snapshot = snapshot,
            cornerRadius = 14.dp,
            useLiveSurface = true,
            allowInlineTouch = false,
            onCanvasClick = onOpenFullBrowser,
            modifier = Modifier
                .fillMaxWidth()
                .height(STAGE_CANVAS_HEIGHT),
        )

        snapshot.pendingDialog?.let { dialog ->
            BrowserPendingDialogBanner(
                dialog = dialog,
                onConfirm = { onResolveDialog(true) },
                onCancel = { onResolveDialog(false) },
            )
        }

        // 极简画廊底栏：状态 + 桌面/移动切换 + 接管 + 收起
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(if (snapshot.isAgentActive || snapshot.isLoading) StatusRunning else StatusSuccess),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = resolveStageStatusLine(snapshot),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val hostLine = snapshot.host.ifBlank { snapshot.title }
                if (hostLine.isNotBlank()) {
                    Text(
                        text = hostLine,
                        style = MiuixTheme.textStyles.footnote2,
                        color = colors.onSurfaceVariantSummary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            IconButton(
                onClick = onToggleViewportMode,
                minWidth = 30.dp,
                minHeight = 30.dp,
            ) {
                Icon(
                    painter = rememberSymbolPainter(if (isDesktop) MiuixIcons.Symbol.Computer else MiuixIcons.Symbol.Phone),
                    contentDescription = stringResource(
                        if (isDesktop) R.string.browser_stage_mobile_mode else R.string.browser_stage_desktop_mode,
                    ),
                    modifier = Modifier.size(16.dp),
                    tint = if (isDesktop) colors.primary else colors.onSurfaceVariantActions,
                )
            }
            BrowserStageActionPill(
                label = stringResource(R.string.browser_stage_takeover),
                highlighted = snapshot.needsUserAttention || snapshot.isAgentActive,
                onClick = onOpenFullBrowser,
            )
            IconButton(
                onClick = onOpenFullBrowser,
                minWidth = 30.dp,
                minHeight = 30.dp,
            ) {
                Icon(
                    painter = rememberSymbolPainter(MiuixIcons.Symbol.SmallWindow),
                    contentDescription = stringResource(R.string.browser_stage_fullscreen),
                    modifier = Modifier.size(16.dp),
                    tint = colors.onSurfaceVariantActions,
                )
            }
            IconButton(
                onClick = onCollapse,
                minWidth = 30.dp,
                minHeight = 30.dp,
            ) {
                Icon(
                    painter = rememberSymbolPainter(MiuixIcons.Symbol.ArrowDown),
                    contentDescription = stringResource(R.string.browser_stage_collapse),
                    modifier = Modifier.size(16.dp),
                    tint = colors.onSurfaceVariantActions,
                )
            }
        }
    }
}

@Composable
internal fun resolveStageStatusLine(snapshot: BrowserSessionSnapshot): String = when {
    snapshot.isUserControlling -> stringResource(R.string.browser_stage_user_controlling)
    !snapshot.activeActionLabel.isNullOrBlank() -> snapshot.activeActionLabel
    snapshot.isLoading -> stringResource(R.string.tool_browser_loading, snapshot.progress)
    snapshot.isAgentActive -> stringResource(R.string.browser_stage_running)
    snapshot.title.isNotBlank() -> snapshot.title
    else -> snapshot.host.ifBlank { stringResource(R.string.tool_browser_use) }
}

private val STAGE_CANVAS_HEIGHT = 176.dp
private const val IDLE_COLLAPSE_DELAY_MS = 2_500L
