package io.github.mangi.eta.ui.screens.terminal

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.DecayAnimationSpec
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.rememberSplineBasedDecay
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.terminal.SgrStyle
import io.github.mangi.eta.agent.terminal.TerminalKey
import io.github.mangi.eta.agent.terminal.TerminalModifiers
import io.github.mangi.eta.agent.terminal.TerminalMouseAction
import io.github.mangi.eta.agent.terminal.TerminalMouseButton
import io.github.mangi.eta.agent.terminal.TerminalScreenBuffer
import io.github.mangi.eta.agent.terminal.extractSelectionText
import io.github.mangi.eta.agent.terminal.terminalCharWidth
import io.github.mangi.eta.ui.components.EtaMonospace
import io.github.mangi.eta.ui.components.TopLayer
import io.github.mangi.eta.ui.components.captureGlassBackdrop
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.components.pane.rememberGlassShadowOutsets
import io.github.mangi.eta.ui.components.rememberGlassBackdrop
import io.github.mangi.eta.ui.state.ConsoleFrame
import io.github.mangi.eta.ui.state.ConsoleUiState
import kotlin.math.abs
import kotlin.math.hypot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassPopupDefaults
import top.yukonga.miuix.kmp.glass.glassPanel
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Computer
import top.yukonga.miuix.kmp.icon.symbol.Copy
import top.yukonga.miuix.kmp.icon.symbol.Link
import top.yukonga.miuix.kmp.icon.symbol.MultiSelect
import top.yukonga.miuix.kmp.icon.symbol.Paste
import top.yukonga.miuix.kmp.material.GlassDefaults
import top.yukonga.miuix.kmp.material.GlassShadows
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.squircle.squircleBackground
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.LocalWindowComponentFrame

private val GRID_HORIZONTAL_PADDING = 8.dp
private val HANDLE_KNOB_RADIUS = 6.5.dp
private val HANDLE_HIT_RADIUS = 28.dp
private val EDGE_AUTOSCROLL_ZONE = 48.dp
private val EDGE_AUTOSCROLL_MAX_SPEED = 420.dp
private val PINCH_SLOP = 14.dp
private val ACTION_BAR_GAP = 10.dp
private val ACTION_BAR_SAFE_MARGIN = 10.dp
private val ACTION_BAR_CORNER = 22.dp

/** 软键盘动画或捏合缩放结束后的尺寸防抖时间，避免连续 SIGWINCH 导致 TUI 反复重绘。 */
private const val RESIZE_SETTLE_MS = 120L
private const val MONOSPACE_FONT_FEATURES = "'calt' 0, 'liga' 0"
private const val GLYPH_OVERFLOW_TOLERANCE = 1.08f
private const val DIM_ALPHA = 0.6f
private const val MAX_FLING_STEPS = 40
private const val CURSOR_BLINK_IDLE_MS = 520L
private const val CURSOR_BLINK_HOLD_OFF_MS = 280L
private const val CURSOR_BLINK_HOLD_ON_MS = 480L
private const val CURSOR_BLINK_MIN_ALPHA = 0.22f
private const val FLING_MIN_VELOCITY_PX = 120f
private val COMPOSING_STYLE = SgrStyle(underline = true)

/** 终端画布渲染所需的主题色；反显、光标、选区与组字预览显式持有默认色。 */
@Immutable
internal data class ConsolePalette(
    val foreground: Color,
    val background: Color,
    val composing: Color,
    val selection: Color,
    val handle: Color,
)

/** 单元格尺寸与基线（像素）；行高与列宽由同一份度量决定，保证画布网格与 PTY 尺寸严格一致。 */
@Immutable
internal data class ConsoleCellMetrics(
    val width: Float,
    val height: Float,
    val baseline: Float,
)

/**
 * 字形与同行 ASCII 合并段排版缓存：
 * 相同字符/段与字重字形组合只测量一次，绘制时动态着色。
 * 禁用编程连字并校验等宽特性，保证合并绘制与逐格回退的列坐标完全重合。
 */
internal class ConsoleGlyphCache(
    private val measurer: TextMeasurer,
    baseStyle: TextStyle,
) {
    private data class Key(val text: String, val bold: Boolean, val italic: Boolean)
    private data class VariantKey(val bold: Boolean, val italic: Boolean)

    private val effectiveBaseStyle = baseStyle.copy(fontFeatureSettings = MONOSPACE_FONT_FEATURES)
    private val singleLayouts = HashMap<Key, TextLayoutResult>()
    private val runLayouts = HashMap<Key, TextLayoutResult>()
    private val monospaceVariants = HashMap<VariantKey, Boolean>()
    private val cachedMetrics: ConsoleCellMetrics = measureMetrics()

    fun metrics(): ConsoleCellMetrics = cachedMetrics

    fun isAsciiMonospace(bold: Boolean, italic: Boolean): Boolean {
        val variant = VariantKey(bold, italic)
        monospaceVariants[variant]?.let { return it }
        val style = variantStyle(bold, italic)
        val expected = cachedMetrics.width
        val wZero = measureLineWidth("0000000000", style) / 10f
        val wNarrow = measureLineWidth("iiiiiiiiii", style) / 10f
        val wWide = measureLineWidth("WWWWWWWWWW", style) / 10f
        val tolerance = (expected * 0.04f).coerceIn(0.2f, 0.8f)
        val isMono = abs(wZero - expected) <= tolerance &&
            abs(wNarrow - expected) <= tolerance &&
            abs(wWide - expected) <= tolerance
        monospaceVariants[variant] = isMono
        return isMono
    }

    fun layout(text: String, bold: Boolean, italic: Boolean): TextLayoutResult {
        val key = Key(text, bold, italic)
        singleLayouts[key]?.let { return it }
        if (singleLayouts.size >= MAX_CACHED_GLYPHS) singleLayouts.clear()
        return measurer.measure(text, variantStyle(bold, italic), softWrap = false, maxLines = 1)
            .also { singleLayouts[key] = it }
    }

    fun runLayout(text: String, bold: Boolean, italic: Boolean): TextLayoutResult {
        val key = Key(text, bold, italic)
        runLayouts[key]?.let { return it }
        if (runLayouts.size >= MAX_CACHED_RUNS) runLayouts.clear()
        return measurer.measure(text, variantStyle(bold, italic), softWrap = false, maxLines = 1)
            .also { runLayouts[key] = it }
    }

    private fun measureMetrics(): ConsoleCellMetrics {
        val single = measurer.measure("0", effectiveBaseStyle, softWrap = false, maxLines = 1)
        val probeWidth = measureLineWidth("0000000000", effectiveBaseStyle) / 10f
        val cellWidth = (if (probeWidth > 0f) probeWidth else single.size.width.toFloat()).coerceAtLeast(1f)
        return ConsoleCellMetrics(
            width = cellWidth,
            height = single.size.height.toFloat().coerceAtLeast(1f),
            baseline = single.firstBaseline,
        )
    }

    private fun measureLineWidth(text: String, style: TextStyle): Float {
        val result = measurer.measure(text, style, softWrap = false, maxLines = 1)
        return if (result.lineCount > 0) result.getLineRight(0) else result.size.width.toFloat()
    }

    private fun variantStyle(bold: Boolean, italic: Boolean): TextStyle =
        if (!bold && !italic) {
            effectiveBaseStyle
        } else {
            effectiveBaseStyle.copy(
                fontWeight = if (bold) FontWeight.Bold else effectiveBaseStyle.fontWeight,
                fontStyle = if (italic) FontStyle.Italic else effectiveBaseStyle.fontStyle,
            )
        }

    private companion object {
        const val MAX_CACHED_GLYPHS = 4096
        const val MAX_CACHED_RUNS = 512
    }
}

/**
 * 纯 Compose 画布的像素级滚动与惯性 Fling 控制器：
 * `atBottom` 仅由像素偏移确定性决定，彻底根除 LazyColumn 异步测量导致的跟底抖动。
 */
@Stable
internal class ConsoleScrollState(
    private val scope: CoroutineScope,
    private val decaySpec: DecayAnimationSpec<Float>,
) {
    var snapshot by mutableStateOf(ConsoleScrollSnapshot())
        private set

    private var animationJob: Job? = null

    val scrollOffsetPx: Float get() = snapshot.scrollOffsetPx
    val maxScrollOffsetPx: Float get() = snapshot.maxScrollOffsetPx
    val keepBottomAnchored: Boolean get() = snapshot.keepBottomAnchored
    val isAtBottom: Boolean get() = snapshot.isAtBottom
    val hasLocalScrollback: Boolean get() = snapshot.hasLocalScrollback
    val showScrollToBottom: Boolean get() = snapshot.showScrollToBottom

    fun reconcile(
        newLineCount: Int,
        newCellHeightPx: Float,
        newViewportHeightPx: Float,
        oldCellHeightPx: Float = newCellHeightPx,
        anchorLineIndexDelta: Int = 0,
    ) {
        val next = reconcileConsoleScrollAfterLayout(
            current = snapshot,
            newLineCount = newLineCount,
            newCellHeightPx = newCellHeightPx,
            newViewportHeightPx = newViewportHeightPx,
            oldCellHeightPx = oldCellHeightPx,
            anchorLineIndexDelta = anchorLineIndexDelta,
        )
        if (next != snapshot) {
            snapshot = next
        }
    }

    fun scrollBy(deltaScrollOffsetPx: Float) {
        val next = applyConsoleUserScrollDelta(snapshot, deltaScrollOffsetPx)
        if (next != snapshot) {
            snapshot = next
        }
    }

    fun snapToBottom() {
        cancelAnimation()
        snapshot = snapConsoleScrollToBottom(snapshot)
    }

    fun animateToBottom() {
        cancelAnimation()
        val start = snapshot.scrollOffsetPx
        val target = snapshot.maxScrollOffsetPx
        if (target - start <= CONSOLE_AT_BOTTOM_EPSILON_PX) {
            snapshot = snapConsoleScrollToBottom(snapshot)
            return
        }
        animationJob = scope.launch {
            try {
                val anim = Animatable(start)
                anim.animateTo(target, animationSpec = tween(durationMillis = 220)) {
                    val currentMax = snapshot.maxScrollOffsetPx
                    val clamped = value.coerceIn(0f, currentMax)
                    val atBottom = (currentMax - clamped) <= CONSOLE_AT_BOTTOM_EPSILON_PX
                    snapshot = snapshot.copy(
                        scrollOffsetPx = if (atBottom) currentMax else clamped,
                        keepBottomAnchored = atBottom,
                    )
                }
                snapshot = snapConsoleScrollToBottom(snapshot)
            } catch (cancelled: CancellationException) {
                if (!currentCoroutineContext().isActive) throw cancelled
            }
        }
    }

    fun fling(velocityScrollOffsetPxPerSec: Float) {
        if (!velocityScrollOffsetPxPerSec.isFinite() || abs(velocityScrollOffsetPxPerSec) < FLING_MIN_VELOCITY_PX) {
            return
        }
        if (!snapshot.hasLocalScrollback) return
        cancelAnimation()
        animationJob = scope.launch {
            try {
                var lastValue = snapshot.scrollOffsetPx
                AnimationState(
                    initialValue = lastValue,
                    initialVelocity = velocityScrollOffsetPxPerSec,
                ).animateDecay(decaySpec) {
                    val delta = value - lastValue
                    lastValue = value
                    val before = snapshot
                    val next = applyConsoleUserScrollDelta(before, delta)
                    snapshot = next
                    val hitTop = delta < 0f && next.scrollOffsetPx <= 0f
                    val hitBottom = delta > 0f && next.isAtBottom
                    if (hitTop || hitBottom) {
                        cancelAnimation()
                    }
                }
            } catch (cancelled: CancellationException) {
                if (!currentCoroutineContext().isActive) throw cancelled
            }
        }
    }

    fun cancelAnimation() {
        animationJob?.cancel()
        animationJob = null
    }
}

private enum class GesturePhase {
    IDLE_PENDING,
    LOCAL_SCROLL,
    STEP_SCROLL,
    MOUSE_DRAG,
    LONG_PRESS_SELECT,
    LONG_PRESS_MOUSE_PENDING,
    TWO_FINGER_PENDING,
    PINCH_ZOOM,
    TWO_FINGER_SCROLL,
}

/**
 * 纯 Compose 单张全屏终端画布：
 * - 零 SurfaceView，100% 兼容 Miuix `captureGlassBackdrop` 与 `miuix-nav` 原生转场；
 * - 同行同样式单宽 ASCII 合并绘制 + 宽字符/非等宽逐格回退 + OSC 8 细下划线；
 * - DECSCUSR 光标形态（BLOCK / UNDERLINE / BAR）与聚焦空闲温和闪烁；
 * - 单/双指手势统一状态机：单击、滚动/Fling、鼠标协议、备用屏滚屏、捏合缩放、长按划选与手柄拖拽。
 */
@Composable
internal fun ConsoleCanvas(
    state: ConsoleUiState,
    composing: String,
    isFocused: Boolean,
    followTrigger: Int,
    onGridSize: (cols: Int, rows: Int) -> Unit,
    onFontSizeChange: (Float) -> Unit,
    onSendKey: (TerminalKey) -> Unit,
    onSendMouseEvent: (TerminalMouseButton, TerminalMouseAction, Int, Int) -> Unit,
    onPaste: () -> Unit,
    onRequestKeyboard: () -> Unit,
    onReconnect: () -> Unit,
    onOpenEnvironment: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val haptic = LocalHapticFeedback.current
    val clipboard = LocalClipboard.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val decaySpec = rememberSplineBasedDecay<Float>()

    val defaultFontSizeSp = clampConsoleFontSizeSp(MiuixTheme.textStyles.footnote1.fontSize.value)
    var liveFontSizeSp by remember(state.activeSessionId) {
        mutableFloatStateOf(clampConsoleFontSizeSp(state.fontSizeSp ?: defaultFontSizeSp))
    }
    var isPinching by remember { mutableStateOf(false) }
    LaunchedEffect(state.fontSizeSp) {
        state.fontSizeSp?.let { persisted ->
            val clamped = clampConsoleFontSizeSp(persisted)
            if (!isPinching && abs(liveFontSizeSp - clamped) > 0.01f) {
                liveFontSizeSp = clamped
            }
        }
    }

    val baseFootnote = MiuixTheme.textStyles.footnote1
    val cellStyle = remember(baseFootnote, liveFontSizeSp) {
        baseFootnote.copy(
            fontFamily = EtaMonospace,
            fontSize = liveFontSizeSp.sp,
            lineHeight = (liveFontSizeSp * 1.32f).sp,
        )
    }
    val glyphs = remember(textMeasurer, cellStyle) { ConsoleGlyphCache(textMeasurer, cellStyle) }
    val metrics = remember(glyphs) { glyphs.metrics() }

    val colors = MiuixTheme.colorScheme
    val palette = remember(colors.onSurface, colors.surface, colors.primary) {
        ConsolePalette(
            foreground = colors.onSurface,
            background = colors.surface,
            composing = colors.primary,
            selection = colors.primary.copy(alpha = 0.28f),
            handle = colors.primary,
        )
    }

    val currentOnGridSize by rememberUpdatedState(onGridSize)
    val currentOnFontSizeChange by rememberUpdatedState(onFontSizeChange)
    val currentOnSendKey by rememberUpdatedState(onSendKey)
    val currentOnSendMouseEvent by rememberUpdatedState(onSendMouseEvent)
    val currentOnPaste by rememberUpdatedState(onPaste)
    val currentOnRequestKeyboard by rememberUpdatedState(onRequestKeyboard)
    val hasSession by rememberUpdatedState(state.activeSessionId != null)

    val horizontalPaddingPx = with(density) { GRID_HORIZONTAL_PADDING.toPx() }
    val handleKnobRadiusPx = with(density) { HANDLE_KNOB_RADIUS.toPx() }
    val handleHitRadiusPx = with(density) { HANDLE_HIT_RADIUS.toPx() }
    val edgeAutoScrollZonePx = with(density) { EDGE_AUTOSCROLL_ZONE.toPx() }
    val edgeAutoScrollMaxSpeedPx = with(density) { EDGE_AUTOSCROLL_MAX_SPEED.toPx() }
    val pinchSlopPx = with(density) { PINCH_SLOP.toPx() }

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val viewportWidthPx = with(density) { maxWidth.toPx() }
        val viewportHeightPx = with(density) { maxHeight.toPx() }
        val gridSize = computeConsoleGridSize(
            viewportWidthPx = viewportWidthPx,
            viewportHeightPx = viewportHeightPx,
            horizontalPaddingPx = horizontalPaddingPx,
            cellWidthPx = metrics.width,
            cellHeightPx = metrics.height,
        )
        LaunchedEffect(gridSize.cols, gridSize.rows, isPinching) {
            if (isPinching || gridSize.cols <= 0 || gridSize.rows <= 0) return@LaunchedEffect
            if (hasSession) delay(RESIZE_SETTLE_MS)
            currentOnGridSize(gridSize.cols, gridSize.rows)
        }

        val frame = state.frame
        val disconnected = state.exited || state.failMessage != null
        val viewport = remember(viewportWidthPx, viewportHeightPx, horizontalPaddingPx, metrics) {
            ConsoleViewportMetrics(
                viewportWidthPx = viewportWidthPx,
                viewportHeightPx = viewportHeightPx,
                horizontalPaddingPx = horizontalPaddingPx,
                cellWidthPx = metrics.width,
                cellHeightPx = metrics.height,
            )
        }

        key(state.activeSessionId) {
            val scrollState = remember(scope, decaySpec) { ConsoleScrollState(scope, decaySpec) }
            var selection by remember { mutableStateOf<ConsoleSelection?>(null) }
            var selectionLineIds by remember { mutableStateOf<Pair<Long, Long>?>(null) }
            var isDraggingHandle by remember { mutableStateOf(false) }
            var canvasBoundsInWindow by remember { mutableStateOf(Rect.Zero) }
            var stepFlingJob by remember { mutableStateOf<Job?>(null) }

            DisposableEffect(scrollState) {
                onDispose {
                    scrollState.cancelAnimation()
                    stepFlingJob?.cancel()
                    stepFlingJob = null
                }
            }

            // 记录上一帧状态，用于离底阅读时补偿 3000 行历史裁切与选区行号重映射。
            val anchorTracker = remember { FrameAnchorTracker() }

            val updateSelection: (ConsoleSelection?, List<TerminalScreenBuffer.RenderLine>) -> Unit =
                remember {
                    { next, lines ->
                        selection = next
                        selectionLineIds = next?.let { sel ->
                            val norm = sel.normalized()
                            val startId = lines.getOrNull(norm.start.row)?.id
                            val endId = lines.getOrNull(norm.end.row)?.id
                            if (startId != null && endId != null) startId to endId else null
                        }
                    }
                }

            // 同步协调滚动偏移与选区行号，保证渲染首帧即对齐，避免副作用延迟抖动。
            val currentCols = frame.lines.lastOrNull()?.cells?.size ?: gridSize.cols
            SideEffect {
                val previousCellHeight = anchorTracker.lastCellHeightPx.takeIf { it > 0f } ?: metrics.height
                val anchorDelta = anchorTracker.computeTopLineDelta(
                    scrollOffsetPx = scrollState.scrollOffsetPx,
                    previousCellHeightPx = previousCellHeight,
                    newLines = frame.lines,
                    keepBottomAnchored = scrollState.keepBottomAnchored,
                )
                scrollState.reconcile(
                    newLineCount = frame.lines.size,
                    newCellHeightPx = metrics.height,
                    newViewportHeightPx = viewportHeightPx,
                    oldCellHeightPx = previousCellHeight,
                    anchorLineIndexDelta = anchorDelta,
                )
                val activeSel = selection
                if (activeSel != null) {
                    val screenSwitched = anchorTracker.initialized &&
                        (anchorTracker.lastAltScreen != frame.alternateScreenActive ||
                            (anchorTracker.lastCols > 0 && currentCols > 0 && anchorTracker.lastCols != currentCols))
                    if (screenSwitched || frame.lines.isEmpty()) {
                        selection = null
                        selectionLineIds = null
                    } else {
                        val ids = selectionLineIds
                        val firstChanged = anchorTracker.lastFirstLineId != frame.lines.firstOrNull()?.id
                        if (ids != null && firstChanged) {
                            val remapped = remapSelectionByLineIds(activeSel, ids.first, ids.second, frame.lines)
                            if (remapped != activeSel) {
                                selection = remapped
                                if (remapped == null) selectionLineIds = null
                            }
                        }
                    }
                }
                anchorTracker.record(
                    lines = frame.lines,
                    scrollOffsetPx = scrollState.scrollOffsetPx,
                    cellHeightPx = metrics.height,
                    altScreen = frame.alternateScreenActive,
                    cols = currentCols,
                )
            }

            // 输入字符、键条按键或粘贴时立即退出选区并贴底。
            LaunchedEffect(followTrigger) {
                if (followTrigger > 0) {
                    selection = null
                    selectionLineIds = null
                    stepFlingJob?.cancel()
                    scrollState.snapToBottom()
                }
            }

            // 选区开启时优先拦截系统返回手势退出选区。
            val selectionBackState = rememberNavigationEventState(NavigationEventInfo.None)
            NavigationBackHandler(
                state = selectionBackState,
                isBackEnabled = selection != null,
                onBackCompleted = {
                    selection = null
                    selectionLineIds = null
                },
            )

            // 聚焦且空闲时温和闪烁光标；打字、移动光标或组字期间保持常亮，失焦停止动画零开销。
            val cursorAlpha = remember { Animatable(1f) }
            LaunchedEffect(
                isFocused,
                state.connected,
                disconnected,
                frame.cursorVisible,
                frame.cursorRow,
                frame.cursorCol,
                frame.cursorStyle,
                composing,
                followTrigger,
            ) {
                cursorAlpha.snapTo(1f)
                if (!isFocused || !state.connected || disconnected || !frame.cursorVisible || composing.isNotEmpty()) {
                    return@LaunchedEffect
                }
                delay(CURSOR_BLINK_IDLE_MS)
                while (isActive) {
                    cursorAlpha.animateTo(CURSOR_BLINK_MIN_ALPHA, animationSpec = tween(180))
                    delay(CURSOR_BLINK_HOLD_OFF_MS)
                    cursorAlpha.animateTo(1f, animationSpec = tween(160))
                    delay(CURSOR_BLINK_HOLD_ON_MS)
                }
            }

            val latestFrame by rememberUpdatedState(frame)
            val latestSelection by rememberUpdatedState(selection)
            val latestMetrics by rememberUpdatedState(metrics)
            val latestViewport by rememberUpdatedState(viewport)
            val latestLiveFontSizeSp by rememberUpdatedState(liveFontSizeSp)
            val latestDisconnected by rememberUpdatedState(disconnected)

            val canvasBackdrop = rememberGlassBackdrop()
            val scrollButtonTransition = updateTransition(
                targetState = scrollState.showScrollToBottom && !disconnected && selection == null,
                label = "consoleCanvasScrollToBottom",
            )
            val buttonActive = scrollButtonTransition.currentState || scrollButtonTransition.targetState

            val emitStepEvents: (ConsoleVerticalScrollMode, Int, Offset) -> Unit = remember {
                { mode, steps, pos ->
                    if (steps != 0) {
                        val currentFrame = latestFrame
                        val currentViewport = latestViewport
                        val screenCols = currentFrame.lines.lastOrNull()?.cells?.size
                            ?: computeConsoleGridSize(
                                currentViewport.viewportWidthPx,
                                currentViewport.viewportHeightPx,
                                currentViewport.horizontalPaddingPx,
                                currentViewport.cellWidthPx,
                                currentViewport.cellHeightPx,
                            ).cols
                        val (col1, row1) = pixelToScreenCoords1Based(
                            xPx = pos.x,
                            yPx = pos.y,
                            scrollOffsetPx = scrollState.scrollOffsetPx,
                            viewport = currentViewport,
                            totalLines = currentFrame.lines.size,
                            screenRows = currentFrame.screenRows,
                            screenCols = screenCols,
                        )
                        val count = abs(steps).coerceAtMost(MAX_FLING_STEPS)
                        when (mode) {
                            ConsoleVerticalScrollMode.MOUSE_WHEEL -> {
                                val button = if (steps > 0) {
                                    TerminalMouseButton.WHEEL_UP
                                } else {
                                    TerminalMouseButton.WHEEL_DOWN
                                }
                                repeat(count) {
                                    currentOnSendMouseEvent(button, TerminalMouseAction.PRESS, col1, row1)
                                }
                            }
                            ConsoleVerticalScrollMode.ALTERNATE_SCROLL_KEYS -> {
                                val key = if (steps > 0) TerminalKey.UP else TerminalKey.DOWN
                                repeat(count) { currentOnSendKey(key) }
                            }
                            ConsoleVerticalScrollMode.LOCAL_SCROLLBACK -> Unit
                        }
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .onGloballyPositioned { canvasBoundsInWindow = it.boundsInWindow() }
                    .captureGlassBackdrop(if (buttonActive) canvasBackdrop else null),
            ) {
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .clipToBounds()
                        .pointerInput(scrollState, state.activeSessionId) {
                            awaitEachGesture {
                                val firstDown = awaitFirstDown(requireUnconsumed = false)
                                if (latestDisconnected) return@awaitEachGesture
                                scrollState.cancelAnimation()
                                stepFlingJob?.cancel()
                                stepFlingJob = null

                                val touchSlop = viewConfiguration.touchSlop
                                val longPressTimeoutMs = viewConfiguration.longPressTimeoutMillis
                                val downPos = firstDown.position
                                val downUptimeMs = SystemClock.uptimeMillis()

                                // 1. 优先命中起止选区手柄拖拽（含近边缘自动滚动）。
                                val hitHandle = latestSelection?.let { sel ->
                                    hitTestSelectionHandle(
                                        pointerPos = downPos,
                                        selection = sel,
                                        lines = latestFrame.lines,
                                        scrollOffsetPx = scrollState.scrollOffsetPx,
                                        viewport = latestViewport,
                                        knobRadiusPx = handleKnobRadiusPx,
                                        hitRadiusPx = handleHitRadiusPx,
                                    )
                                }
                                if (hitHandle != null) {
                                    firstDown.consume()
                                    var activeHandle: ConsoleSelectionHandle = hitHandle
                                    var latestPointerPos = downPos
                                    isDraggingHandle = true
                                    val handleDragBiasPx = handleKnobRadiusPx + latestMetrics.height * 0.5f
                                    val autoScrollJob = scope.launch {
                                        while (isActive) {
                                            delay(16L)
                                            val vp = latestViewport
                                            val speed = computeEdgeAutoScrollSpeedPxPerSec(
                                                pointerYPx = latestPointerPos.y,
                                                viewportHeightPx = vp.viewportHeightPx,
                                                edgeZonePx = edgeAutoScrollZonePx,
                                                maxSpeedPxPerSec = edgeAutoScrollMaxSpeedPx,
                                            )
                                            if (speed != 0f) {
                                                scrollState.scrollBy(speed * 0.016f)
                                                val targetCell = pixelToDocumentCell(
                                                    xPx = latestPointerPos.x,
                                                    yPx = latestPointerPos.y - handleDragBiasPx,
                                                    scrollOffsetPx = scrollState.scrollOffsetPx,
                                                    viewport = vp,
                                                    lines = latestFrame.lines,
                                                )
                                                val curSel = latestSelection
                                                if (targetCell != null && curSel != null) {
                                                    val dragResult = updateSelectionByHandleDrag(
                                                        current = curSel,
                                                        draggingHandle = activeHandle,
                                                        targetPos = targetCell,
                                                        lines = latestFrame.lines,
                                                    )
                                                    activeHandle = dragResult.activeHandle
                                                    if (dragResult.selection != curSel) {
                                                        updateSelection(dragResult.selection, latestFrame.lines)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    try {
                                        while (true) {
                                            val event = awaitPointerEvent()
                                            val change = event.changes.firstOrNull { it.id == firstDown.id }
                                                ?: event.changes.firstOrNull()
                                                ?: break
                                            if (!change.pressed) {
                                                change.consume()
                                                break
                                            }
                                            latestPointerPos = change.position
                                            change.consume()
                                            val targetCell = pixelToDocumentCell(
                                                xPx = latestPointerPos.x,
                                                yPx = latestPointerPos.y - handleDragBiasPx,
                                                scrollOffsetPx = scrollState.scrollOffsetPx,
                                                viewport = latestViewport,
                                                lines = latestFrame.lines,
                                            )
                                            val curSel = latestSelection
                                            if (targetCell != null && curSel != null) {
                                                val dragResult = updateSelectionByHandleDrag(
                                                    current = curSel,
                                                    draggingHandle = activeHandle,
                                                    targetPos = targetCell,
                                                    lines = latestFrame.lines,
                                                )
                                                activeHandle = dragResult.activeHandle
                                                if (dragResult.selection != curSel) {
                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    updateSelection(dragResult.selection, latestFrame.lines)
                                                }
                                            }
                                        }
                                    } finally {
                                        autoScrollJob.cancel()
                                        isDraggingHandle = false
                                    }
                                    return@awaitEachGesture
                                }

                                    // 2. 统一单指 / 双指手势状态机。
                                    val velocityTracker = VelocityTracker()
                                    var phase = GesturePhase.IDLE_PENDING
                                    var prevSinglePos = downPos
                                    var lastKnownPos = downPos
                                    var stepScrollMode = ConsoleVerticalScrollMode.LOCAL_SCROLLBACK
                                    var stepRemainderPx = 0f
                                    var lastMouseCell: Pair<Int, Int>? = null
                                    var initialSpanPx = 0f
                                    var initialCentroidY = 0f
                                    var lastCentroidY = 0f
                                    var pinchStartFontSizeSp = latestLiveFontSizeSp
                                    var longPressSelectAnchorHandle = ConsoleSelectionHandle.END
                                    var longPressAutoScrollJob: Job? = null
                                    val longPressDeadlineMs = downUptimeMs + longPressTimeoutMs

                                    fun mapToScreen1Based(pos: Offset): Pair<Int, Int> {
                                        val curFrame = latestFrame
                                        val curVp = latestViewport
                                        val screenCols = curFrame.lines.lastOrNull()?.cells?.size
                                            ?: computeConsoleGridSize(
                                                curVp.viewportWidthPx,
                                                curVp.viewportHeightPx,
                                                curVp.horizontalPaddingPx,
                                                curVp.cellWidthPx,
                                                curVp.cellHeightPx,
                                            ).cols
                                        return pixelToScreenCoords1Based(
                                            xPx = pos.x,
                                            yPx = pos.y,
                                            scrollOffsetPx = scrollState.scrollOffsetPx,
                                            viewport = curVp,
                                            totalLines = curFrame.lines.size,
                                            screenRows = curFrame.screenRows,
                                            screenCols = screenCols,
                                        )
                                    }

                                    fun supportsMouseDrag(): Boolean {
                                        val mode = latestFrame.mouseTrackingMode
                                        return (mode == TerminalScreenBuffer.MouseTrackingMode.BUTTON_MOTION ||
                                            mode == TerminalScreenBuffer.MouseTrackingMode.ANY_MOTION) &&
                                            scrollState.isAtBottom &&
                                            latestSelection == null
                                    }

                                    fun startLongPressSelectAutoScroll() {
                                        longPressAutoScrollJob?.cancel()
                                        longPressAutoScrollJob = scope.launch {
                                            while (isActive) {
                                                delay(16L)
                                                val vp = latestViewport
                                                val speed = computeEdgeAutoScrollSpeedPxPerSec(
                                                    pointerYPx = lastKnownPos.y,
                                                    viewportHeightPx = vp.viewportHeightPx,
                                                    edgeZonePx = edgeAutoScrollZonePx,
                                                    maxSpeedPxPerSec = edgeAutoScrollMaxSpeedPx,
                                                )
                                                if (speed != 0f) {
                                                    scrollState.scrollBy(speed * 0.016f)
                                                    val targetCell = pixelToDocumentCell(
                                                        xPx = lastKnownPos.x,
                                                        yPx = lastKnownPos.y,
                                                        scrollOffsetPx = scrollState.scrollOffsetPx,
                                                        viewport = vp,
                                                        lines = latestFrame.lines,
                                                    )
                                                    val curSel = latestSelection
                                                    if (targetCell != null && curSel != null) {
                                                        val dragResult = updateSelectionByHandleDrag(
                                                            current = curSel,
                                                            draggingHandle = longPressSelectAnchorHandle,
                                                            targetPos = targetCell,
                                                            lines = latestFrame.lines,
                                                        )
                                                        longPressSelectAnchorHandle = dragResult.activeHandle
                                                        if (dragResult.selection != curSel) {
                                                            updateSelection(dragResult.selection, latestFrame.lines)
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }

                                    fun enterLongPress() {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        if (supportsMouseDrag()) {
                                            phase = GesturePhase.LONG_PRESS_MOUSE_PENDING
                                        } else {
                                            val cell = pixelToDocumentCell(
                                                xPx = downPos.x,
                                                yPx = downPos.y,
                                                scrollOffsetPx = scrollState.scrollOffsetPx,
                                                viewport = latestViewport,
                                                lines = latestFrame.lines,
                                            )
                                            val wordSelection = cell?.let { createWordSelectionAt(latestFrame.lines, it) }
                                            if (wordSelection != null) {
                                                updateSelection(wordSelection, latestFrame.lines)
                                                longPressSelectAnchorHandle = ConsoleSelectionHandle.END
                                                isDraggingHandle = true
                                                phase = GesturePhase.LONG_PRESS_SELECT
                                                startLongPressSelectAutoScroll()
                                            }
                                        }
                                    }

                                    try {
                                        while (true) {
                                            val event = if (phase == GesturePhase.IDLE_PENDING) {
                                                val remaining = longPressDeadlineMs - SystemClock.uptimeMillis()
                                                if (remaining <= 0L) {
                                                    null
                                                } else {
                                                    withTimeoutOrNull(remaining) { awaitPointerEvent() }
                                                }
                                            } else {
                                                awaitPointerEvent()
                                            }

                                            if (event == null) {
                                                if (phase == GesturePhase.IDLE_PENDING) {
                                                    enterLongPress()
                                                }
                                                continue
                                            }

                                            val pressed = event.changes.filter { it.pressed }
                                            if (pressed.isEmpty()) {
                                                event.changes.forEach { it.consume() }
                                                when (phase) {
                                                    GesturePhase.IDLE_PENDING -> {
                                                        if (latestSelection != null) {
                                                            updateSelection(null, latestFrame.lines)
                                                        } else if (
                                                            latestFrame.mouseTrackingMode !=
                                                            TerminalScreenBuffer.MouseTrackingMode.NONE &&
                                                            scrollState.isAtBottom
                                                        ) {
                                                            val (col1, row1) = mapToScreen1Based(downPos)
                                                            currentOnSendMouseEvent(
                                                                TerminalMouseButton.LEFT,
                                                                TerminalMouseAction.PRESS,
                                                                col1,
                                                                row1,
                                                            )
                                                            currentOnSendMouseEvent(
                                                                TerminalMouseButton.LEFT,
                                                                TerminalMouseAction.RELEASE,
                                                                col1,
                                                                row1,
                                                            )
                                                        } else {
                                                            currentOnRequestKeyboard()
                                                        }
                                                    }
                                                    GesturePhase.LONG_PRESS_MOUSE_PENDING -> {
                                                        val cell = pixelToDocumentCell(
                                                            xPx = downPos.x,
                                                            yPx = downPos.y,
                                                            scrollOffsetPx = scrollState.scrollOffsetPx,
                                                            viewport = latestViewport,
                                                            lines = latestFrame.lines,
                                                        )
                                                        cell?.let { createWordSelectionAt(latestFrame.lines, it) }
                                                            ?.let { updateSelection(it, latestFrame.lines) }
                                                    }
                                                    GesturePhase.MOUSE_DRAG -> {
                                                        val (col1, row1) = lastMouseCell ?: mapToScreen1Based(lastKnownPos)
                                                        currentOnSendMouseEvent(
                                                            TerminalMouseButton.LEFT,
                                                            TerminalMouseAction.RELEASE,
                                                            col1,
                                                            row1,
                                                        )
                                                        lastMouseCell = null
                                                    }
                                                    GesturePhase.LOCAL_SCROLL,
                                                    GesturePhase.TWO_FINGER_SCROLL -> {
                                                        val vy = velocityTracker.calculateVelocity().y
                                                        scrollState.fling(-vy)
                                                    }
                                                    GesturePhase.STEP_SCROLL -> {
                                                        val vy = velocityTracker.calculateVelocity().y
                                                        val capturedMode = stepScrollMode
                                                        val capturedPos = lastKnownPos
                                                        if (abs(vy) >= FLING_MIN_VELOCITY_PX) {
                                                            stepFlingJob?.cancel()
                                                            stepFlingJob = scope.launch {
                                                                try {
                                                                    var lastVal = 0f
                                                                    var rem = stepRemainderPx
                                                                    var totalEmitted = 0
                                                                    AnimationState(
                                                                        initialValue = 0f,
                                                                        initialVelocity = vy,
                                                                    ).animateDecay(decaySpec) {
                                                                        val delta = value - lastVal
                                                                        lastVal = value
                                                                        val stepHeight = latestMetrics.height
                                                                        val acc = accumulateScrollSteps(rem, delta, stepHeight)
                                                                        rem = acc.remainderPx
                                                                        if (acc.steps != 0) {
                                                                            val remainingBudget =
                                                                                (MAX_FLING_STEPS - totalEmitted).coerceAtLeast(0)
                                                                            if (remainingBudget == 0) {
                                                                                cancelAnimation()
                                                                            } else {
                                                                                val clipped = if (acc.steps > 0) {
                                                                                    acc.steps.coerceAtMost(remainingBudget)
                                                                                } else {
                                                                                    acc.steps.coerceAtLeast(-remainingBudget)
                                                                                }
                                                                                totalEmitted += abs(clipped)
                                                                                emitStepEvents(capturedMode, clipped, capturedPos)
                                                                                if (totalEmitted >= MAX_FLING_STEPS) {
                                                                                    cancelAnimation()
                                                                                }
                                                                            }
                                                                        }
                                                                    }
                                                                } catch (cancelled: CancellationException) {
                                                                    if (!currentCoroutineContext().isActive) throw cancelled
                                                                }
                                                            }
                                                        }
                                                    }
                                                    GesturePhase.PINCH_ZOOM -> {
                                                        isPinching = false
                                                        currentOnFontSizeChange(latestLiveFontSizeSp)
                                                    }
                                                    GesturePhase.LONG_PRESS_SELECT,
                                                    GesturePhase.TWO_FINGER_PENDING -> Unit
                                                }
                                                break
                                            }

                                            // 双指及以上：进入捏合缩放或双指本地 scrollback 拖动。
                                            if (pressed.size >= 2) {
                                                val p0 = pressed[0].position
                                                val p1 = pressed[1].position
                                                val span = hypot(p1.x - p0.x, p1.y - p0.y)
                                                val centroidY = (p0.y + p1.y) * 0.5f
                                                val uptime = pressed[0].uptimeMillis

                                                if (phase != GesturePhase.TWO_FINGER_PENDING &&
                                                    phase != GesturePhase.PINCH_ZOOM &&
                                                    phase != GesturePhase.TWO_FINGER_SCROLL
                                                ) {
                                                    if (phase == GesturePhase.MOUSE_DRAG) {
                                                        val (col1, row1) = lastMouseCell ?: mapToScreen1Based(lastKnownPos)
                                                        currentOnSendMouseEvent(
                                                            TerminalMouseButton.LEFT,
                                                            TerminalMouseAction.RELEASE,
                                                            col1,
                                                            row1,
                                                        )
                                                        lastMouseCell = null
                                                    }
                                                    longPressAutoScrollJob?.cancel()
                                                    isDraggingHandle = false
                                                    phase = GesturePhase.TWO_FINGER_PENDING
                                                    initialSpanPx = span
                                                    initialCentroidY = centroidY
                                                    lastCentroidY = centroidY
                                                    pinchStartFontSizeSp = latestLiveFontSizeSp
                                                    velocityTracker.resetTracking()
                                                    velocityTracker.addPosition(uptime, Offset(0f, centroidY))
                                                }

                                                when (phase) {
                                                    GesturePhase.TWO_FINGER_PENDING -> {
                                                        val spanDelta = abs(span - initialSpanPx)
                                                        val panDelta = abs(centroidY - initialCentroidY)
                                                        if (initialSpanPx > 1f && spanDelta > pinchSlopPx &&
                                                            spanDelta >= panDelta * 0.75f
                                                        ) {
                                                            phase = GesturePhase.PINCH_ZOOM
                                                            isPinching = true
                                                            updateSelection(null, latestFrame.lines)
                                                        } else if (panDelta > touchSlop) {
                                                            phase = GesturePhase.TWO_FINGER_SCROLL
                                                            val dy = centroidY - lastCentroidY
                                                            scrollState.scrollBy(-dy)
                                                        }
                                                        lastCentroidY = centroidY
                                                        velocityTracker.addPosition(uptime, Offset(0f, centroidY))
                                                    }
                                                    GesturePhase.PINCH_ZOOM -> {
                                                        if (initialSpanPx > 1f && span > 1f) {
                                                            liveFontSizeSp = scaleConsoleFontSizeSp(
                                                                baseSp = pinchStartFontSizeSp,
                                                                zoomFactor = span / initialSpanPx,
                                                            )
                                                        }
                                                    }
                                                    GesturePhase.TWO_FINGER_SCROLL -> {
                                                        val dy = centroidY - lastCentroidY
                                                        lastCentroidY = centroidY
                                                        scrollState.scrollBy(-dy)
                                                        velocityTracker.addPosition(uptime, Offset(0f, centroidY))
                                                    }
                                                    else -> Unit
                                                }
                                                event.changes.forEach { it.consume() }
                                                continue
                                            }

                                            // 单指移动事件。
                                            val primary = pressed[0]
                                            val pos = primary.position
                                            val uptime = primary.uptimeMillis
                                            lastKnownPos = pos

                                            when (phase) {
                                                GesturePhase.PINCH_ZOOM,
                                                GesturePhase.TWO_FINGER_PENDING,
                                                GesturePhase.TWO_FINGER_SCROLL -> {
                                                    // 双指抬起其中一指时保持等待全部抬起，避免误触单指滚动或点击。
                                                    primary.consume()
                                                }
                                                GesturePhase.IDLE_PENDING -> {
                                                    val totalDx = pos.x - downPos.x
                                                    val totalDy = pos.y - downPos.y
                                                    if (hypot(totalDx, totalDy) > touchSlop) {
                                                        if (supportsMouseDrag() && abs(totalDx) >= abs(totalDy)) {
                                                            phase = GesturePhase.MOUSE_DRAG
                                                            val downCell = mapToScreen1Based(downPos)
                                                            lastMouseCell = downCell
                                                            currentOnSendMouseEvent(
                                                                TerminalMouseButton.LEFT,
                                                                TerminalMouseAction.PRESS,
                                                                downCell.first,
                                                                downCell.second,
                                                            )
                                                            val curCell = mapToScreen1Based(pos)
                                                            if (curCell != downCell) {
                                                                lastMouseCell = curCell
                                                                currentOnSendMouseEvent(
                                                                    TerminalMouseButton.LEFT,
                                                                    TerminalMouseAction.DRAG,
                                                                    curCell.first,
                                                                    curCell.second,
                                                                )
                                                            }
                                                        } else {
                                                            val mode = resolveVerticalScrollMode(
                                                                mouseTrackingMode = latestFrame.mouseTrackingMode,
                                                                alternateScreenActive = latestFrame.alternateScreenActive,
                                                                alternateScrollMode = latestFrame.alternateScrollMode,
                                                                hasLocalScrollback = scrollState.hasLocalScrollback,
                                                                atBottom = scrollState.isAtBottom,
                                                                pointerCount = 1,
                                                                selectionActive = latestSelection != null,
                                                            )
                                                            val dy = pos.y - prevSinglePos.y
                                                            velocityTracker.addPosition(uptime, Offset(0f, pos.y))
                                                            if (mode == ConsoleVerticalScrollMode.LOCAL_SCROLLBACK) {
                                                                phase = GesturePhase.LOCAL_SCROLL
                                                                scrollState.scrollBy(-dy)
                                                            } else {
                                                                phase = GesturePhase.STEP_SCROLL
                                                                stepScrollMode = mode
                                                                val acc = accumulateScrollSteps(
                                                                    accumulatorPx = stepRemainderPx,
                                                                    deltaYPx = dy,
                                                                    stepHeightPx = latestMetrics.height,
                                                                )
                                                                stepRemainderPx = acc.remainderPx
                                                                emitStepEvents(mode, acc.steps, pos)
                                                            }
                                                        }
                                                        primary.consume()
                                                    } else if (SystemClock.uptimeMillis() >= longPressDeadlineMs) {
                                                        enterLongPress()
                                                    }
                                                }
                                                GesturePhase.LOCAL_SCROLL -> {
                                                    val dy = pos.y - prevSinglePos.y
                                                    scrollState.scrollBy(-dy)
                                                    velocityTracker.addPosition(uptime, Offset(0f, pos.y))
                                                    primary.consume()
                                                }
                                                GesturePhase.STEP_SCROLL -> {
                                                    val dy = pos.y - prevSinglePos.y
                                                    val acc = accumulateScrollSteps(
                                                        accumulatorPx = stepRemainderPx,
                                                        deltaYPx = dy,
                                                        stepHeightPx = latestMetrics.height,
                                                    )
                                                    stepRemainderPx = acc.remainderPx
                                                    emitStepEvents(stepScrollMode, acc.steps, pos)
                                                    velocityTracker.addPosition(uptime, Offset(0f, pos.y))
                                                    primary.consume()
                                                }
                                                GesturePhase.LONG_PRESS_MOUSE_PENDING -> {
                                                    if (hypot(pos.x - downPos.x, pos.y - downPos.y) > touchSlop) {
                                                        phase = GesturePhase.MOUSE_DRAG
                                                        val downCell = mapToScreen1Based(downPos)
                                                        lastMouseCell = downCell
                                                        currentOnSendMouseEvent(
                                                            TerminalMouseButton.LEFT,
                                                            TerminalMouseAction.PRESS,
                                                            downCell.first,
                                                            downCell.second,
                                                        )
                                                        val curCell = mapToScreen1Based(pos)
                                                        if (curCell != downCell) {
                                                            lastMouseCell = curCell
                                                            currentOnSendMouseEvent(
                                                                TerminalMouseButton.LEFT,
                                                                TerminalMouseAction.DRAG,
                                                                curCell.first,
                                                                curCell.second,
                                                            )
                                                        }
                                                    }
                                                    primary.consume()
                                                }
                                                GesturePhase.MOUSE_DRAG -> {
                                                    val curCell = mapToScreen1Based(pos)
                                                    if (curCell != lastMouseCell) {
                                                        lastMouseCell = curCell
                                                        currentOnSendMouseEvent(
                                                            TerminalMouseButton.LEFT,
                                                            TerminalMouseAction.DRAG,
                                                            curCell.first,
                                                            curCell.second,
                                                        )
                                                    }
                                                    primary.consume()
                                                }
                                                GesturePhase.LONG_PRESS_SELECT -> {
                                                    val targetCell = pixelToDocumentCell(
                                                        xPx = pos.x,
                                                        yPx = pos.y,
                                                        scrollOffsetPx = scrollState.scrollOffsetPx,
                                                        viewport = latestViewport,
                                                        lines = latestFrame.lines,
                                                    )
                                                    val curSel = latestSelection
                                                    if (targetCell != null && curSel != null) {
                                                        val dragResult = updateSelectionByHandleDrag(
                                                            current = curSel,
                                                            draggingHandle = longPressSelectAnchorHandle,
                                                            targetPos = targetCell,
                                                            lines = latestFrame.lines,
                                                        )
                                                        longPressSelectAnchorHandle = dragResult.activeHandle
                                                        if (dragResult.selection != curSel) {
                                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                            updateSelection(dragResult.selection, latestFrame.lines)
                                                        }
                                                    }
                                                    primary.consume()
                                                }
                                            }
                                            prevSinglePos = pos
                                        }
                                    } finally {
                                        longPressAutoScrollJob?.cancel()
                                        isDraggingHandle = false
                                        if (isPinching) {
                                            isPinching = false
                                            currentOnFontSizeChange(latestLiveFontSizeSp)
                                        }
                                        val unreleased = if (phase == GesturePhase.MOUSE_DRAG) lastMouseCell else null
                                        if (unreleased != null) {
                                            currentOnSendMouseEvent(
                                                TerminalMouseButton.LEFT,
                                                TerminalMouseAction.RELEASE,
                                                unreleased.first,
                                                unreleased.second,
                                            )
                                        }
                                    }
                            }
                        },
                ) {
                    drawConsoleFrame(
                        frame = frame,
                        connected = state.connected,
                        isFocused = isFocused,
                        cursorAlpha = cursorAlpha.value,
                        composing = composing,
                        selection = selection,
                        scrollOffsetPx = scrollState.scrollOffsetPx,
                        viewport = viewport,
                        palette = palette,
                        metrics = metrics,
                        glyphs = glyphs,
                        handleKnobRadiusPx = handleKnobRadiusPx,
                    )
                }

                TerminalScrollToBottomButton(
                    transition = scrollButtonTransition,
                    backdrop = canvasBackdrop,
                    onClick = { scrollState.animateToBottom() },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 12.dp),
                )
            }

            // 选区悬浮操作胶囊：经 TopLayer 提升到全窗顶层，避免被顶栏/键条裁剪。
            val activeSelection = selection
            if (activeSelection != null && !isDraggingHandle && !isPinching && !disconnected &&
                canvasBoundsInWindow.width > 0f && canvasBoundsInWindow.height > 0f
            ) {
                val resolvedLink = remember(activeSelection, frame.lines) {
                    resolveSelectionLink(frame.lines, activeSelection)
                }
                ConsoleSelectionActionOverlay(
                    selection = activeSelection,
                    lines = frame.lines,
                    scrollOffsetPx = scrollState.scrollOffsetPx,
                    viewport = viewport,
                    canvasBoundsInWindow = canvasBoundsInWindow,
                    handleKnobRadiusPx = handleKnobRadiusPx,
                    resolvedLink = resolvedLink,
                    onCopy = {
                        val norm = activeSelection.normalized()
                        val text = extractSelectionText(
                            lines = frame.lines,
                            startRow = norm.start.row,
                            startCol = norm.start.col,
                            endRow = norm.end.row,
                            endCol = norm.end.col,
                        )
                        if (text.isNotEmpty()) {
                            scope.launch {
                                try {
                                    clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(null, text)))
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    // 系统限制后台或受限状态写剪贴板时静默降级，避免崩溃。
                                }
                            }
                            haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                        }
                        updateSelection(null, frame.lines)
                    },
                    onPaste = {
                        updateSelection(null, frame.lines)
                        currentOnPaste()
                    },
                    onSelectAll = {
                        createSelectAllSelection(frame.lines)?.let { all ->
                            updateSelection(all, frame.lines)
                        }
                    },
                    onOpenLink = resolvedLink?.let { url ->
                        {
                            updateSelection(null, frame.lines)
                            openTerminalHttpLink(context, url)
                        }
                    },
                )
            }
        }

        if (disconnected) {
            TerminalPlaceholder(
                icon = MiuixIcons.Symbol.Computer,
                message = state.failMessage ?: stringResource(R.string.terminal_session_closed),
                actionText = stringResource(R.string.terminal_reconnect),
                onAction = onReconnect,
                secondaryActionText = state.failMessage?.let { stringResource(R.string.terminal_open_environment) },
                onSecondaryAction = onOpenEnvironment,
                modifier = Modifier.background(colors.surface),
            )
        }
    }
}

/** 跟踪上一帧的顶部可见行 ID 与布局特征，用于历史满 3000 行裁切时保持阅读位置稳定。 */
private class FrameAnchorTracker {
    var initialized = false
    var lastFirstLineId: Long? = null
    var lastTopLineId: Long? = null
    var lastTopLineIndex: Int = 0
    var lastCellHeightPx: Float = 0f
    var lastAltScreen: Boolean = false
    var lastCols: Int = 0

    fun computeTopLineDelta(
        scrollOffsetPx: Float,
        previousCellHeightPx: Float,
        newLines: List<TerminalScreenBuffer.RenderLine>,
        keepBottomAnchored: Boolean,
    ): Int {
        if (!initialized || keepBottomAnchored || newLines.isEmpty() || previousCellHeightPx <= 0f) return 0
        val newFirstId = newLines.firstOrNull()?.id
        if (newFirstId == lastFirstLineId) return 0
        val anchorId = lastTopLineId ?: return 0
        val newIdx = newLines.indexOfFirst { it.id == anchorId }
        if (newIdx < 0) return 0
        return newIdx - lastTopLineIndex
    }

    fun record(
        lines: List<TerminalScreenBuffer.RenderLine>,
        scrollOffsetPx: Float,
        cellHeightPx: Float,
        altScreen: Boolean,
        cols: Int,
    ) {
        initialized = true
        lastFirstLineId = lines.firstOrNull()?.id
        lastCellHeightPx = cellHeightPx
        lastAltScreen = altScreen
        lastCols = cols
        if (lines.isNotEmpty() && cellHeightPx > 0f) {
            val topIndex = (scrollOffsetPx / cellHeightPx).toInt().coerceIn(0, lines.lastIndex)
            lastTopLineIndex = topIndex
            lastTopLineId = lines[topIndex].id
        } else {
            lastTopLineIndex = 0
            lastTopLineId = null
        }
    }
}

private fun DrawScope.drawConsoleFrame(
    frame: ConsoleFrame,
    connected: Boolean,
    isFocused: Boolean,
    cursorAlpha: Float,
    composing: String,
    selection: ConsoleSelection?,
    scrollOffsetPx: Float,
    viewport: ConsoleViewportMetrics,
    palette: ConsolePalette,
    metrics: ConsoleCellMetrics,
    glyphs: ConsoleGlyphCache,
    handleKnobRadiusPx: Float,
) {
    val lines = frame.lines
    if (lines.isEmpty()) return

    val visibleRows = visibleRowRange(
        lineCount = lines.size,
        scrollOffsetPx = scrollOffsetPx,
        viewportHeightPx = size.height,
        cellHeightPx = metrics.height,
    )
    if (visibleRows.isEmpty()) return

    val cursorLineIndex = lines.size - frame.screenRows + frame.cursorRow
    val normalizedSelection = selection?.normalized()
    val horizontalPad = viewport.horizontalPaddingPx

    for (rowIndex in visibleRows) {
        val line = lines[rowIndex]
        val cells = line.cells
        val rowTop = rowIndex * metrics.height - scrollOffsetPx
        val onCursorLine = connected && rowIndex == cursorLineIndex
        val focusedBlockCursorCol = if (
            onCursorLine &&
            frame.cursorVisible &&
            isFocused &&
            frame.cursorStyle == TerminalScreenBuffer.CursorStyle.BLOCK &&
            frame.cursorCol in cells.indices
        ) {
            frame.cursorCol
        } else {
            null
        }

        // 1. 合并绘制单元格背景色。
        drawRowBackgrounds(
            cells = cells,
            rowTop = rowTop,
            horizontalPaddingPx = horizontalPad,
            palette = palette,
            metrics = metrics,
        )

        // 2. 绘制选区半透明主题高亮（置于背景之上、文字之下，保持字形清晰锐利）。
        if (normalizedSelection != null && rowIndex in normalizedSelection.start.row..normalizedSelection.end.row) {
            drawRowSelectionHighlight(
                cells = cells,
                rowIndex = rowIndex,
                selection = normalizedSelection,
                rowTop = rowTop,
                horizontalPaddingPx = horizontalPad,
                palette = palette,
                metrics = metrics,
            )
        }

        // 3. 若为聚焦方块光标，先铺光标底块，再让文本段在该格反色混色绘制。
        if (focusedBlockCursorCol != null) {
            val cursorSpan = cellSpan(cells, focusedBlockCursorCol)
            drawRect(
                color = palette.foreground.copy(alpha = cursorAlpha),
                topLeft = Offset(horizontalPad + focusedBlockCursorCol * metrics.width, rowTop),
                size = Size(cursorSpan * metrics.width, metrics.height),
            )
        }

        // 4. 按样式分段合并绘制文本（宽字符/非等宽/方块光标回退按单元格精确对齐）。
        val runs = buildLineTextRuns(cells, blockCursorCol = focusedBlockCursorCol)
        for (i in runs.indices) {
            val run = runs[i]
            val (baseForeground, _) = resolveColors(run.style, palette)
            val foreground = if (focusedBlockCursorCol != null && run.startCol == focusedBlockCursorCol) {
                lerp(baseForeground, palette.background, cursorAlpha)
            } else {
                baseForeground
            }
            val x = horizontalPad + run.startCol * metrics.width
            val decoration = resolveDecoration(run.style)
            val canMerge = run.mergeableAscii &&
                run.spanCols > 1 &&
                glyphs.isAsciiMonospace(run.style.bold, run.style.italic)
            if (canMerge) {
                val layout = glyphs.runLayout(run.text, run.style.bold, run.style.italic)
                val measuredWidth = if (layout.lineCount > 0) {
                    layout.getLineRight(0)
                } else {
                    layout.size.width.toFloat()
                }
                if (canDrawMergedRun(measuredWidth, run.spanCols, metrics.width)) {
                    val top = rowTop + (metrics.baseline - layout.firstBaseline)
                    drawText(
                        textLayoutResult = layout,
                        color = foreground,
                        topLeft = Offset(x, top),
                        textDecoration = decoration,
                    )
                    continue
                }
                // 实测宽度偏离网格列宽：回退逐单元格精确绘制。
                for (offset in 0 until run.spanCols) {
                    val cell = cells[run.startCol + offset]
                    if (cell.text.isNotBlank() || decoration != null) {
                        drawSingleGlyph(
                            text = cell.text,
                            style = run.style,
                            color = foreground,
                            x = horizontalPad + (run.startCol + offset) * metrics.width,
                            rowTop = rowTop,
                            cellWidth = metrics.width,
                            decoration = decoration,
                            metrics = metrics,
                            glyphs = glyphs,
                        )
                    }
                }
            } else {
                drawSingleGlyph(
                    text = run.text,
                    style = run.style,
                    color = foreground,
                    x = x,
                    rowTop = rowTop,
                    cellWidth = run.spanCols * metrics.width,
                    decoration = decoration,
                    metrics = metrics,
                    glyphs = glyphs,
                )
            }
        }

        // 5. OSC 8 超链接克制细下划线。
        val hyperlinkSpans = buildHyperlinkSpans(cells)
        if (hyperlinkSpans.isNotEmpty()) {
            val strokeWidth = 1.dp.toPx().coerceAtLeast(1f)
            val lineY = rowTop + (metrics.baseline + 2.dp.toPx()).coerceAtMost(metrics.height - strokeWidth)
            for (i in hyperlinkSpans.indices) {
                val span = hyperlinkSpans[i]
                val (fg, _) = resolveColors(span.style, palette)
                val startX = horizontalPad + span.startCol * metrics.width
                val endX = startX + span.spanCols * metrics.width
                drawLine(
                    color = fg.copy(alpha = 0.52f),
                    start = Offset(startX, lineY),
                    end = Offset(endX, lineY),
                    strokeWidth = strokeWidth,
                )
            }
        }

        // 6. 非聚焦方块光标描边 / UNDERLINE / BAR 光标形态。
        if (onCursorLine && frame.cursorVisible && frame.cursorCol in cells.indices) {
            drawCursorOverlay(
                cells = cells,
                cursorCol = frame.cursorCol,
                cursorStyle = frame.cursorStyle,
                isFocused = isFocused,
                cursorAlpha = cursorAlpha,
                rowTop = rowTop,
                horizontalPaddingPx = horizontalPad,
                palette = palette,
                metrics = metrics,
            )
        }

        // 7. 输入法组字预览覆盖在光标处。
        if (onCursorLine && composing.isNotEmpty()) {
            drawComposing(
                composing = composing,
                col = frame.cursorCol,
                rowTop = rowTop,
                horizontalPaddingPx = horizontalPad,
                palette = palette,
                metrics = metrics,
                glyphs = glyphs,
            )
        }
    }

    // 8. 选区起止水滴手柄。
    if (normalizedSelection != null) {
        drawSelectionHandles(
            selection = normalizedSelection,
            lines = lines,
            scrollOffsetPx = scrollOffsetPx,
            viewport = viewport,
            palette = palette,
            knobRadiusPx = handleKnobRadiusPx,
        )
    }
}

private fun DrawScope.drawRowBackgrounds(
    cells: List<TerminalScreenBuffer.Cell>,
    rowTop: Float,
    horizontalPaddingPx: Float,
    palette: ConsolePalette,
    metrics: ConsoleCellMetrics,
) {
    var col = 0
    while (col < cells.size) {
        val cell = cells[col]
        if (cell.continuation) {
            col++
            continue
        }
        val (_, bg) = resolveColors(cell.style, palette)
        if (bg == Color.Unspecified) {
            col += cellSpan(cells, col)
            continue
        }
        val startCol = col
        var endCol = col + cellSpan(cells, col)
        while (endCol < cells.size) {
            val next = cells[endCol]
            if (next.continuation) {
                endCol++
                continue
            }
            val (_, nextBg) = resolveColors(next.style, palette)
            if (nextBg != bg) break
            endCol += cellSpan(cells, endCol)
        }
        drawRect(
            color = bg,
            topLeft = Offset(horizontalPaddingPx + startCol * metrics.width, rowTop),
            size = Size((endCol - startCol) * metrics.width, metrics.height),
        )
        col = endCol
    }
}

private fun DrawScope.drawRowSelectionHighlight(
    cells: List<TerminalScreenBuffer.Cell>,
    rowIndex: Int,
    selection: ConsoleSelection,
    rowTop: Float,
    horizontalPaddingPx: Float,
    palette: ConsolePalette,
    metrics: ConsoleCellMetrics,
) {
    if (cells.isEmpty()) return
    val rawFrom = if (rowIndex == selection.start.row) selection.start.col else 0
    val rawTo = if (rowIndex == selection.end.row) selection.end.col else cells.lastIndex
    val from = alignStartColForWideChar(cells, rawFrom)
    val to = alignEndColForWideChar(cells, rawTo)
    if (from > to) return
    val corner = 2.dp.toPx()
    drawRoundRect(
        color = palette.selection,
        topLeft = Offset(horizontalPaddingPx + from * metrics.width, rowTop),
        size = Size((to - from + 1) * metrics.width, metrics.height),
        cornerRadius = CornerRadius(corner, corner),
    )
}

private fun DrawScope.drawCursorOverlay(
    cells: List<TerminalScreenBuffer.Cell>,
    cursorCol: Int,
    cursorStyle: TerminalScreenBuffer.CursorStyle,
    isFocused: Boolean,
    cursorAlpha: Float,
    rowTop: Float,
    horizontalPaddingPx: Float,
    palette: ConsolePalette,
    metrics: ConsoleCellMetrics,
) {
    val span = cellSpan(cells, cursorCol)
    val x = horizontalPaddingPx + cursorCol * metrics.width
    val cellWidth = span * metrics.width
    when (cursorStyle) {
        TerminalScreenBuffer.CursorStyle.BLOCK -> {
            if (!isFocused) {
                val stroke = 1.dp.toPx().coerceAtLeast(1f)
                drawRect(
                    color = palette.foreground.copy(alpha = 0.55f),
                    topLeft = Offset(x + stroke * 0.5f, rowTop + stroke * 0.5f),
                    size = Size(
                        (cellWidth - stroke).coerceAtLeast(1f),
                        (metrics.height - stroke).coerceAtLeast(1f),
                    ),
                    style = Stroke(width = stroke),
                )
            }
        }
        TerminalScreenBuffer.CursorStyle.UNDERLINE -> {
            val thickness = maxOf(2.dp.toPx(), metrics.height * 0.12f)
            drawRect(
                color = palette.foreground.copy(alpha = if (isFocused) cursorAlpha else 0.45f),
                topLeft = Offset(x, rowTop + metrics.height - thickness),
                size = Size(cellWidth, thickness),
            )
        }
        TerminalScreenBuffer.CursorStyle.BAR -> {
            val barWidth = maxOf(2.dp.toPx(), metrics.width * 0.18f)
            drawRect(
                color = palette.foreground.copy(alpha = if (isFocused) cursorAlpha else 0.45f),
                topLeft = Offset(x, rowTop),
                size = Size(barWidth, metrics.height),
            )
        }
    }
}

private fun DrawScope.drawSingleGlyph(
    text: String,
    style: SgrStyle,
    color: Color,
    x: Float,
    rowTop: Float,
    cellWidth: Float,
    decoration: TextDecoration?,
    metrics: ConsoleCellMetrics,
    glyphs: ConsoleGlyphCache,
) {
    val layout = glyphs.layout(text, style.bold, style.italic)
    val glyphWidth = layout.size.width.toFloat()
    val top = rowTop + (metrics.baseline - layout.firstBaseline)
    if (glyphWidth > cellWidth * GLYPH_OVERFLOW_TOLERANCE) {
        scale(scaleX = cellWidth / glyphWidth, scaleY = 1f, pivot = Offset(x, rowTop)) {
            drawText(layout, color = color, topLeft = Offset(x, top), textDecoration = decoration)
        }
    } else {
        val inset = ((cellWidth - glyphWidth) / 2f).coerceAtLeast(0f)
        drawText(layout, color = color, topLeft = Offset(x + inset, top), textDecoration = decoration)
    }
}

/** 组字预览覆盖在光标处，宽度按字符占格计算，未上屏前不进入网格。 */
private fun DrawScope.drawComposing(
    composing: String,
    col: Int,
    rowTop: Float,
    horizontalPaddingPx: Float,
    palette: ConsolePalette,
    metrics: ConsoleCellMetrics,
    glyphs: ConsoleGlyphCache,
) {
    var x = horizontalPaddingPx + col * metrics.width
    var index = 0
    while (index < composing.length) {
        val codePoint = composing.codePointAt(index)
        val value = String(Character.toChars(codePoint))
        val span = terminalCharWidth(codePoint).coerceAtLeast(1)
        val cellWidth = span * metrics.width
        drawRect(palette.background, topLeft = Offset(x, rowTop), size = Size(cellWidth, metrics.height))
        drawSingleGlyph(
            text = value,
            style = COMPOSING_STYLE,
            color = palette.composing,
            x = x,
            rowTop = rowTop,
            cellWidth = cellWidth,
            decoration = TextDecoration.Underline,
            metrics = metrics,
            glyphs = glyphs,
        )
        x += cellWidth
        index += Character.charCount(codePoint)
    }
}

private data class SelectionHandleGeometry(
    val stemX: Float,
    val stemTop: Float,
    val stemBottom: Float,
    val knobCenter: Offset,
    val visible: Boolean,
)

private fun computeSelectionHandleGeometries(
    selection: ConsoleSelection,
    lines: List<TerminalScreenBuffer.RenderLine>,
    scrollOffsetPx: Float,
    viewport: ConsoleViewportMetrics,
    knobRadiusPx: Float,
): Pair<SelectionHandleGeometry, SelectionHandleGeometry>? {
    if (lines.isEmpty()) return null
    val norm = selection.normalized()
    if (norm.start.row !in lines.indices || norm.end.row !in lines.indices) return null

    val startCells = lines[norm.start.row].cells
    val endCells = lines[norm.end.row].cells
    val startCol = alignStartColForWideChar(startCells, norm.start.col)
    val endCol = alignEndColForWideChar(endCells, norm.end.col)

    val (startX, startTop) = cellTopLeftPx(norm.start.row, startCol, scrollOffsetPx, viewport)
    val startBottom = startTop + viewport.cellHeightPx
    val (endCellLeft, endTop) = cellTopLeftPx(norm.end.row, endCol, scrollOffsetPx, viewport)
    val endX = endCellLeft + viewport.cellWidthPx
    val endBottom = endTop + viewport.cellHeightPx

    val margin = knobRadiusPx * 1.15f
    val maxX = (viewport.viewportWidthPx - margin).coerceAtLeast(margin)
    val maxY = (viewport.viewportHeightPx - margin).coerceAtLeast(margin)

    val startVisible = startBottom >= -knobRadiusPx && startTop <= viewport.viewportHeightPx + knobRadiusPx
    val endVisible = endBottom >= -knobRadiusPx && endTop <= viewport.viewportHeightPx + knobRadiusPx

    val startKnob = Offset(
        x = (startX - knobRadiusPx * 0.72f).coerceIn(margin, maxX),
        y = (startBottom + knobRadiusPx * 0.92f).coerceAtMost(maxY),
    )
    val endKnob = Offset(
        x = (endX + knobRadiusPx * 0.72f).coerceIn(margin, maxX),
        y = (endBottom + knobRadiusPx * 0.92f).coerceAtMost(maxY),
    )

    return SelectionHandleGeometry(startX, startTop, startBottom, startKnob, startVisible) to
        SelectionHandleGeometry(endX, endTop, endBottom, endKnob, endVisible)
}

private fun hitTestSelectionHandle(
    pointerPos: Offset,
    selection: ConsoleSelection,
    lines: List<TerminalScreenBuffer.RenderLine>,
    scrollOffsetPx: Float,
    viewport: ConsoleViewportMetrics,
    knobRadiusPx: Float,
    hitRadiusPx: Float,
): ConsoleSelectionHandle? {
    val (startGeo, endGeo) = computeSelectionHandleGeometries(
        selection = selection,
        lines = lines,
        scrollOffsetPx = scrollOffsetPx,
        viewport = viewport,
        knobRadiusPx = knobRadiusPx,
    ) ?: return null
    val distStart = if (startGeo.visible) {
        hypot(pointerPos.x - startGeo.knobCenter.x, pointerPos.y - startGeo.knobCenter.y)
    } else {
        Float.POSITIVE_INFINITY
    }
    val distEnd = if (endGeo.visible) {
        hypot(pointerPos.x - endGeo.knobCenter.x, pointerPos.y - endGeo.knobCenter.y)
    } else {
        Float.POSITIVE_INFINITY
    }
    val minDist = minOf(distStart, distEnd)
    if (minDist > hitRadiusPx) return null
    return if (distStart <= distEnd) ConsoleSelectionHandle.START else ConsoleSelectionHandle.END
}

private fun DrawScope.drawSelectionHandles(
    selection: ConsoleSelection,
    lines: List<TerminalScreenBuffer.RenderLine>,
    scrollOffsetPx: Float,
    viewport: ConsoleViewportMetrics,
    palette: ConsolePalette,
    knobRadiusPx: Float,
) {
    val (startGeo, endGeo) = computeSelectionHandleGeometries(
        selection = selection,
        lines = lines,
        scrollOffsetPx = scrollOffsetPx,
        viewport = viewport,
        knobRadiusPx = knobRadiusPx,
    ) ?: return
    val stemWidth = 2.dp.toPx()
    val haloWidth = 1.25.dp.toPx()

    fun drawHandle(geo: SelectionHandleGeometry, isStart: Boolean) {
        if (!geo.visible) return
        drawLine(
            color = palette.handle,
            start = Offset(geo.stemX, geo.stemTop),
            end = Offset(geo.stemX, geo.stemBottom),
            strokeWidth = stemWidth,
        )
        val cx = geo.knobCenter.x
        val cy = geo.knobCenter.y
        val tipX = if (isStart) cx + knobRadiusPx else cx - knobRadiusPx
        val tipY = cy - knobRadiusPx
        val teardrop = Path().apply {
            addOval(Rect(cx - knobRadiusPx, cy - knobRadiusPx, cx + knobRadiusPx, cy + knobRadiusPx))
            moveTo(cx, cy - knobRadiusPx)
            lineTo(tipX, tipY)
            lineTo(tipX, cy)
            close()
        }
        drawPath(teardrop, color = palette.background.copy(alpha = 0.85f), style = Stroke(width = haloWidth * 2f))
        drawPath(teardrop, color = palette.handle)
    }

    drawHandle(startGeo, isStart = true)
    drawHandle(endGeo, isStart = false)
}

@Composable
private fun ConsoleSelectionActionOverlay(
    selection: ConsoleSelection,
    lines: List<TerminalScreenBuffer.RenderLine>,
    scrollOffsetPx: Float,
    viewport: ConsoleViewportMetrics,
    canvasBoundsInWindow: Rect,
    handleKnobRadiusPx: Float,
    resolvedLink: String?,
    onCopy: () -> Unit,
    onPaste: () -> Unit,
    onSelectAll: () -> Unit,
    onOpenLink: (() -> Unit)?,
) {
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val colors = MiuixTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val backdrop = currentGlassOverlayBackdrop()
    val shadow = GlassShadows.Regular
    val shadowOutsets = rememberGlassShadowOutsets(shadow)
    val pillShape = remember { GlassShape(ACTION_BAR_CORNER) }
    val entryProgress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        entryProgress.animateTo(1f, animationSpec = tween(150))
    }

    val norm = selection.normalized()
    val startCells = lines.getOrNull(norm.start.row)?.cells.orEmpty()
    val endCells = lines.getOrNull(norm.end.row)?.cells.orEmpty()
    val startCol = alignStartColForWideChar(startCells, norm.start.col)
    val endCol = alignEndColForWideChar(endCells, norm.end.col)

    val (startX, startTop) = cellTopLeftPx(norm.start.row, startCol, scrollOffsetPx, viewport)
    val (endCellLeft, endTop) = cellTopLeftPx(norm.end.row, endCol, scrollOffsetPx, viewport)
    val endX = endCellLeft + viewport.cellWidthPx

    val selTopWindow = canvasBoundsInWindow.top + startTop.coerceIn(0f, canvasBoundsInWindow.height)
    val selBottomWindow = canvasBoundsInWindow.top +
        (endTop + viewport.cellHeightPx).coerceIn(0f, canvasBoundsInWindow.height)
    val selCenterXWindow = if (norm.start.row == norm.end.row) {
        canvasBoundsInWindow.left + (startX + endX) * 0.5f
    } else {
        canvasBoundsInWindow.left + canvasBoundsInWindow.width * 0.5f
    }

    TopLayer {
        val windowInsets = LocalWindowComponentFrame.current?.insets
            ?: WindowInsets.safeDrawing.union(WindowInsets.ime)
        var barSize by remember { mutableStateOf(IntSize.Zero) }

        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val containerWidthPx = with(density) { maxWidth.toPx() }
            val containerHeightPx = with(density) { maxHeight.toPx() }
            val marginPx = with(density) { ACTION_BAR_SAFE_MARGIN.toPx() }
            val gapPx = with(density) { ACTION_BAR_GAP.toPx() }
            val safeBounds = ConsoleRectF(
                left = windowInsets.getLeft(density, layoutDirection).toFloat() + marginPx,
                top = windowInsets.getTop(density).toFloat() + marginPx,
                right = containerWidthPx - windowInsets.getRight(density, layoutDirection).toFloat() - marginPx,
                bottom = containerHeightPx - windowInsets.getBottom(density).toFloat() - marginPx,
            )
            val placement = computeActionBarPlacement(
                selectionTopPx = selTopWindow,
                selectionBottomPx = selBottomWindow,
                selectionCenterXPx = selCenterXWindow,
                barWidthPx = barSize.width.toFloat(),
                barHeightPx = barSize.height.toFloat(),
                safeBounds = safeBounds,
                gapPx = gapPx,
                handleAllowancePx = handleKnobRadiusPx * 2.2f,
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .offset { IntOffset(placement.x, placement.y) }
                    .onSizeChanged { barSize = it }
                    .graphicsLayer {
                        val p = entryProgress.value
                        alpha = if (barSize.width > 0) p else 0f
                        val s = 0.94f + 0.06f * p
                        scaleX = s
                        scaleY = s
                        outsets = shadowOutsets
                    }
                    .glassPanel(
                        backdrop = backdrop,
                        shape = pillShape,
                        style = GlassDefaults.style(isDark),
                        material = GlassPopupDefaults.material(),
                        stroke = GlassPopupDefaults.stroke(),
                        shadow = shadow,
                        shading = false,
                        fallback = Modifier
                            .squircleSurface(
                                color = colors.surfaceContainer,
                                cornerRadius = ACTION_BAR_CORNER,
                            )
                            .squircleBorder(
                                width = 0.5.dp,
                                color = colors.outline.copy(alpha = 0.45f),
                                cornerRadius = ACTION_BAR_CORNER,
                            ),
                    )
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 6.dp, vertical = 4.dp),
            ) {
                SelectionActionPillButton(
                    icon = MiuixIcons.Symbol.Copy,
                    label = stringResource(R.string.ui_copy_4edd1d),
                    onClick = onCopy,
                )
                SelectionActionDivider()
                SelectionActionPillButton(
                    icon = MiuixIcons.Symbol.Paste,
                    label = stringResource(R.string.terminal_key_paste),
                    onClick = onPaste,
                )
                SelectionActionDivider()
                SelectionActionPillButton(
                    icon = MiuixIcons.Symbol.MultiSelect,
                    label = stringResource(R.string.page_select_all_3e44b2),
                    onClick = onSelectAll,
                )
                if (resolvedLink != null && onOpenLink != null) {
                    SelectionActionDivider()
                    SelectionActionPillButton(
                        icon = MiuixIcons.Symbol.Link,
                        label = stringResource(R.string.terminal_open_link),
                        tint = colors.primary,
                        onClick = onOpenLink,
                    )
                }
            }
        }
    }
}

@Composable
private fun SelectionActionDivider() {
    Box(
        modifier = Modifier
            .padding(horizontal = 1.dp)
            .width(0.5.dp)
            .height(16.dp)
            .background(MiuixTheme.colorScheme.dividerLine.copy(alpha = 0.7f)),
    )
}

@Composable
private fun SelectionActionPillButton(
    icon: VariableSymbol,
    label: String,
    onClick: () -> Unit,
    tint: Color = MiuixTheme.colorScheme.onSurface,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val pressedBg = GlassPopupDefaults.itemPressedColor()
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
            .squircleBackground(if (pressed) pressedBg else Color.Transparent, 16.dp)
            .semantics { role = Role.Button }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 10.dp, vertical = 7.dp),
    ) {
        Icon(
            painter = rememberSymbolPainter(icon),
            contentDescription = null,
            modifier = Modifier.size(15.dp),
            tint = tint,
        )
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote1,
            fontWeight = FontWeight.Medium,
            color = tint,
            maxLines = 1,
        )
    }
}

private fun openTerminalHttpLink(context: Context, rawUrl: String) {
    val safeUrl = sanitizeHttpUrl(rawUrl) ?: return
    val uri = runCatching { Uri.parse(safeUrl) }.getOrNull() ?: return
    val scheme = uri.scheme.orEmpty()
    if (!scheme.equals("https", ignoreCase = true) && !scheme.equals("http", ignoreCase = true)) return
    try {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, uri).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
        )
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, context.getString(R.string.chat_sources_open_failed), Toast.LENGTH_SHORT).show()
    } catch (_: SecurityException) {
        Toast.makeText(context, context.getString(R.string.chat_sources_open_failed), Toast.LENGTH_SHORT).show()
    }
}

private fun cellSpan(cells: List<TerminalScreenBuffer.Cell>, col: Int): Int =
    if (col + 1 < cells.size && cells[col + 1].continuation) 2 else 1

private fun resolveDecoration(style: SgrStyle): TextDecoration? = when {
    style.underline && style.strikethrough -> TextDecoration.combine(
        listOf(TextDecoration.Underline, TextDecoration.LineThrough),
    )
    style.underline -> TextDecoration.Underline
    style.strikethrough -> TextDecoration.LineThrough
    else -> null
}

/** 显式颜色优先，未指定时落到主题默认色；反显互换前景与背景，dim 以透明度衰减。 */
private fun resolveColors(style: SgrStyle, palette: ConsolePalette): Pair<Color, Color> {
    val foreground = style.fg?.let { Color(it) } ?: palette.foreground
    val background = style.bg?.let { Color(it) }
    val (text, fill) = if (style.inverse) {
        (background ?: palette.background) to foreground
    } else {
        foreground to (background ?: Color.Unspecified)
    }
    return (if (style.dim) text.copy(alpha = text.alpha * DIM_ALPHA) else text) to fill
}
