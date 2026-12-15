package io.github.mangi.eta.ui.components.browser

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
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
import io.github.mangi.eta.ui.components.pane.rememberGlassShadowOutsets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.glass.glassPanel
import top.yukonga.miuix.kmp.glass.glassPress
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.material.GlassDefaults
import top.yukonga.miuix.kmp.material.GlassEdgeStrokes
import top.yukonga.miuix.kmp.material.GlassMaterials
import top.yukonga.miuix.kmp.material.GlassShadows
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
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
 * 手机竖屏输入框上方灵动浏览器舞台的纯函数状态机。
 *
 * 原则：
 * - 浏览与思考工具循环期间保持稳定展开，避免模型每次思考间隙反复展开/折叠；
 * - 仅在 AI 开始流式输出正文回答、用户主动收起或软键盘/输入附件区出现时，平滑收敛为居中玻璃胶囊；
 * - 本轮对话结束后经短暂停留自动收起隐藏，不长期滞留在输入框上方。
 */
internal fun resolveBrowserDockMode(
    snapshot: BrowserSessionSnapshot,
    isStreaming: Boolean,
    activeInCurrentTurn: Boolean,
    userPreference: BrowserDockUserPreference,
    yieldedToReply: Boolean,
    postTurnSettling: Boolean,
    isKeyboardVisible: Boolean,
    hasInputDeckConflict: Boolean,
    suppressedByCompanionPane: Boolean,
): BrowserDockMode {
    if (!snapshot.available || suppressedByCompanionPane) return BrowserDockMode.Hidden
    if (snapshot.needsUserAttention) {
        return if (isKeyboardVisible || hasInputDeckConflict) {
            BrowserDockMode.MicroCapsule
        } else {
            BrowserDockMode.ExpandedStage
        }
    }
    if (isStreaming &&
        !activeInCurrentTurn &&
        !snapshot.isAgentActive &&
        !snapshot.isUserControlling &&
        userPreference != BrowserDockUserPreference.Expanded
    ) {
        return BrowserDockMode.Hidden
    }
    if (!isStreaming &&
        !snapshot.isAgentActive &&
        !snapshot.isUserControlling &&
        !postTurnSettling &&
        userPreference != BrowserDockUserPreference.Expanded
    ) {
        return BrowserDockMode.Hidden
    }
    if (userPreference == BrowserDockUserPreference.Dismissed && !snapshot.isAgentActive) {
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
            if (yieldedToReply && !snapshot.isAgentActive) {
                BrowserDockMode.MicroCapsule
            } else {
                BrowserDockMode.ExpandedStage
            }
        }
    }
}

/**
 * 手机端锚定在聊天输入框正上方的 Miuix 玻璃灵动浏览器舞台。
 *
 * 同一块玻璃面板在「居中 40dp 灵动胶囊 ↔ 全宽同心圆角画廊预览 ↔ 收起关闭」之间连续变形，
 * 与下方悬浮输入胶囊共享一致的 Miuix Glass 材质、边光与阴影层级。
 */
@Composable
internal fun ChatBrowserDockStage(
    session: AgentBrowserSession,
    snapshot: BrowserSessionSnapshot,
    isStreaming: Boolean,
    isStreamingReplyText: Boolean,
    isKeyboardVisible: Boolean,
    hasInputDeckConflict: Boolean,
    suppressedByCompanionPane: Boolean,
    glassBackdrop: Backdrop?,
    onOpenFullBrowser: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current

    var userPreference by rememberSaveable(session.hashCode()) {
        mutableStateOf(BrowserDockUserPreference.Auto)
    }
    var yieldedToReply by remember(session) { mutableStateOf(false) }
    var postTurnSettling by remember(session) { mutableStateOf(false) }
    var hadStreamingTurn by remember(session) { mutableStateOf(isStreaming) }
    var activeInCurrentTurn by remember(session) { mutableStateOf(snapshot.isAgentActive) }

    // 只有本轮真正触发过浏览器工具时才显现舞台，避免多轮热保留期间纯文字追问误弹出旧网页。
    LaunchedEffect(isStreaming) {
        if (isStreaming) {
            activeInCurrentTurn = snapshot.isAgentActive || snapshot.needsUserAttention
        }
    }

    // AI 浏览或工具间隙思考期间保持稳定展开；仅在转向流式输出最终正文时平滑让位为居中玻璃胶囊。
    LaunchedEffect(
        isStreaming,
        isStreamingReplyText,
        snapshot.isAgentActive,
        snapshot.lastAgentToolCallId,
        snapshot.needsUserAttention,
    ) {
        if (snapshot.isAgentActive || snapshot.needsUserAttention) {
            activeInCurrentTurn = true
            yieldedToReply = false
            if (userPreference == BrowserDockUserPreference.Dismissed) {
                userPreference = BrowserDockUserPreference.Auto
            }
        } else if (isStreaming && isStreamingReplyText) {
            delay(REPLY_YIELD_DELAY_MS)
            yieldedToReply = true
        } else if (!isStreaming) {
            // 对话收尾停顿阶段维持当前形态，避免结束前多跳一次变形。
        } else {
            yieldedToReply = false
        }
    }

    // 对话轮次结束时先平滑收起舞台并暂停离屏 WebView（零前端占位与后台耗电），
    // 保留短暂多轮热会话窗口供用户连续追问，超时无交互再彻底回收页面。
    LaunchedEffect(
        isStreaming,
        snapshot.available,
        snapshot.isUserControlling,
        snapshot.needsUserAttention,
        suppressedByCompanionPane,
        userPreference,
    ) {
        if (isStreaming) {
            hadStreamingTurn = true
            postTurnSettling = false
            return@LaunchedEffect
        }
        if (suppressedByCompanionPane || !snapshot.available) {
            postTurnSettling = false
            return@LaunchedEffect
        }
        if (snapshot.isUserControlling ||
            snapshot.needsUserAttention ||
            userPreference == BrowserDockUserPreference.Expanded
        ) {
            postTurnSettling = false
            session.setIdlePaused(false)
            return@LaunchedEffect
        }
        if (!hadStreamingTurn) return@LaunchedEffect
        if (activeInCurrentTurn && userPreference == BrowserDockUserPreference.Auto) {
            postTurnSettling = true
            delay(POST_TURN_SETTLE_DELAY_MS)
            postTurnSettling = false
        } else {
            // 未在本轮使用浏览器或用户已主动收起/关闭时不再延迟滞留。
            postTurnSettling = false
        }
        yieldedToReply = false
        // 等待退场动画收尾后再暂停离屏 WebView，避免收起瞬间画布闪白。
        delay(EXIT_CLEANUP_DELAY_MS)
        session.setIdlePaused(true)
        delay(IDLE_PAGE_RELEASE_DELAY_MS)
        session.releaseIdlePageAsync()
        hadStreamingTurn = false
        activeInCurrentTurn = false
        if (userPreference != BrowserDockUserPreference.Auto) {
            userPreference = BrowserDockUserPreference.Auto
        }
    }

    val mode = resolveBrowserDockMode(
        snapshot = snapshot,
        isStreaming = isStreaming,
        activeInCurrentTurn = activeInCurrentTurn,
        userPreference = userPreference,
        yieldedToReply = yieldedToReply,
        postTurnSettling = postTurnSettling,
        isKeyboardVisible = isKeyboardVisible,
        hasInputDeckConflict = hasInputDeckConflict,
        suppressedByCompanionPane = suppressedByCompanionPane,
    )

    val shadow = GlassShadows.Regular
    val shadowOutsets = rememberGlassShadowOutsets(shadow)

    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.BottomCenter,
    ) {
        AnimatedVisibility(
            visible = mode != BrowserDockMode.Hidden,
            enter = fadeIn(tween(220)) +
                scaleIn(
                    initialScale = 0.88f,
                    transformOrigin = TransformOrigin(0.5f, 1f),
                    animationSpec = spring(dampingRatio = 0.80f, stiffness = 380f),
                ) +
                expandVertically(
                    animationSpec = spring(dampingRatio = 0.84f, stiffness = 360f),
                    expandFrom = Alignment.Bottom,
                    clip = false,
                ),
            exit = fadeOut(tween(180)) +
                scaleOut(
                    targetScale = 0.90f,
                    transformOrigin = TransformOrigin(0.5f, 1f),
                    animationSpec = tween(180),
                ) +
                shrinkVertically(
                    animationSpec = spring(dampingRatio = 0.92f, stiffness = 440f),
                    shrinkTowards = Alignment.Bottom,
                    clip = false,
                ),
        ) {
            val isExpanded = mode == BrowserDockMode.ExpandedStage
            val dragOffsetY = remember { Animatable(0f) }
            val collapseThresholdPx = with(density) { 32.dp.toPx() }
            val colors = MiuixTheme.colorScheme
            val isDark = colors.surface.luminance() < 0.5f
            val fallbackBg = if (!isDark && colors.surfaceContainer == colors.surface) {
                Color(0xFFF5F6F8)
            } else {
                colors.surfaceContainer
            }
            val fallbackBorder = if (snapshot.needsUserAttention) {
                colors.primary.copy(alpha = 0.48f)
            } else {
                colors.outline.copy(alpha = 0.45f)
            }
            // 24dp 连续圆角在 40dp 胶囊态自动贴合为 20dp 正胶囊，展开态与下方输入胶囊同径，变形零着色器重建。
            val dockShape = remember { GlassShape(24.dp) }
            val glassActive = glassBackdrop != null && isRuntimeShaderSupported()

            Box(
                modifier = Modifier
                    .padding(top = 4.dp)
                    .graphicsLayer {
                        val dy = dragOffsetY.value
                        translationY = dy
                        val stretch = (dy / 420f).coerceIn(-0.025f, 0.035f)
                        scaleX = 1f - stretch * 0.6f
                        scaleY = 1f - stretch * 0.35f
                        outsets = shadowOutsets
                    }
                    .glassPanel(
                        backdrop = glassBackdrop,
                        shape = dockShape,
                        style = GlassDefaults.style(isDark),
                        material = GlassMaterials.puredThinGlass(isDark),
                        stroke = GlassEdgeStrokes.forTheme(
                            isDark = isDark,
                            light = GlassEdgeStrokes.SmallLight,
                            dark = GlassEdgeStrokes.SmallDark,
                        ),
                        shadow = shadow,
                        shading = false,
                        fallback = Modifier
                            .squircleSurface(
                                color = fallbackBg,
                                cornerRadius = 24.dp,
                            )
                            .squircleBorder(
                                width = if (snapshot.needsUserAttention) 1.dp else 0.5.dp,
                                color = fallbackBorder,
                                cornerRadius = 24.dp,
                            ),
                    )
                    .then(
                        if (snapshot.needsUserAttention && glassActive) {
                            Modifier.border(1.dp, colors.primary.copy(alpha = 0.5f), dockShape)
                        } else {
                            Modifier
                        },
                    )
                    .pointerInput(isExpanded, isStreaming, snapshot.isAgentActive) {
                        detectVerticalDragGestures(
                            onVerticalDrag = { _, dragAmount ->
                                val clamped = (dragOffsetY.value + dragAmount * 0.52f).coerceIn(-36f, 68f)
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
                                } else if (!isExpanded && current < -collapseThresholdPx * 0.65f) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    userPreference = BrowserDockUserPreference.Expanded
                                } else if (!isExpanded && current > collapseThresholdPx) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    userPreference = BrowserDockUserPreference.Dismissed
                                    if (!isStreaming && !snapshot.isAgentActive) {
                                        session.releaseIdlePageAsync()
                                    }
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
                contentAlignment = Alignment.BottomCenter,
            ) {
                AnimatedContent(
                    targetState = isExpanded,
                    contentAlignment = Alignment.BottomCenter,
                    transitionSpec = {
                        (fadeIn(tween(180, delayMillis = 45)) + scaleIn(
                            initialScale = 0.96f,
                            animationSpec = spring(dampingRatio = 0.84f, stiffness = 380f),
                        )) togetherWith fadeOut(tween(110)) using SizeTransform(clip = false) { _, _ ->
                            spring(dampingRatio = 0.82f, stiffness = 360f)
                        }
                    },
                    label = "browser_dock_morph",
                ) { expanded ->
                    if (expanded) {
                        ExpandedBrowserStageContent(
                            session = session,
                            snapshot = snapshot,
                            onCollapse = { userPreference = BrowserDockUserPreference.Collapsed },
                            onOpenFullBrowser = onOpenFullBrowser,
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
                        )
                    }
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
) {
    val colors = MiuixTheme.colorScheme
    val interactionSource = remember { MutableInteractionSource() }
    val statusText = resolveStageStatusLine(snapshot)

    Row(
        modifier = Modifier
            .widthIn(min = 168.dp, max = 264.dp)
            .height(40.dp)
            .glassPress(interactionSource)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onExpand,
            )
            .padding(start = 9.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BrowserMicroLens(session = session, snapshot = snapshot)
        BrowserStatusDot(active = snapshot.isAgentActive || snapshot.isLoading)
        Text(
            text = statusText,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Medium,
            color = colors.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Icon(
            painter = rememberSymbolPainter(MiuixIcons.Symbol.ChevronForward),
            contentDescription = stringResource(R.string.browser_stage_expand),
            modifier = Modifier
                .size(13.dp)
                .graphicsLayer { rotationZ = -90f },
            tint = colors.onSurfaceVariantActions,
        )
    }
}

@Composable
private fun ExpandedBrowserStageContent(
    session: AgentBrowserSession,
    snapshot: BrowserSessionSnapshot,
    onCollapse: () -> Unit,
    onOpenFullBrowser: () -> Unit,
    onResolveDialog: (Boolean) -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val statusText = resolveStageStatusLine(snapshot)
    val hostHint = snapshot.host.takeIf { it.isNotBlank() && !statusText.contains(it, ignoreCase = true) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // 桌面模式按 16:10 完整比例微缩呈现整块 1280×800 桌面屏，移动模式保持克制高度配合智能运镜。
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val targetCanvasHeight = if (snapshot.viewportMode == BrowserViewportMode.DESKTOP) {
                (maxWidth / DESKTOP_STAGE_ASPECT).coerceIn(STAGE_MIN_CANVAS_HEIGHT, STAGE_DESKTOP_MAX_HEIGHT)
            } else {
                STAGE_MOBILE_CANVAS_HEIGHT
            }
            val canvasHeight by animateDpAsState(
                targetValue = targetCanvasHeight,
                animationSpec = spring(dampingRatio = 0.84f, stiffness = 360f),
                label = "browser_stage_canvas_height",
            )
            // 同心 18dp 圆角画廊内衬（外玻璃壳 24dp - 6dp 留白），轻描边托住纯白网页边缘。
            BrowserLiveCanvas(
                session = session,
                snapshot = snapshot,
                cornerRadius = 18.dp,
                useLiveSurface = true,
                allowInlineTouch = false,
                clipToViewport = true,
                showFloatingActionLabel = false,
                onCanvasClick = onOpenFullBrowser,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(canvasHeight)
                    .squircleBorder(
                        width = 0.5.dp,
                        color = colors.outline.copy(alpha = if (isDark) 0.22f else 0.16f),
                        cornerRadius = 18.dp,
                    ),
            )
        }

        snapshot.pendingDialog?.let { dialog ->
            BrowserPendingDialogBanner(
                dialog = dialog,
                onConfirm = { onResolveDialog(true) },
                onCancel = { onResolveDialog(false) },
                modifier = Modifier.padding(horizontal = 2.dp),
            )
        }

        // 克制单行底栏：呼吸状态点 + 语义标题 · 域名 + 仅保留「接管」与「收起」两个主控。
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(34.dp)
                .padding(start = 6.dp, end = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            BrowserStatusDot(active = snapshot.isAgentActive || snapshot.isLoading)
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text(
                    text = statusText,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (hostHint != null) {
                    Text(
                        text = hostHint,
                        fontSize = 11.5.sp,
                        color = colors.onSurfaceVariantSummary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            BrowserStageActionPill(
                label = stringResource(R.string.browser_stage_takeover),
                highlighted = snapshot.needsUserAttention || snapshot.isAgentActive,
                onClick = onOpenFullBrowser,
            )
            IconButton(
                onClick = onCollapse,
                minWidth = 30.dp,
                minHeight = 30.dp,
            ) {
                Icon(
                    painter = rememberSymbolPainter(MiuixIcons.Symbol.ChevronForward),
                    contentDescription = stringResource(R.string.browser_stage_collapse),
                    modifier = Modifier
                        .size(14.dp)
                        .graphicsLayer { rotationZ = 90f },
                    tint = colors.onSurfaceVariantActions,
                )
            }
        }
    }
}

@Composable
private fun BrowserStatusDot(
    active: Boolean,
    modifier: Modifier = Modifier,
) {
    val color = if (active) StatusRunning else StatusSuccess
    val haloProgress = if (active) {
        val infinite = rememberInfiniteTransition(label = "browser_status_dot")
        val progress by infinite.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(1_350, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "browser_status_halo",
        )
        progress
    } else {
        0f
    }

    Canvas(modifier = modifier.size(12.dp)) {
        val coreR = 3.dp.toPx()
        if (active) {
            val ringR = coreR + haloProgress * 3.dp.toPx()
            drawCircle(
                color = color.copy(alpha = (1f - haloProgress) * 0.42f),
                radius = ringR,
            )
        }
        drawCircle(color = color, radius = coreR)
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

private const val DESKTOP_STAGE_ASPECT = 1.6f
private val STAGE_MIN_CANVAS_HEIGHT = 168.dp
private val STAGE_MOBILE_CANVAS_HEIGHT = 176.dp
private val STAGE_DESKTOP_MAX_HEIGHT = 224.dp
private const val REPLY_YIELD_DELAY_MS = 1_200L
private const val POST_TURN_SETTLE_DELAY_MS = 900L
private const val EXIT_CLEANUP_DELAY_MS = 280L
private const val IDLE_PAGE_RELEASE_DELAY_MS = 90_000L
