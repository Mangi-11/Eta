package io.github.mangi.eta.agent.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GhosttyFrameDecoderTest {

    private fun buildBundle(
        cols: Int,
        viewportRows: Int,
        capturedRows: Int = viewportRows,
        overscanAbove: Int = 0,
        overscanBelow: Int = 0,
        totalRows: Int = viewportRows,
        viewportTopRow: Int = 0,
        firstCapturedAbsRow: Int = 0,
        dirty: Int = GhosttyVtConstants.DIRTY_FULL,
        cursorViewportCol: Int = 0,
        cursorViewportRow: Int = 0,
        cursorActiveCol: Int = 0,
        cursorActiveRow: Int = 0,
        cursorStyle: Int = TerminalCursorStyle.BLOCK.code,
        flags: Int = GhosttyVtConstants.FLAG_CURSOR_VISIBLE or GhosttyVtConstants.FLAG_VIEWPORT_ACTIVE,
        mouseTrackingMode: Int = TerminalMouseTrackingMode.NONE.code,
        kittyKeyboardFlags: Int = 0,
        defaultFgArgb: Int = 0xFFEEEEEE.toInt(),
        defaultBgArgb: Int = 0xFF101010.toInt(),
        cursorArgb: Int = 0,
        generation: Int = 1,
        rowIds: LongArray = LongArray(capturedRows * 2) { idx -> if (idx % 2 == 0) (idx / 2 + 100).toLong() else 1L },
        rowMeta: IntArray = IntArray(capturedRows * 2) { idx ->
            if (idx % 2 == 0) GhosttyVtConstants.ROW_FLAG_DIRTY else (idx / 2) - overscanAbove
        },
        cells: IntArray = IntArray(capturedRows * cols * GhosttyVtConstants.CELL_STRIDE),
        textUtf8: ByteArray = ByteArray(0),
        hyperlinks: List<String> = emptyList(),
    ): Array<Any> {
        val linkBytesList = ArrayList<Byte>()
        val offsets = IntArray(hyperlinks.size + 1)
        offsets[0] = 0
        for (i in hyperlinks.indices) {
            val b = hyperlinks[i].toByteArray(Charsets.UTF_8)
            for (byte in b) linkBytesList.add(byte)
            offsets[i + 1] = linkBytesList.size
        }
        val linkBytes = ByteArray(linkBytesList.size) { linkBytesList[it] }

        val meta = IntArray(GhosttyVtConstants.META_LEN)
        meta[GhosttyVtConstants.META_DIRTY] = dirty
        meta[GhosttyVtConstants.META_COLS] = cols
        meta[GhosttyVtConstants.META_VIEWPORT_ROWS] = viewportRows
        meta[GhosttyVtConstants.META_CAPTURED_ROWS] = capturedRows
        meta[GhosttyVtConstants.META_OVERSCAN_ABOVE] = overscanAbove
        meta[GhosttyVtConstants.META_OVERSCAN_BELOW] = overscanBelow
        meta[GhosttyVtConstants.META_TOTAL_ROWS] = totalRows
        meta[GhosttyVtConstants.META_VIEWPORT_TOP_ROW] = viewportTopRow
        meta[GhosttyVtConstants.META_FIRST_CAPTURED_ABS_ROW] = firstCapturedAbsRow
        meta[GhosttyVtConstants.META_CURSOR_VIEWPORT_COL] = cursorViewportCol
        meta[GhosttyVtConstants.META_CURSOR_VIEWPORT_ROW] = cursorViewportRow
        meta[GhosttyVtConstants.META_CURSOR_ACTIVE_COL] = cursorActiveCol
        meta[GhosttyVtConstants.META_CURSOR_ACTIVE_ROW] = cursorActiveRow
        meta[GhosttyVtConstants.META_CURSOR_STYLE] = cursorStyle
        meta[GhosttyVtConstants.META_FLAGS] = flags
        meta[GhosttyVtConstants.META_MOUSE_TRACKING_MODE] = mouseTrackingMode
        meta[GhosttyVtConstants.META_KITTY_KEYBOARD_FLAGS] = kittyKeyboardFlags
        meta[GhosttyVtConstants.META_DEFAULT_FG_ARGB] = defaultFgArgb
        meta[GhosttyVtConstants.META_DEFAULT_BG_ARGB] = defaultBgArgb
        meta[GhosttyVtConstants.META_CURSOR_ARGB] = cursorArgb
        meta[GhosttyVtConstants.META_HYPERLINK_COUNT] = hyperlinks.size
        meta[GhosttyVtConstants.META_TEXT_BYTES_LEN] = textUtf8.size
        meta[GhosttyVtConstants.META_HYPERLINKS_BYTES_LEN] = linkBytes.size
        meta[GhosttyVtConstants.META_GENERATION] = generation

        return arrayOf(meta, rowIds, rowMeta, cells, textUtf8, offsets, linkBytes)
    }

    private fun putCell(
        cells: IntArray,
        cols: Int,
        row: Int,
        col: Int,
        fg: Int = 0,
        bg: Int = 0,
        ul: Int = 0,
        attr: Int = 0,
        glyph: Int = 0,
        glyphLen: Int = 0,
    ) {
        val base = (row * cols + col) * GhosttyVtConstants.CELL_STRIDE
        cells[base + 0] = fg
        cells[base + 1] = bg
        cells[base + 2] = ul
        cells[base + 3] = attr
        cells[base + 4] = glyph
        cells[base + 5] = glyphLen
    }

    @Test
    fun decodesRichStylesGraphemesWideSpacersHyperlinksAndFlags() {
        val cols = 10
        val capturedRows = 3
        val cells = IntArray(capturedRows * cols * GhosttyVtConstants.CELL_STRIDE)

        // Grapheme UTF-8 pool: "e\u0301" (3 bytes) + "👨‍👩‍👧‍👦" (25 bytes)
        val combining = "e\u0301".toByteArray(Charsets.UTF_8)
        val zwjEmoji = "👨\u200D👩\u200D👧\u200D👦".toByteArray(Charsets.UTF_8)
        val textUtf8 = combining + zwjEmoji

        // Row 0 (overscanAbove, viewportY = -1, absRow = 35):
        // col 0: 'A' with TrueColor fg/bg, curly underline + custom ul color, bold+italic+overline+strikethrough, link #1
        putCell(
            cells = cells,
            cols = cols,
            row = 0,
            col = 0,
            fg = 0xFF123456.toInt(),
            bg = 0xFFABCDEF.toInt(),
            ul = 0xFFFF0080.toInt(),
            attr = GhosttyVtConstants.CELL_BOLD or
                GhosttyVtConstants.CELL_ITALIC or
                GhosttyVtConstants.CELL_STRIKETHROUGH or
                GhosttyVtConstants.CELL_OVERLINE or
                (TerminalUnderlineStyle.CURLY.code shl GhosttyVtConstants.CELL_UNDERLINE_SHIFT) or
                GhosttyVtConstants.CELL_HAS_TEXT or
                (1 shl GhosttyVtConstants.CELL_HYPERLINK_SHIFT),
            glyph = 'A'.code,
        )
        // col 1..2: wide CJK '中' + SPACER_TAIL
        putCell(
            cells = cells,
            cols = cols,
            row = 0,
            col = 1,
            attr = (TerminalCellWide.WIDE.code shl GhosttyVtConstants.CELL_WIDE_SHIFT) or GhosttyVtConstants.CELL_HAS_TEXT,
            glyph = 0x4E2D,
        )
        putCell(
            cells = cells,
            cols = cols,
            row = 0,
            col = 2,
            attr = (TerminalCellWide.SPACER_TAIL.code shl GhosttyVtConstants.CELL_WIDE_SHIFT),
        )
        // col 3: combining grapheme e + U+0301 (dotted underline, faint, inverse)
        putCell(
            cells = cells,
            cols = cols,
            row = 0,
            col = 3,
            attr = GhosttyVtConstants.CELL_FAINT or
                GhosttyVtConstants.CELL_INVERSE or
                (TerminalUnderlineStyle.DOTTED.code shl GhosttyVtConstants.CELL_UNDERLINE_SHIFT) or
                GhosttyVtConstants.CELL_HAS_TEXT or
                GhosttyVtConstants.CELL_GRAPHEME,
            glyph = 0,
            glyphLen = combining.size,
        )
        // col 4..5: wide ZWJ emoji + SPACER_TAIL + hyperlink #2
        putCell(
            cells = cells,
            cols = cols,
            row = 0,
            col = 4,
            attr = (TerminalCellWide.WIDE.code shl GhosttyVtConstants.CELL_WIDE_SHIFT) or
                GhosttyVtConstants.CELL_HAS_TEXT or
                GhosttyVtConstants.CELL_GRAPHEME or
                (2 shl GhosttyVtConstants.CELL_HYPERLINK_SHIFT),
            glyph = combining.size,
            glyphLen = zwjEmoji.size,
        )
        putCell(
            cells = cells,
            cols = cols,
            row = 0,
            col = 5,
            attr = (TerminalCellWide.SPACER_TAIL.code shl GhosttyVtConstants.CELL_WIDE_SHIFT) or
                (2 shl GhosttyVtConstants.CELL_HYPERLINK_SHIFT),
        )
        // col 6: invisible cell with dashed underline
        putCell(
            cells = cells,
            cols = cols,
            row = 0,
            col = 6,
            attr = GhosttyVtConstants.CELL_INVISIBLE or
                (TerminalUnderlineStyle.DASHED.code shl GhosttyVtConstants.CELL_UNDERLINE_SHIFT) or
                GhosttyVtConstants.CELL_HAS_TEXT,
            glyph = 'S'.code,
        )
        // col 9: SPACER_HEAD at end of wrapped row
        putCell(
            cells = cells,
            cols = cols,
            row = 0,
            col = 9,
            attr = (TerminalCellWide.SPACER_HEAD.code shl GhosttyVtConstants.CELL_WIDE_SHIFT),
        )

        val rowMeta = intArrayOf(
            GhosttyVtConstants.ROW_FLAG_DIRTY or
                GhosttyVtConstants.ROW_FLAG_WRAPPED or
                GhosttyVtConstants.ROW_FLAG_HAS_HYPERLINK or
                GhosttyVtConstants.ROW_FLAG_HAS_GRAPHEME or
                (1 shl GhosttyVtConstants.ROW_SEMANTIC_SHIFT),
            -1,
            GhosttyVtConstants.ROW_FLAG_DIRTY or GhosttyVtConstants.ROW_FLAG_WRAP_CONTINUATION,
            0,
            GhosttyVtConstants.ROW_FLAG_DIRTY,
            1,
        )

        val flags = GhosttyVtConstants.FLAG_CURSOR_VISIBLE or
            GhosttyVtConstants.FLAG_CURSOR_BLINKING or
            GhosttyVtConstants.FLAG_CURSOR_WIDE_TAIL or
            GhosttyVtConstants.FLAG_ALT_SCREEN or
            GhosttyVtConstants.FLAG_BRACKETED_PASTE or
            GhosttyVtConstants.FLAG_SYNC_OUTPUT or
            GhosttyVtConstants.FLAG_APP_CURSOR_KEYS or
            GhosttyVtConstants.FLAG_FOCUS_REPORTING or
            GhosttyVtConstants.FLAG_ALT_SCROLL or
            GhosttyVtConstants.FLAG_SGR_MOUSE or
            GhosttyVtConstants.FLAG_SGR_PIXELS_MOUSE or
            GhosttyVtConstants.FLAG_REVERSE_VIDEO or
            GhosttyVtConstants.FLAG_HAS_CURSOR_COLOR or
            GhosttyVtConstants.FLAG_COLOR_SCHEME_REPORT

        val bundle = buildBundle(
            cols = cols,
            viewportRows = 2,
            capturedRows = capturedRows,
            overscanAbove = 1,
            overscanBelow = 0,
            totalRows = 38,
            viewportTopRow = 36,
            firstCapturedAbsRow = 35,
            cursorViewportCol = 4,
            cursorViewportRow = 1,
            cursorActiveCol = 4,
            cursorActiveRow = 1,
            cursorStyle = TerminalCursorStyle.HOLLOW.code,
            flags = flags,
            mouseTrackingMode = TerminalMouseTrackingMode.BUTTON_MOTION.code,
            kittyKeyboardFlags = GhosttyVtConstants.KITTY_KEY_DISAMBIGUATE or GhosttyVtConstants.KITTY_KEY_REPORT_EVENTS,
            cursorArgb = 0xFF00AAFF.toInt(),
            generation = 42,
            rowMeta = rowMeta,
            cells = cells,
            textUtf8 = textUtf8,
            hyperlinks = listOf("https://eta.dev/docs", "https://example.org/link"),
        )

        val frame = GhosttyFrameDecoder.decode(bundle)
        assertNotNull(frame)
        frame!!

        assertEquals(cols, frame.cols)
        assertEquals(2, frame.viewportRows)
        assertEquals(3, frame.capturedRows)
        assertEquals(1, frame.overscanAbove)
        assertEquals(0, frame.overscanBelow)
        assertEquals(38, frame.totalRows)
        assertEquals(36, frame.viewportTopRow)
        assertEquals(35, frame.firstCapturedAbsRow)
        assertEquals(4, frame.cursorViewportCol)
        assertEquals(1, frame.cursorViewportRow)
        assertEquals(TerminalCursorStyle.HOLLOW, frame.cursorStyle)
        assertEquals(TerminalMouseTrackingMode.BUTTON_MOTION, frame.mouseTrackingMode)
        assertEquals(3, frame.kittyKeyboardFlags)
        assertEquals(0xFF00AAFF.toInt(), frame.cursorArgb)
        assertEquals(42, frame.generation)

        assertTrue(frame.cursorVisible)
        assertTrue(frame.cursorBlinking)
        assertTrue(frame.cursorWideTail)
        assertTrue(frame.alternateScreenActive)
        assertFalse(frame.viewportActive)
        assertTrue(frame.bracketedPaste)
        assertTrue(frame.synchronizedOutput)
        assertTrue(frame.applicationCursorKeys)
        assertTrue(frame.focusReporting)
        assertTrue(frame.alternateScrollMode)
        assertTrue(frame.sgrMouseMode)
        assertTrue(frame.sgrPixelsMouseMode)
        assertTrue(frame.reverseVideo)
        assertTrue(frame.hasCursorColor)
        assertTrue(frame.colorSchemeReport)

        // O(1) row lookups by absoluteRow and viewportY
        val row0 = frame.rowByAbsoluteRow(35)!!
        assertEquals(-1, row0.viewportY)
        assertEquals(35, row0.absoluteRow)
        assertEquals(row0, frame.rowByViewportY(-1))
        assertTrue(row0.isWrapped)
        assertTrue(row0.hasHyperlink)
        assertTrue(row0.hasGrapheme)
        assertEquals(1, row0.semanticPrompt)
        assertTrue(frame.rowByViewportY(0)!!.isWrapContinuation)
        assertNull(frame.rowByAbsoluteRow(34))
        assertNull(frame.rowByAbsoluteRow(38))

        // Cell 0 ('A')
        assertEquals(0xFF123456.toInt(), row0.fgArgb(0))
        assertEquals(0xFFABCDEF.toInt(), row0.bgArgb(0))
        assertEquals(0xFFFF0080.toInt(), row0.ulArgb(0))
        assertTrue(row0.isBold(0))
        assertTrue(row0.isItalic(0))
        assertTrue(row0.isStrikethrough(0))
        assertTrue(row0.isOverline(0))
        assertEquals(TerminalUnderlineStyle.CURLY, row0.underlineStyle(0))
        assertEquals('A'.code, row0.codepoint(0))
        assertEquals("A", row0.cellText(0))
        assertEquals(1, row0.hyperlinkId(0))
        assertEquals("https://eta.dev/docs", frame.hyperlinkUri(row0.hyperlinkId(0)))

        // Cell 1..2 ('中' + SPACER_TAIL)
        assertEquals(TerminalCellWide.WIDE, row0.wide(1))
        assertEquals(2, row0.cellSpan(1))
        assertEquals("中", row0.cellText(1))
        assertEquals(TerminalCellWide.SPACER_TAIL, row0.wide(2))
        assertTrue(row0.isSpacer(2))
        assertEquals("", row0.cellText(2))

        // Cell 3 (combining grapheme)
        assertTrue(row0.isGrapheme(3))
        assertTrue(row0.isFaint(3))
        assertTrue(row0.isInverse(3))
        assertEquals(TerminalUnderlineStyle.DOTTED, row0.underlineStyle(3))
        assertEquals("e\u0301", row0.cellText(3))

        // Cell 4..5 (ZWJ emoji + hyperlink #2)
        assertTrue(row0.isGrapheme(4))
        assertEquals(2, row0.cellSpan(4))
        assertEquals("👨\u200D👩\u200D👧\u200D👦", row0.cellText(4))
        assertEquals("https://example.org/link", frame.hyperlinkUri(row0.hyperlinkId(4)))

        // Cell 6 (invisible + dashed underline) & Cell 9 (SPACER_HEAD)
        assertTrue(row0.isInvisible(6))
        assertEquals(TerminalUnderlineStyle.DASHED, row0.underlineStyle(6))
        assertEquals(TerminalCellWide.SPACER_HEAD, row0.wide(9))
        assertTrue(row0.isSpacerHead(9))
        assertEquals("", row0.cellText(9))
        assertNull(frame.hyperlinkUri(0))
        assertNull(frame.hyperlinkUri(99))
    }

    @Test
    fun decodesAllFourDecscusrCursorStyles() {
        val expected = listOf(
            0 to TerminalCursorStyle.BAR,
            1 to TerminalCursorStyle.BLOCK,
            2 to TerminalCursorStyle.UNDERLINE,
            3 to TerminalCursorStyle.HOLLOW,
            99 to TerminalCursorStyle.BLOCK,
        )
        for ((code, style) in expected) {
            val frame = GhosttyFrameDecoder.decode(buildBundle(cols = 4, viewportRows = 1, cursorStyle = code))!!
            assertEquals(style, frame.cursorStyle)
        }
    }

    @Test
    fun preservesRowContentRevisionForUnchangedRowsOnPartialUpdate() {
        val allocator = RowRevisionAllocator()
        val rowIds = longArrayOf(10L, 1L, 20L, 2L)
        val rowMetaFull = intArrayOf(
            GhosttyVtConstants.ROW_FLAG_DIRTY, 0,
            GhosttyVtConstants.ROW_FLAG_DIRTY, 1,
        )
        val first = GhosttyFrameDecoder.decode(
            bundle = buildBundle(
                cols = 4,
                viewportRows = 2,
                dirty = GhosttyVtConstants.DIRTY_FULL,
                rowIds = rowIds,
                rowMeta = rowMetaFull,
                generation = 1,
            ),
            previousFrame = null,
            revisionAllocator = allocator,
        )!!

        // Row 0 clean, Row 1 dirty in PARTIAL update
        val rowMetaPartial = intArrayOf(
            0, 0,
            GhosttyVtConstants.ROW_FLAG_DIRTY, 1,
        )
        val second = GhosttyFrameDecoder.decode(
            bundle = buildBundle(
                cols = 4,
                viewportRows = 2,
                dirty = GhosttyVtConstants.DIRTY_PARTIAL,
                rowIds = rowIds,
                rowMeta = rowMetaPartial,
                generation = 2,
            ),
            previousFrame = first,
            revisionAllocator = allocator,
        )!!

        assertEquals(first.rows[0].contentRevision, second.rows[0].contentRevision)
        assertNotEquals(first.rows[1].contentRevision, second.rows[1].contentRevision)
    }

    @Test
    fun safelyRejectsNullOrMalformedBundlesWithoutThrowing() {
        assertNull(GhosttyFrameDecoder.decode(null))
        assertNull(GhosttyFrameDecoder.decode(emptyArray()))
        assertNull(GhosttyFrameDecoder.decode(arrayOf("wrong", 1, 2, 3, 4, 5, 6)))

        // Meta too short
        val shortMeta = buildBundle(cols = 4, viewportRows = 1)
        shortMeta[0] = IntArray(10)
        assertNull(GhosttyFrameDecoder.decode(shortMeta))

        // Cells array truncated
        val truncatedCells = buildBundle(cols = 4, viewportRows = 2)
        truncatedCells[3] = IntArray(6)
        assertNull(GhosttyFrameDecoder.decode(truncatedCells))

        // Negative cols
        val negCols = buildBundle(cols = 4, viewportRows = 1)
        (negCols[0] as IntArray)[GhosttyVtConstants.META_COLS] = -1
        assertNull(GhosttyFrameDecoder.decode(negCols))

        // Out-of-bounds hyperlink offsets
        val badLinks = buildBundle(cols = 4, viewportRows = 1, hyperlinks = listOf("https://a.test"))
        badLinks[5] = intArrayOf(0, 9999)
        assertNull(GhosttyFrameDecoder.decode(badLinks))

        // Out-of-bounds grapheme byte offset degrades gracefully without throwing
        val badGraphemeCells = IntArray(4 * GhosttyVtConstants.CELL_STRIDE)
        putCell(
            cells = badGraphemeCells,
            cols = 4,
            row = 0,
            col = 0,
            attr = GhosttyVtConstants.CELL_HAS_TEXT or GhosttyVtConstants.CELL_GRAPHEME,
            glyph = 100,
            glyphLen = 50,
        )
        val badGrapheme = buildBundle(
            cols = 4,
            viewportRows = 1,
            cells = badGraphemeCells,
            textUtf8 = "abc".toByteArray(),
        )
        val decoded = GhosttyFrameDecoder.decode(badGrapheme)!!
        assertEquals("", decoded.rows[0].cellText(0))

        // Zero captured rows valid empty frame
        val emptyFrame = GhosttyFrameDecoder.decode(
            buildBundle(cols = 80, viewportRows = 24, capturedRows = 0, totalRows = 0),
        )!!
        assertTrue(emptyFrame.rows.isEmpty())
    }
}
