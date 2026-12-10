package io.github.mangi.eta.agent.overlay.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.overlay.AgentOverlayDockGeometry
import io.github.mangi.eta.agent.overlay.AgentOverlayPhase
import io.github.mangi.eta.agent.overlay.AgentOverlayState
import io.github.mangi.eta.agent.overlay.OverlayAnchor
import io.github.mangi.eta.agent.overlay.OverlayDockEdge
import io.github.mangi.eta.agent.overlay.OverlayRect
import io.github.mangi.eta.agent.overlay.localizedText
import io.github.mangi.eta.agent.virtualdisplay.VirtualDisplaySnapshot
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.Compress
import top.yukonga.miuix.kmp.icon.symbol.Edit
import top.yukonga.miuix.kmp.icon.symbol.ExpandLess
import top.yukonga.miuix.kmp.icon.symbol.Pause
import top.yukonga.miuix.kmp.icon.symbol.Play
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 空间多态流体浮窗（运行在常驻全屏舞台画布内，窗口尺寸恒定不变，彻底杜绝跨进程扩缩窗闪烁）：
 * - 停靠顶中时呈现完整文字状态胶囊（后台虚拟屏激活时右侧嵌 18×32.dp 实时微缩镜）；
 * - 拖向屏幕两侧时连续收拢变形为微缩画中画挂件（48×86.dp）或圆润灵动扣（42×42.dp）；
 * - 向屏幕外侧轻拨（或点击展开面板中的"贴边收起"）时滑入边缘化为 20×58.dp 的呼吸光刃耳标；
 * - 处于侧边缩小态时，展开面板提供"恢复顶部胶囊"一键飞回顶中文字胶囊。
 */
@Composable
internal fun AgentOverlayCapsule(
    state: AgentOverlayState,
    spatialState: AgentOverlaySpatialState,
    expanded: Boolean,
    yielded: Boolean,
    onToggleExpanded: () -> Unit,
    onCollapse: () -> Unit,
    onTuckToEdge: () -> Unit,
    onRestoreTopCapsule: () -> Unit,
    onCollapsedSettled: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
    onSupplementModeChange: (Boolean) -> Unit,
    onSupplement: (String) -> Unit,
    virtualDisplay: VirtualDisplaySnapshot = VirtualDisplaySnapshot.Inactive,
    onTakeOverVirtualDisplay: () -> Unit = {},
    onResumeVirtualDisplay: () -> Unit = {},
    onFullscreenVirtualDisplay: () -> Unit = {},
    onTapVirtualCanvas: (Float, Float, Boolean) -> Unit = { _, _, _ -> },
    onSwipeVirtualCanvas: (Float, Float, Float, Float, Int) -> Unit = { _, _, _, _, _ -> },
) {
    if (virtualDisplay.materializingToMain) return

    var entered by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { entered = true }
    val entrance by animateFloatAsState(
        targetValue = if (entered) 1f else 0f,
        animationSpec = tween(durationMillis = 240, easing = SmoothOutEasing),
        label = "overlay_entrance",
    )

    var supplementMode by remember { mutableStateOf(false) }
    val supplementText = remember { TextFieldState() }
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current

    fun setSupplementMode(enabled: Boolean) {
        onSupplementModeChange(enabled)
        supplementMode = enabled
        if (!enabled) supplementText.clearText()
    }

    // 收起键盘后再切换窗口焦点，避免输入法在窗口失焦瞬间闪退或残留。
    fun leaveSupplementMode(then: () -> Unit = {}) {
        focusManager.clearFocus(force = true)
        keyboard?.hide()
        scope.launch {
            delay(80)
            setSupplementMode(false)
            then()
        }
    }

    LaunchedEffect(expanded) {
        if (!expanded && supplementMode) leaveSupplementMode()
    }

    // 为 Agent 前台手势让路：快速淡出放行，手势结束后柔和淡回。
    val clearance by animateFloatAsState(
        targetValue = if (yielded) 1f else 0f,
        animationSpec = if (yielded) {
            tween(durationMillis = 180, easing = FastOutLinearInEasing)
        } else {
            tween(durationMillis = 240, easing = SmoothOutEasing)
        },
        label = "capsule_clearance",
    )

    val expandProgress by animateFloatAsState(
        targetValue = if (expanded) 1f else 0f,
        animationSpec = spring(
            dampingRatio = 0.88f,
            stiffness = 420f,
            visibilityThreshold = 0.002f,
        ),
        label = "overlay_stage_expand",
        finishedListener = {
            if (!expanded) onCollapsedSettled()
        },
    )

    val pressScale by animateFloatAsState(
        targetValue = if (spatialState.isPressed && !expanded) 0.95f else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 720f),
        label = "overlay_press_scale",
    )

    val accent by animateColorAsState(overlayPhaseAccent(state.phase), tween(240), label = "capsule_accent")
    val statusText = state.status.localizedText()
    val isPeekAnchor = spatialState.anchor is OverlayAnchor.EdgePeek
    val isDockedAtSide = spatialState.anchor !is OverlayAnchor.TopCenter
    val accessibilityLabel = stringResource(
        if (isPeekAnchor) R.string.overlay_peek_restore else R.string.overlay_capsule_toggle,
        statusText,
    )

    val vdActive = virtualDisplay.active
    val density = LocalDensity.current
    val stageTargetWidthPx = with(density) {
        (if (vdActive) StageCapsuleWidth else DefaultCapsuleWidth).roundToPx()
    }
    val showStageContent = expanded || expandProgress > 0.003f

    val vesselShape = remember(spatialState, vdActive) {
        PolymorphicOverlayShape(
            spatialState = spatialState,
            virtualDisplayActiveProvider = { vdActive },
            expandProgressProvider = { expandProgress.coerceIn(0f, 1f) },
        )
    }

    val surfaceBg = MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.96f)
    val borderBase = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.09f)

    Box(modifier = Modifier.fillMaxSize()) {
        // 展开态全屏微暗环境遮罩：点击舞台外任意空白区域平滑飞回停靠点。
        if (showStageContent) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        alpha = 0.13f * expandProgress.coerceIn(0f, 1f) * (1f - clearance)
                    }
                    .background(Color.Black)
                    .then(
                        if (expanded) {
                            Modifier.pointerInput(supplementMode) {
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    down.consume()
                                    do {
                                        val event = awaitPointerEvent()
                                        event.changes.forEach { it.consume() }
                                    } while (event.changes.any { it.pressed })
                                    if (supplementMode) {
                                        leaveSupplementMode { onCollapse() }
                                    } else {
                                        onCollapse()
                                    }
                                }
                            }
                        } else {
                            Modifier
                        },
                    ),
            )
        }

        SpatialVesselPositioner(
            spatialState = spatialState,
            expanded = expanded,
            expandProgressProvider = { expandProgress },
            stageTargetWidthPx = stageTargetWidthPx,
            vesselModifier = Modifier
                .semantics { contentDescription = accessibilityLabel }
                .graphicsLayer {
                    val exp = expandProgress.coerceIn(0f, 1f)
                    val peek = spatialState.peekProgress.coerceIn(0f, 1f) * (1f - exp)
                    val yieldShrink = 1f - 0.08f * clearance
                    val entryScale = lerp(0.92f, 1f, entrance)
                    val combinedScale = pressScale * yieldShrink * entryScale
                    scaleX = combinedScale
                    scaleY = combinedScale
                    alpha = entrance * (1f - clearance)
                    // 贴边耳标态按贴靠边缘做缩放锚点，避免按压反馈把耳标拉开屏幕边缘露出缝隙。
                    transformOrigin = when {
                        peek > 0.5f && spatialState.activeEdge == OverlayDockEdge.LEFT -> TransformOrigin(0f, 0.5f)
                        peek > 0.5f && spatialState.activeEdge == OverlayDockEdge.RIGHT -> TransformOrigin(1f, 0.5f)
                        spatialState.anchor is OverlayAnchor.TopCenter && exp < 0.1f -> TransformOrigin(0.5f, 0f)
                        else -> TransformOrigin(0.5f, 0.5f)
                    }
                    val elevationDp = lerp(10.dp, 3.dp, peek)
                    shadowElevation = elevationDp.toPx()
                    ambientShadowColor = accent
                    spotShadowColor = accent
                    shape = vesselShape
                    clip = true
                }
                .background(surfaceBg)
                .drawWithContent {
                    drawContent()
                    val outline = vesselShape.createOutline(size, layoutDirection, this)
                    if (outline is Outline.Rounded) {
                        val path = Path().apply { addRoundRect(outline.roundRect) }
                        drawPath(
                            path = path,
                            color = borderBase,
                            style = Stroke(width = 0.75.dp.toPx()),
                        )
                    }
                }
                .then(
                    if (expanded) {
                        // 拦截舞台卡片内部的空白衬底触摸，防止误穿透触发背景遮罩收起。
                        Modifier.pointerInput(Unit) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = true)
                                down.consume()
                            }
                        }
                    } else {
                        Modifier
                    },
                ),
            virtualDisplayActive = vdActive,
            capsuleContent = {
                CollapsedCapsuleRow(
                    state = state,
                    statusText = statusText,
                    accent = accent,
                    virtualDisplay = virtualDisplay,
                )
            },
            miniContent = {
                if (vdActive) {
                    VirtualDisplayMiniPip(
                        snapshot = virtualDisplay,
                        phase = state.phase,
                        accent = accent,
                    )
                } else {
                    OverlayMiniOrb(
                        phase = state.phase,
                        accent = accent,
                    )
                }
            },
            peekContent = {
                OverlayEdgePeekBlade(
                    phase = state.phase,
                    edge = spatialState.activeEdge,
                    accent = accent,
                    touchSequence = virtualDisplay.touchEffect?.sequence ?: 0L,
                )
            },
            stageContent = if (showStageContent) {
                {
                    ExpandedStagePanel(
                        state = state,
                        statusText = statusText,
                        accent = accent,
                        isDockedAtSide = isDockedAtSide,
                        supplementMode = supplementMode,
                        supplementText = supplementText,
                        virtualDisplay = virtualDisplay,
                        onHeaderClick = {
                            if (supplementMode) {
                                leaveSupplementMode { onToggleExpanded() }
                            } else {
                                onToggleExpanded()
                            }
                        },
                        onEnterSupplement = { setSupplementMode(true) },
                        onCancelSupplement = { leaveSupplementMode() },
                        onSendSupplement = {
                            val text = supplementText.text.toString().trim()
                            if (text.isNotBlank()) leaveSupplementMode { onSupplement(text) }
                        },
                        onPause = onPause,
                        onResume = onResume,
                        onRestoreTopCapsule = {
                            if (supplementMode) {
                                leaveSupplementMode { onRestoreTopCapsule() }
                            } else {
                                onRestoreTopCapsule()
                            }
                        },
                        onTuckToEdge = {
                            if (supplementMode) {
                                leaveSupplementMode { onTuckToEdge() }
                            } else {
                                onTuckToEdge()
                            }
                        },
                        onStop = onStop,
                        onTakeOverVirtualDisplay = onTakeOverVirtualDisplay,
                        onResumeVirtualDisplay = onResumeVirtualDisplay,
                        onFullscreenVirtualDisplay = onFullscreenVirtualDisplay,
                        onTapVirtualCanvas = onTapVirtualCanvas,
                        onSwipeVirtualCanvas = onSwipeVirtualCanvas,
                    )
                }
            } else {
                null
            },
        )
    }
}

private class StageSizeHolder(var size: Size = Size.Zero)

/**
 * 常驻全屏舞台内的单遍测量与直接屏幕坐标定位容器。
 * 宿主舞台窗口固定为 `(0, 0, screenW, screenH)` 永不缩放，卡片直接按 `liveRect` 绝对像素摆放，零跳帧零拉伸。
 */
@Composable
private fun SpatialVesselPositioner(
    spatialState: AgentOverlaySpatialState,
    expanded: Boolean,
    expandProgressProvider: () -> Float,
    stageTargetWidthPx: Int,
    vesselModifier: Modifier,
    virtualDisplayActive: Boolean,
    capsuleContent: @Composable () -> Unit,
    miniContent: @Composable () -> Unit,
    peekContent: @Composable () -> Unit,
    stageContent: (@Composable () -> Unit)?,
) {
    val measuredStage = remember { StageSizeHolder() }

    Layout(
        content = {
            Layout(
                content = {
                    Box(Modifier.layoutId(ID_CAPSULE)) { capsuleContent() }
                    Box(Modifier.layoutId(ID_MINI)) { miniContent() }
                    Box(Modifier.layoutId(ID_PEEK)) { peekContent() }
                    if (stageContent != null) {
                        Box(Modifier.layoutId(ID_STAGE)) { stageContent() }
                    }
                },
                modifier = vesselModifier.layoutId(ID_VESSEL),
            ) { measurables, _ ->
                val vp = spatialState.viewport
                val metrics = spatialState.metrics
                val collapsedRect = spatialState.collapsedRect
                val expRaw = expandProgressProvider()
                val exp = expRaw.coerceIn(0f, 1f)
                val miniP = spatialState.miniProgress.coerceIn(0f, 1f)
                val peekP = spatialState.peekProgress.coerceIn(0f, 1f)

                val stagePlaceable = measurables.firstOrNull { it.layoutId == ID_STAGE }
                    ?.measure(Constraints.fixedWidth(stageTargetWidthPx.coerceAtLeast(1)))
                measuredStage.size = if (stagePlaceable != null) {
                    Size(stagePlaceable.width.toFloat(), stagePlaceable.height.toFloat())
                } else {
                    Size.Zero
                }

                val liveRect = if (stagePlaceable != null && (expanded || exp > 0.001f)) {
                    val targetStageRect = AgentOverlayDockGeometry.resolveExpandedStageRect(
                        originAnchor = spatialState.stageOriginAnchor,
                        viewport = vp,
                        metrics = metrics,
                        stageWidthPx = stagePlaceable.width.toFloat(),
                        stageHeightPx = stagePlaceable.height.toFloat(),
                    )
                    OverlayRect.lerp(collapsedRect, targetStageRect, expRaw)
                } else {
                    collapsedRect
                }

                val vesselW = liveRect.width.roundToInt().coerceAtLeast(1)
                val vesselH = liveRect.height.roundToInt().coerceAtLeast(1)

                val coverVisibility = (1f - exp * 1.65f).coerceIn(0f, 1f)
                val capsuleAlpha = ((1f - miniP * 1.45f) * (1f - peekP * 2f) * coverVisibility).coerceIn(0f, 1f)
                val miniAlpha = (((miniP - 0.12f) / 0.88f) * (1f - peekP * 1.35f) * coverVisibility).coerceIn(0f, 1f)
                val peekAlpha = (((peekP - 0.18f) / 0.82f) * coverVisibility).coerceIn(0f, 1f)

                // 胶囊行固定以标准胶囊宽度测量，确保向侧边收缩及拖回顶中过程中文字与微缩镜不重排跳动。
                val nominalCapsuleW = AgentOverlayDockGeometry.topCapsuleWidth(metrics, virtualDisplayActive)
                    .roundToInt()
                    .coerceAtLeast(1)
                val capsulePlaceable = if (capsuleAlpha > 0.005f) {
                    measurables.first { it.layoutId == ID_CAPSULE }.measure(
                        Constraints.fixed(
                            width = nominalCapsuleW,
                            height = metrics.topCapsuleHeightPx.roundToInt().coerceAtLeast(1),
                        ),
                    )
                } else {
                    null
                }

                val fixedVesselConstraints = Constraints.fixed(vesselW, vesselH)
                val miniPlaceable = if (miniAlpha > 0.005f) {
                    measurables.first { it.layoutId == ID_MINI }.measure(fixedVesselConstraints)
                } else {
                    null
                }
                val peekPlaceable = if (peekAlpha > 0.005f) {
                    measurables.first { it.layoutId == ID_PEEK }.measure(fixedVesselConstraints)
                } else {
                    null
                }

                layout(vesselW, vesselH) {
                    capsulePlaceable?.placeWithLayer(0, (vesselH - capsulePlaceable.height) / 2) {
                        alpha = capsuleAlpha
                    }
                    miniPlaceable?.placeWithLayer(0, 0) {
                        alpha = miniAlpha
                    }
                    peekPlaceable?.placeWithLayer(0, 0) {
                        alpha = peekAlpha
                    }
                    if (stagePlaceable != null) {
                        val stageAlpha = ((exp - 0.08f) / 0.72f).coerceIn(0f, 1f)
                        if (stageAlpha > 0.005f) {
                            val sw = stagePlaceable.width.toFloat().coerceAtLeast(1f)
                            val sh = stagePlaceable.height.toFloat().coerceAtLeast(1f)
                            val minRatio = minOf(collapsedRect.width / sw, collapsedRect.height / sh)
                                .coerceIn(0.42f, 1f)
                            val uniformScale = lerp(minRatio, 1f, exp)
                            val offsetX = ((vesselW - sw) * 0.5f).roundToInt()
                            val fromTop = spatialState.stageOriginAnchor is OverlayAnchor.TopCenter
                            val offsetY = if (fromTop) 0 else ((vesselH - sh) * 0.5f).roundToInt()
                            stagePlaceable.placeWithLayer(offsetX, offsetY) {
                                this.alpha = stageAlpha
                                scaleX = uniformScale
                                scaleY = uniformScale
                                transformOrigin = if (fromTop) {
                                    TransformOrigin(0.5f, 0f)
                                } else {
                                    TransformOrigin(0.5f, 0.5f)
                                }
                            }
                        }
                    }
                }
            }
        },
        modifier = Modifier.fillMaxSize(),
    ) { measurables, windowConstraints ->
        val winW = windowConstraints.maxWidth
        val winH = windowConstraints.maxHeight
        val vesselPlaceable = measurables.first().measure(
            Constraints(maxWidth = winW.coerceAtLeast(1), maxHeight = winH.coerceAtLeast(1)),
        )

        val vp = spatialState.viewport
        val metrics = spatialState.metrics
        val collapsedRect = spatialState.collapsedRect
        val expRaw = expandProgressProvider()
        val exp = expRaw.coerceIn(0f, 1f)

        val stageSize = measuredStage.size
        val liveRect = if (stageSize != Size.Zero && (expanded || exp > 0.001f)) {
            val targetStageRect = AgentOverlayDockGeometry.resolveExpandedStageRect(
                originAnchor = spatialState.stageOriginAnchor,
                viewport = vp,
                metrics = metrics,
                stageWidthPx = stageSize.width,
                stageHeightPx = stageSize.height,
            )
            OverlayRect.lerp(collapsedRect, targetStageRect, expRaw)
        } else {
            collapsedRect
        }

        layout(winW, winH) {
            vesselPlaceable.placeWithLayer(liveRect.left.roundToInt(), liveRect.top.roundToInt())
        }
    }
}

@Composable
private fun CollapsedCapsuleRow(
    state: AgentOverlayState,
    statusText: String,
    accent: Color,
    virtualDisplay: VirtualDisplaySnapshot,
) {
    Row(
        modifier = Modifier
            .fillMaxSize()
            .padding(
                start = 13.dp,
                end = if (virtualDisplay.active) 10.dp else 16.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OverlayPhaseIndicator(phase = state.phase, accent = accent)
        Spacer(Modifier.width(9.dp))
        Column(modifier = Modifier.weight(1f)) {
            StatusTextHeadline(statusText = statusText)
            ThoughtLine(thought = state.thought.takeIf { state.phase == AgentOverlayPhase.RUNNING }.orEmpty())
        }
        if (virtualDisplay.active) {
            Spacer(Modifier.width(8.dp))
            VirtualDisplayMicroLens(
                snapshot = virtualDisplay,
                accent = accent,
            )
        }
    }
}

@Composable
private fun ExpandedStagePanel(
    state: AgentOverlayState,
    statusText: String,
    accent: Color,
    isDockedAtSide: Boolean,
    supplementMode: Boolean,
    supplementText: TextFieldState,
    virtualDisplay: VirtualDisplaySnapshot,
    onHeaderClick: () -> Unit,
    onEnterSupplement: () -> Unit,
    onCancelSupplement: () -> Unit,
    onSendSupplement: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onRestoreTopCapsule: () -> Unit,
    onTuckToEdge: () -> Unit,
    onStop: () -> Unit,
    onTakeOverVirtualDisplay: () -> Unit,
    onResumeVirtualDisplay: () -> Unit,
    onFullscreenVirtualDisplay: () -> Unit,
    onTapVirtualCanvas: (Float, Float, Boolean) -> Unit,
    onSwipeVirtualCanvas: (Float, Float, Float, Float, Int) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onHeaderClick,
                )
                .padding(start = 14.dp, end = 16.dp, top = 11.dp, bottom = 9.5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OverlayPhaseIndicator(phase = state.phase, accent = accent)
            Spacer(Modifier.width(9.dp))
            Column(modifier = Modifier.weight(1f)) {
                StatusTextHeadline(statusText = statusText)
                ThoughtLine(thought = state.thought.takeIf { state.phase == AgentOverlayPhase.RUNNING }.orEmpty())
            }
        }

        Column(
            modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
        ) {
            if (virtualDisplay.active && !supplementMode) {
                VirtualDisplayStageSection(
                    snapshot = virtualDisplay,
                    accent = accent,
                    isPaused = state.phase == AgentOverlayPhase.PAUSED,
                    onTakeOver = onTakeOverVirtualDisplay,
                    onResumeAuto = onResumeVirtualDisplay,
                    onFullscreen = onFullscreenVirtualDisplay,
                    onTapCanvas = onTapVirtualCanvas,
                    onSwipeCanvas = onSwipeVirtualCanvas,
                )
                Spacer(Modifier.height(10.dp))
            }
            if (supplementMode) {
                OverlaySupplementInput(
                    state = supplementText,
                    onCancel = onCancelSupplement,
                    onSend = onSendSupplement,
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(
                        if (isDockedAtSide) 8.dp else 10.dp,
                        Alignment.CenterHorizontally,
                    ),
                ) {
                    CapsuleAction(
                        icon = MiuixIcons.Symbol.Edit,
                        label = stringResource(R.string.overlay_supplement),
                        tint = MiuixTheme.colorScheme.onSurface,
                        onClick = onEnterSupplement,
                    )
                    if (state.phase == AgentOverlayPhase.RUNNING) {
                        CapsuleAction(
                            icon = MiuixIcons.Symbol.Pause,
                            label = stringResource(R.string.overlay_pause),
                            tint = MiuixTheme.colorScheme.onSurface,
                            onClick = onPause,
                        )
                    } else if (state.phase == AgentOverlayPhase.PAUSED) {
                        CapsuleAction(
                            icon = MiuixIcons.Symbol.Play,
                            label = stringResource(R.string.overlay_resume),
                            tint = MiuixTheme.colorScheme.primary,
                            onClick = onResume,
                        )
                    }
                    if (isDockedAtSide) {
                        CapsuleAction(
                            icon = MiuixIcons.Symbol.ExpandLess,
                            label = stringResource(R.string.overlay_restore_top_capsule),
                            tint = MiuixTheme.colorScheme.onSurface,
                            onClick = onRestoreTopCapsule,
                        )
                    }
                    CapsuleAction(
                        icon = MiuixIcons.Symbol.Compress,
                        label = stringResource(R.string.overlay_tuck_edge),
                        tint = MiuixTheme.colorScheme.onSurface,
                        onClick = onTuckToEdge,
                    )
                    CapsuleAction(
                        icon = MiuixIcons.Symbol.Close1,
                        label = stringResource(R.string.action_stop),
                        tint = MiuixTheme.colorScheme.error,
                        onClick = onStop,
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusTextHeadline(statusText: String) {
    AnimatedContent(
        targetState = statusText,
        transitionSpec = {
            (slideInVertically(tween(220)) { it / 2 } + fadeIn(tween(220))) togetherWith
                (slideOutVertically(tween(180)) { -it / 2 } + fadeOut(tween(160))) using
                SizeTransform(clip = true) { _, _ -> snap() }
        },
        label = "capsule_status",
    ) { text ->
        Text(
            text = text,
            color = MiuixTheme.colorScheme.onSurface,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 思考尾句：单行、从左侧裁掉旧内容，让最新的字始终可见。
 * 流式增量只改文字，不做逐字动画；行的出现与消失用高度不变的淡入淡出，避免胶囊上下跳动。
 */
@Composable
private fun ThoughtLine(thought: String) {
    val shown = thought.isNotBlank()
    val alpha by animateFloatAsState(if (shown) 1f else 0f, tween(220), label = "thought_alpha")
    var lastThought by remember { mutableStateOf("") }
    if (shown) lastThought = thought
    Text(
        text = lastThought,
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        maxLines = 1,
        overflow = TextOverflow.StartEllipsis,
        modifier = Modifier
            .padding(top = 1.dp)
            .graphicsLayer { this.alpha = alpha },
    )
}

@Composable
private fun CapsuleAction(icon: VariableSymbol, label: String, tint: Color, onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        backgroundColor = MiuixTheme.colorScheme.surfaceContainerHigh,
        minWidth = 39.dp,
        minHeight = 34.dp,
        cornerRadius = 17.dp,
    ) {
        Icon(
            painter = rememberSymbolPainter(icon),
            contentDescription = label,
            modifier = Modifier.size(17.dp),
            tint = tint,
        )
    }
}

/**
 * 在绘制层实时读取变形因子的动态圆角形状。
 * 支持从胶囊对称圆角、画中画圆角、贴边耳标单侧直角到展开舞台大圆角的零重组连续插值。
 */
@Stable
private class PolymorphicOverlayShape(
    private val spatialState: AgentOverlaySpatialState,
    private val virtualDisplayActiveProvider: () -> Boolean,
    private val expandProgressProvider: () -> Float,
) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val vdActive = virtualDisplayActiveProvider()
        val miniP = spatialState.miniProgress.coerceIn(0f, 1f)
        val peekP = spatialState.peekProgress.coerceIn(0f, 1f)
        val expP = expandProgressProvider().coerceIn(0f, 1f)
        val edge = spatialState.activeEdge

        val miniBaseCorner: Dp = if (vdActive) MiniPipCorner else MiniOrbCorner
        val baseCollapsedCorner = lerp(CapsuleCorner, miniBaseCorner, miniP)
        val leftCollapsed = if (edge == OverlayDockEdge.LEFT) {
            lerp(baseCollapsedCorner, 0.dp, peekP)
        } else {
            lerp(baseCollapsedCorner, PeekInnerCorner, peekP)
        }
        val rightCollapsed = if (edge == OverlayDockEdge.RIGHT) {
            lerp(baseCollapsedCorner, 0.dp, peekP)
        } else {
            lerp(baseCollapsedCorner, PeekInnerCorner, peekP)
        }

        val stageCorner = if (vdActive) StageOuterCorner else ExpandedControlsCorner
        val maxRadius = size.minDimension * 0.5f
        val leftPx = with(density) { lerp(leftCollapsed, stageCorner, expP).toPx() }.coerceIn(0f, maxRadius)
        val rightPx = with(density) { lerp(rightCollapsed, stageCorner, expP).toPx() }.coerceIn(0f, maxRadius)

        return Outline.Rounded(
            RoundRect(
                rect = Rect(Offset.Zero, size),
                topLeft = CornerRadius(leftPx, leftPx),
                topRight = CornerRadius(rightPx, rightPx),
                bottomRight = CornerRadius(rightPx, rightPx),
                bottomLeft = CornerRadius(leftPx, leftPx),
            ),
        )
    }
}

private const val ID_VESSEL = "vessel"
private const val ID_CAPSULE = "capsule"
private const val ID_MINI = "mini"
private const val ID_PEEK = "peek"
private const val ID_STAGE = "stage"

private val CapsuleCorner = 24.dp
private val MiniPipCorner = 13.5.dp
private val MiniOrbCorner = 21.dp
private val PeekInnerCorner = 12.dp
private val ExpandedControlsCorner = 24.dp
private val StageOuterCorner = 28.dp
private val SmoothOutEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
