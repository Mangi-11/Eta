package io.github.mangi.eta.agent.terminal

/**
 * 单次 `write` 调用产生的终端副作用汇总。
 */
internal data class TerminalWriteEffects(
    val ptyResponses: ByteArray? = null,
    val clipboardWrites: List<String> = emptyList(),
    val bellCount: Int = 0,
    val title: String? = null,
    val pwd: String? = null,
    val syncOutputActive: Boolean = false,
    val alternateScreenActive: Boolean = false,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TerminalWriteEffects) return false
        return ptyResponses.contentEquals(other.ptyResponses) &&
            clipboardWrites == other.clipboardWrites &&
            bellCount == other.bellCount &&
            title == other.title &&
            pwd == other.pwd &&
            syncOutputActive == other.syncOutputActive &&
            alternateScreenActive == other.alternateScreenActive
    }

    override fun hashCode(): Int {
        var result = ptyResponses?.contentHashCode() ?: 0
        result = 31 * result + clipboardWrites.hashCode()
        result = 31 * result + bellCount
        result = 31 * result + (title?.hashCode() ?: 0)
        result = 31 * result + (pwd?.hashCode() ?: 0)
        result = 31 * result + syncOutputActive.hashCode()
        result = 31 * result + alternateScreenActive.hashCode()
        return result
    }
}

/** 选区边界（含起止端点）。 */
internal data class TerminalSelectionBounds(
    val startRow: Int,
    val startCol: Int,
    val endRow: Int,
    val endCol: Int,
)

/** 终端默认前背景、光标与 ANSI 调色板配置。 */
internal data class TerminalThemeColors(
    val foregroundArgb: Int,
    val backgroundArgb: Int,
    val cursorArgb: Int = 0,
    val palette16Rgb: IntArray? = null,
    val isDark: Boolean = false,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TerminalThemeColors) return false
        return foregroundArgb == other.foregroundArgb &&
            backgroundArgb == other.backgroundArgb &&
            cursorArgb == other.cursorArgb &&
            palette16Rgb.contentEquals(other.palette16Rgb) &&
            isDark == other.isDark
    }

    override fun hashCode(): Int {
        var result = foregroundArgb
        result = 31 * result + backgroundArgb
        result = 31 * result + cursorArgb
        result = 31 * result + (palette16Rgb?.contentHashCode() ?: 0)
        result = 31 * result + isDark.hashCode()
        return result
    }
}

/**
 * 终端 VT 引擎统一抽象：屏蔽底层原生 `libghostty-vt` 与宿主 JVM 回退实现的差异。
 *
 * 所有实现必须保证线程安全与幂等 [close]。
 */
internal interface TerminalEngine : AutoCloseable {
    val isClosed: Boolean
    val isNativeBacked: Boolean
    val cols: Int
    val rows: Int

    fun write(data: ByteArray, offset: Int = 0, length: Int = data.size): TerminalWriteEffects

    fun resize(cols: Int, rows: Int, cellWidthPx: Int = 0, cellHeightPx: Int = 0): Boolean

    fun reset()

    fun scrollViewportDelta(deltaRows: Int)

    fun scrollViewportToTop()

    fun scrollViewportToBottom()

    fun scrollViewportToRow(row: Int)

    /** 更新主题色；若触发 Mode 2031 主题报告则立即排空并返回待回写 PTY 的字节。 */
    fun setThemeColors(theme: TerminalThemeColors): ByteArray?

    /** 排空待回写 PTY 的终端应答字节（如 resize 触发的 Mode 2048 带内尺寸报告）；无应答时返回 null。 */
    fun drainPtyResponses(): ByteArray?

    /** Mode 2026 同步输出期间距离安全上限的剩余暂缓毫秒数；0 表示可立即出帧。 */
    fun remainingSyncOutputHoldMs(): Long

    /**
     * 捕获当前视口（含上下 overscan）不可变快照。
     * - [onlyIfDirty] 为 true 且无内容变化时返回 null；
     * - [respectSyncOutput] 为 true 且处于 Mode 2026 暂缓窗口内时返回 null。
     */
    fun snapshotFrame(
        overscanAbove: Int = DEFAULT_OVERSCAN_ROWS,
        overscanBelow: Int = DEFAULT_OVERSCAN_ROWS,
        onlyIfDirty: Boolean = false,
        respectSyncOutput: Boolean = true,
    ): TerminalFrame?

    fun encodeKey(
        key: TerminalKey,
        modifiers: TerminalModifiers = TerminalModifiers.NONE,
        action: GhosttyKeyAction = GhosttyKeyAction.PRESS,
        composing: Boolean = false,
    ): ByteArray?

    fun encodeText(
        text: String,
        modifiers: TerminalModifiers = TerminalModifiers.NONE,
        composing: Boolean = false,
    ): ByteArray?

    fun encodeMouseCell(
        button: TerminalMouseButton,
        action: TerminalMouseAction,
        col1Based: Int,
        row1Based: Int,
        modifiers: TerminalModifiers = TerminalModifiers.NONE,
        anyButtonPressed: Boolean = false,
    ): ByteArray?

    fun encodeMouse(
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
        modifiers: TerminalModifiers = TerminalModifiers.NONE,
        anyButtonPressed: Boolean = false,
    ): ByteArray?

    fun encodePaste(text: String): ByteArray?

    fun isPasteSafe(text: String): Boolean

    fun encodeFocus(focused: Boolean): ByteArray?

    fun getHyperlinkAt(coordSpace: Int, row: Int, col: Int): String?

    fun extractSelectionText(
        coordSpace: Int,
        startRow: Int,
        startCol: Int,
        endRow: Int,
        endCol: Int,
        rectangle: Boolean = false,
    ): String

    fun selectWordAt(coordSpace: Int, row: Int, col: Int): TerminalSelectionBounds?

    fun getTailPlainText(maxLines: Int, maxChars: Int): String

    override fun close()

    companion object {
        const val DEFAULT_OVERSCAN_ROWS = 8
        /** Mode 2026 同步输出暂缓上限：留足容器内 TUI 全屏重绘时间避免半帧撕裂，同时防止未闭合序列冻结画面。 */
        const val DEFAULT_SYNC_OUTPUT_TIMEOUT_MS = 500L
    }
}

internal object TerminalEngineFactory {
    fun create(
        cols: Int,
        rows: Int,
        maxScrollbackLines: Int,
        backend: GhosttyVtBackend = GhosttyVtBridge,
    ): TerminalEngine {
        if (backend.isAvailable) {
            GhosttyTerminalEngine.tryCreate(cols, rows, maxScrollbackLines, backend)?.let { return it }
        }
        return FallbackTerminalEngine(cols, rows, maxScrollbackLines)
    }
}

/**
 * 宿主 JVM 单测或原生库不可用时的优雅降级适配器：
 * 复用 [TerminalScreenBuffer]，并对外输出与 [GhosttyFrameDecoder] 完全同构的视口级 [TerminalFrame]。
 */
internal class FallbackTerminalEngine(
    cols: Int,
    rows: Int,
    private val maxScrollbackLines: Int = 3_000,
    private val syncOutputTimeoutMs: Long = TerminalEngine.DEFAULT_SYNC_OUTPUT_TIMEOUT_MS,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) : TerminalEngine {

    private val lock = Any()
    private val buffer = TerminalScreenBuffer(cols.coerceAtLeast(1), rows.coerceAtLeast(1), maxScrollbackLines)

    @Volatile
    private var closed = false
    private var generation = 1
    private var lastSnapshotGeneration = 0
    private var viewportTopRow = 0
    private var viewportActive = true
    private var lastFirstLineId: Long? = null
    private var syncHoldStartedAtMs = -1L
    private var lastFrame: TerminalFrame? = null
    private var theme = TerminalThemeColors(
        foregroundArgb = 0xFF000000.toInt(),
        backgroundArgb = 0xFFFFFFFF.toInt(),
    )

    override val isClosed: Boolean get() = closed
    override val isNativeBacked: Boolean get() = false
    override val cols: Int get() = synchronized(lock) { buffer.cols }
    override val rows: Int get() = synchronized(lock) { buffer.rows }

    override fun write(data: ByteArray, offset: Int, length: Int): TerminalWriteEffects = synchronized(lock) {
        if (closed || offset < 0 || length < 0 || offset > data.size || length > data.size - offset) {
            return TerminalWriteEffects()
        }
        if (length > 0) {
            val slice = if (offset == 0 && length == data.size) data else data.copyOfRange(offset, offset + length)
            buffer.feed(slice, slice.size)
            reconcileViewportAfterMutationLocked()
            generation++
        }
        val syncActive = buffer.synchronizedOutput
        if (syncActive) {
            if (syncHoldStartedAtMs < 0L) syncHoldStartedAtMs = clockMs()
        } else {
            syncHoldStartedAtMs = -1L
        }
        val replyBytes = buffer.drainResponses()?.takeIf { it.isNotEmpty() }?.toByteArray(Charsets.UTF_8)
        val clipboard = buffer.drainClipboardWrites()
        TerminalWriteEffects(
            ptyResponses = replyBytes,
            clipboardWrites = clipboard,
            syncOutputActive = syncActive,
            alternateScreenActive = buffer.alternateScreenActive,
        )
    }

    override fun resize(cols: Int, rows: Int, cellWidthPx: Int, cellHeightPx: Int): Boolean = synchronized(lock) {
        if (closed || cols <= 0 || rows <= 0) return false
        buffer.resize(cols, rows)
        syncHoldStartedAtMs = -1L
        reconcileViewportAfterMutationLocked()
        generation++
        true
    }

    override fun reset() {
        synchronized(lock) {
            if (closed) return
            buffer.process("\u001Bc")
            syncHoldStartedAtMs = -1L
            viewportActive = true
            reconcileViewportAfterMutationLocked()
            generation++
        }
    }

    override fun scrollViewportDelta(deltaRows: Int) {
        synchronized(lock) {
            if (closed || deltaRows == 0) return
            val maxTop = maxViewportTopLocked()
            val next = (viewportTopRow + deltaRows).coerceIn(0, maxTop)
            updateViewportLocked(next, next >= maxTop)
        }
    }

    override fun scrollViewportToTop() {
        synchronized(lock) {
            if (closed) return
            updateViewportLocked(0, maxViewportTopLocked() == 0)
        }
    }

    override fun scrollViewportToBottom() {
        synchronized(lock) {
            if (closed) return
            updateViewportLocked(maxViewportTopLocked(), true)
        }
    }

    override fun scrollViewportToRow(row: Int) {
        synchronized(lock) {
            if (closed) return
            val maxTop = maxViewportTopLocked()
            val clamped = row.coerceIn(0, maxTop)
            updateViewportLocked(clamped, clamped >= maxTop)
        }
    }

    override fun setThemeColors(theme: TerminalThemeColors): ByteArray? = synchronized(lock) {
        if (closed) return null
        this.theme = theme
        buffer.defaultForeground = theme.foregroundArgb.toLong() and 0xFFFFFFFFL
        buffer.defaultBackground = theme.backgroundArgb.toLong() and 0xFFFFFFFFL
        generation++
        null
    }

    override fun drainPtyResponses(): ByteArray? = synchronized(lock) {
        if (closed) return null
        buffer.drainResponses()?.takeIf { it.isNotEmpty() }?.toByteArray(Charsets.UTF_8)
    }

    override fun remainingSyncOutputHoldMs(): Long = synchronized(lock) {
        remainingSyncHoldLocked(clockMs())
    }

    override fun snapshotFrame(
        overscanAbove: Int,
        overscanBelow: Int,
        onlyIfDirty: Boolean,
        respectSyncOutput: Boolean,
    ): TerminalFrame? = synchronized(lock) {
        if (closed) return null
        val nowMs = clockMs()
        if (respectSyncOutput && syncHoldStartedAtMs >= 0L) {
            if (nowMs - syncHoldStartedAtMs < syncOutputTimeoutMs) {
                return null
            }
            syncHoldStartedAtMs = nowMs
        }
        if (onlyIfDirty && generation == lastSnapshotGeneration && lastFrame != null) {
            return null
        }

        val allLines = buffer.renderLines()
        val total = allLines.size
        val vRows = buffer.rows
        val vCols = buffer.cols
        val maxTop = (total - vRows).coerceAtLeast(0)
        if (viewportActive) {
            viewportTopRow = maxTop
        } else {
            viewportTopRow = viewportTopRow.coerceIn(0, maxTop)
        }

        val safeAbove = overscanAbove.coerceIn(0, GhosttyVtConstants.MAX_OVERSCAN)
        val safeBelow = overscanBelow.coerceIn(0, GhosttyVtConstants.MAX_OVERSCAN)
        val firstAbs = (viewportTopRow - safeAbove).coerceAtLeast(0)
        val endExclusive = (viewportTopRow + vRows + safeBelow).coerceAtMost(total)
        val actualAbove = viewportTopRow - firstAbs
        val actualBelow = (endExclusive - (viewportTopRow + vRows)).coerceAtLeast(0)
        val captured = (endExclusive - firstAbs).coerceAtLeast(0)

        val cells = IntArray(captured * vCols * GhosttyVtConstants.CELL_STRIDE)
        val hyperlinks = ArrayList<String>()
        val linkIndex = HashMap<String, Int>()
        val outRows = ArrayList<TerminalRow>(captured)

        for (r in 0 until captured) {
            val absRow = firstAbs + r
            val line = allLines[absRow]
            val cellBase = r * vCols * GhosttyVtConstants.CELL_STRIDE
            var rowFlags = GhosttyVtConstants.ROW_FLAG_DIRTY
            if (line.wrapped) rowFlags = rowFlags or GhosttyVtConstants.ROW_FLAG_WRAPPED
            if (absRow > 0 && allLines[absRow - 1].wrapped) {
                rowFlags = rowFlags or GhosttyVtConstants.ROW_FLAG_WRAP_CONTINUATION
            }
            var graphemes: MutableMap<Int, String>? = null

            for (c in 0 until vCols) {
                val cell = line.cells.getOrNull(c) ?: TerminalScreenBuffer.Cell()
                val base = cellBase + c * GhosttyVtConstants.CELL_STRIDE
                val style = cell.style
                val fgArgb = style.fg?.toInt() ?: 0
                val bgArgb = style.bg?.toInt() ?: 0
                var attr = 0
                if (style.bold) attr = attr or GhosttyVtConstants.CELL_BOLD
                if (style.italic) attr = attr or GhosttyVtConstants.CELL_ITALIC
                if (style.dim) attr = attr or GhosttyVtConstants.CELL_FAINT
                if (style.inverse) attr = attr or GhosttyVtConstants.CELL_INVERSE
                if (style.strikethrough) attr = attr or GhosttyVtConstants.CELL_STRIKETHROUGH
                if (style.underline) {
                    attr = attr or (TerminalUnderlineStyle.SINGLE.code shl GhosttyVtConstants.CELL_UNDERLINE_SHIFT)
                }

                val isWideLead = !cell.continuation && c + 1 < line.cells.size && line.cells[c + 1].continuation
                val isWideWrapSpacer = !cell.continuation && cell.text.isEmpty() && c == vCols - 1 && line.wrapped
                val wideCode = when {
                    cell.continuation -> TerminalCellWide.SPACER_TAIL.code
                    isWideWrapSpacer -> TerminalCellWide.SPACER_HEAD.code
                    isWideLead -> TerminalCellWide.WIDE.code
                    else -> TerminalCellWide.NARROW.code
                }
                attr = attr or (wideCode shl GhosttyVtConstants.CELL_WIDE_SHIFT)

                val link = cell.hyperlink?.takeIf { it.isNotBlank() }
                if (link != null) {
                    rowFlags = rowFlags or GhosttyVtConstants.ROW_FLAG_HAS_HYPERLINK
                    val id = linkIndex.getOrPut(link) {
                        hyperlinks.add(link)
                        hyperlinks.size
                    }
                    attr = attr or (id shl GhosttyVtConstants.CELL_HYPERLINK_SHIFT)
                }

                var glyph = 0
                if (!cell.continuation && !isWideWrapSpacer && cell.text.isNotEmpty() && cell.text != " ") {
                    val firstCp = cell.text.codePointAt(0)
                    val firstCharCount = Character.charCount(firstCp)
                    if (cell.text.length == firstCharCount) {
                        glyph = firstCp
                        attr = attr or GhosttyVtConstants.CELL_HAS_TEXT
                    } else {
                        rowFlags = rowFlags or GhosttyVtConstants.ROW_FLAG_HAS_GRAPHEME
                        attr = attr or GhosttyVtConstants.CELL_HAS_TEXT or GhosttyVtConstants.CELL_GRAPHEME
                        val gMap = graphemes ?: HashMap<Int, String>(2).also { graphemes = it }
                        gMap[c] = cell.text
                    }
                }

                cells[base + 0] = fgArgb
                cells[base + 1] = bgArgb
                cells[base + 2] = 0
                cells[base + 3] = attr
                cells[base + 4] = glyph
                cells[base + 5] = 0
            }

            outRows.add(
                TerminalRow(
                    idLow = line.id + 1L,
                    idHigh = 0L,
                    contentRevision = line.version + 1L,
                    flags = rowFlags,
                    viewportY = absRow - viewportTopRow,
                    absoluteRow = absRow,
                    cols = vCols,
                    cells = cells,
                    cellBase = cellBase,
                    graphemes = graphemes ?: emptyMap(),
                ),
            )
        }

        val activeScreenStart = (total - vRows).coerceAtLeast(0)
        val cursorAbsRow = activeScreenStart + buffer.cursorRow
        val cursorViewportRow = cursorAbsRow - viewportTopRow
        val cursorInViewport = cursorViewportRow in 0 until vRows

        var flags = 0
        if (buffer.cursorVisible) flags = flags or GhosttyVtConstants.FLAG_CURSOR_VISIBLE
        if (buffer.alternateScreenActive) flags = flags or GhosttyVtConstants.FLAG_ALT_SCREEN
        if (viewportActive) flags = flags or GhosttyVtConstants.FLAG_VIEWPORT_ACTIVE
        if (buffer.bracketedPaste) flags = flags or GhosttyVtConstants.FLAG_BRACKETED_PASTE
        if (buffer.synchronizedOutput) flags = flags or GhosttyVtConstants.FLAG_SYNC_OUTPUT
        if (buffer.applicationCursorKeys) flags = flags or GhosttyVtConstants.FLAG_APP_CURSOR_KEYS
        if (buffer.alternateScrollMode) flags = flags or GhosttyVtConstants.FLAG_ALT_SCROLL
        if (buffer.sgrMouseMode) flags = flags or GhosttyVtConstants.FLAG_SGR_MOUSE
        if (buffer.mouseTrackingMode != TerminalScreenBuffer.MouseTrackingMode.NONE) {
            flags = flags or GhosttyVtConstants.FLAG_MOUSE_ANY_TRACKING
        }
        if (theme.cursorArgb != 0) flags = flags or GhosttyVtConstants.FLAG_HAS_CURSOR_COLOR

        val frame = TerminalFrame(
            dirty = GhosttyVtConstants.DIRTY_FULL,
            cols = vCols,
            viewportRows = vRows,
            capturedRows = captured,
            overscanAbove = actualAbove,
            overscanBelow = actualBelow,
            totalRows = total,
            viewportTopRow = viewportTopRow,
            firstCapturedAbsRow = firstAbs,
            cursorViewportCol = if (cursorInViewport) buffer.cursorCol else -1,
            cursorViewportRow = if (cursorInViewport) cursorViewportRow else -1,
            cursorActiveCol = buffer.cursorCol,
            cursorActiveRow = buffer.cursorRow,
            cursorStyle = mapCursorStyle(buffer.cursorStyle),
            flags = flags,
            mouseTrackingMode = mapMouseTrackingMode(buffer.mouseTrackingMode),
            kittyKeyboardFlags = 0,
            defaultFgArgb = theme.foregroundArgb,
            defaultBgArgb = theme.backgroundArgb,
            cursorArgb = theme.cursorArgb,
            generation = generation,
            rows = outRows,
            hyperlinks = hyperlinks,
        )
        lastSnapshotGeneration = generation
        lastFrame = frame
        frame
    }

    override fun encodeKey(
        key: TerminalKey,
        modifiers: TerminalModifiers,
        action: GhosttyKeyAction,
        composing: Boolean,
    ): ByteArray? = synchronized(lock) {
        if (closed || action == GhosttyKeyAction.RELEASE || composing) return null
        val encoded = TerminalKeyEncoder.key(key, modifiers, buffer.applicationCursorKeys)
        encoded.takeIf { it.isNotEmpty() }?.toByteArray(Charsets.UTF_8)
    }

    override fun encodeText(
        text: String,
        modifiers: TerminalModifiers,
        composing: Boolean,
    ): ByteArray? = synchronized(lock) {
        if (closed || text.isEmpty() || composing) return null
        val encoded = TerminalKeyEncoder.text(text, modifiers)
        encoded.takeIf { it.isNotEmpty() }?.toByteArray(Charsets.UTF_8)
    }

    override fun encodeMouseCell(
        button: TerminalMouseButton,
        action: TerminalMouseAction,
        col1Based: Int,
        row1Based: Int,
        modifiers: TerminalModifiers,
        anyButtonPressed: Boolean,
    ): ByteArray? = synchronized(lock) {
        if (closed) return null
        if (buffer.mouseTrackingMode == TerminalScreenBuffer.MouseTrackingMode.NONE) return null
        if (action == TerminalMouseAction.DRAG &&
            buffer.mouseTrackingMode == TerminalScreenBuffer.MouseTrackingMode.NORMAL
        ) {
            return null
        }
        val clampedCol = col1Based.coerceIn(1, buffer.cols.coerceAtLeast(1))
        val clampedRow = row1Based.coerceIn(1, buffer.rows.coerceAtLeast(1))
        val encoded = TerminalKeyEncoder.mouseEvent(
            button = button,
            action = action,
            col1Based = clampedCol,
            row1Based = clampedRow,
            modifiers = modifiers,
            sgr = buffer.sgrMouseMode,
        )
        encoded.takeIf { it.isNotEmpty() }?.toByteArray(Charsets.UTF_8)
    }

    override fun encodeMouse(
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
        modifiers: TerminalModifiers,
        anyButtonPressed: Boolean,
    ): ByteArray? {
        if (cellWidthPx <= 0 || cellHeightPx <= 0 || !posX.isFinite() || !posY.isFinite()) return null
        val col1 = (((posX - paddingLeftPx) / cellWidthPx).toInt() + 1)
        val row1 = (((posY - paddingTopPx) / cellHeightPx).toInt() + 1)
        return encodeMouseCell(button, action, col1, row1, modifiers, anyButtonPressed)
    }

    override fun encodePaste(text: String): ByteArray? = synchronized(lock) {
        if (closed || text.isEmpty()) return null
        TerminalKeyEncoder.paste(text, buffer.bracketedPaste).toByteArray(Charsets.UTF_8)
    }

    override fun isPasteSafe(text: String): Boolean = GhosttyVtBridge.fallbackIsPasteSafe(text)

    override fun encodeFocus(focused: Boolean): ByteArray? = null

    override fun getHyperlinkAt(coordSpace: Int, row: Int, col: Int): String? = synchronized(lock) {
        if (closed || row < 0 || col < 0) return null
        val lines = buffer.renderLines()
        val absRow = resolveAbsRowLocked(coordSpace, row, lines.size) ?: return null
        val line = lines.getOrNull(absRow) ?: return null
        line.cells.getOrNull(col)?.hyperlink?.takeIf { it.isNotBlank() }
    }

    override fun extractSelectionText(
        coordSpace: Int,
        startRow: Int,
        startCol: Int,
        endRow: Int,
        endCol: Int,
        rectangle: Boolean,
    ): String = synchronized(lock) {
        if (closed) return ""
        val lines = buffer.renderLines()
        if (lines.isEmpty()) return ""
        val absStart = resolveAbsRowLocked(coordSpace, startRow, lines.size) ?: return ""
        val absEnd = resolveAbsRowLocked(coordSpace, endRow, lines.size) ?: return ""
        extractSelectionText(lines, absStart, startCol, absEnd, endCol)
    }

    override fun selectWordAt(coordSpace: Int, row: Int, col: Int): TerminalSelectionBounds? = synchronized(lock) {
        if (closed || row < 0 || col < 0) return null
        val lines = buffer.renderLines()
        val absRow = resolveAbsRowLocked(coordSpace, row, lines.size) ?: return null
        val line = lines.getOrNull(absRow) ?: return null
        val range = wordRangeAt(line, col) ?: return null
        val resultRow = when (coordSpace) {
            GhosttyVtConstants.COORD_SCREEN -> absRow
            GhosttyVtConstants.COORD_VIEWPORT -> absRow - viewportTopRow
            GhosttyVtConstants.COORD_ACTIVE -> absRow - (lines.size - buffer.rows).coerceAtLeast(0)
            else -> return null
        }
        TerminalSelectionBounds(resultRow, range.first, resultRow, range.last)
    }

    override fun getTailPlainText(maxLines: Int, maxChars: Int): String = synchronized(lock) {
        if (closed) return ""
        val lines = buffer.renderLines()
        if (lines.isEmpty()) return ""
        val start = if (maxLines > 0 && maxLines < lines.size) lines.size - maxLines else 0
        val text = extractSelectionText(lines, start, 0, lines.lastIndex, (buffer.cols - 1).coerceAtLeast(0))
        if (maxChars <= 0 || text.length <= maxChars) return text
        text.takeLast(maxChars)
    }

    override fun close() {
        synchronized(lock) {
            closed = true
            lastFrame = null
        }
    }

    private fun remainingSyncHoldLocked(nowMs: Long): Long {
        if (syncHoldStartedAtMs < 0L) return 0L
        return (syncOutputTimeoutMs - (nowMs - syncHoldStartedAtMs)).coerceAtLeast(0L)
    }

    private fun maxViewportTopLocked(): Int = (buffer.lines().size - buffer.rows).coerceAtLeast(0)

    private fun updateViewportLocked(nextTop: Int, nextActive: Boolean) {
        if (nextTop != viewportTopRow || nextActive != viewportActive) {
            viewportTopRow = nextTop
            viewportActive = nextActive
            generation++
        }
    }

    private fun reconcileViewportAfterMutationLocked() {
        val lines = buffer.lines()
        val total = lines.size
        val maxTop = (total - buffer.rows).coerceAtLeast(0)
        val firstId = lines.firstOrNull()?.id
        if (viewportActive) {
            viewportTopRow = maxTop
        } else {
            val evicted = if (firstId != null && lastFirstLineId != null && firstId > lastFirstLineId!!) {
                (firstId - lastFirstLineId!!).toInt().coerceAtLeast(0)
            } else {
                0
            }
            viewportTopRow = (viewportTopRow - evicted).coerceIn(0, maxTop)
        }
        lastFirstLineId = firstId
    }

    private fun resolveAbsRowLocked(coordSpace: Int, row: Int, totalRows: Int): Int? {
        if (totalRows <= 0) return null
        return when (coordSpace) {
            GhosttyVtConstants.COORD_SCREEN -> row.coerceIn(0, totalRows - 1)
            GhosttyVtConstants.COORD_VIEWPORT -> (viewportTopRow + row).coerceIn(0, totalRows - 1)
            GhosttyVtConstants.COORD_ACTIVE -> ((totalRows - buffer.rows).coerceAtLeast(0) + row).coerceIn(0, totalRows - 1)
            else -> null
        }
    }

    private fun mapCursorStyle(style: TerminalScreenBuffer.CursorStyle): TerminalCursorStyle = when (style) {
        TerminalScreenBuffer.CursorStyle.BLOCK -> TerminalCursorStyle.BLOCK
        TerminalScreenBuffer.CursorStyle.UNDERLINE -> TerminalCursorStyle.UNDERLINE
        TerminalScreenBuffer.CursorStyle.BAR -> TerminalCursorStyle.BAR
    }

    private fun mapMouseTrackingMode(mode: TerminalScreenBuffer.MouseTrackingMode): TerminalMouseTrackingMode =
        when (mode) {
            TerminalScreenBuffer.MouseTrackingMode.NONE -> TerminalMouseTrackingMode.NONE
            TerminalScreenBuffer.MouseTrackingMode.NORMAL -> TerminalMouseTrackingMode.NORMAL
            TerminalScreenBuffer.MouseTrackingMode.BUTTON_MOTION -> TerminalMouseTrackingMode.BUTTON_MOTION
            TerminalScreenBuffer.MouseTrackingMode.ANY_MOTION -> TerminalMouseTrackingMode.ANY_MOTION
        }
}
