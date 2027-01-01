package io.github.mangi.eta.ui.screens.terminal

import io.github.mangi.eta.agent.terminal.SgrStyle
import io.github.mangi.eta.agent.terminal.TerminalScreenBuffer
import io.github.mangi.eta.agent.terminal.extractSelectionText
import io.github.mangi.eta.agent.terminal.linkAt
import io.github.mangi.eta.agent.terminal.wordRangeAt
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

internal data class ConsoleViewportMetrics(
    val viewportWidthPx: Float,
    val viewportHeightPx: Float,
    val horizontalPaddingPx: Float,
    val cellWidthPx: Float,
    val cellHeightPx: Float,
)

/** 文档坐标（滚动历史 + 当前屏幕）中的单元格位置。 */
internal data class ConsoleCellPos(
    val row: Int,
    val col: Int,
) : Comparable<ConsoleCellPos> {
    override fun compareTo(other: ConsoleCellPos): Int {
        val rowCmp = row.compareTo(other.row)
        return if (rowCmp != 0) rowCmp else col.compareTo(other.col)
    }
}

/** 计算当前视口覆盖的渲染行下标范围；仅绘制此切片避免全量遍历 3000+ 行历史。 */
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

/** 将画布像素坐标映射到文档（scrollback + screen）的单元格行列。 */
internal fun pixelToDocumentCell(
    xPx: Float,
    yPx: Float,
    scrollOffsetPx: Float,
    viewport: ConsoleViewportMetrics,
    lines: List<TerminalScreenBuffer.RenderLine>,
): ConsoleCellPos? {
    if (lines.isEmpty() || viewport.cellWidthPx <= 0f || viewport.cellHeightPx <= 0f) return null
    val row = floor((yPx + scrollOffsetPx) / viewport.cellHeightPx).toInt().coerceIn(0, lines.lastIndex)
    val maxCol = (lines[row].cells.size - 1).coerceAtLeast(0)
    val col = floor((xPx - viewport.horizontalPaddingPx) / viewport.cellWidthPx).toInt().coerceIn(0, maxCol)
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

/** 计算指定单元格左上角在画布中的像素坐标。 */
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
 * 彻底避免 LazyColumn 测量时序导致的跟底抖动。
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
    mouseTrackingMode: TerminalScreenBuffer.MouseTrackingMode,
    alternateScreenActive: Boolean,
    alternateScrollMode: Boolean,
    hasLocalScrollback: Boolean,
    atBottom: Boolean,
    pointerCount: Int = 1,
    selectionActive: Boolean = false,
): ConsoleVerticalScrollMode = when {
    pointerCount >= 2 || selectionActive -> ConsoleVerticalScrollMode.LOCAL_SCROLLBACK
    !atBottom -> ConsoleVerticalScrollMode.LOCAL_SCROLLBACK
    mouseTrackingMode != TerminalScreenBuffer.MouseTrackingMode.NONE -> ConsoleVerticalScrollMode.MOUSE_WHEEL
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

internal fun alignStartColForWideChar(cells: List<TerminalScreenBuffer.Cell>, col: Int): Int {
    if (cells.isEmpty()) return 0
    val clamped = col.coerceIn(0, cells.lastIndex)
    return if (cells[clamped].continuation && clamped > 0) clamped - 1 else clamped
}

internal fun alignEndColForWideChar(cells: List<TerminalScreenBuffer.Cell>, col: Int): Int {
    if (cells.isEmpty()) return 0
    val clamped = col.coerceIn(0, cells.lastIndex)
    return if (!cells[clamped].continuation && clamped + 1 < cells.size && cells[clamped + 1].continuation) {
        clamped + 1
    } else {
        clamped
    }
}

/** 长按定位处选词：优先复用 `wordRangeAt`，命中空白格时回退选中当前单元格以便继续拖选或粘贴/全选。 */
internal fun createWordSelectionAt(
    lines: List<TerminalScreenBuffer.RenderLine>,
    pos: ConsoleCellPos,
): ConsoleSelection? {
    if (pos.row !in lines.indices) return null
    val line = lines[pos.row]
    if (line.cells.isEmpty()) return null
    val clampedCol = pos.col.coerceIn(0, line.cells.lastIndex)
    val link = sanitizeHttpUrl(linkAt(line, clampedCol))
    val range = wordRangeAt(line, clampedCol)
    return if (range != null) {
        ConsoleSelection(
            start = ConsoleCellPos(pos.row, range.first),
            end = ConsoleCellPos(pos.row, range.last),
            anchorLink = link,
        )
    } else {
        val startCol = alignStartColForWideChar(line.cells, clampedCol)
        val endCol = alignEndColForWideChar(line.cells, startCol)
        ConsoleSelection(
            start = ConsoleCellPos(pos.row, startCol),
            end = ConsoleCellPos(pos.row, endCol),
            anchorLink = link,
        )
    }
}

/** 全选当前缓冲区：从首行首列到最后一个非空单元格（全空时到末行末列）。 */
internal fun createSelectAllSelection(
    lines: List<TerminalScreenBuffer.RenderLine>,
): ConsoleSelection? {
    if (lines.isEmpty()) return null
    var lastRow = -1
    var lastCol = -1
    for (r in lines.lastIndex downTo 0) {
        val cells = lines[r].cells
        for (c in cells.lastIndex downTo 0) {
            val cell = cells[c]
            if (cell.continuation || (cell.text.isNotEmpty() && cell.text != " ")) {
                lastRow = r
                lastCol = alignEndColForWideChar(cells, c)
                break
            }
        }
        if (lastRow >= 0) break
    }
    if (lastRow < 0) {
        lastRow = lines.lastIndex
        lastCol = (lines[lastRow].cells.lastIndex).coerceAtLeast(0)
    }
    return ConsoleSelection(
        start = ConsoleCellPos(0, 0),
        end = ConsoleCellPos(lastRow, lastCol),
    )
}

/**
 * 拖拽起止手柄更新选区：自动按宽字符边界对齐，拖拽越过另一端时自动归一化并交换活跃手柄。
 */
internal fun updateSelectionByHandleDrag(
    current: ConsoleSelection,
    draggingHandle: ConsoleSelectionHandle,
    targetPos: ConsoleCellPos,
    lines: List<TerminalScreenBuffer.RenderLine>,
): SelectionDragResult {
    if (lines.isEmpty()) return SelectionDragResult(current.normalized(), draggingHandle)
    val norm = current.normalized()
    val clampedRow = targetPos.row.coerceIn(0, lines.lastIndex)
    val clampedCol = targetPos.col.coerceIn(0, (lines[clampedRow].cells.lastIndex).coerceAtLeast(0))
    val target = ConsoleCellPos(clampedRow, clampedCol)
    val fixed = if (draggingHandle == ConsoleSelectionHandle.START) norm.end else norm.start
    val fixedRow = fixed.row.coerceIn(0, lines.lastIndex)
    val fixedCol = fixed.col.coerceIn(0, (lines[fixedRow].cells.lastIndex).coerceAtLeast(0))
    val clampedFixed = ConsoleCellPos(fixedRow, fixedCol)

    val (rawStart, rawEnd, nextHandle) = if (target <= clampedFixed) {
        Triple(target, clampedFixed, ConsoleSelectionHandle.START)
    } else {
        Triple(clampedFixed, target, ConsoleSelectionHandle.END)
    }
    val alignedStart = ConsoleCellPos(
        row = rawStart.row,
        col = alignStartColForWideChar(lines[rawStart.row].cells, rawStart.col),
    )
    val alignedEnd = ConsoleCellPos(
        row = rawEnd.row,
        col = alignEndColForWideChar(lines[rawEnd.row].cells, rawEnd.col),
    )
    val updated = ConsoleSelection(start = alignedStart, end = alignedEnd)
    val resolvedLink = resolveSelectionLink(lines, updated)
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
    lines: List<TerminalScreenBuffer.RenderLine>,
    selection: ConsoleSelection,
): String? {
    if (lines.isEmpty()) return null
    val norm = selection.normalized()
    if (norm.start.row !in lines.indices || norm.end.row !in lines.indices) return null

    // 1. 显式 OSC 8 超链接优先：跨软换行时目标 URI 仍完整。
    val startCells = lines[norm.start.row].cells
    val endCells = lines[norm.end.row].cells
    val startLead = alignStartColForWideChar(startCells, norm.start.col)
    val endLead = alignStartColForWideChar(endCells, norm.end.col)
    startCells.getOrNull(startLead)?.hyperlink?.let { sanitizeHttpUrl(it) }?.let { return it }
    endCells.getOrNull(endLead)?.hyperlink?.let { sanitizeHttpUrl(it) }?.let { return it }

    // 2. 多行选区（如软换行折断的长 URL）优先提取拼接后的完整链接，避免被首行截断。
    if (norm.end.row > norm.start.row && norm.end.row - norm.start.row <= 4) {
        val extracted = extractSelectionText(
            lines = lines,
            startRow = norm.start.row,
            startCol = norm.start.col,
            endRow = norm.end.row,
            endCol = norm.end.col,
        )
        sanitizeHttpUrl(extracted)?.let { return it }
    }

    // 3. 单行纯文本 URL 与长按锚点。
    sanitizeHttpUrl(linkAt(lines[norm.start.row], norm.start.col))?.let { return it }
    sanitizeHttpUrl(linkAt(lines[norm.end.row], norm.end.col))?.let { return it }
    if (norm.start.row == norm.end.row) {
        val midCol = (norm.start.col + norm.end.col) / 2
        sanitizeHttpUrl(linkAt(lines[norm.start.row], midCol))?.let { return it }
    }
    sanitizeHttpUrl(selection.anchorLink)?.let { return it }
    if (norm.start.row == norm.end.row) {
        val extracted = extractSelectionText(
            lines = lines,
            startRow = norm.start.row,
            startCol = norm.start.col,
            endRow = norm.end.row,
            endCol = norm.end.col,
        )
        sanitizeHttpUrl(extracted)?.let { return it }
    }
    return null
}

/** 当历史行裁切移动了行下标时，按稳定的 RenderLine.id 重新定位选区行号；已被淘汰则返回 null。 */
internal fun remapSelectionByLineIds(
    selection: ConsoleSelection,
    startLineId: Long,
    endLineId: Long,
    lines: List<TerminalScreenBuffer.RenderLine>,
): ConsoleSelection? {
    if (lines.isEmpty()) return null
    val newStartRow = lines.indexOfFirst { it.id == startLineId }
    val newEndRow = if (endLineId == startLineId) newStartRow else lines.indexOfFirst { it.id == endLineId }
    if (newStartRow < 0 || newEndRow < 0) return null
    val startCol = selection.start.col.coerceIn(0, (lines[newStartRow].cells.lastIndex).coerceAtLeast(0))
    val endCol = selection.end.col.coerceIn(0, (lines[newEndRow].cells.lastIndex).coerceAtLeast(0))
    return selection.copy(
        start = ConsoleCellPos(newStartRow, startCol),
        end = ConsoleCellPos(newEndRow, endCol),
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
 * 同一行内可绘制文本段：
 * 相邻、同 [SgrStyle] 且单宽可打印 ASCII 的单元格合并为 `mergeableAscii = true` 的单段；
 * 宽字符、非 ASCII、组合字符或方块光标所在格保持 `mergeableAscii = false` 按单元格精确对齐。
 */
internal data class ConsoleTextRun(
    val startCol: Int,
    val spanCols: Int,
    val text: String,
    val style: SgrStyle,
    val mergeableAscii: Boolean,
)

internal fun isMergeableAsciiCell(
    cells: List<TerminalScreenBuffer.Cell>,
    col: Int,
    blockCursorCol: Int? = null,
): Boolean {
    if (col !in cells.indices) return false
    val cell = cells[col]
    if (cell.continuation) return false
    if (col == blockCursorCol) return false
    if (col + 1 < cells.size && cells[col + 1].continuation) return false
    if (cell.text.length != 1) return false
    val code = cell.text[0].code
    return code in 0x20..0x7E
}

internal fun buildLineTextRuns(
    cells: List<TerminalScreenBuffer.Cell>,
    blockCursorCol: Int? = null,
): List<ConsoleTextRun> {
    if (cells.isEmpty()) return emptyList()
    val runs = ArrayList<ConsoleTextRun>()
    var col = 0
    while (col < cells.size) {
        val cell = cells[col]
        if (cell.continuation) {
            col++
            continue
        }
        if (isMergeableAsciiCell(cells, col, blockCursorCol)) {
            val runStyle = cell.style
            var end = col + 1
            while (
                end < cells.size &&
                isMergeableAsciiCell(cells, end, blockCursorCol) &&
                cells[end].style == runStyle
            ) {
                end++
            }
            var trimmedStart = col
            var trimmedEnd = end - 1
            if (!runStyle.underline && !runStyle.strikethrough) {
                while (trimmedStart <= trimmedEnd && cells[trimmedStart].text == " ") trimmedStart++
                while (trimmedEnd >= trimmedStart && cells[trimmedEnd].text == " ") trimmedEnd--
            }
            if (trimmedStart <= trimmedEnd) {
                val span = trimmedEnd - trimmedStart + 1
                val text = if (span == 1) {
                    cells[trimmedStart].text
                } else {
                    buildString(span) {
                        for (i in trimmedStart..trimmedEnd) append(cells[i].text[0])
                    }
                }
                runs += ConsoleTextRun(
                    startCol = trimmedStart,
                    spanCols = span,
                    text = text,
                    style = runStyle,
                    mergeableAscii = true,
                )
            }
            col = end
        } else {
            val span = if (col + 1 < cells.size && cells[col + 1].continuation) 2 else 1
            if (cell.text.isNotBlank() || cell.style.underline || cell.style.strikethrough) {
                runs += ConsoleTextRun(
                    startCol = col,
                    spanCols = span,
                    text = cell.text,
                    style = cell.style,
                    mergeableAscii = false,
                )
            }
            col += span
        }
    }
    return runs
}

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
    val style: SgrStyle,
)

internal fun buildHyperlinkSpans(cells: List<TerminalScreenBuffer.Cell>): List<ConsoleHyperlinkSpan> {
    if (cells.isEmpty()) return emptyList()
    val spans = ArrayList<ConsoleHyperlinkSpan>()
    var col = 0
    while (col < cells.size) {
        val cell = cells[col]
        val link = cell.hyperlink?.takeIf { it.isNotBlank() }
        if (link == null || cell.style.underline) {
            col++
            continue
        }
        val spanStyle = cell.style
        val start = col
        var end = col + 1
        while (end < cells.size) {
            val next = cells[end]
            val sameLink = next.hyperlink == link && !next.style.underline
            val sameColor = next.style.fg == spanStyle.fg &&
                next.style.bg == spanStyle.bg &&
                next.style.inverse == spanStyle.inverse &&
                next.style.dim == spanStyle.dim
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
