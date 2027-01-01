package io.github.mangi.eta.ui.screens.terminal

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.DecayAnimationSpec
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.navigationBars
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
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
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
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.terminal.GhosttyVtConstants
import io.github.mangi.eta.agent.terminal.TerminalCursorStyle
import io.github.mangi.eta.agent.terminal.TerminalFrame
import io.github.mangi.eta.agent.terminal.TerminalKey
import io.github.mangi.eta.agent.terminal.TerminalMouseAction
import io.github.mangi.eta.agent.terminal.TerminalMouseButton
import io.github.mangi.eta.agent.terminal.TerminalMouseTrackingMode
import io.github.mangi.eta.agent.terminal.TerminalRow
import io.github.mangi.eta.agent.terminal.TerminalRowId
import io.github.mangi.eta.agent.terminal.TerminalSelectionBounds
import io.github.mangi.eta.agent.terminal.TerminalUnderlineStyle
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
import kotlin.math.roundToInt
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
private val COMPOSING_STYLE = TerminalCellStyleKey(
    styleBits = TerminalUnderlineStyle.SINGLE.code shl GhosttyVtConstants.CELL_UNDERLINE_SHIFT,
)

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

/** 按 128-bit 稳定行 ID 与内容修订号缓存行级渲染分段，未改动行零重复扫描。 */
private class ConsoleRowRunCache {
    private data class CacheKey(
        val idLow: Long,
        val idHigh: Long,
        val contentRevision: Long,
        val cols: Int,
    )

    private val textRuns = HashMap<CacheKey, List<ConsoleTextRun>>(128)
    private val linkSpans = HashMap<CacheKey, List<ConsoleHyperlinkSpan>>(64)

    fun textRunsFor(row: TerminalRow): List<ConsoleTextRun> {
        if (row.idLow == 0L && row.idHigh == 0L) return buildLineTextRuns(row)
        val key = CacheKey(row.idLow, row.idHigh, row.contentRevision, row.cols)
        textRuns[key]?.let { return it }
        if (textRuns.size >= MAX_ENTRIES) textRuns.clear()
        return buildLineTextRuns(row).also { textRuns[key] = it }
    }

    fun hyperlinkSpansFor(row: TerminalRow): List<ConsoleHyperlinkSpan> {
        if (!row.hasHyperlink) return emptyList()
        if (row.idLow == 0L && row.idHigh == 0L) return buildHyperlinkSpans(row)
        val key = CacheKey(row.idLow, row.idHigh, row.contentRevision, row.cols)
        linkSpans[key]?.let { return it }
        if (linkSpans.size >= MAX_ENTRIES) linkSpans.clear()
        return buildHyperlinkSpans(row).also { linkSpans[key] = it }
    }

    fun clear() {
        textRuns.clear()
        linkSpans.clear()
    }

    private companion object {
        const val MAX_ENTRIES = 256
    }
}

/**
 * 纯 Compose 视口级像素滚动与惯性 Fling 控制器：
 * - `scrollOffsetPx` 驱动 120Hz 平滑像素滚屏；
 * - 跨越整数行边界时同步驱动原生 `scrollViewportToRow` / `scrollViewportToBottom`，
 *   结合 overscan 行实现零全量搬运且丝滑无跳变的历史浏览。
 */
@Stable
internal class ConsoleScrollState(
    private val scope: CoroutineScope,
    private val decaySpec: DecayAnimationSpec<Float>,
    private val onScrollViewportToRow: (Int) -> Unit,
    private val onScrollViewportToBottom: () -> Unit,
) {
    var snapshot by mutableStateOf(ConsoleScrollSnapshot())
        private set

    private var animationJob: Job? = null
    private var cellHeightPx: Float = 0f
    private var maxViewportTopRow: Int = 0
    private var lastSyncedRow: Int = 0
    private var lastSyncedAtBottom: Boolean = true

    val scrollOffsetPx: Float get() = snapshot.scrollOffsetPx
    val maxScrollOffsetPx: Float get() = snapshot.maxScrollOffsetPx
    val keepBottomAnchored: Boolean get() = snapshot.keepBottomAnchored
    val isAtBottom: Boolean get() = snapshot.isAtBottom
    val hasLocalScrollback: Boolean get() = snapshot.hasLocalScrollback
    val showScrollToBottom: Boolean get() = snapshot.showScrollToBottom

    fun reconcile(
        newTotalRows: Int,
        newViewportRows: Int,
        newCellHeightPx: Float,
        newViewportHeightPx: Float,
        oldCellHeightPx: Float = newCellHeightPx,
        anchorLineIndexDelta: Int = 0,
        engineViewportTopRow: Int = 0,
        engineViewportActive: Boolean = true,
    ) {
        cellHeightPx = newCellHeightPx
        maxViewportTopRow = (newTotalRows - newViewportRows).coerceAtLeast(0)
        lastSyncedRow = engineViewportTopRow
        lastSyncedAtBottom = engineViewportActive
        val next = reconcileConsoleScrollAfterLayout(
            current = snapshot,
            newLineCount = newTotalRows,
            newCellHeightPx = newCellHeightPx,
            newViewportHeightPx = newViewportHeightPx,
            oldCellHeightPx = oldCellHeightPx,
            anchorLineIndexDelta = anchorLineIndexDelta,
        )
        if (next != snapshot) {
            snapshot = next
        }
    }

    /** 布局/字号变化导致虚拟滚动行与原生视口产生偏差时对齐原生视口。 */
    fun ensureNativeViewportAligned(engineViewportTopRow: Int, engineViewportActive: Boolean) {
        if (cellHeightPx <= 0f) return
        if (snapshot.keepBottomAnchored || snapshot.isAtBottom) {
            if (!engineViewportActive) {
                lastSyncedAtBottom = true
                lastSyncedRow = maxViewportTopRow
                onScrollViewportToBottom()
            }
        } else {
            val desired = computeTargetViewportTopRow(snapshot.scrollOffsetPx, cellHeightPx, maxViewportTopRow)
            if (desired != engineViewportTopRow || (engineViewportActive && desired < maxViewportTopRow)) {
                lastSyncedAtBottom = false
                lastSyncedRow = desired
                onScrollViewportToRow(desired)
            }
        }
    }

    fun scrollBy(deltaScrollOffsetPx: Float) {
        val next = applyConsoleUserScrollDelta(snapshot, deltaScrollOffsetPx)
        if (next != snapshot) {
            snapshot = next
            syncNativeViewport(next)
        }
    }

    fun snapToBottom() {
        cancelAnimation()
        val next = snapConsoleScrollToBottom(snapshot)
        snapshot = next
        if (!lastSyncedAtBottom) {
            lastSyncedAtBottom = true
            lastSyncedRow = maxViewportTopRow
            onScrollViewportToBottom()
        }
    }

    fun animateToBottom() {
        cancelAnimation()
        val start = snapshot.scrollOffsetPx
        val target = snapshot.maxScrollOffsetPx
        if (target - start <= CONSOLE_AT_BOTTOM_EPSILON_PX) {
            snapToBottom()
            return
        }
        animationJob = scope.launch {
            try {
                val anim = Animatable(start)
                anim.animateTo(target, animationSpec = tween(durationMillis = 220)) {
                    val currentMax = snapshot.maxScrollOffsetPx
                    val clamped = value.coerceIn(0f, currentMax)
                    val atBottom = (currentMax - clamped) <= CONSOLE_AT_BOTTOM_EPSILON_PX
                    val next = snapshot.copy(
                        scrollOffsetPx = if (atBottom) currentMax else clamped,
                        keepBottomAnchored = atBottom,
                    )
                    snapshot = next
                    syncNativeViewport(next)
                }
                val finalState = snapConsoleScrollToBottom(snapshot)
                snapshot = finalState
                lastSyncedAtBottom = true
                lastSyncedRow = maxViewportTopRow
                onScrollViewportToBottom()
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
                    syncNativeViewport(next)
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

    private fun syncNativeViewport(next: ConsoleScrollSnapshot) {
        if (cellHeightPx <= 0f) return
        if (next.keepBottomAnchored || next.isAtBottom) {
            if (!lastSyncedAtBottom) {
                lastSyncedAtBottom = true
                lastSyncedRow = maxViewportTopRow
                onScrollViewportToBottom()
            }
        } else {
            val targetRow = computeTargetViewportTopRow(next.scrollOffsetPx, cellHeightPx, maxViewportTopRow)
            if (lastSyncedAtBottom || targetRow != lastSyncedRow) {
                lastSyncedAtBottom = false
                lastSyncedRow = targetRow
                onScrollViewportToRow(targetRow)
            }
        }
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
 * - 视口级渲染（viewport + overscan）与按 128-bit 行 ID + 修订号缓存分段，高速输出零卡顿；
 * - 完整富样式：宽字符/Spacer、Grapheme/Emoji ZWJ、24-bit/256/16 色、粗/斜/淡/隐/反/删/上划线、
 *   5 种下划线形态（含波浪下划线）与自定义下划线色、DECSCUSR 四种光标与 OSC 8 点击/选区。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ConsoleCanvas(
    state: ConsoleUiState,
    composing: String,
    isFocused: Boolean,
    followTrigger: Int,
    onGridSize: (cols: Int, rows: Int, cellWidthPx: Int, cellHeightPx: Int) -> Unit,
    onFontSizeChange: (Float) -> Unit,
    onScrollViewportToRow: (Int) -> Unit,
    onScrollViewportToBottom: () -> Unit,
    onSendKey: (TerminalKey) -> Unit,
    onSendMouseEvent: (TerminalMouseButton, TerminalMouseAction, Int, Int) -> Unit,
    onSendMousePixelEvent: (
        button: TerminalMouseButton,
        action: TerminalMouseAction,
        posX: Float,
        posY: Float,
        screenWidthPx: Int,
        screenHeightPx: Int,
        cellWidthPx: Int,
        cellHeightPx: Int,
        paddingLeftPx: Int,
        paddingTopPx: Int,
    ) -> Unit,
    onExtractSelectionText: (startRow: Int, startCol: Int, endRow: Int, endCol: Int) -> String,
    onSelectWordAt: (absRow: Int, col: Int) -> TerminalSelectionBounds?,
    onGetHyperlinkAt: (absRow: Int, col: Int) -> String?,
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
    val currentOnScrollViewportToRow by rememberUpdatedState(onScrollViewportToRow)
    val currentOnScrollViewportToBottom by rememberUpdatedState(onScrollViewportToBottom)
    val currentOnSendKey by rememberUpdatedState(onSendKey)
    val currentOnSendMouseEvent by rememberUpdatedState(onSendMouseEvent)
    val currentOnSendMousePixelEvent by rememberUpdatedState(onSendMousePixelEvent)
    val currentOnExtractSelectionText by rememberUpdatedState(onExtractSelectionText)
    val currentOnSelectWordAt by rememberUpdatedState(onSelectWordAt)
    val currentOnGetHyperlinkAt by rememberUpdatedState(onGetHyperlinkAt)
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
        val cellWidthIntPx = metrics.width.roundToInt().coerceAtLeast(1)
        val cellHeightIntPx = metrics.height.roundToInt().coerceAtLeast(1)
        val imeBottomPx = WindowInsets.ime.getBottom(density)
        val imeTargetBottomPx = WindowInsets.imeAnimationTarget.getBottom(density)
        val navBottomPx = WindowInsets.navigationBars.getBottom(density)
        val isImeAnimating = imeBottomPx != imeTargetBottomPx
        val targetViewportHeightPx = computeImeTargetViewportHeightPx(
            currentViewportHeightPx = viewportHeightPx,
            imeBottomPx = imeBottomPx,
            imeTargetBottomPx = imeTargetBottomPx,
            navBottomPx = navBottomPx,
        )
        val targetGridSize = computeConsoleGridSize(
            viewportWidthPx = viewportWidthPx,
            viewportHeightPx = targetViewportHeightPx,
            horizontalPaddingPx = horizontalPaddingPx,
            cellWidthPx = metrics.width,
            cellHeightPx = metrics.height,
        )
        val currentIsImeAnimating by rememberUpdatedState(isImeAnimating)

        LaunchedEffect(
            state.environment,
            hasSession,
            targetGridSize.cols,
            targetGridSize.rows,
            cellWidthIntPx,
            cellHeightIntPx,
            isPinching,
        ) {
            if (targetGridSize.cols <= 0 || targetGridSize.rows <= 0) return@LaunchedEffect
            if (isPinching) return@LaunchedEffect
            // 软键盘动画首帧即按预测目标高度同步一次 PTY 尺寸，让 TUI 利用动画时长并行重排；
            // 其余缩放/分屏尺寸变化保留防抖，避免连续 SIGWINCH。
            if (hasSession && !currentIsImeAnimating) delay(RESIZE_SETTLE_MS)
            currentOnGridSize(targetGridSize.cols, targetGridSize.rows, cellWidthIntPx, cellHeightIntPx)
        }

        val frame = state.frame
        val terminalFrame = frame.terminal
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
            val scrollState = remember(scope, decaySpec) {
                ConsoleScrollState(
                    scope = scope,
                    decaySpec = decaySpec,
                    onScrollViewportToRow = { row -> currentOnScrollViewportToRow(row) },
                    onScrollViewportToBottom = { currentOnScrollViewportToBottom() },
                )
            }
            val rowRunCache = remember { ConsoleRowRunCache() }
            var selection by remember { mutableStateOf<ConsoleSelection?>(null) }
            var selectionRowIds by remember { mutableStateOf<Pair<TerminalRowId?, TerminalRowId?>?>(null) }
            var isDraggingHandle by remember { mutableStateOf(false) }
            var canvasBoundsInWindow by remember { mutableStateOf(Rect.Zero) }
            var stepFlingJob by remember { mutableStateOf<Job?>(null) }

            DisposableEffect(scrollState) {
                onDispose {
                    scrollState.cancelAnimation()
                    stepFlingJob?.cancel()
                    stepFlingJob = null
                    rowRunCache.clear()
                }
            }

            // 跟踪上一帧的顶部可见行 128-bit ID 与布局特征，用于历史满载裁切时保持阅读位置与选区稳定。
            val anchorTracker = remember { FrameAnchorTracker() }

            val updateSelection: (ConsoleSelection?, TerminalFrame) -> Unit = remember {
                { next, tf ->
                    selection = next
                    selectionRowIds = next?.let { sel ->
                        val norm = sel.normalized()
                        val startId = tf.rowByAbsoluteRow(norm.start.row)?.rowId
                        val endId = tf.rowByAbsoluteRow(norm.end.row)?.rowId
                        startId to endId
                    }
                }
            }

            val currentCols = terminalFrame.cols.takeIf { it > 0 } ?: gridSize.cols
            SideEffect {
                val previousCellHeight = anchorTracker.lastCellHeightPx.takeIf { it > 0f } ?: metrics.height
                val anchorDelta = anchorTracker.computeTopLineDelta(
                    newFrame = terminalFrame,
                    keepBottomAnchored = scrollState.keepBottomAnchored,
                )
                val scrollableRows = effectiveScrollableRowCount(
                    frame = terminalFrame,
                    viewportHeightPx = viewportHeightPx,
                    cellHeightPx = metrics.height,
                )
                scrollState.reconcile(
                    newTotalRows = scrollableRows,
                    newViewportRows = terminalFrame.viewportRows,
                    newCellHeightPx = metrics.height,
                    newViewportHeightPx = viewportHeightPx,
                    oldCellHeightPx = previousCellHeight,
                    anchorLineIndexDelta = anchorDelta,
                    engineViewportTopRow = terminalFrame.viewportTopRow,
                    engineViewportActive = terminalFrame.viewportActive,
                )
                val activeSel = selection
                if (activeSel != null) {
                    val screenSwitched = anchorTracker.initialized &&
                        (anchorTracker.lastAltScreen != terminalFrame.alternateScreenActive ||
                            (anchorTracker.lastCols > 0 && currentCols > 0 && anchorTracker.lastCols != currentCols))
                    if (screenSwitched || terminalFrame.totalRows <= 0) {
                        selection = null
                        selectionRowIds = null
                    } else if (anchorDelta != 0 || anchorTracker.lastTotalRows != terminalFrame.totalRows) {
                        val ids = selectionRowIds
                        val remapped = remapSelectionByRowIds(
                            selection = activeSel,
                            startRowId = ids?.first,
                            endRowId = ids?.second,
                            frame = terminalFrame,
                            fallbackAnchorDelta = anchorDelta,
                        )
                        if (remapped != activeSel) {
                            selection = remapped
                            if (remapped == null) {
                                selectionRowIds = null
                            } else {
                                val norm = remapped.normalized()
                                selectionRowIds =
                                    terminalFrame.rowByAbsoluteRow(norm.start.row)?.rowId to
                                        terminalFrame.rowByAbsoluteRow(norm.end.row)?.rowId
                            }
                        }
                    }
                }
                anchorTracker.record(
                    frame = terminalFrame,
                    scrollOffsetPx = scrollState.scrollOffsetPx,
                    cellHeightPx = metrics.height,
                    cols = currentCols,
                )
            }

            // 字号缩放或视口高度变化后若原生视口与虚拟滚动偏移出现偏离，异步对齐原生视口。
            LaunchedEffect(
                scrollState.snapshot,
                terminalFrame.viewportTopRow,
                terminalFrame.viewportActive,
                metrics.height,
            ) {
                scrollState.ensureNativeViewportAligned(
                    engineViewportTopRow = terminalFrame.viewportTopRow,
                    engineViewportActive = terminalFrame.viewportActive,
                )
            }

            // 输入字符、键条按键或粘贴时立即退出选区并贴底。
            LaunchedEffect(followTrigger) {
                if (followTrigger > 0) {
                    selection = null
                    selectionRowIds = null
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
                    selectionRowIds = null
                },
            )

            // 遵循 DECSCUSR / ?12 闪烁标志：仅在光标开启闪烁且聚焦空闲时温和闪烁，稳态光标零动画开销。
            val cursorAlpha = remember { Animatable(1f) }
            LaunchedEffect(
                isFocused,
                state.connected,
                disconnected,
                frame.cursorVisible,
                frame.cursorBlinking,
                frame.cursorViewportRow,
                frame.cursorViewportCol,
                frame.cursorStyle,
                composing,
                followTrigger,
            ) {
                cursorAlpha.snapTo(1f)
                if (
                    !isFocused ||
                    !state.connected ||
                    disconnected ||
                    !frame.cursorVisible ||
                    !frame.cursorBlinking ||
                    composing.isNotEmpty()
                ) {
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
            var showZoomHud by remember { mutableStateOf(false) }
            LaunchedEffect(isPinching, liveFontSizeSp) {
                if (isPinching) {
                    showZoomHud = true
                } else if (showZoomHud) {
                    delay(650L)
                    showZoomHud = false
                }
            }
            val scrollButtonTransition = updateTransition(
                targetState = scrollState.showScrollToBottom && !disconnected && selection == null,
                label = "consoleCanvasScrollToBottom",
            )
            val zoomHudTransition = updateTransition(
                targetState = showZoomHud && !disconnected,
                label = "consoleCanvasZoomHud",
            )
            val captureCanvasBackdrop = scrollButtonTransition.currentState ||
                scrollButtonTransition.targetState ||
                zoomHudTransition.currentState ||
                zoomHudTransition.targetState

            val dispatchMouseAtPos: (TerminalMouseButton, TerminalMouseAction, Offset) -> Unit = remember {
                { button, action, pos ->
                    val curFrame = latestFrame
                    val curVp = latestViewport
                    if (curFrame.sgrPixelsMouseMode) {
                        val geom = computeMousePixelGeometry(
                            viewport = curVp,
                            cols = curFrame.cols,
                            screenRows = curFrame.screenRows,
                            totalRows = curFrame.totalRows,
                            scrollOffsetPx = scrollState.scrollOffsetPx,
                        )
                        currentOnSendMousePixelEvent(
                            button,
                            action,
                            pos.x,
                            pos.y,
                            geom.screenWidthPx,
                            geom.screenHeightPx,
                            geom.cellWidthPx,
                            geom.cellHeightPx,
                            geom.paddingLeftPx,
                            geom.paddingTopPx,
                        )
                    } else {
                        val screenCols = curFrame.cols.takeIf { it > 0 }
                            ?: computeConsoleGridSize(
                                curVp.viewportWidthPx,
                                curVp.viewportHeightPx,
                                curVp.horizontalPaddingPx,
                                curVp.cellWidthPx,
                                curVp.cellHeightPx,
                            ).cols
                        val (col1, row1) = pixelToScreenCoords1Based(
                            xPx = pos.x,
                            yPx = pos.y,
                            scrollOffsetPx = scrollState.scrollOffsetPx,
                            viewport = curVp,
                            totalLines = curFrame.totalRows,
                            screenRows = curFrame.screenRows,
                            screenCols = screenCols,
                        )
                        currentOnSendMouseEvent(button, action, col1, row1)
                    }
                }
            }

            val emitStepEvents: (ConsoleVerticalScrollMode, Int, Offset) -> Unit = remember {
                { mode, steps, pos ->
                    if (steps != 0) {
                        val count = abs(steps).coerceAtMost(MAX_FLING_STEPS)
                        when (mode) {
                            ConsoleVerticalScrollMode.MOUSE_WHEEL -> {
                                val button = if (steps > 0) {
                                    TerminalMouseButton.WHEEL_UP
                                } else {
                                    TerminalMouseButton.WHEEL_DOWN
                                }
                                repeat(count) {
                                    dispatchMouseAtPos(button, TerminalMouseAction.PRESS, pos)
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
                    .onGloballyPositioned { canvasBoundsInWindow = it.boundsInWindow() },
            ) {
                // 背景与画布作为独立底层被捕获，避免回底按钮与缩放胶囊落入自身 backdrop 造成玻璃自采样透明。
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(colors.surface)
                        .captureGlassBackdrop(if (captureCanvasBackdrop) canvasBackdrop else null)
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
                                        frame = latestFrame.terminal,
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
                                                val tf = latestFrame.terminal
                                                val targetCell = pixelToDocumentCell(
                                                    xPx = latestPointerPos.x,
                                                    yPx = latestPointerPos.y - handleDragBiasPx,
                                                    scrollOffsetPx = scrollState.scrollOffsetPx,
                                                    viewport = vp,
                                                    frame = tf,
                                                )
                                                val curSel = latestSelection
                                                if (targetCell != null && curSel != null) {
                                                    val dragResult = updateSelectionByHandleDrag(
                                                        current = curSel,
                                                        draggingHandle = activeHandle,
                                                        targetPos = targetCell,
                                                        frame = tf,
                                                        extractText = currentOnExtractSelectionText,
                                                        queryHyperlinkAt = currentOnGetHyperlinkAt,
                                                    )
                                                    activeHandle = dragResult.activeHandle
                                                    if (dragResult.selection != curSel) {
                                                        updateSelection(dragResult.selection, tf)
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
                                            val tf = latestFrame.terminal
                                            val targetCell = pixelToDocumentCell(
                                                xPx = latestPointerPos.x,
                                                yPx = latestPointerPos.y - handleDragBiasPx,
                                                scrollOffsetPx = scrollState.scrollOffsetPx,
                                                viewport = latestViewport,
                                                frame = tf,
                                            )
                                            val curSel = latestSelection
                                            if (targetCell != null && curSel != null) {
                                                val dragResult = updateSelectionByHandleDrag(
                                                    current = curSel,
                                                    draggingHandle = activeHandle,
                                                    targetPos = targetCell,
                                                    frame = tf,
                                                    extractText = currentOnExtractSelectionText,
                                                    queryHyperlinkAt = currentOnGetHyperlinkAt,
                                                )
                                                activeHandle = dragResult.activeHandle
                                                if (dragResult.selection != curSel) {
                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    updateSelection(dragResult.selection, tf)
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
                                var lastMousePos: Offset = downPos
                                var initialSpanPx = 0f
                                var initialCentroidY = 0f
                                var lastCentroidY = 0f
                                var pinchStartFontSizeSp = latestLiveFontSizeSp
                                var longPressSelectAnchorHandle = ConsoleSelectionHandle.END
                                var longPressDragUnlocked = false
                                var longPressAutoScrollJob: Job? = null
                                val longPressDeadlineMs = downUptimeMs + longPressTimeoutMs

                                fun mapToScreen1Based(pos: Offset): Pair<Int, Int> {
                                    val curFrame = latestFrame
                                    val curVp = latestViewport
                                    val screenCols = curFrame.cols.takeIf { it > 0 }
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
                                        totalLines = curFrame.totalRows,
                                        screenRows = curFrame.screenRows,
                                        screenCols = screenCols,
                                    )
                                }

                                fun supportsMouseDrag(): Boolean {
                                    val mode = latestFrame.mouseTrackingMode
                                    return (mode == TerminalMouseTrackingMode.BUTTON_MOTION ||
                                        mode == TerminalMouseTrackingMode.ANY_MOTION) &&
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
                                                val tf = latestFrame.terminal
                                                val targetCell = pixelToDocumentCell(
                                                    xPx = lastKnownPos.x,
                                                    yPx = lastKnownPos.y,
                                                    scrollOffsetPx = scrollState.scrollOffsetPx,
                                                    viewport = vp,
                                                    frame = tf,
                                                )
                                                val curSel = latestSelection
                                                if (targetCell != null && curSel != null) {
                                                    val dragResult = updateSelectionByHandleDrag(
                                                        current = curSel,
                                                        draggingHandle = longPressSelectAnchorHandle,
                                                        targetPos = targetCell,
                                                        frame = tf,
                                                        extractText = currentOnExtractSelectionText,
                                                        queryHyperlinkAt = currentOnGetHyperlinkAt,
                                                    )
                                                    longPressSelectAnchorHandle = dragResult.activeHandle
                                                    if (dragResult.selection != curSel) {
                                                        updateSelection(dragResult.selection, tf)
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
                                        val tf = latestFrame.terminal
                                        val cell = pixelToDocumentCell(
                                            xPx = downPos.x,
                                            yPx = downPos.y,
                                            scrollOffsetPx = scrollState.scrollOffsetPx,
                                            viewport = latestViewport,
                                            frame = tf,
                                        )
                                        val wordSelection = cell?.let {
                                            createWordSelectionAt(
                                                frame = tf,
                                                pos = it,
                                                nativeSelectWord = currentOnSelectWordAt,
                                            )
                                        }
                                        if (wordSelection != null) {
                                            updateSelection(wordSelection, tf)
                                            longPressSelectAnchorHandle = ConsoleSelectionHandle.END
                                            longPressDragUnlocked = false
                                            isDraggingHandle = true
                                            phase = GesturePhase.LONG_PRESS_SELECT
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
                                                    val tf = latestFrame.terminal
                                                    if (latestSelection != null) {
                                                        updateSelection(null, tf)
                                                    } else if (
                                                        latestFrame.mouseTrackingMode != TerminalMouseTrackingMode.NONE &&
                                                        scrollState.isAtBottom
                                                    ) {
                                                        dispatchMouseAtPos(
                                                            TerminalMouseButton.LEFT,
                                                            TerminalMouseAction.PRESS,
                                                            downPos,
                                                        )
                                                        dispatchMouseAtPos(
                                                            TerminalMouseButton.LEFT,
                                                            TerminalMouseAction.RELEASE,
                                                            downPos,
                                                        )
                                                    } else {
                                                        // 命中显式 OSC 8 http(s) 超链接时直接点击打开；其余区域唤起键盘。
                                                        val tappedCell = pixelToDocumentCell(
                                                            xPx = downPos.x,
                                                            yPx = downPos.y,
                                                            scrollOffsetPx = scrollState.scrollOffsetPx,
                                                            viewport = latestViewport,
                                                            frame = tf,
                                                        )
                                                        val osc8Link = tappedCell?.let { cell ->
                                                            val rowObj = tf.rowByAbsoluteRow(cell.row)
                                                            val rawUri = if (rowObj != null) {
                                                                val lead = alignStartColForWideChar(rowObj, cell.col)
                                                                tf.hyperlinkUri(rowObj.hyperlinkId(lead))
                                                            } else {
                                                                currentOnGetHyperlinkAt(cell.row, cell.col)
                                                            }
                                                            sanitizeHttpUrl(rawUri)
                                                        }
                                                        if (osc8Link != null) {
                                                            haptic.performHapticFeedback(HapticFeedbackType.VirtualKey)
                                                            openTerminalHttpLink(context, osc8Link)
                                                        } else {
                                                            currentOnRequestKeyboard()
                                                        }
                                                    }
                                                }
                                                GesturePhase.LONG_PRESS_MOUSE_PENDING -> {
                                                    val tf = latestFrame.terminal
                                                    val cell = pixelToDocumentCell(
                                                        xPx = downPos.x,
                                                        yPx = downPos.y,
                                                        scrollOffsetPx = scrollState.scrollOffsetPx,
                                                        viewport = latestViewport,
                                                        frame = tf,
                                                    )
                                                    cell?.let {
                                                        createWordSelectionAt(
                                                            frame = tf,
                                                            pos = it,
                                                            nativeSelectWord = currentOnSelectWordAt,
                                                        )
                                                    }?.let { updateSelection(it, tf) }
                                                }
                                                GesturePhase.MOUSE_DRAG -> {
                                                    dispatchMouseAtPos(
                                                        TerminalMouseButton.LEFT,
                                                        TerminalMouseAction.RELEASE,
                                                        lastMousePos,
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
                                                    dispatchMouseAtPos(
                                                        TerminalMouseButton.LEFT,
                                                        TerminalMouseAction.RELEASE,
                                                        lastMousePos,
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
                                                        updateSelection(null, latestFrame.terminal)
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
                                                        lastMousePos = downPos
                                                        dispatchMouseAtPos(
                                                            TerminalMouseButton.LEFT,
                                                            TerminalMouseAction.PRESS,
                                                            downPos,
                                                        )
                                                        val curCell = mapToScreen1Based(pos)
                                                        if (curCell != downCell || latestFrame.sgrPixelsMouseMode) {
                                                            lastMouseCell = curCell
                                                            lastMousePos = pos
                                                            dispatchMouseAtPos(
                                                                TerminalMouseButton.LEFT,
                                                                TerminalMouseAction.DRAG,
                                                                pos,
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
                                                    lastMousePos = downPos
                                                    dispatchMouseAtPos(
                                                        TerminalMouseButton.LEFT,
                                                        TerminalMouseAction.PRESS,
                                                        downPos,
                                                    )
                                                    val curCell = mapToScreen1Based(pos)
                                                    if (curCell != downCell || latestFrame.sgrPixelsMouseMode) {
                                                        lastMouseCell = curCell
                                                        lastMousePos = pos
                                                        dispatchMouseAtPos(
                                                            TerminalMouseButton.LEFT,
                                                            TerminalMouseAction.DRAG,
                                                            pos,
                                                        )
                                                    }
                                                }
                                                primary.consume()
                                            }
                                            GesturePhase.MOUSE_DRAG -> {
                                                val curCell = mapToScreen1Based(pos)
                                                if (curCell != lastMouseCell || latestFrame.sgrPixelsMouseMode) {
                                                    lastMouseCell = curCell
                                                    lastMousePos = pos
                                                    dispatchMouseAtPos(
                                                        TerminalMouseButton.LEFT,
                                                        TerminalMouseAction.DRAG,
                                                        pos,
                                                    )
                                                }
                                                primary.consume()
                                            }
                                            GesturePhase.LONG_PRESS_SELECT -> {
                                                if (!longPressDragUnlocked) {
                                                    if (hypot(pos.x - downPos.x, pos.y - downPos.y) <= touchSlop) {
                                                        primary.consume()
                                                        prevSinglePos = pos
                                                        continue
                                                    }
                                                    longPressDragUnlocked = true
                                                    longPressSelectAnchorHandle = if (
                                                        pos.x < downPos.x &&
                                                        abs(pos.y - downPos.y) < latestMetrics.height
                                                    ) {
                                                        ConsoleSelectionHandle.START
                                                    } else {
                                                        ConsoleSelectionHandle.END
                                                    }
                                                    startLongPressSelectAutoScroll()
                                                }
                                                val tf = latestFrame.terminal
                                                val targetCell = pixelToDocumentCell(
                                                    xPx = pos.x,
                                                    yPx = pos.y,
                                                    scrollOffsetPx = scrollState.scrollOffsetPx,
                                                    viewport = latestViewport,
                                                    frame = tf,
                                                )
                                                val curSel = latestSelection
                                                if (targetCell != null && curSel != null) {
                                                    val dragResult = updateSelectionByHandleDrag(
                                                        current = curSel,
                                                        draggingHandle = longPressSelectAnchorHandle,
                                                        targetPos = targetCell,
                                                        frame = tf,
                                                        extractText = currentOnExtractSelectionText,
                                                        queryHyperlinkAt = currentOnGetHyperlinkAt,
                                                    )
                                                    longPressSelectAnchorHandle = dragResult.activeHandle
                                                    if (dragResult.selection != curSel) {
                                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                        updateSelection(dragResult.selection, tf)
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
                                    if (phase == GesturePhase.MOUSE_DRAG && lastMouseCell != null) {
                                        dispatchMouseAtPos(
                                            TerminalMouseButton.LEFT,
                                            TerminalMouseAction.RELEASE,
                                            lastMousePos,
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
                        rowRunCache = rowRunCache,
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

                ConsoleZoomHudPill(
                    transition = zoomHudTransition,
                    fontSizeSp = liveFontSizeSp,
                    backdrop = canvasBackdrop,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 12.dp),
                )
            }

            // 选区悬浮操作胶囊：经 TopLayer 提升到全窗顶层，避免被顶栏/键条裁剪。
            val activeSelection = selection
            if (activeSelection != null && !isDraggingHandle && !isPinching && !disconnected &&
                canvasBoundsInWindow.width > 0f && canvasBoundsInWindow.height > 0f
            ) {
                val resolvedLink = remember(activeSelection, terminalFrame) {
                    resolveSelectionLink(
                        frame = terminalFrame,
                        selection = activeSelection,
                        extractText = currentOnExtractSelectionText,
                        queryHyperlinkAt = currentOnGetHyperlinkAt,
                    )
                }
                ConsoleSelectionActionOverlay(
                    selection = activeSelection,
                    frame = terminalFrame,
                    scrollOffsetPx = scrollState.scrollOffsetPx,
                    viewport = viewport,
                    canvasBoundsInWindow = canvasBoundsInWindow,
                    handleKnobRadiusPx = handleKnobRadiusPx,
                    resolvedLink = resolvedLink,
                    onCopy = {
                        val norm = activeSelection.normalized()
                        val text = currentOnExtractSelectionText(
                            norm.start.row,
                            norm.start.col,
                            norm.end.row,
                            norm.end.col,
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
                        updateSelection(null, terminalFrame)
                    },
                    onPaste = {
                        updateSelection(null, terminalFrame)
                        currentOnPaste()
                    },
                    onSelectAll = {
                        createSelectAllSelection(terminalFrame)?.let { all ->
                            updateSelection(all, terminalFrame)
                        }
                    },
                    onOpenLink = resolvedLink?.let { url ->
                        {
                            updateSelection(null, terminalFrame)
                            openTerminalHttpLink(context, url)
                        }
                    },
                )
            }
        }

        AnimatedVisibility(
            visible = disconnected,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(120)),
        ) {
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

/** 跟踪上一帧的顶部可见行 128-bit ID 与布局特征，用于历史满载裁切时保持阅读位置与选区稳定。 */
private class FrameAnchorTracker {
    var initialized = false
    var lastTopRowId: TerminalRowId? = null
    var lastTopAbsRow: Int = 0
    var lastTotalRows: Int = 0
    var lastCellHeightPx: Float = 0f
    var lastAltScreen: Boolean = false
    var lastCols: Int = 0

    fun computeTopLineDelta(
        newFrame: TerminalFrame,
        keepBottomAnchored: Boolean,
    ): Int {
        if (!initialized || keepBottomAnchored || newFrame.rows.isEmpty()) return 0
        val anchorId = lastTopRowId ?: return 0
        if (anchorId.low == 0L && anchorId.high == 0L) return 0
        val matched = newFrame.rows.firstOrNull { it.idLow == anchorId.low && it.idHigh == anchorId.high }
            ?: return 0
        return matched.absoluteRow - lastTopAbsRow
    }

    fun record(
        frame: TerminalFrame,
        scrollOffsetPx: Float,
        cellHeightPx: Float,
        cols: Int,
    ) {
        initialized = true
        lastTotalRows = frame.totalRows
        lastCellHeightPx = cellHeightPx
        lastAltScreen = frame.alternateScreenActive
        lastCols = cols
        if (frame.rows.isNotEmpty() && cellHeightPx > 0f) {
            val topAbsRow = (scrollOffsetPx / cellHeightPx).toInt().coerceIn(0, (frame.totalRows - 1).coerceAtLeast(0))
            val topRow = frame.rowByAbsoluteRow(topAbsRow) ?: frame.rows.first()
            lastTopAbsRow = topRow.absoluteRow
            lastTopRowId = topRow.rowId
        } else {
            lastTopAbsRow = 0
            lastTopRowId = null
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
    rowRunCache: ConsoleRowRunCache,
    handleKnobRadiusPx: Float,
) {
    val tf = frame.terminal
    if (tf.rows.isEmpty() || tf.totalRows <= 0) return

    val baseFg = if (tf.defaultFgArgb != 0) Color(tf.defaultFgArgb) else palette.foreground
    val baseBg = if (tf.defaultBgArgb != 0) Color(tf.defaultBgArgb) else palette.background
    val screenFg = if (tf.reverseVideo) baseBg else baseFg
    val screenBg = if (tf.reverseVideo) baseFg else baseBg
    val cursorColor = if (tf.hasCursorColor && tf.cursorArgb != 0) Color(tf.cursorArgb) else screenFg

    if (tf.reverseVideo) {
        drawRect(color = screenBg)
    }

    val visibleRows = visibleRowRange(
        lineCount = tf.totalRows,
        scrollOffsetPx = scrollOffsetPx,
        viewportHeightPx = size.height,
        cellHeightPx = metrics.height,
    )
    if (visibleRows.isEmpty()) return

    val cursorAbsRow = if (tf.cursorViewportRow >= 0) tf.viewportTopRow + tf.cursorViewportRow else -1
    val cursorDrawCol = if (tf.cursorWideTail && tf.cursorViewportCol > 0) {
        tf.cursorViewportCol - 1
    } else {
        tf.cursorViewportCol
    }
    val normalizedSelection = selection?.normalized()
    val horizontalPad = viewport.horizontalPaddingPx
    val strokeWidth = maxOf(1.dp.toPx(), metrics.height * 0.055f)

    for (rIndex in tf.rows.indices) {
        val row = tf.rows[rIndex]
        val rowIndex = row.absoluteRow
        if (rowIndex !in visibleRows) continue

        val rowTop = rowIndex * metrics.height - scrollOffsetPx
        val onCursorLine = connected && rowIndex == cursorAbsRow
        val focusedBlockCursorCol = if (
            onCursorLine &&
            tf.cursorVisible &&
            isFocused &&
            tf.cursorStyle == TerminalCursorStyle.BLOCK &&
            cursorDrawCol in 0 until row.cols
        ) {
            cursorDrawCol
        } else {
            null
        }

        // 1. 合并绘制单元格背景色。
        drawRowBackgrounds(
            row = row,
            rowTop = rowTop,
            horizontalPaddingPx = horizontalPad,
            screenFg = screenFg,
            screenBg = screenBg,
            metrics = metrics,
        )

        // 2. 绘制选区半透明主题高亮（置于背景之上、文字之下，保持字形清晰锐利）。
        if (normalizedSelection != null && rowIndex in normalizedSelection.start.row..normalizedSelection.end.row) {
            drawRowSelectionHighlight(
                row = row,
                rowIndex = rowIndex,
                selection = normalizedSelection,
                rowTop = rowTop,
                horizontalPaddingPx = horizontalPad,
                palette = palette,
                metrics = metrics,
            )
        }

        // 3. 若为聚焦实心方块光标，先铺光标底块，再让该格字形按反色混色绘制。
        if (focusedBlockCursorCol != null) {
            val cursorSpan = row.cellSpan(focusedBlockCursorCol)
            drawRect(
                color = cursorColor.copy(alpha = cursorAlpha),
                topLeft = Offset(horizontalPad + focusedBlockCursorCol * metrics.width, rowTop),
                size = Size(cursorSpan * metrics.width, metrics.height),
            )
        }

        // 4. 按样式分段合并绘制文本及完整装饰（含波浪下划线、自定义下划线色、删除线、上划线）。
        val runs = if (focusedBlockCursorCol == null) {
            rowRunCache.textRunsFor(row)
        } else {
            buildLineTextRuns(row, blockCursorCol = focusedBlockCursorCol)
        }
        for (i in runs.indices) {
            val run = runs[i]
            val (baseForeground, _) = resolveCellColors(run.style, screenFg, screenBg)
            val foreground = if (focusedBlockCursorCol != null && run.startCol == focusedBlockCursorCol) {
                lerp(baseForeground, screenBg, cursorAlpha)
            } else {
                baseForeground
            }
            val x = horizontalPad + run.startCol * metrics.width
            val runWidth = run.spanCols * metrics.width

            if (!run.style.isInvisible && run.text.isNotBlank()) {
                val canMerge = run.mergeableAscii &&
                    run.spanCols > 1 &&
                    glyphs.isAsciiMonospace(run.style.isBold, run.style.isItalic)
                if (canMerge) {
                    val layout = glyphs.runLayout(run.text, run.style.isBold, run.style.isItalic)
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
                        )
                    } else {
                        // 实测宽度偏离网格列宽：回退逐单元格精确绘制。
                        for (offset in 0 until run.spanCols) {
                            val ch = run.text[offset]
                            if (ch != ' ') {
                                drawSingleGlyph(
                                    text = ch.toString(),
                                    bold = run.style.isBold,
                                    italic = run.style.isItalic,
                                    color = foreground,
                                    x = horizontalPad + (run.startCol + offset) * metrics.width,
                                    rowTop = rowTop,
                                    cellWidth = metrics.width,
                                    metrics = metrics,
                                    glyphs = glyphs,
                                )
                            }
                        }
                    }
                } else {
                    drawSingleGlyph(
                        text = run.text,
                        bold = run.style.isBold,
                        italic = run.style.isItalic,
                        color = foreground,
                        x = x,
                        rowTop = rowTop,
                        cellWidth = runWidth,
                        metrics = metrics,
                        glyphs = glyphs,
                    )
                }
            }

            if (run.style.hasDecoration) {
                drawRunDecorations(
                    style = run.style,
                    foreground = foreground,
                    startX = x,
                    width = runWidth,
                    rowTop = rowTop,
                    strokeWidth = strokeWidth,
                    metrics = metrics,
                )
            }
        }

        // 5. OSC 8 超链接克制细下划线。
        val hyperlinkSpans = rowRunCache.hyperlinkSpansFor(row)
        if (hyperlinkSpans.isNotEmpty()) {
            val lineY = rowTop + (metrics.baseline + 2.dp.toPx()).coerceAtMost(metrics.height - strokeWidth)
            for (i in hyperlinkSpans.indices) {
                val span = hyperlinkSpans[i]
                val (fg, _) = resolveCellColors(span.style, screenFg, screenBg)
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

        // 6. 非聚焦方块光标描边 / HOLLOW / UNDERLINE / BAR 光标形态。
        if (onCursorLine && tf.cursorVisible && cursorDrawCol in 0 until row.cols) {
            drawCursorOverlay(
                row = row,
                cursorCol = cursorDrawCol,
                cursorStyle = tf.cursorStyle,
                isFocused = isFocused,
                cursorAlpha = cursorAlpha,
                rowTop = rowTop,
                horizontalPaddingPx = horizontalPad,
                cursorColor = cursorColor,
                metrics = metrics,
            )
        }

        // 7. 输入法组字预览覆盖在光标处。
        if (onCursorLine && composing.isNotEmpty() && cursorDrawCol >= 0) {
            drawComposing(
                composing = composing,
                col = cursorDrawCol,
                rowTop = rowTop,
                horizontalPaddingPx = horizontalPad,
                screenBg = screenBg,
                composingColor = palette.composing,
                strokeWidth = strokeWidth,
                metrics = metrics,
                glyphs = glyphs,
            )
        }
    }

    // 8. 选区起止水滴手柄。
    if (normalizedSelection != null) {
        drawSelectionHandles(
            selection = normalizedSelection,
            frame = tf,
            scrollOffsetPx = scrollOffsetPx,
            viewport = viewport,
            palette = palette,
            knobRadiusPx = handleKnobRadiusPx,
        )
    }
}

private fun DrawScope.drawRowBackgrounds(
    row: TerminalRow,
    rowTop: Float,
    horizontalPaddingPx: Float,
    screenFg: Color,
    screenBg: Color,
    metrics: ConsoleCellMetrics,
) {
    val cols = row.cols
    var col = 0
    while (col < cols) {
        if (row.isSpacerTail(col)) {
            col++
            continue
        }
        val (_, bg) = resolveCellColorsAt(row, col, screenFg, screenBg)
        val span = row.cellSpan(col)
        if (bg == Color.Unspecified) {
            col += span
            continue
        }
        val startCol = col
        var endCol = col + span
        while (endCol < cols) {
            if (row.isSpacerTail(endCol)) {
                endCol++
                continue
            }
            val (_, nextBg) = resolveCellColorsAt(row, endCol, screenFg, screenBg)
            if (nextBg != bg) break
            endCol += row.cellSpan(endCol)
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
    row: TerminalRow,
    rowIndex: Int,
    selection: ConsoleSelection,
    rowTop: Float,
    horizontalPaddingPx: Float,
    palette: ConsolePalette,
    metrics: ConsoleCellMetrics,
) {
    if (row.cols <= 0) return
    val rawFrom = if (rowIndex == selection.start.row) selection.start.col else 0
    val rawTo = if (rowIndex == selection.end.row) selection.end.col else row.cols - 1
    val from = alignStartColForWideChar(row, rawFrom)
    val to = alignEndColForWideChar(row, rawTo)
    if (from > to) return
    val corner = 2.dp.toPx()
    drawRoundRect(
        color = palette.selection,
        topLeft = Offset(horizontalPaddingPx + from * metrics.width, rowTop),
        size = Size((to - from + 1) * metrics.width, metrics.height),
        cornerRadius = CornerRadius(corner, corner),
    )
}

private fun DrawScope.drawRunDecorations(
    style: TerminalCellStyleKey,
    foreground: Color,
    startX: Float,
    width: Float,
    rowTop: Float,
    strokeWidth: Float,
    metrics: ConsoleCellMetrics,
) {
    val endX = startX + width
    val ulStyle = style.underlineStyle
    if (ulStyle != TerminalUnderlineStyle.NONE) {
        val ulColor = if (style.ulArgb != 0) Color(style.ulArgb) else foreground
        val ulY = rowTop + (metrics.baseline + 2.dp.toPx()).coerceAtMost(metrics.height - strokeWidth)
        when (ulStyle) {
            TerminalUnderlineStyle.NONE -> Unit
            TerminalUnderlineStyle.SINGLE -> drawLine(
                color = ulColor,
                start = Offset(startX, ulY),
                end = Offset(endX, ulY),
                strokeWidth = strokeWidth,
            )
            TerminalUnderlineStyle.DOUBLE -> {
                val gap = (strokeWidth * 1.8f).coerceAtLeast(1.5f)
                val upperY = (ulY - gap * 0.5f).coerceAtLeast(rowTop + strokeWidth)
                val lowerY = (ulY + gap * 0.5f).coerceAtMost(rowTop + metrics.height - strokeWidth * 0.5f)
                drawLine(color = ulColor, start = Offset(startX, upperY), end = Offset(endX, upperY), strokeWidth = strokeWidth)
                drawLine(color = ulColor, start = Offset(startX, lowerY), end = Offset(endX, lowerY), strokeWidth = strokeWidth)
            }
            TerminalUnderlineStyle.CURLY -> {
                val amplitude = maxOf(1.25.dp.toPx(), metrics.height * 0.075f)
                val halfWave = maxOf(2.5.dp.toPx(), metrics.width * 0.35f)
                val waveCenterY = ulY.coerceIn(
                    rowTop + amplitude + strokeWidth,
                    rowTop + metrics.height - amplitude - strokeWidth * 0.5f,
                )
                val wavePath = Path().apply {
                    moveTo(startX, waveCenterY)
                    var x = startX
                    var up = true
                    while (x < endX) {
                        val nextX = (x + halfWave).coerceAtMost(endX)
                        val midX = (x + nextX) * 0.5f
                        val ctrlY = if (up) waveCenterY - amplitude else waveCenterY + amplitude
                        quadraticTo(midX, ctrlY, nextX, waveCenterY)
                        x = nextX
                        up = !up
                    }
                }
                drawPath(
                    path = wavePath,
                    color = ulColor,
                    style = Stroke(width = strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }
            TerminalUnderlineStyle.DOTTED -> drawLine(
                color = ulColor,
                start = Offset(startX, ulY),
                end = Offset(endX, ulY),
                strokeWidth = strokeWidth,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(strokeWidth, strokeWidth * 1.6f), 0f),
            )
            TerminalUnderlineStyle.DASHED -> drawLine(
                color = ulColor,
                start = Offset(startX, ulY),
                end = Offset(endX, ulY),
                strokeWidth = strokeWidth,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(strokeWidth * 3.2f, strokeWidth * 2.0f), 0f),
            )
        }
    }

    if (style.isStrikethrough) {
        val strikeY = rowTop + metrics.height * 0.52f
        drawLine(
            color = foreground,
            start = Offset(startX, strikeY),
            end = Offset(endX, strikeY),
            strokeWidth = strokeWidth,
        )
    }

    if (style.isOverline) {
        val overY = rowTop + strokeWidth * 0.5f
        drawLine(
            color = foreground,
            start = Offset(startX, overY),
            end = Offset(endX, overY),
            strokeWidth = strokeWidth,
        )
    }
}

private fun DrawScope.drawCursorOverlay(
    row: TerminalRow,
    cursorCol: Int,
    cursorStyle: TerminalCursorStyle,
    isFocused: Boolean,
    cursorAlpha: Float,
    rowTop: Float,
    horizontalPaddingPx: Float,
    cursorColor: Color,
    metrics: ConsoleCellMetrics,
) {
    val span = row.cellSpan(cursorCol)
    val x = horizontalPaddingPx + cursorCol * metrics.width
    val cellWidth = span * metrics.width
    when (cursorStyle) {
        TerminalCursorStyle.BLOCK -> {
            if (!isFocused) {
                val stroke = 1.dp.toPx().coerceAtLeast(1f)
                drawRect(
                    color = cursorColor.copy(alpha = 0.55f),
                    topLeft = Offset(x + stroke * 0.5f, rowTop + stroke * 0.5f),
                    size = Size(
                        (cellWidth - stroke).coerceAtLeast(1f),
                        (metrics.height - stroke).coerceAtLeast(1f),
                    ),
                    style = Stroke(width = stroke),
                )
            }
        }
        TerminalCursorStyle.HOLLOW -> {
            val stroke = 1.2.dp.toPx().coerceAtLeast(1f)
            drawRect(
                color = cursorColor.copy(alpha = if (isFocused) cursorAlpha else 0.55f),
                topLeft = Offset(x + stroke * 0.5f, rowTop + stroke * 0.5f),
                size = Size(
                    (cellWidth - stroke).coerceAtLeast(1f),
                    (metrics.height - stroke).coerceAtLeast(1f),
                ),
                style = Stroke(width = stroke),
            )
        }
        TerminalCursorStyle.UNDERLINE -> {
            val thickness = maxOf(2.dp.toPx(), metrics.height * 0.12f)
            drawRect(
                color = cursorColor.copy(alpha = if (isFocused) cursorAlpha else 0.45f),
                topLeft = Offset(x, rowTop + metrics.height - thickness),
                size = Size(cellWidth, thickness),
            )
        }
        TerminalCursorStyle.BAR -> {
            val barWidth = maxOf(2.dp.toPx(), metrics.width * 0.18f)
            drawRect(
                color = cursorColor.copy(alpha = if (isFocused) cursorAlpha else 0.45f),
                topLeft = Offset(x, rowTop),
                size = Size(barWidth, metrics.height),
            )
        }
    }
}

private fun DrawScope.drawSingleGlyph(
    text: String,
    bold: Boolean,
    italic: Boolean,
    color: Color,
    x: Float,
    rowTop: Float,
    cellWidth: Float,
    metrics: ConsoleCellMetrics,
    glyphs: ConsoleGlyphCache,
) {
    val layout = glyphs.layout(text, bold, italic)
    val glyphWidth = layout.size.width.toFloat()
    val top = rowTop + (metrics.baseline - layout.firstBaseline)
    if (glyphWidth > cellWidth * GLYPH_OVERFLOW_TOLERANCE) {
        scale(scaleX = cellWidth / glyphWidth, scaleY = 1f, pivot = Offset(x, rowTop)) {
            drawText(layout, color = color, topLeft = Offset(x, top))
        }
    } else {
        val inset = ((cellWidth - glyphWidth) / 2f).coerceAtLeast(0f)
        drawText(layout, color = color, topLeft = Offset(x + inset, top))
    }
}

/** 组字预览覆盖在光标处，宽度按字符占格计算，未上屏前不进入网格。 */
private fun DrawScope.drawComposing(
    composing: String,
    col: Int,
    rowTop: Float,
    horizontalPaddingPx: Float,
    screenBg: Color,
    composingColor: Color,
    strokeWidth: Float,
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
        drawRect(screenBg, topLeft = Offset(x, rowTop), size = Size(cellWidth, metrics.height))
        drawSingleGlyph(
            text = value,
            bold = false,
            italic = false,
            color = composingColor,
            x = x,
            rowTop = rowTop,
            cellWidth = cellWidth,
            metrics = metrics,
            glyphs = glyphs,
        )
        drawRunDecorations(
            style = COMPOSING_STYLE,
            foreground = composingColor,
            startX = x,
            width = cellWidth,
            rowTop = rowTop,
            strokeWidth = strokeWidth,
            metrics = metrics,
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
    frame: TerminalFrame,
    scrollOffsetPx: Float,
    viewport: ConsoleViewportMetrics,
    knobRadiusPx: Float,
): Pair<SelectionHandleGeometry, SelectionHandleGeometry>? {
    if (frame.totalRows <= 0 || frame.cols <= 0) return null
    val norm = selection.normalized()
    if (norm.start.row !in 0 until frame.totalRows || norm.end.row !in 0 until frame.totalRows) return null

    val startCol = alignStartColForWideChar(frame.rowByAbsoluteRow(norm.start.row), norm.start.col, frame.cols)
    val endCol = alignEndColForWideChar(frame.rowByAbsoluteRow(norm.end.row), norm.end.col, frame.cols)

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
    frame: TerminalFrame,
    scrollOffsetPx: Float,
    viewport: ConsoleViewportMetrics,
    knobRadiusPx: Float,
    hitRadiusPx: Float,
): ConsoleSelectionHandle? {
    val (startGeo, endGeo) = computeSelectionHandleGeometries(
        selection = selection,
        frame = frame,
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
    frame: TerminalFrame,
    scrollOffsetPx: Float,
    viewport: ConsoleViewportMetrics,
    palette: ConsolePalette,
    knobRadiusPx: Float,
) {
    val (startGeo, endGeo) = computeSelectionHandleGeometries(
        selection = selection,
        frame = frame,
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
    frame: TerminalFrame,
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
        entryProgress.animateTo(1f, animationSpec = spring(dampingRatio = 0.82f, stiffness = 520f))
    }

    val norm = selection.normalized()
    val startCol = alignStartColForWideChar(frame.rowByAbsoluteRow(norm.start.row), norm.start.col, frame.cols)
    val endCol = alignEndColForWideChar(frame.rowByAbsoluteRow(norm.end.row), norm.end.col, frame.cols)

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
private fun ConsoleZoomHudPill(
    transition: Transition<Boolean>,
    fontSizeSp: Float,
    backdrop: top.yukonga.miuix.kmp.blur.Backdrop?,
    modifier: Modifier = Modifier,
) {
    val alpha = transition.animateFloat(
        transitionSpec = { if (targetState) tween(140) else tween(200) },
        label = "consoleZoomHudAlpha",
    ) { visible -> if (visible) 1f else 0f }
    val scale = transition.animateFloat(
        transitionSpec = {
            if (targetState) spring(dampingRatio = 0.82f, stiffness = 500f) else tween(160)
        },
        label = "consoleZoomHudScale",
    ) { visible -> if (visible) 1f else 0.9f }

    if (transition.currentState || transition.targetState) {
        val colors = MiuixTheme.colorScheme
        val isDark = colors.surface.luminance() < 0.5f
        val shadow = GlassShadows.Regular
        val shadowOutsets = rememberGlassShadowOutsets(shadow)
        val pillShape = remember { GlassShape(16.dp) }
        Box(
            modifier = modifier
                .graphicsLayer {
                    this.alpha = alpha.value
                    scaleX = scale.value
                    scaleY = scale.value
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
                        .squircleSurface(color = colors.surfaceContainer, cornerRadius = 16.dp)
                        .squircleBorder(
                            width = 0.5.dp,
                            color = colors.outline.copy(alpha = 0.4f),
                            cornerRadius = 16.dp,
                        ),
                )
                .padding(horizontal = 12.dp, vertical = 5.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "${fontSizeSp.roundToInt()} sp",
                style = MiuixTheme.textStyles.footnote1.copy(fontFamily = EtaMonospace),
                fontWeight = FontWeight.Medium,
                color = colors.onSurface,
                maxLines = 1,
            )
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

/** 显式颜色优先，未指定时落到主题默认色；反显互换前景与背景，faint 以透明度衰减。 */
private fun resolveCellColors(
    style: TerminalCellStyleKey,
    screenFg: Color,
    screenBg: Color,
): Pair<Color, Color> = resolveCellColorsRaw(
    fgArgb = style.fgArgb,
    bgArgb = style.bgArgb,
    inverse = style.isInverse,
    faint = style.isFaint,
    screenFg = screenFg,
    screenBg = screenBg,
)

private fun resolveCellColorsAt(
    row: TerminalRow,
    col: Int,
    screenFg: Color,
    screenBg: Color,
): Pair<Color, Color> = resolveCellColorsRaw(
    fgArgb = row.fgArgb(col),
    bgArgb = row.bgArgb(col),
    inverse = row.isInverse(col),
    faint = row.isFaint(col),
    screenFg = screenFg,
    screenBg = screenBg,
)

private fun resolveCellColorsRaw(
    fgArgb: Int,
    bgArgb: Int,
    inverse: Boolean,
    faint: Boolean,
    screenFg: Color,
    screenBg: Color,
): Pair<Color, Color> {
    val foreground = if (fgArgb != 0) Color(fgArgb) else screenFg
    val background = if (bgArgb != 0) Color(bgArgb) else null
    val (text, fill) = if (inverse) {
        (background ?: screenBg) to foreground
    } else {
        foreground to (background ?: Color.Unspecified)
    }
    return (if (faint) text.copy(alpha = text.alpha * DIM_ALPHA) else text) to fill
}
