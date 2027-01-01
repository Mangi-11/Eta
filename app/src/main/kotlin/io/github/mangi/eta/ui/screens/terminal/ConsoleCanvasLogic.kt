package io.github.mangi.eta.ui.screens.terminal

import io.github.mangi.eta.agent.terminal.GhosttyVtConstants
import io.github.mangi.eta.agent.terminal.TerminalFrame
import io.github.mangi.eta.agent.terminal.TerminalMouseTrackingMode
import io.github.mangi.eta.agent.terminal.TerminalRow
import io.github.mangi.eta.agent.terminal.TerminalRowId
import io.github.mangi.eta.agent.terminal.TerminalSelectionBounds
import io.github.mangi.eta.agent.terminal.TerminalUnderlineStyle
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

internal const val CONSOLE_MIN_FONT_SIZE_SP = 10f
internal const val CONSOLE_MAX_FONT_SIZE_SP = 24f
internal const val CONSOLE_FONT_SIZE_STEP_SP = 0.25f
internal const val CONSOLE_AT_BOTTOM_EPSILON_PX = 1f

/** 字号钳位到终端允许范围 [10sp..24sp]，过滤 NaN/无穷大。 */
internal fun clampConsoleFontSizeSp(sp: Float): Float {
    if (!sp.isFinite()) return CONSOLE_MIN_FONT_SIZE_SP
    return sp.coerceIn(CONSOLE_MIN_FONT_SIZE_SP, CONSOLE_MAX_FONT_SIZE_SP)
}

/** 捏合缩放字号：按比例缩放、按步进量化以减少字形缓存抖动，并钳位到 [10sp..24sp]。 */
internal fun scaleConsoleFontSizeSp(
    baseSp: Float,
    zoomFactor: Float,
    quantizeStep: Float = CONSOLE_FONT_SIZE_STEP_SP,
): Float {
    val safeBase = clampConsoleFontSizeSp(baseSp)
    if (!zoomFactor.isFinite() || zoomFactor <= 0f) return safeBase
    val raw = clampConsoleFontSizeSp(safeBase * zoomFactor)
    if (quantizeStep <= 0f || !quantizeStep.isFinite()) return raw
    val snapped = (raw / quantizeStep).roundToInt() * quantizeStep
    return clampConsoleFontSizeSp(snapped)
}

internal data class ConsoleGridSize(
    val cols: Int,
    val rows: Int,
)

/** 根据画布像素尺寸、水平内边距与单元格度量计算 PTY 行列数。 */
internal fun computeConsoleGridSize(
    viewportWidthPx: Float,
    viewportHeightPx: Float,
    horizontalPaddingPx: Float,
    cellWidthPx: Float,
    cellHeightPx: Float,
): ConsoleGridSize {
    if (viewportWidthPx <= 0f || viewportHeightPx <= 0f || cellWidthPx <= 0f || cellHeightPx <= 0f) {
        return ConsoleGridSize(cols = 0, rows = 0)
    }
    val usableWidth = (viewportWidthPx - horizontalPaddingPx * 2f).coerceAtLeast(0f)
    return ConsoleGridSize(
        cols = (usableWidth / cellWidthPx).toInt().coerceAtLeast(0),
        rows = (viewportHeightPx / cellHeightPx).toInt().coerceAtLeast(0),
    )
}

/**
 * 按当前画布高度与软键盘实时/目标底边距预测动画结束后的画布高度。
 * 动画首帧到末帧期间目标值恒定，使 PTY 可提前一次同步目标尺寸而无需等动画播完。
 */
internal fun computeImeTargetViewportHeightPx(
    currentViewportHeightPx: Float,
    imeBottomPx: Int,
    imeTargetBottomPx: Int,
    navBottomPx: Int,
): Float {
    if (currentViewportHeightPx <= 0f || !currentViewportHeightPx.isFinite()) return 0f
    val currentBottomInset = maxOf(imeBottomPx, navBottomPx)
    val targetBottomInset = maxOf(imeTargetBottomPx, navBottomPx)
    return (currentViewportHeightPx + (currentBottomInset - targetBottomInset)).coerceAtLeast(0f)
}

internal data class ConsoleViewportMetrics(
    val viewportWidthPx: Float,
    val viewportHeightPx: Float,
    val horizontalPaddingPx: Float,
    val cellWidthPx: Float,
    val cellHeightPx: Float,
)

internal data class ConsoleMousePixelGeometry(
    val screenWidthPx: Int,
    val screenHeightPx: Int,
    val cellWidthPx: Int,
    val cellHeightPx: Int,
    val paddingLeftPx: Int,
    val paddingTopPx: Int,
)

/**
 * 计算 SGR-Pixels（?1016）等像素级鼠标编码所需的 surface 几何参数：
 * `screenWidthPx`/`screenHeightPx` 至少覆盖 `padL + cols * cellW` 与 `padT + screenRows * cellH`，
 * 确保画布最右侧/底部含 padding 的点击坐标不被视口边界判定误丢弃。
 */
internal fun computeMousePixelGeometry(
    viewport: ConsoleViewportMetrics,
    cols: Int,
    screenRows: Int,
    totalRows: Int,
    scrollOffsetPx: Float,
): ConsoleMousePixelGeometry {
    val cellW = viewport.cellWidthPx.roundToInt().coerceAtLeast(1)
    val cellH = viewport.cellHeightPx.roundToInt().coerceAtLeast(1)
    val padL = viewport.horizontalPaddingPx.roundToInt().coerceAtLeast(0)
    val activeTopPx = (totalRows - screenRows).coerceAtLeast(0) * viewport.cellHeightPx - scrollOffsetPx
    val padT = activeTopPx.roundToInt().coerceAtLeast(0)
    val minScreenW = padL + cols.coerceAtLeast(1) * cellW
    val minScreenH = padT + screenRows.coerceAtLeast(1) * cellH
    val screenW = viewport.viewportWidthPx.roundToInt().coerceAtLeast(minScreenW)
    val screenH = viewport.viewportHeightPx.roundToInt().coerceAtLeast(minScreenH)
    return ConsoleMousePixelGeometry(
        screenWidthPx = screenW,
        screenHeightPx = screenH,
        cellWidthPx = cellW,
        cellHeightPx = cellH,
        paddingLeftPx = padL,
        paddingTopPx = padT,
    )
}

/** 全局文档坐标（含 scrollback + 当前活跃屏，0-based 绝对行号）中的单元格位置。 */
internal data class ConsoleCellPos(
    val row: Int,
    val col: Int,
) : Comparable<ConsoleCellPos> {
    override fun compareTo(other: ConsoleCellPos): Int {
        val rowCmp = row.compareTo(other.row)
        return if (rowCmp != 0) rowCmp else col.compareTo(other.col)
    }
}

/** 计算当前视口覆盖的绝对行号范围；仅绘制此切片。 */
internal fun visibleRowRange(
    lineCount: Int,
    scrollOffsetPx: Float,
    viewportHeightPx: Float,
    cellHeightPx: Float,
): IntRange {
    if (lineCount <= 0 || viewportHeightPx <= 0f || cellHeightPx <= 0f) return IntRange.EMPTY
    val safeOffset = scrollOffsetPx.coerceAtLeast(0f)
    val first = floor(safeOffset / cellHeightPx).toInt().coerceIn(0, lineCount - 1)
    val last = (ceil((safeOffset + viewportHeightPx) / cellHeightPx).toInt() - 1)
        .coerceIn(first, lineCount - 1)
    return first..last
}

/** 将画布像素坐标映射到全局文档（0-based 绝对行号）的单元格行列。 */
internal fun pixelToDocumentCell(
    xPx: Float,
    yPx: Float,
    scrollOffsetPx: Float,
    viewport: ConsoleViewportMetrics,
    frame: TerminalFrame,
): ConsoleCellPos? {
    if (frame.totalRows <= 0 || frame.cols <= 0 || viewport.cellWidthPx <= 0f || viewport.cellHeightPx <= 0f) {
        return null
    }
    val row = floor((yPx + scrollOffsetPx) / viewport.cellHeightPx).toInt().coerceIn(0, frame.totalRows - 1)
    val col = floor((xPx - viewport.horizontalPaddingPx) / viewport.cellWidthPx).toInt().coerceIn(0, frame.cols - 1)
    return ConsoleCellPos(row = row, col = col)
}

/** 将画布像素坐标映射到 VT 鼠标协议所需的 1-based 屏幕列/行。 */
internal fun pixelToScreenCoords1Based(
    xPx: Float,
    yPx: Float,
    scrollOffsetPx: Float,
    viewport: ConsoleViewportMetrics,
    totalLines: Int,
    screenRows: Int,
    screenCols: Int,
): Pair<Int, Int> {
    val safeRows = screenRows.coerceAtLeast(1)
    val safeCols = screenCols.coerceAtLeast(1)
    val screenStartRow = (totalLines - safeRows).coerceAtLeast(0)
    val docRow = if (viewport.cellHeightPx > 0f) {
        floor((yPx + scrollOffsetPx) / viewport.cellHeightPx).toInt()
    } else {
        screenStartRow
    }
    val row1 = (docRow - screenStartRow + 1).coerceIn(1, safeRows)
    val col0 = if (viewport.cellWidthPx > 0f) {
        floor((xPx - viewport.horizontalPaddingPx) / viewport.cellWidthPx).toInt()
    } else {
        0
    }
    val col1 = (col0 + 1).coerceIn(1, safeCols)
    return col1 to row1
}

/** 计算指定绝对行号单元格左上角在画布中的像素坐标。 */
internal fun cellTopLeftPx(
    row: Int,
    col: Int,
    scrollOffsetPx: Float,
    viewport: ConsoleViewportMetrics,
): Pair<Float, Float> {
    val x = viewport.horizontalPaddingPx + col * viewport.cellWidthPx
    val y = row * viewport.cellHeightPx - scrollOffsetPx
    return x to y
}

/**
 * 确定性像素滚动与跟底状态快照：
 * [scrollOffsetPx] 范围恒为 `[0, maxScrollOffsetPx]`，`atBottom` 仅由偏移量确定性判定，
 * 配合视口级原生滚动与 overscan 行实现 120Hz 平滑滚屏。
 */
internal data class ConsoleScrollSnapshot(
    val scrollOffsetPx: Float = 0f,
    val maxScrollOffsetPx: Float = 0f,
    val keepBottomAnchored: Boolean = true,
) {
    val isAtBottom: Boolean
        get() = maxScrollOffsetPx <= CONSOLE_AT_BOTTOM_EPSILON_PX ||
            (maxScrollOffsetPx - scrollOffsetPx) <= CONSOLE_AT_BOTTOM_EPSILON_PX

    val hasLocalScrollback: Boolean
        get() = maxScrollOffsetPx > CONSOLE_AT_BOTTOM_EPSILON_PX

    val showScrollToBottom: Boolean
        get() = !keepBottomAnchored && !isAtBottom
}

internal fun computeMaxScrollOffsetPx(
    lineCount: Int,
    cellHeightPx: Float,
    viewportHeightPx: Float,
): Float {
    if (lineCount <= 0 || cellHeightPx <= 0f || viewportHeightPx <= 0f) return 0f
    return (lineCount * cellHeightPx - viewportHeightPx).coerceAtLeast(0f)
}

/**
 * 计算视口临时收缩（例如软键盘弹出动画尚未触发 PTY resize）时应参与贴底锚定的有效行数：
 * 跳过光标与末行有效内容之后的尾部空白行，避免清屏或仅有数行输出时软键盘升起把提示符顶出屏幕上方。
 */
internal fun effectiveScrollableRowCount(
    frame: TerminalFrame,
    viewportHeightPx: Float,
    cellHeightPx: Float,
): Int {
    if (frame.totalRows <= 0) return 0
    if (!frame.viewportActive || cellHeightPx <= 0f || viewportHeightPx <= 0f) {
        return frame.totalRows
    }
    if (viewportHeightPx >= frame.viewportRows * cellHeightPx - 1f) {
        return frame.totalRows
    }
    // 备用屏无滚回历史：视口临时收缩等待 TUI 重排期间保持顶对齐，避免把顶栏与对话内容顶出屏幕上沿变空白。
    if (frame.alternateScreenActive) {
        return floor(viewportHeightPx / cellHeightPx).toInt().coerceIn(0, frame.totalRows)
    }
    var lastNonBlankRow = -1
    for (i in frame.rows.lastIndex downTo 0) {
        val row = frame.rows[i]
        if (rowHasVisibleContent(row)) {
            lastNonBlankRow = row.absoluteRow
            break
        }
    }
    val cursorAbsRow = if (frame.cursorViewportRow >= 0) {
        frame.viewportTopRow + frame.cursorViewportRow
    } else {
        -1
    }
    return maxOf(lastNonBlankRow + 1, cursorAbsRow + 1, frame.viewportTopRow)
        .coerceIn(0, frame.totalRows)
}

private fun rowHasVisibleContent(row: TerminalRow): Boolean {
    for (col in 0 until row.cols) {
        if (row.bgArgb(col) != 0 || row.isInverse(col)) return true
        if (row.hasText(col)) {
            if (row.isGrapheme(col)) return true
            val cp = row.codepoint(col)
            if (cp != 0 && cp != ' '.code) return true
        }
    }
    return false
}

/** 计算虚拟像素滚动偏移对应的原生视口顶行号。 */
internal fun computeTargetViewportTopRow(
    scrollOffsetPx: Float,
    cellHeightPx: Float,
    maxViewportTopRow: Int,
): Int {
    if (cellHeightPx <= 0f || maxViewportTopRow <= 0 || !scrollOffsetPx.isFinite()) return 0
    return floor(scrollOffsetPx.coerceAtLeast(0f) / cellHeightPx).toInt().coerceIn(0, maxViewportTopRow)
}

/**
 * 应用用户的滚动增量（[deltaScrollOffsetPx] > 0 表示向下朝底部滚动，< 0 表示向上翻看历史）。
 * 上滑离底立即解除跟底锚定；滚回底部自动重新锚定。
 */
internal fun applyConsoleUserScrollDelta(
    current: ConsoleScrollSnapshot,
    deltaScrollOffsetPx: Float,
): ConsoleScrollSnapshot {
    if (!deltaScrollOffsetPx.isFinite()) return current
    val max = current.maxScrollOffsetPx.coerceAtLeast(0f)
    if (max <= CONSOLE_AT_BOTTOM_EPSILON_PX) {
        return ConsoleScrollSnapshot(scrollOffsetPx = 0f, maxScrollOffsetPx = max, keepBottomAnchored = true)
    }
    val nextOffset = (current.scrollOffsetPx + deltaScrollOffsetPx).coerceIn(0f, max)
    val atBottom = (max - nextOffset) <= CONSOLE_AT_BOTTOM_EPSILON_PX
    val snappedOffset = if (atBottom) max else nextOffset
    val anchored = when {
        deltaScrollOffsetPx < 0f && !atBottom -> false
        atBottom -> true
        else -> current.keepBottomAnchored
    }
    return current.copy(
        scrollOffsetPx = snappedOffset,
        maxScrollOffsetPx = max,
        keepBottomAnchored = anchored,
    )
}

/**
 * 在新帧到达、视口高度变化（如软键盘弹收）或字号变化后协调滚动偏移：
 * - 跟底锚定时始终贴紧新底部；
 * - 离底浏览历史时保持阅读行稳定（含历史满 3000 行顶部裁切与字号缩放时的按行比例保位）。
 */
internal fun reconcileConsoleScrollAfterLayout(
    current: ConsoleScrollSnapshot,
    newLineCount: Int,
    newCellHeightPx: Float,
    newViewportHeightPx: Float,
    oldCellHeightPx: Float = newCellHeightPx,
    anchorLineIndexDelta: Int = 0,
): ConsoleScrollSnapshot {
    val newMax = computeMaxScrollOffsetPx(newLineCount, newCellHeightPx, newViewportHeightPx)
    if (newMax <= CONSOLE_AT_BOTTOM_EPSILON_PX) {
        return ConsoleScrollSnapshot(scrollOffsetPx = 0f, maxScrollOffsetPx = 0f, keepBottomAnchored = true)
    }
    if (current.keepBottomAnchored) {
        return ConsoleScrollSnapshot(scrollOffsetPx = newMax, maxScrollOffsetPx = newMax, keepBottomAnchored = true)
    }
    val baseLinePos = if (oldCellHeightPx > 0f && oldCellHeightPx != newCellHeightPx) {
        (current.scrollOffsetPx / oldCellHeightPx) + anchorLineIndexDelta
    } else if (newCellHeightPx > 0f) {
        (current.scrollOffsetPx / newCellHeightPx) + anchorLineIndexDelta
    } else {
        0f
    }
    val preserved = (baseLinePos * newCellHeightPx).coerceIn(0f, newMax)
    val atBottom = (newMax - preserved) <= CONSOLE_AT_BOTTOM_EPSILON_PX
    return ConsoleScrollSnapshot(
        scrollOffsetPx = if (atBottom) newMax else preserved,
        maxScrollOffsetPx = newMax,
        keepBottomAnchored = atBottom,
    )
}

internal fun snapConsoleScrollToBottom(current: ConsoleScrollSnapshot): ConsoleScrollSnapshot =
    current.copy(
        scrollOffsetPx = current.maxScrollOffsetPx.coerceAtLeast(0f),
        keepBottomAnchored = true,
    )

internal enum class ConsoleVerticalScrollMode {
    LOCAL_SCROLLBACK,
    MOUSE_WHEEL,
    ALTERNATE_SCROLL_KEYS,
}

/**
 * 判定垂直滑动手势路由：
 * - 双指拖动永远浏览本地 scrollback；
 * - 已离底查看本地历史时继续滚动本地 scrollback 直到回底；
 * - 鼠标追踪开启时发 `WHEEL_UP`/`WHEEL_DOWN`；
 * - 备用屏且开启 `alternateScrollMode` 或无本地可滚历史时发 `UP`/`DOWN` 方向键；
 * - 其余情况平滑滚动本地 scrollback。
 */
internal fun resolveVerticalScrollMode(
    mouseTrackingMode: TerminalMouseTrackingMode,
    alternateScreenActive: Boolean,
    alternateScrollMode: Boolean,
    hasLocalScrollback: Boolean,
    atBottom: Boolean,
    pointerCount: Int = 1,
    selectionActive: Boolean = false,
): ConsoleVerticalScrollMode = when {
    pointerCount >= 2 || selectionActive -> ConsoleVerticalScrollMode.LOCAL_SCROLLBACK
    !atBottom -> ConsoleVerticalScrollMode.LOCAL_SCROLLBACK
    mouseTrackingMode != TerminalMouseTrackingMode.NONE -> ConsoleVerticalScrollMode.MOUSE_WHEEL
    alternateScreenActive && (alternateScrollMode || !hasLocalScrollback) -> ConsoleVerticalScrollMode.ALTERNATE_SCROLL_KEYS
    else -> ConsoleVerticalScrollMode.LOCAL_SCROLLBACK
}

internal data class ScrollStepResult(
    /** 正数表示手指下滑（向更早内容滚：WHEEL_UP / UP），负数表示手指上滑（WHEEL_DOWN / DOWN）。 */
    val steps: Int,
    val remainderPx: Float,
)

/** 按行高步进累计滚轮或方向键步数，保留不足一行的余量供下帧续接。 */
internal fun accumulateScrollSteps(
    accumulatorPx: Float,
    deltaYPx: Float,
    stepHeightPx: Float,
): ScrollStepResult {
    if (stepHeightPx <= 0f || !deltaYPx.isFinite() || !accumulatorPx.isFinite()) {
        return ScrollStepResult(steps = 0, remainderPx = 0f)
    }
    val total = accumulatorPx + deltaYPx
    val steps = (total / stepHeightPx).toInt()
    val remainder = total - steps * stepHeightPx
    return ScrollStepResult(steps = steps, remainderPx = remainder)
}

internal enum class ConsoleSelectionHandle { START, END }

internal data class ConsoleSelection(
    val start: ConsoleCellPos,
    val end: ConsoleCellPos,
    val anchorLink: String? = null,
) {
    fun normalized(): ConsoleSelection =
        if (start <= end) this else copy(start = end, end = start)
}

internal data class SelectionDragResult(
    val selection: ConsoleSelection,
    val activeHandle: ConsoleSelectionHandle,
)

internal fun alignStartColForWideChar(row: TerminalRow?, col: Int, fallbackCols: Int = row?.cols ?: 0): Int {
    val maxCol = ((row?.cols ?: fallbackCols) - 1).coerceAtLeast(0)
    val clamped = col.coerceIn(0, maxCol)
    if (row == null) return clamped
    return if (row.isSpacerTail(clamped) && clamped > 0) clamped - 1 else clamped
}

internal fun alignEndColForWideChar(row: TerminalRow?, col: Int, fallbackCols: Int = row?.cols ?: 0): Int {
    val maxCol = ((row?.cols ?: fallbackCols) - 1).coerceAtLeast(0)
    val clamped = col.coerceIn(0, maxCol)
    if (row == null) return clamped
    return if (row.isWide(clamped) && clamped + 1 < row.cols && row.isSpacerTail(clamped + 1)) {
        clamped + 1
    } else {
        clamped
    }
}

/**
 * 长按定位处选词：
 * 1. 优先完整选中 OSC 8 超链接与纯文本 `http(s)://` URL；
 * 2. 其次委托原生 `selectWordAt`（支持跨软换行边界），再回退行内分词；
 * 3. 命中空白格时选中当前单元格，方便继续拖选或粘贴/全选。
 */
internal fun createWordSelectionAt(
    frame: TerminalFrame,
    pos: ConsoleCellPos,
    nativeSelectWord: ((absRow: Int, col: Int) -> TerminalSelectionBounds?)? = null,
): ConsoleSelection? {
    if (frame.totalRows <= 0 || frame.cols <= 0) return null
    val absRow = pos.row.coerceIn(0, frame.totalRows - 1)
    val row = frame.rowByAbsoluteRow(absRow) ?: return null
    if (row.cols <= 0) return null
    val clampedCol = pos.col.coerceIn(0, row.cols - 1)
    val anchor = alignStartColForWideChar(row, clampedCol)
    val link = sanitizeHttpUrl(linkAt(frame, row, anchor))

    // 1. OSC 8 显式超链接：整段选中。
    val linkId = row.hyperlinkId(anchor)
    if (linkId != 0 && !frame.hyperlinkUri(linkId).isNullOrBlank()) {
        var left = anchor
        while (left > 0) {
            val prevLead = alignStartColForWideChar(row, left - 1)
            if (row.hyperlinkId(prevLead) != linkId) break
            left = prevLead
        }
        var right = alignEndColForWideChar(row, anchor)
        while (right + 1 < row.cols && row.hyperlinkId(right + 1) == linkId) {
            right = alignEndColForWideChar(row, right + 1)
        }
        return ConsoleSelection(
            start = ConsoleCellPos(absRow, left),
            end = ConsoleCellPos(absRow, right),
            anchorLink = link,
        )
    }

    // 2. 纯文本 http:// / https:// URL：完整选中（不含尾部标点与多余闭括号）。
    findPlainUrlAt(row, anchor)?.let { urlMatch ->
        return ConsoleSelection(
            start = ConsoleCellPos(absRow, urlMatch.colRange.first),
            end = ConsoleCellPos(absRow, urlMatch.colRange.last),
            anchorLink = sanitizeHttpUrl(urlMatch.url),
        )
    }

    val anchorBlank = row.isSpacer(anchor) || row.cellText(anchor).isBlank()

    // 3. 原生选词（非空白处优先调用，支持跨软换行）。
    if (!anchorBlank && nativeSelectWord != null) {
        val nativeBounds = nativeSelectWord(absRow, anchor)
        if (nativeBounds != null) {
            val startRow = nativeBounds.startRow.coerceIn(0, frame.totalRows - 1)
            val endRow = nativeBounds.endRow.coerceIn(0, frame.totalRows - 1)
            val startCol = alignStartColForWideChar(frame.rowByAbsoluteRow(startRow), nativeBounds.startCol, frame.cols)
            val endCol = alignEndColForWideChar(frame.rowByAbsoluteRow(endRow), nativeBounds.endCol, frame.cols)
            return ConsoleSelection(
                start = ConsoleCellPos(startRow, startCol),
                end = ConsoleCellPos(endRow, endCol),
                anchorLink = link,
            ).normalized()
        }
    }

    // 4. 回退行内词段扩展；命中空白时回退单格。
    val range = if (!anchorBlank) wordRangeAtRow(row, anchor) else null
    return if (range != null) {
        ConsoleSelection(
            start = ConsoleCellPos(absRow, range.first),
            end = ConsoleCellPos(absRow, range.last),
            anchorLink = link,
        )
    } else {
        val endCol = alignEndColForWideChar(row, anchor)
        ConsoleSelection(
            start = ConsoleCellPos(absRow, anchor),
            end = ConsoleCellPos(absRow, endCol),
            anchorLink = link,
        )
    }
}

/** 全选当前会话全部滚动历史与屏幕：裁掉底部可见空行，支持跨 scrollback 原生提取。 */
internal fun createSelectAllSelection(frame: TerminalFrame): ConsoleSelection? {
    if (frame.totalRows <= 0 || frame.cols <= 0) return null
    var lastRow = frame.totalRows - 1
    var lastCol = frame.cols - 1

    if (frame.viewportActive && frame.rows.isNotEmpty()) {
        var foundNonBlank = false
        for (i in frame.rows.lastIndex downTo 0) {
            val row = frame.rows[i]
            for (c in row.cols - 1 downTo 0) {
                if (row.isSpacerTail(c) || (!row.isSpacer(c) && row.hasText(c) && row.cellText(c) != " ")) {
                    lastRow = row.absoluteRow
                    lastCol = alignEndColForWideChar(row, c)
                    foundNonBlank = true
                    break
                }
            }
            if (foundNonBlank) break
        }
        if (!foundNonBlank && frame.firstCapturedAbsRow > 0) {
            lastRow = frame.firstCapturedAbsRow - 1
            lastCol = frame.cols - 1
        }
    }

    return ConsoleSelection(
        start = ConsoleCellPos(0, 0),
        end = ConsoleCellPos(lastRow.coerceAtLeast(0), lastCol.coerceAtLeast(0)),
    )
}

/**
 * 拖拽起止手柄更新选区：自动按宽字符边界对齐，拖拽越过另一端时自动归一化并交换活跃手柄。
 */
internal fun updateSelectionByHandleDrag(
    current: ConsoleSelection,
    draggingHandle: ConsoleSelectionHandle,
    targetPos: ConsoleCellPos,
    frame: TerminalFrame,
    extractText: ((startRow: Int, startCol: Int, endRow: Int, endCol: Int) -> String)? = null,
    queryHyperlinkAt: ((absRow: Int, col: Int) -> String?)? = null,
): SelectionDragResult {
    if (frame.totalRows <= 0 || frame.cols <= 0) {
        return SelectionDragResult(current.normalized(), draggingHandle)
    }
    val norm = current.normalized()
    val maxRow = frame.totalRows - 1
    val maxCol = frame.cols - 1
    val target = ConsoleCellPos(
        row = targetPos.row.coerceIn(0, maxRow),
        col = targetPos.col.coerceIn(0, maxCol),
    )
    val fixedRaw = if (draggingHandle == ConsoleSelectionHandle.START) norm.end else norm.start
    val fixed = ConsoleCellPos(
        row = fixedRaw.row.coerceIn(0, maxRow),
        col = fixedRaw.col.coerceIn(0, maxCol),
    )

    val (rawStart, rawEnd, nextHandle) = if (target <= fixed) {
        Triple(target, fixed, ConsoleSelectionHandle.START)
    } else {
        Triple(fixed, target, ConsoleSelectionHandle.END)
    }
    val alignedStart = ConsoleCellPos(
        row = rawStart.row,
        col = alignStartColForWideChar(frame.rowByAbsoluteRow(rawStart.row), rawStart.col, frame.cols),
    )
    val alignedEnd = ConsoleCellPos(
        row = rawEnd.row,
        col = alignEndColForWideChar(frame.rowByAbsoluteRow(rawEnd.row), rawEnd.col, frame.cols),
    )
    val updated = ConsoleSelection(start = alignedStart, end = alignedEnd)
    val resolvedLink = resolveSelectionLink(
        frame = frame,
        selection = updated,
        extractText = extractText,
        queryHyperlinkAt = queryHyperlinkAt,
    )
    return SelectionDragResult(
        selection = updated.copy(anchorLink = resolvedLink),
        activeHandle = nextHandle,
    )
}

/** 仅允许合法的 http:// 与 https:// 链接，拦截控制字符及其他协议。 */
internal fun sanitizeHttpUrl(raw: String?): String? {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    if (trimmed.any { it.code <= 0x20 || it.code == 0x7F }) return null
    val schemeLen = when {
        trimmed.startsWith("https://", ignoreCase = true) -> 8
        trimmed.startsWith("http://", ignoreCase = true) -> 7
        else -> return null
    }
    if (trimmed.length <= schemeLen) return null
    val hostStart = trimmed[schemeLen]
    if (hostStart == '/' || hostStart == '?' || hostStart == '#') return null
    return trimmed
}

/** 从当前选区或长按锚点识别可打开的 http(s) 链接（支持 OSC 8、单行 URL 及软换行拼接 URL）。 */
internal fun resolveSelectionLink(
    frame: TerminalFrame,
    selection: ConsoleSelection,
    extractText: ((startRow: Int, startCol: Int, endRow: Int, endCol: Int) -> String)? = null,
    queryHyperlinkAt: ((absRow: Int, col: Int) -> String?)? = null,
): String? {
    if (frame.totalRows <= 0 || frame.cols <= 0) return null
    val norm = selection.normalized()
    if (norm.start.row !in 0 until frame.totalRows || norm.end.row !in 0 until frame.totalRows) return null

    // 1. 显式 OSC 8 超链接优先：跨软换行时目标 URI 仍完整。
    val startRowObj = frame.rowByAbsoluteRow(norm.start.row)
    val endRowObj = frame.rowByAbsoluteRow(norm.end.row)
    val startLead = alignStartColForWideChar(startRowObj, norm.start.col, frame.cols)
    val endLead = alignStartColForWideChar(endRowObj, norm.end.col, frame.cols)

    startRowObj?.let { sanitizeHttpUrl(frame.hyperlinkUri(it.hyperlinkId(startLead))) }?.let { return it }
    endRowObj?.let { sanitizeHttpUrl(frame.hyperlinkUri(it.hyperlinkId(endLead))) }?.let { return it }
    if (startRowObj == null && queryHyperlinkAt != null) {
        sanitizeHttpUrl(queryHyperlinkAt(norm.start.row, startLead))?.let { return it }
    }
    if (endRowObj == null && queryHyperlinkAt != null) {
        sanitizeHttpUrl(queryHyperlinkAt(norm.end.row, endLead))?.let { return it }
    }

    // 2. 多行选区（如软换行折断的长 URL）优先提取拼接后的完整链接，避免被首行截断。
    if (norm.end.row > norm.start.row && norm.end.row - norm.start.row <= 4 && extractText != null) {
        val extracted = extractText(norm.start.row, norm.start.col, norm.end.row, norm.end.col)
        sanitizeHttpUrl(extracted)?.let { return it }
    }

    // 3. 单行纯文本 URL 与长按锚点。
    startRowObj?.let { sanitizeHttpUrl(linkAt(frame, it, norm.start.col)) }?.let { return it }
    endRowObj?.let { sanitizeHttpUrl(linkAt(frame, it, norm.end.col)) }?.let { return it }
    if (norm.start.row == norm.end.row && startRowObj != null) {
        val midCol = (norm.start.col + norm.end.col) / 2
        sanitizeHttpUrl(linkAt(frame, startRowObj, midCol))?.let { return it }
    }
    sanitizeHttpUrl(selection.anchorLink)?.let { return it }
    if (norm.start.row == norm.end.row && extractText != null) {
        val extracted = extractText(norm.start.row, norm.start.col, norm.end.row, norm.end.col)
        sanitizeHttpUrl(extracted)?.let { return it }
    }
    return null
}

/**
 * 识别 [row] 第 [col] 列对应的链接目标：优先返回单元格附着的 OSC 8 超链接，
 * 否则识别覆盖该列的 `http://` / `https://` 纯文本 URL 并剔除尾部标点与多余括号。
 */
internal fun linkAt(frame: TerminalFrame, row: TerminalRow, col: Int): String? {
    if (col !in 0 until row.cols) return null
    val anchor = alignStartColForWideChar(row, col)
    frame.hyperlinkUri(row.hyperlinkId(anchor))?.takeIf { it.isNotBlank() }?.let { return it }
    return findPlainUrlAt(row, anchor)?.url
}

/**
 * 当历史行裁切移动了绝对行号时，优先按 128-bit [TerminalRowId] 在捕获窗口内精确定位选区端点；
 * 端点在视口外时按顶部锚点偏移量 [fallbackAnchorDelta] 同步平移；已被淘汰出 scrollback 则返回 null。
 */
internal fun remapSelectionByRowIds(
    selection: ConsoleSelection,
    startRowId: TerminalRowId?,
    endRowId: TerminalRowId?,
    frame: TerminalFrame,
    fallbackAnchorDelta: Int = 0,
): ConsoleSelection? {
    if (frame.totalRows <= 0 || frame.cols <= 0) return null
    val norm = selection.normalized()
    val matchedStart = startRowId?.let { id -> frame.rows.firstOrNull { it.idLow == id.low && it.idHigh == id.high }?.absoluteRow }
    val matchedEnd = if (endRowId != null && endRowId == startRowId) {
        matchedStart
    } else {
        endRowId?.let { id -> frame.rows.firstOrNull { it.idLow == id.low && it.idHigh == id.high }?.absoluteRow }
    }

    val newStartRow = when {
        matchedStart != null -> matchedStart
        startRowId != null && norm.start.row in frame.firstCapturedAbsRow until (frame.firstCapturedAbsRow + frame.capturedRows) -> {
            // 原先在捕获窗口内的行按 ID 消失，说明已被淘汰或重写。
            return null
        }
        else -> norm.start.row + fallbackAnchorDelta
    }
    val newEndRow = when {
        matchedEnd != null -> matchedEnd
        endRowId != null && norm.end.row in frame.firstCapturedAbsRow until (frame.firstCapturedAbsRow + frame.capturedRows) -> {
            return null
        }
        else -> norm.end.row + fallbackAnchorDelta
    }
    if (newStartRow !in 0 until frame.totalRows || newEndRow !in 0 until frame.totalRows) return null
    val maxCol = (frame.cols - 1).coerceAtLeast(0)
    return selection.copy(
        start = ConsoleCellPos(newStartRow, norm.start.col.coerceIn(0, maxCol)),
        end = ConsoleCellPos(newEndRow, norm.end.col.coerceIn(0, maxCol)),
    )
}

/** 拖拽手柄接近视口上下边缘时的自动滚动速度（px/s；负数上滚，正数下滚）。 */
internal fun computeEdgeAutoScrollSpeedPxPerSec(
    pointerYPx: Float,
    viewportHeightPx: Float,
    edgeZonePx: Float,
    maxSpeedPxPerSec: Float,
): Float {
    if (viewportHeightPx <= 0f || edgeZonePx <= 0f || maxSpeedPxPerSec <= 0f) return 0f
    return when {
        pointerYPx < edgeZonePx -> {
            val ratio = ((edgeZonePx - pointerYPx) / edgeZonePx).coerceIn(0f, 1f)
            -ratio * maxSpeedPxPerSec
        }
        pointerYPx > viewportHeightPx - edgeZonePx -> {
            val ratio = ((pointerYPx - (viewportHeightPx - edgeZonePx)) / edgeZonePx).coerceIn(0f, 1f)
            ratio * maxSpeedPxPerSec
        }
        else -> 0f
    }
}

internal data class ConsoleRectF(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
)

internal data class ConsoleIntPoint(
    val x: Int,
    val y: Int,
)

/**
 * 计算悬浮操作胶囊在窗口坐标系中的位置：优先置于选区上方，空间不足时置于选区与手柄下方，
 * 全程钳位在顶底左右安全区内。
 */
internal fun computeActionBarPlacement(
    selectionTopPx: Float,
    selectionBottomPx: Float,
    selectionCenterXPx: Float,
    barWidthPx: Float,
    barHeightPx: Float,
    safeBounds: ConsoleRectF,
    gapPx: Float,
    handleAllowancePx: Float,
): ConsoleIntPoint {
    val minX = safeBounds.left
    val maxX = (safeBounds.right - barWidthPx).coerceAtLeast(minX)
    val x = (selectionCenterXPx - barWidthPx / 2f).coerceIn(minX, maxX)

    val minY = safeBounds.top
    val maxY = (safeBounds.bottom - barHeightPx).coerceAtLeast(minY)
    val aboveY = selectionTopPx - gapPx - barHeightPx
    val belowY = selectionBottomPx + handleAllowancePx + gapPx
    val y = when {
        aboveY >= minY && aboveY <= maxY -> aboveY
        belowY >= minY && belowY <= maxY -> belowY
        else -> aboveY.coerceIn(minY, maxY)
    }
    return ConsoleIntPoint(x = x.roundToInt(), y = y.roundToInt())
}

/**
 * 紧凑单元格样式键：直接打包原生 ARGB 颜色与低 11 位样式位，零额外对象层级。
 */
internal data class TerminalCellStyleKey(
    val fgArgb: Int = 0,
    val bgArgb: Int = 0,
    val ulArgb: Int = 0,
    val styleBits: Int = 0,
) {
    val isBold: Boolean get() = (styleBits and GhosttyVtConstants.CELL_BOLD) != 0
    val isItalic: Boolean get() = (styleBits and GhosttyVtConstants.CELL_ITALIC) != 0
    val isFaint: Boolean get() = (styleBits and GhosttyVtConstants.CELL_FAINT) != 0
    val isBlink: Boolean get() = (styleBits and GhosttyVtConstants.CELL_BLINK) != 0
    val isInverse: Boolean get() = (styleBits and GhosttyVtConstants.CELL_INVERSE) != 0
    val isInvisible: Boolean get() = (styleBits and GhosttyVtConstants.CELL_INVISIBLE) != 0
    val isStrikethrough: Boolean get() = (styleBits and GhosttyVtConstants.CELL_STRIKETHROUGH) != 0
    val isOverline: Boolean get() = (styleBits and GhosttyVtConstants.CELL_OVERLINE) != 0
    val underlineStyle: TerminalUnderlineStyle
        get() = TerminalUnderlineStyle.fromCode(
            (styleBits and GhosttyVtConstants.CELL_UNDERLINE_MASK) ushr GhosttyVtConstants.CELL_UNDERLINE_SHIFT,
        )
    val hasDecoration: Boolean
        get() = underlineStyle != TerminalUnderlineStyle.NONE || isStrikethrough || isOverline

    companion object {
        val PLAIN = TerminalCellStyleKey()
    }
}

/**
 * 同一行内可绘制文本段：
 * 相邻、同 [TerminalCellStyleKey] 且单宽可打印 ASCII 的单元格合并为 `mergeableAscii = true` 的单段；
 * 宽字符、多码点 Grapheme/Emoji ZWJ、非 ASCII、隐藏格或方块光标所在格保持 `mergeableAscii = false` 按单元格精确对齐。
 */
internal data class ConsoleTextRun(
    val startCol: Int,
    val spanCols: Int,
    val text: String,
    val style: TerminalCellStyleKey,
    val mergeableAscii: Boolean,
)

internal fun isMergeableAsciiCell(
    row: TerminalRow,
    col: Int,
    blockCursorCol: Int? = null,
): Boolean {
    if (col !in 0 until row.cols) return false
    if (col == blockCursorCol) return false
    if (row.isSpacer(col) || row.isWide(col) || row.isGrapheme(col) || row.isInvisible(col)) return false
    val cp = row.codepoint(col)
    return cp == 0 || cp in 0x20..0x7E
}

internal fun buildLineTextRuns(
    row: TerminalRow,
    blockCursorCol: Int? = null,
): List<ConsoleTextRun> {
    val cols = row.cols
    if (cols <= 0) return emptyList()
    val runs = ArrayList<ConsoleTextRun>()
    var col = 0
    while (col < cols) {
        if (row.isSpacer(col)) {
            col++
            continue
        }
        val fg = row.fgArgb(col)
        val bg = row.bgArgb(col)
        val ul = row.ulArgb(col)
        val bits = row.styleBits(col)

        if (isMergeableAsciiCell(row, col, blockCursorCol)) {
            var end = col + 1
            while (
                end < cols &&
                isMergeableAsciiCell(row, end, blockCursorCol) &&
                row.fgArgb(end) == fg &&
                row.bgArgb(end) == bg &&
                row.ulArgb(end) == ul &&
                row.styleBits(end) == bits
            ) {
                end++
            }
            val style = TerminalCellStyleKey(fg, bg, ul, bits)
            var trimmedStart = col
            var trimmedEnd = end - 1
            if (!style.hasDecoration) {
                while (trimmedStart <= trimmedEnd && isBlankAsciiCodepoint(row.codepoint(trimmedStart))) {
                    trimmedStart++
                }
                while (trimmedEnd >= trimmedStart && isBlankAsciiCodepoint(row.codepoint(trimmedEnd))) {
                    trimmedEnd--
                }
            }
            if (trimmedStart <= trimmedEnd) {
                val span = trimmedEnd - trimmedStart + 1
                val text = buildString(span) {
                    for (i in trimmedStart..trimmedEnd) {
                        val cp = row.codepoint(i)
                        append(if (cp == 0) ' ' else cp.toChar())
                    }
                }
                runs += ConsoleTextRun(
                    startCol = trimmedStart,
                    spanCols = span,
                    text = text,
                    style = style,
                    mergeableAscii = true,
                )
            }
            col = end
        } else {
            val style = TerminalCellStyleKey(fg, bg, ul, bits)
            val span = row.cellSpan(col)
            val text = if (style.isInvisible) "" else row.cellText(col)
            if (text.isNotBlank() || style.hasDecoration) {
                runs += ConsoleTextRun(
                    startCol = col,
                    spanCols = span,
                    text = text,
                    style = style,
                    mergeableAscii = false,
                )
            }
            col += span
        }
    }
    return runs
}

private fun isBlankAsciiCodepoint(cp: Int): Boolean = cp == 0 || cp == 0x20

/**
 * 校验合并 ASCII 段的实测宽度是否与 `spanCols * cellWidthPx` 一致；
 * 不一致（如系统替换为比例字体或特殊回退字形）时回退按单元格精确绘制。
 */
internal fun canDrawMergedRun(
    measuredWidthPx: Float,
    spanCols: Int,
    cellWidthPx: Float,
    tolerancePx: Float = (cellWidthPx * 0.12f).coerceIn(0.75f, 1.5f),
): Boolean {
    if (spanCols <= 1 || cellWidthPx <= 0f || !measuredWidthPx.isFinite()) return false
    return abs(measuredWidthPx - spanCols * cellWidthPx) <= tolerancePx
}

/** 合并同行相邻的 OSC 8 超链接单元格，用于绘制克制细下划线（跳过已带 SGR 下划线的单元格）。 */
internal data class ConsoleHyperlinkSpan(
    val startCol: Int,
    val spanCols: Int,
    val style: TerminalCellStyleKey,
)

internal fun buildHyperlinkSpans(row: TerminalRow): List<ConsoleHyperlinkSpan> {
    if (!row.hasHyperlink || row.cols <= 0) return emptyList()
    val spans = ArrayList<ConsoleHyperlinkSpan>()
    var col = 0
    while (col < row.cols) {
        if (row.isSpacerHead(col)) {
            col++
            continue
        }
        val linkId = row.hyperlinkId(col)
        if (linkId == 0 || row.underlineStyle(col) != TerminalUnderlineStyle.NONE) {
            col++
            continue
        }
        val fg = row.fgArgb(col)
        val bg = row.bgArgb(col)
        val inv = row.isInverse(col)
        val faint = row.isFaint(col)
        val spanStyle = TerminalCellStyleKey(
            fgArgb = fg,
            bgArgb = bg,
            ulArgb = 0,
            styleBits = row.styleBits(col),
        )
        val start = col
        var end = col + 1
        while (end < row.cols) {
            if (row.isSpacerHead(end)) break
            val sameLink = row.hyperlinkId(end) == linkId &&
                row.underlineStyle(end) == TerminalUnderlineStyle.NONE
            val sameColor = row.fgArgb(end) == fg &&
                row.bgArgb(end) == bg &&
                row.isInverse(end) == inv &&
                row.isFaint(end) == faint
            if (!sameLink || !sameColor) break
            end++
        }
        spans += ConsoleHyperlinkSpan(
            startCol = start,
            spanCols = end - start,
            style = spanStyle,
        )
        col = end
    }
    return spans
}

// --- 行内纯文本 URL 识别与兜底分词（支持 Grapheme/宽字符） ---

private enum class RowTokenKind {
    WORD_OR_PATH,
    CJK_WORD,
    OTHER,
}

private data class RowUrlMatch(
    val colRange: IntRange,
    val url: String,
)

private fun wordRangeAtRow(row: TerminalRow, anchor: Int): IntRange? {
    val text = row.cellText(anchor)
    if (text.isBlank()) return null
    val kind = classifyRowCell(text)
    if (kind == RowTokenKind.OTHER) {
        return anchor..alignEndColForWideChar(row, anchor)
    }

    var left = anchor
    while (left > 0) {
        val prevLead = alignStartColForWideChar(row, left - 1)
        if (row.isSpacer(prevLead)) break
        if (classifyRowCell(row.cellText(prevLead)) != kind) break
        left = prevLead
    }
    var right = alignEndColForWideChar(row, anchor)
    while (right + 1 < row.cols) {
        val nextLead = right + 1
        if (row.isSpacer(nextLead)) break
        if (classifyRowCell(row.cellText(nextLead)) != kind) break
        right = alignEndColForWideChar(row, nextLead)
    }

    if (kind == RowTokenKind.WORD_OR_PATH && right > left && row.cellText(right) == ".") {
        val prevText = row.cellText(alignStartColForWideChar(row, right - 1))
        if (prevText != "." && prevText != "/") {
            if (anchor == right) return right..right
            right = alignEndColForWideChar(row, alignStartColForWideChar(row, right - 1))
        }
    }
    return left..right
}

private fun classifyRowCell(text: String): RowTokenKind {
    if (text.isBlank()) return RowTokenKind.OTHER
    val cp = text.codePointAt(0)
    return when {
        isCjkWordCp(cp) -> RowTokenKind.CJK_WORD
        isWordOrPathCp(cp) -> RowTokenKind.WORD_OR_PATH
        else -> RowTokenKind.OTHER
    }
}

private fun isCjkWordCp(cp: Int): Boolean =
    cp in 0x3400..0x4DBF ||
        cp in 0x4E00..0x9FFF ||
        cp in 0xF900..0xFAFF ||
        cp in 0x3040..0x309F ||
        cp in 0x30A0..0x30FF ||
        cp in 0xAC00..0xD7AF ||
        cp in 0x20000..0x2FFFD ||
        cp in 0x30000..0x3FFFD

private fun isWordOrPathCp(cp: Int): Boolean =
    cp in 'a'.code..'z'.code ||
        cp in 'A'.code..'Z'.code ||
        cp in '0'.code..'9'.code ||
        cp == '_'.code ||
        cp == '-'.code ||
        cp == '.'.code ||
        cp == '/'.code ||
        cp == '~'.code ||
        cp == '+'.code ||
        cp == '@'.code ||
        (cp >= 0x80 && !isCjkPunctCp(cp) && Character.isLetterOrDigit(cp))

private fun isCjkPunctCp(cp: Int): Boolean =
    cp in 0x3000..0x303F ||
        cp in 0xFE30..0xFE4F ||
        cp in 0xFF00..0xFF60 ||
        cp in 0xFFE0..0xFFEE ||
        cp in 0x2018..0x201F

private fun findPlainUrlAt(row: TerminalRow, anchorCol: Int): RowUrlMatch? {
    val cols = row.cols
    if (cols <= 0) return null
    val text = StringBuilder(cols)
    val startCols = ArrayList<Int>(cols)
    val endCols = ArrayList<Int>(cols)

    for (c in 0 until cols) {
        if (row.isSpacer(c)) continue
        val endCol = alignEndColForWideChar(row, c)
        val cellText = row.cellText(c)
        for (i in cellText.indices) {
            text.append(cellText[i])
            startCols.add(c)
            endCols.add(endCol)
        }
    }

    val raw = text.toString()
    var searchFrom = 0
    while (searchFrom < raw.length) {
        val httpIdx = raw.indexOf("http://", searchFrom)
        val httpsIdx = raw.indexOf("https://", searchFrom)
        val start = when {
            httpIdx < 0 && httpsIdx < 0 -> break
            httpIdx < 0 -> httpsIdx
            httpsIdx < 0 -> httpIdx
            else -> minOf(httpIdx, httpsIdx)
        }
        val schemeLen = if (raw.startsWith("https://", start)) 8 else 7
        if (start > 0 && isAsciiIdent(raw[start - 1])) {
            searchFrom = start + schemeLen
            continue
        }
        var end = start + schemeLen
        while (end < raw.length) {
            val cp = raw.codePointAt(end)
            if (!isUrlCandidateCp(cp)) break
            end += Character.charCount(cp)
        }
        val trimmedEnd = trimTrailingUrlPunct(raw, start, end)
        if (trimmedEnd > start + schemeLen && raw[start + schemeLen] != '/') {
            val colStart = startCols[start]
            val colEnd = endCols[trimmedEnd - 1]
            if (anchorCol in colStart..colEnd) {
                return RowUrlMatch(colStart..colEnd, raw.substring(start, trimmedEnd))
            }
        }
        searchFrom = maxOf(end, start + schemeLen)
    }
    return null
}

private fun isAsciiIdent(ch: Char): Boolean =
    ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '_'

private fun isUrlCandidateCp(cp: Int): Boolean {
    if (cp <= 0x20 || cp == 0x7F) return false
    if (cp == '<'.code || cp == '>'.code || cp == '"'.code || cp == '`'.code) return false
    if (isCjkPunctCp(cp) || isCjkWordCp(cp)) return false
    return !Character.isWhitespace(cp)
}

private fun trimTrailingUrlPunct(text: String, start: Int, end: Int): Int {
    var cursor = end
    while (cursor > start) {
        val last = text[cursor - 1]
        val shouldDrop = when (last) {
            '.', ',', ';', ':', '!', '?', '\'', '"', '`' -> true
            ')' -> countOccurrences(text, start, cursor, ')') > countOccurrences(text, start, cursor, '(')
            ']' -> countOccurrences(text, start, cursor, ']') > countOccurrences(text, start, cursor, '[')
            '}' -> countOccurrences(text, start, cursor, '}') > countOccurrences(text, start, cursor, '{')
            else -> false
        }
        if (!shouldDrop) break
        cursor--
    }
    return cursor
}

private fun countOccurrences(text: String, start: Int, end: Int, target: Char): Int {
    var count = 0
    for (i in start until end) {
        if (text[i] == target) count++
    }
    return count
}
