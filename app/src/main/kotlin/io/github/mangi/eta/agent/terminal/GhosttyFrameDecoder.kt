package io.github.mangi.eta.agent.terminal

/** 对应 `GhosttyCursorStyle`（`ghostty/vt/types.h`：0=BAR, 1=BLOCK, 2=UNDERLINE, 3=HOLLOW）。 */
internal enum class TerminalCursorStyle(val code: Int) {
    BAR(0),
    BLOCK(1),
    UNDERLINE(2),
    HOLLOW(3),
    ;

    companion object {
        fun fromCode(code: Int): TerminalCursorStyle = when (code) {
            0 -> BAR
            1 -> BLOCK
            2 -> UNDERLINE
            3 -> HOLLOW
            else -> BLOCK
        }
    }
}

/** 鼠标追踪级别（对应 `eta_ghostty_vt.c` `query_mouse_tracking_mode_locked`）。 */
internal enum class TerminalMouseTrackingMode(val code: Int) {
    NONE(0),
    X10(1),
    NORMAL(2),
    BUTTON_MOTION(3),
    ANY_MOTION(4),
    ;

    companion object {
        fun fromCode(code: Int): TerminalMouseTrackingMode = when (code) {
            1 -> X10
            2 -> NORMAL
            3 -> BUTTON_MOTION
            4 -> ANY_MOTION
            else -> NONE
        }
    }
}

/** 下划线形态（对应 `GhosttySgrUnderline`：`ghostty/vt/sgr.h`）。 */
internal enum class TerminalUnderlineStyle(val code: Int) {
    NONE(0),
    SINGLE(1),
    DOUBLE(2),
    CURLY(3),
    DOTTED(4),
    DASHED(5),
    ;

    companion object {
        fun fromCode(code: Int): TerminalUnderlineStyle = when (code) {
            0 -> NONE
            1 -> SINGLE
            2 -> DOUBLE
            3 -> CURLY
            4 -> DOTTED
            5 -> DASHED
            else -> SINGLE
        }
    }
}

/** 单元格宽度属性（对应 `GhosttyCellWide`：`ghostty/vt/screen.h`）。 */
internal enum class TerminalCellWide(val code: Int) {
    NARROW(0),
    WIDE(1),
    SPACER_TAIL(2),
    SPACER_HEAD(3),
    ;

    companion object {
        fun fromCode(code: Int): TerminalCellWide = when (code) {
            1 -> WIDE
            2 -> SPACER_TAIL
            3 -> SPACER_HEAD
            else -> NARROW
        }
    }
}

/** 128-bit 稳定行标识（对应 `GhosttyRenderStateRowId`）。 */
internal data class TerminalRowId(
    val low: Long,
    val high: Long,
)

/**
 * 不可变终端单行视图：直接零拷贝引用帧平面 `cells` 切片，避免逐格对象与 ASCII 字符串分配。
 *
 * 每格 6 ints：`[fgArgb, bgArgb, ulArgb, attr, glyph, glyphLen]`。
 * 多码点组合字形/Emoji ZWJ 在解码阶段一次性校验并提取到稀疏 [graphemes] 映射中，热绘制路径零 UTF-8 解码。
 */
internal class TerminalRow internal constructor(
    val idLow: Long,
    val idHigh: Long,
    /** 行内容单调修订号：部分刷新时未变更行复用上一帧修订号，用于 Canvas 行级分段缓存键。 */
    val contentRevision: Long,
    val flags: Int,
    /** 相对视口顶行的偏移（overscanAbove 为负，视口内为 `0..<viewportRows`，overscanBelow >= viewportRows）。 */
    val viewportY: Int,
    /** 0-based 全局屏幕绝对行号（包含 scrollback）。 */
    val absoluteRow: Int,
    val cols: Int,
    private val cells: IntArray,
    private val cellBase: Int,
    private val graphemes: Map<Int, String>,
) {
    val rowId: TerminalRowId get() = TerminalRowId(idLow, idHigh)
    val isDirty: Boolean get() = (flags and GhosttyVtConstants.ROW_FLAG_DIRTY) != 0
    val isWrapped: Boolean get() = (flags and GhosttyVtConstants.ROW_FLAG_WRAPPED) != 0
    val isWrapContinuation: Boolean get() = (flags and GhosttyVtConstants.ROW_FLAG_WRAP_CONTINUATION) != 0
    val hasHyperlink: Boolean get() = (flags and GhosttyVtConstants.ROW_FLAG_HAS_HYPERLINK) != 0
    val hasGrapheme: Boolean get() = (flags and GhosttyVtConstants.ROW_FLAG_HAS_GRAPHEME) != 0 || graphemes.isNotEmpty()
    val semanticPrompt: Int
        get() = (flags and GhosttyVtConstants.ROW_SEMANTIC_MASK) ushr GhosttyVtConstants.ROW_SEMANTIC_SHIFT

    fun fgArgb(col: Int): Int = if (col in 0 until cols) cells[cellBase + col * GhosttyVtConstants.CELL_STRIDE] else 0

    fun bgArgb(col: Int): Int =
        if (col in 0 until cols) cells[cellBase + col * GhosttyVtConstants.CELL_STRIDE + 1] else 0

    fun ulArgb(col: Int): Int =
        if (col in 0 until cols) cells[cellBase + col * GhosttyVtConstants.CELL_STRIDE + 2] else 0

    fun attr(col: Int): Int =
        if (col in 0 until cols) cells[cellBase + col * GhosttyVtConstants.CELL_STRIDE + 3] else 0

    fun styleBits(col: Int): Int = attr(col) and GhosttyVtConstants.CELL_STYLE_BITS_MASK

    fun isBold(col: Int): Boolean = (attr(col) and GhosttyVtConstants.CELL_BOLD) != 0
    fun isItalic(col: Int): Boolean = (attr(col) and GhosttyVtConstants.CELL_ITALIC) != 0
    fun isFaint(col: Int): Boolean = (attr(col) and GhosttyVtConstants.CELL_FAINT) != 0
    fun isBlink(col: Int): Boolean = (attr(col) and GhosttyVtConstants.CELL_BLINK) != 0
    fun isInverse(col: Int): Boolean = (attr(col) and GhosttyVtConstants.CELL_INVERSE) != 0
    fun isInvisible(col: Int): Boolean = (attr(col) and GhosttyVtConstants.CELL_INVISIBLE) != 0
    fun isStrikethrough(col: Int): Boolean = (attr(col) and GhosttyVtConstants.CELL_STRIKETHROUGH) != 0
    fun isOverline(col: Int): Boolean = (attr(col) and GhosttyVtConstants.CELL_OVERLINE) != 0

    fun underlineStyle(col: Int): TerminalUnderlineStyle =
        TerminalUnderlineStyle.fromCode(
            (attr(col) and GhosttyVtConstants.CELL_UNDERLINE_MASK) ushr GhosttyVtConstants.CELL_UNDERLINE_SHIFT,
        )

    fun wide(col: Int): TerminalCellWide =
        TerminalCellWide.fromCode(
            (attr(col) and GhosttyVtConstants.CELL_WIDE_MASK) ushr GhosttyVtConstants.CELL_WIDE_SHIFT,
        )

    fun wideCode(col: Int): Int =
        (attr(col) and GhosttyVtConstants.CELL_WIDE_MASK) ushr GhosttyVtConstants.CELL_WIDE_SHIFT

    fun isWide(col: Int): Boolean = wideCode(col) == TerminalCellWide.WIDE.code
    fun isSpacerTail(col: Int): Boolean = wideCode(col) == TerminalCellWide.SPACER_TAIL.code
    fun isSpacerHead(col: Int): Boolean = wideCode(col) == TerminalCellWide.SPACER_HEAD.code
    fun isSpacer(col: Int): Boolean {
        val w = wideCode(col)
        return w == TerminalCellWide.SPACER_TAIL.code || w == TerminalCellWide.SPACER_HEAD.code
    }

    fun hasText(col: Int): Boolean = (attr(col) and GhosttyVtConstants.CELL_HAS_TEXT) != 0
    fun isSelected(col: Int): Boolean = (attr(col) and GhosttyVtConstants.CELL_SELECTED) != 0
    fun isGrapheme(col: Int): Boolean = (attr(col) and GhosttyVtConstants.CELL_GRAPHEME) != 0

    /** 1-based 超链接表索引；0 表示无超链接。 */
    fun hyperlinkId(col: Int): Int = (attr(col) ushr GhosttyVtConstants.CELL_HYPERLINK_SHIFT) and 0xFFFF

    /** 单码点字符的 Unicode 码点；多码点组合字形、spacer 或空单元格返回 0。 */
    fun codepoint(col: Int): Int {
        if (col !in 0 until cols) return 0
        val base = cellBase + col * GhosttyVtConstants.CELL_STRIDE
        val cellAttr = cells[base + 3]
        if ((cellAttr and GhosttyVtConstants.CELL_GRAPHEME) != 0) return 0
        val w = (cellAttr and GhosttyVtConstants.CELL_WIDE_MASK) ushr GhosttyVtConstants.CELL_WIDE_SHIFT
        if (w == TerminalCellWide.SPACER_TAIL.code || w == TerminalCellWide.SPACER_HEAD.code) return 0
        return cells[base + 4]
    }

    /** 单元格占列数（宽字符占 2 列，其余占 1 列）。 */
    fun cellSpan(col: Int): Int {
        if (col !in 0 until cols) return 1
        return if (isWide(col) && col + 1 < cols && isSpacerTail(col + 1)) 2 else 1
    }

    /** 取出单元格渲染文本；spacer 返回空串，空单元格返回空格 `" "`。 */
    fun cellText(col: Int): String {
        if (col !in 0 until cols) return ""
        if (isSpacer(col)) return ""
        if (isGrapheme(col)) return graphemes[col].orEmpty()
        val cp = codepoint(col)
        if (cp <= 0) return " "
        if (cp in 0x20..0x7E) return cp.toChar().toString()
        return if (Character.isValidCodePoint(cp)) String(Character.toChars(cp)) else "\uFFFD"
    }

    /** 单行纯文本（尾随空格裁剪）；仅用于内部纯函数与单元测试，禁止打印日志。 */
    fun plainText(): String {
        if (cols <= 0) return ""
        val sb = StringBuilder(cols)
        for (c in 0 until cols) {
            if (isSpacer(c)) continue
            sb.append(cellText(c))
        }
        var end = sb.length
        while (end > 0 && sb[end - 1] == ' ') end--
        sb.setLength(end)
        return sb.toString()
    }
}

/**
 * 不可变视口级终端帧快照（只包含当前视口 + 少量 overscan 行）。
 */
internal class TerminalFrame(
    val dirty: Int = GhosttyVtConstants.DIRTY_FALSE,
    val cols: Int = 0,
    val viewportRows: Int = 0,
    val capturedRows: Int = 0,
    val overscanAbove: Int = 0,
    val overscanBelow: Int = 0,
    val totalRows: Int = 0,
    val viewportTopRow: Int = 0,
    val firstCapturedAbsRow: Int = 0,
    val cursorViewportCol: Int = -1,
    val cursorViewportRow: Int = -1,
    val cursorActiveCol: Int = 0,
    val cursorActiveRow: Int = 0,
    val cursorStyle: TerminalCursorStyle = TerminalCursorStyle.BLOCK,
    val flags: Int = GhosttyVtConstants.FLAG_CURSOR_VISIBLE or GhosttyVtConstants.FLAG_VIEWPORT_ACTIVE,
    val mouseTrackingMode: TerminalMouseTrackingMode = TerminalMouseTrackingMode.NONE,
    val kittyKeyboardFlags: Int = 0,
    val defaultFgArgb: Int = 0,
    val defaultBgArgb: Int = 0,
    val cursorArgb: Int = 0,
    val generation: Int = 0,
    val rows: List<TerminalRow> = emptyList(),
    val hyperlinks: List<String> = emptyList(),
) {
    val cursorVisible: Boolean get() = (flags and GhosttyVtConstants.FLAG_CURSOR_VISIBLE) != 0
    val cursorBlinking: Boolean get() = (flags and GhosttyVtConstants.FLAG_CURSOR_BLINKING) != 0
    val cursorWideTail: Boolean get() = (flags and GhosttyVtConstants.FLAG_CURSOR_WIDE_TAIL) != 0
    val cursorPasswordInput: Boolean get() = (flags and GhosttyVtConstants.FLAG_CURSOR_PASSWORD_INPUT) != 0
    val alternateScreenActive: Boolean get() = (flags and GhosttyVtConstants.FLAG_ALT_SCREEN) != 0
    val viewportActive: Boolean get() = (flags and GhosttyVtConstants.FLAG_VIEWPORT_ACTIVE) != 0
    val bracketedPaste: Boolean get() = (flags and GhosttyVtConstants.FLAG_BRACKETED_PASTE) != 0
    val synchronizedOutput: Boolean get() = (flags and GhosttyVtConstants.FLAG_SYNC_OUTPUT) != 0
    val applicationCursorKeys: Boolean get() = (flags and GhosttyVtConstants.FLAG_APP_CURSOR_KEYS) != 0
    val focusReporting: Boolean get() = (flags and GhosttyVtConstants.FLAG_FOCUS_REPORTING) != 0
    val alternateScrollMode: Boolean get() = (flags and GhosttyVtConstants.FLAG_ALT_SCROLL) != 0
    val sgrMouseMode: Boolean get() = (flags and GhosttyVtConstants.FLAG_SGR_MOUSE) != 0
    val sgrPixelsMouseMode: Boolean get() = (flags and GhosttyVtConstants.FLAG_SGR_PIXELS_MOUSE) != 0
    val mouseAnyTracking: Boolean get() = (flags and GhosttyVtConstants.FLAG_MOUSE_ANY_TRACKING) != 0
    val reverseVideo: Boolean get() = (flags and GhosttyVtConstants.FLAG_REVERSE_VIDEO) != 0
    val hasCursorColor: Boolean get() = (flags and GhosttyVtConstants.FLAG_HAS_CURSOR_COLOR) != 0
    val colorSchemeReport: Boolean get() = (flags and GhosttyVtConstants.FLAG_COLOR_SCHEME_REPORT) != 0
    val inBandSizeReport: Boolean get() = (flags and GhosttyVtConstants.FLAG_IN_BAND_SIZE_REPORT) != 0
    val modifyOtherKeys2: Boolean get() = (flags and GhosttyVtConstants.FLAG_MODIFY_OTHER_KEYS_2) != 0

    val maxViewportTopRow: Int get() = (totalRows - viewportRows).coerceAtLeast(0)
    val hasScrollback: Boolean get() = totalRows > viewportRows

    /** O(1) 按 0-based 屏幕绝对行号查找已捕获的行；超出捕获窗口返回 null。 */
    fun rowByAbsoluteRow(absRow: Int): TerminalRow? {
        val index = absRow - firstCapturedAbsRow
        return if (index in rows.indices) rows[index] else null
    }

    /** O(1) 按视口相对行号查找已捕获的行。 */
    fun rowByViewportY(viewportY: Int): TerminalRow? {
        val index = viewportY + overscanAbove
        return if (index in rows.indices) rows[index] else null
    }

    /** 按 1-based 超链接 ID 查去重表；0 或越界返回 null。 */
    fun hyperlinkUri(hyperlinkId: Int): String? =
        if (hyperlinkId > 0 && hyperlinkId <= hyperlinks.size) hyperlinks[hyperlinkId - 1] else null

    companion object {
        val EMPTY = TerminalFrame()
    }
}

/** 单调行内容修订号分配器；每会话独立持有，保证跨部分刷新时未变更行复用修订号。 */
internal class RowRevisionAllocator {
    private var nextRevision = 1L

    fun next(): Long = nextRevision++
}

/**
 * 将 `nativeSnapshotFrame` 返回的 7 元组紧凑平面数组零多余分配地解包为 [TerminalFrame]。
 *
 * 严格校验所有数组类型、长度与字节偏移边界，任何畸形或截断输入均安全降级返回 `null` 或忽略坏单元，绝不崩溃。
 */
internal object GhosttyFrameDecoder {

    private const val BUNDLE_SIZE = 7

    fun decode(
        bundle: Array<Any>?,
        previousFrame: TerminalFrame? = null,
        revisionAllocator: RowRevisionAllocator = RowRevisionAllocator(),
    ): TerminalFrame? {
        if (bundle == null || bundle.size < BUNDLE_SIZE) return null

        val meta = bundle[0] as? IntArray ?: return null
        val rowIds = bundle[1] as? LongArray ?: return null
        val rowMeta = bundle[2] as? IntArray ?: return null
        val cells = bundle[3] as? IntArray ?: return null
        val textUtf8 = bundle[4] as? ByteArray ?: return null
        val hyperlinkOffsets = bundle[5] as? IntArray ?: return null
        val hyperlinksUtf8 = bundle[6] as? ByteArray ?: return null

        if (meta.size < GhosttyVtConstants.META_LEN) return null

        val dirty = meta[GhosttyVtConstants.META_DIRTY]
        val cols = meta[GhosttyVtConstants.META_COLS]
        val viewportRows = meta[GhosttyVtConstants.META_VIEWPORT_ROWS]
        val capturedRows = meta[GhosttyVtConstants.META_CAPTURED_ROWS]
        val overscanAbove = meta[GhosttyVtConstants.META_OVERSCAN_ABOVE].coerceAtLeast(0)
        val overscanBelow = meta[GhosttyVtConstants.META_OVERSCAN_BELOW].coerceAtLeast(0)
        val totalRows = meta[GhosttyVtConstants.META_TOTAL_ROWS].coerceAtLeast(0)
        val viewportTopRow = meta[GhosttyVtConstants.META_VIEWPORT_TOP_ROW].coerceAtLeast(0)
        val firstCapturedAbsRow = meta[GhosttyVtConstants.META_FIRST_CAPTURED_ABS_ROW].coerceAtLeast(0)
        val cursorViewportCol = meta[GhosttyVtConstants.META_CURSOR_VIEWPORT_COL]
        val cursorViewportRow = meta[GhosttyVtConstants.META_CURSOR_VIEWPORT_ROW]
        val cursorActiveCol = meta[GhosttyVtConstants.META_CURSOR_ACTIVE_COL]
        val cursorActiveRow = meta[GhosttyVtConstants.META_CURSOR_ACTIVE_ROW]
        val cursorStyle = TerminalCursorStyle.fromCode(meta[GhosttyVtConstants.META_CURSOR_STYLE])
        val flags = meta[GhosttyVtConstants.META_FLAGS]
        val mouseTrackingMode = TerminalMouseTrackingMode.fromCode(meta[GhosttyVtConstants.META_MOUSE_TRACKING_MODE])
        val kittyKeyboardFlags = meta[GhosttyVtConstants.META_KITTY_KEYBOARD_FLAGS]
        val defaultFgArgb = meta[GhosttyVtConstants.META_DEFAULT_FG_ARGB]
        val defaultBgArgb = meta[GhosttyVtConstants.META_DEFAULT_BG_ARGB]
        val cursorArgb = meta[GhosttyVtConstants.META_CURSOR_ARGB]
        val hyperlinkCount = meta[GhosttyVtConstants.META_HYPERLINK_COUNT]
        val generation = meta[GhosttyVtConstants.META_GENERATION]

        if (cols < 0 || viewportRows < 0 || capturedRows < 0 || hyperlinkCount < 0) return null

        val rowPairCount = capturedRows.toLong() * 2L
        if (rowPairCount > rowIds.size.toLong() || rowPairCount > rowMeta.size.toLong()) return null

        val neededCellInts = capturedRows.toLong() * cols.toLong() * GhosttyVtConstants.CELL_STRIDE.toLong()
        if (neededCellInts > cells.size.toLong()) return null

        if (hyperlinkCount.toLong() + 1L > hyperlinkOffsets.size.toLong()) return null

        val hyperlinks = decodeHyperlinks(hyperlinkCount, hyperlinkOffsets, hyperlinksUtf8) ?: return null
        val hyperlinksChanged = previousFrame == null || previousFrame.hyperlinks != hyperlinks

        // 仅在部分刷新且列宽一致时，按 128-bit 行 ID 索引上一帧行修订号，供未变行复用缓存。
        val canReuseRevisions = dirty == GhosttyVtConstants.DIRTY_PARTIAL &&
            previousFrame != null &&
            previousFrame.cols == cols &&
            previousFrame.rows.isNotEmpty()
        val prevRevisions = if (canReuseRevisions) {
            HashMap<TerminalRowId, Long>(previousFrame.rows.size * 2).apply {
                for (prev in previousFrame.rows) {
                    put(TerminalRowId(prev.idLow, prev.idHigh), prev.contentRevision)
                }
            }
        } else {
            null
        }

        val rowStrideInts = cols * GhosttyVtConstants.CELL_STRIDE
        val rows = ArrayList<TerminalRow>(capturedRows)
        for (r in 0 until capturedRows) {
            val idLow = rowIds[r * 2]
            val idHigh = rowIds[r * 2 + 1]
            val rFlags = rowMeta[r * 2]
            val viewportY = rowMeta[r * 2 + 1]
            val cellBase = r * rowStrideInts

            val graphemes = decodeRowGraphemes(
                cells = cells,
                cellBase = cellBase,
                cols = cols,
                textUtf8 = textUtf8,
            )

            val rowDirty = (rFlags and GhosttyVtConstants.ROW_FLAG_DIRTY) != 0
            val rowHasHyperlink = (rFlags and GhosttyVtConstants.ROW_FLAG_HAS_HYPERLINK) != 0
            val reusedRev = if (
                prevRevisions != null &&
                !rowDirty &&
                (!rowHasHyperlink || !hyperlinksChanged) &&
                (idLow != 0L || idHigh != 0L)
            ) {
                prevRevisions[TerminalRowId(idLow, idHigh)]
            } else {
                null
            }
            val contentRevision = reusedRev ?: revisionAllocator.next()

            rows.add(
                TerminalRow(
                    idLow = idLow,
                    idHigh = idHigh,
                    contentRevision = contentRevision,
                    flags = rFlags,
                    viewportY = viewportY,
                    absoluteRow = firstCapturedAbsRow + r,
                    cols = cols,
                    cells = cells,
                    cellBase = cellBase,
                    graphemes = graphemes,
                ),
            )
        }

        return TerminalFrame(
            dirty = dirty,
            cols = cols,
            viewportRows = viewportRows,
            capturedRows = capturedRows,
            overscanAbove = overscanAbove,
            overscanBelow = overscanBelow,
            totalRows = totalRows,
            viewportTopRow = viewportTopRow,
            firstCapturedAbsRow = firstCapturedAbsRow,
            cursorViewportCol = cursorViewportCol,
            cursorViewportRow = cursorViewportRow,
            cursorActiveCol = cursorActiveCol,
            cursorActiveRow = cursorActiveRow,
            cursorStyle = cursorStyle,
            flags = flags,
            mouseTrackingMode = mouseTrackingMode,
            kittyKeyboardFlags = kittyKeyboardFlags,
            defaultFgArgb = defaultFgArgb,
            defaultBgArgb = defaultBgArgb,
            cursorArgb = cursorArgb,
            generation = generation,
            rows = rows,
            hyperlinks = hyperlinks,
        )
    }

    private fun decodeHyperlinks(
        count: Int,
        offsets: IntArray,
        bytes: ByteArray,
    ): List<String>? {
        if (count == 0) return emptyList()
        val out = ArrayList<String>(count)
        for (i in 0 until count) {
            val start = offsets[i]
            val end = offsets[i + 1]
            if (start < 0 || end < start || end > bytes.size) return null
            out.add(String(bytes, start, end - start, Charsets.UTF_8))
        }
        return out
    }

    private fun decodeRowGraphemes(
        cells: IntArray,
        cellBase: Int,
        cols: Int,
        textUtf8: ByteArray,
    ): Map<Int, String> {
        if (textUtf8.isEmpty() || cols <= 0) return emptyMap()
        // 只要 textUtf8 非空即按单元格 GRAPHEME 位扫描并做边界校验，防止行标志缺位导致漏解。
        var map: MutableMap<Int, String>? = null
        var col = 0
        while (col < cols) {
            val base = cellBase + col * GhosttyVtConstants.CELL_STRIDE
            val attr = cells[base + 3]
            if ((attr and GhosttyVtConstants.CELL_GRAPHEME) != 0) {
                val offset = cells[base + 4]
                val len = cells[base + 5]
                if (offset >= 0 && len > 0 && offset <= textUtf8.size && len <= textUtf8.size - offset) {
                    val target = map ?: HashMap<Int, String>(4).also { map = it }
                    target[col] = String(textUtf8, offset, len, Charsets.UTF_8)
                }
            }
            col++
        }
        return map ?: emptyMap()
    }
}
