package io.github.mangi.eta.ui.screens.terminal

import io.github.mangi.eta.agent.terminal.SgrStyle
import io.github.mangi.eta.agent.terminal.TerminalMouseAction
import io.github.mangi.eta.agent.terminal.TerminalMouseButton
import io.github.mangi.eta.agent.terminal.TerminalModifiers
import io.github.mangi.eta.agent.terminal.TerminalScreenBuffer
import io.github.mangi.eta.agent.terminal.extractSelectionText
import io.github.mangi.eta.ui.state.ConsoleStore
import io.github.mangi.eta.ui.state.encodeConsoleMouseEvent
import io.github.mangi.eta.ui.state.snapshotConsoleFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConsoleCanvasLogicTest {

    private fun bufferLines(cols: Int, rows: Int, input: String, scrollback: Int = 500): List<TerminalScreenBuffer.RenderLine> {
        val buf = TerminalScreenBuffer(cols, rows, maxScrollback = scrollback)
        buf.process(input)
        return buf.renderLines()
    }

    // --- 字号缩放与网格尺寸 ---

    @Test
    fun fontSizeClampingAndZoomScalingStayWithinRange() {
        assertEquals(10f, clampConsoleFontSizeSp(4f), 0.001f)
        assertEquals(24f, clampConsoleFontSizeSp(40f), 0.001f)
        assertEquals(10f, clampConsoleFontSizeSp(Float.NaN), 0.001f)
        assertEquals(10f, clampConsoleFontSizeSp(Float.POSITIVE_INFINITY), 0.001f)
        assertEquals(15.5f, clampConsoleFontSizeSp(15.5f), 0.001f)

        // 按 0.25sp 步进量化并钳位。
        assertEquals(16.25f, scaleConsoleFontSizeSp(baseSp = 13f, zoomFactor = 1.25f), 0.001f)
        assertEquals(24f, scaleConsoleFontSizeSp(baseSp = 20f, zoomFactor = 2.0f), 0.001f)
        assertEquals(10f, scaleConsoleFontSizeSp(baseSp = 12f, zoomFactor = 0.5f), 0.001f)
        assertEquals(14f, scaleConsoleFontSizeSp(baseSp = 14f, zoomFactor = Float.NaN), 0.001f)
        assertEquals(14f, scaleConsoleFontSizeSp(baseSp = 14f, zoomFactor = -1f), 0.001f)
    }

    @Test
    fun computeGridSizeAccountsForHorizontalPaddingAndBounds() {
        val size = computeConsoleGridSize(
            viewportWidthPx = 420f,
            viewportHeightPx = 600f,
            horizontalPaddingPx = 10f,
            cellWidthPx = 10f,
            cellHeightPx = 20f,
        )
        assertEquals(ConsoleGridSize(cols = 40, rows = 30), size)
        assertEquals(ConsoleGridSize(0, 0), computeConsoleGridSize(0f, 600f, 10f, 10f, 20f))
        assertEquals(ConsoleGridSize(0, 30), computeConsoleGridSize(10f, 600f, 10f, 10f, 20f))
    }

    // --- 坐标 <-> 行列映射与可视切片 ---

    @Test
    fun visibleRowRangeSlicesOnlyViewportLines() {
        assertEquals(IntRange.EMPTY, visibleRowRange(0, 0f, 500f, 20f))
        assertEquals(0..24, visibleRowRange(100, scrollOffsetPx = 0f, viewportHeightPx = 500f, cellHeightPx = 20f))
        assertEquals(0..25, visibleRowRange(100, scrollOffsetPx = 5f, viewportHeightPx = 500f, cellHeightPx = 20f))
        assertEquals(75..99, visibleRowRange(100, scrollOffsetPx = 1500f, viewportHeightPx = 500f, cellHeightPx = 20f))
        // 超大 3000+ 行历史只绘制视口切片。
        val slice = visibleRowRange(3024, scrollOffsetPx = 60_000f, viewportHeightPx = 480f, cellHeightPx = 20f)
        assertEquals(3000..3023, slice)
    }

    @Test
    fun pixelToDocumentCellAndCellTopLeftRoundTrip() {
        val lines = bufferLines(cols = 20, rows = 10, input = "0123456789\r\nabcdefghij")
        val viewport = ConsoleViewportMetrics(
            viewportWidthPx = 216f,
            viewportHeightPx = 200f,
            horizontalPaddingPx = 8f,
            cellWidthPx = 10f,
            cellHeightPx = 20f,
        )
        val scrollOffset = 40f // 滚过 2 行
        val (x, y) = cellTopLeftPx(row = 5, col = 7, scrollOffsetPx = scrollOffset, viewport = viewport)
        assertEquals(78f, x, 0.001f)
        assertEquals(60f, y, 0.001f)

        val mapped = pixelToDocumentCell(x + 3f, y + 10f, scrollOffset, viewport, lines)
        assertEquals(ConsoleCellPos(row = 5, col = 7), mapped)

        // 越界像素钳位到合法单元格范围。
        assertEquals(ConsoleCellPos(row = 0, col = 0), pixelToDocumentCell(-50f, -100f, 0f, viewport, lines))
        assertEquals(ConsoleCellPos(row = 9, col = 19), pixelToDocumentCell(999f, 999f, 0f, viewport, lines))
        assertNull(pixelToDocumentCell(10f, 10f, 0f, viewport, emptyList()))
    }

    @Test
    fun pixelToScreenCoords1BasedMapsRelativeToActiveScreen() {
        val viewport = ConsoleViewportMetrics(
            viewportWidthPx = 816f,
            viewportHeightPx = 480f,
            horizontalPaddingPx = 8f,
            cellWidthPx = 10f,
            cellHeightPx = 20f,
        )
        // 历史 76 行 + 当前屏 24 行 = 总 100 行，滚到底部时 scrollOffset = 76 * 20 = 1520
        val scrollAtBottom = 76 * 20f
        assertEquals(
            1 to 1,
            pixelToScreenCoords1Based(8f, 0f, scrollAtBottom, viewport, totalLines = 100, screenRows = 24, screenCols = 80),
        )
        assertEquals(
            12 to 6,
            pixelToScreenCoords1Based(8f + 115f, 105f, scrollAtBottom, viewport, totalLines = 100, screenRows = 24, screenCols = 80),
        )
        assertEquals(
            80 to 24,
            pixelToScreenCoords1Based(9999f, 9999f, scrollAtBottom, viewport, totalLines = 100, screenRows = 24, screenCols = 80),
        )
    }

    // --- 滚动与确定性跟底状态 ---

    @Test
    fun deterministicScrollFollowStaysAnchoredAndDetachesOnScrollUp() {
        var state = reconcileConsoleScrollAfterLayout(
            current = ConsoleScrollSnapshot(),
            newLineCount = 50,
            newCellHeightPx = 20f,
            newViewportHeightPx = 400f,
        )
        assertEquals(600f, state.maxScrollOffsetPx, 0.001f)
        assertEquals(600f, state.scrollOffsetPx, 0.001f)
        assertTrue(state.keepBottomAnchored)
        assertTrue(state.isAtBottom)
        assertFalse(state.showScrollToBottom)

        // 新输出到达：跟底状态自动贴紧新底部。
        state = reconcileConsoleScrollAfterLayout(state, newLineCount = 60, newCellHeightPx = 20f, newViewportHeightPx = 400f)
        assertEquals(800f, state.scrollOffsetPx, 0.001f)
        assertTrue(state.keepBottomAnchored)

        // 用户上滑离底：立即解除跟底并显示回底按钮。
        state = applyConsoleUserScrollDelta(state, deltaScrollOffsetPx = -120f)
        assertEquals(680f, state.scrollOffsetPx, 0.001f)
        assertFalse(state.keepBottomAnchored)
        assertFalse(state.isAtBottom)
        assertTrue(state.showScrollToBottom)

        // 离底时再来新输出：保持当前阅读位置不被拉回底部。
        state = reconcileConsoleScrollAfterLayout(state, newLineCount = 80, newCellHeightPx = 20f, newViewportHeightPx = 400f)
        assertEquals(680f, state.scrollOffsetPx, 0.001f)
        assertEquals(1200f, state.maxScrollOffsetPx, 0.001f)
        assertFalse(state.keepBottomAnchored)

        // 历史满 3000 行顶部裁切 5 行时，通过 anchorLineIndexDelta 补偿偏移保持阅读行静止。
        state = reconcileConsoleScrollAfterLayout(
            current = state,
            newLineCount = 80,
            newCellHeightPx = 20f,
            newViewportHeightPx = 400f,
            anchorLineIndexDelta = -5,
        )
        assertEquals(580f, state.scrollOffsetPx, 0.001f)
        assertFalse(state.keepBottomAnchored)

        // 捏合缩放字号（行高 20 -> 30）时离底阅读按行比例保位（29 行 -> 29 * 30 = 870）。
        state = reconcileConsoleScrollAfterLayout(
            current = state,
            newLineCount = 80,
            newCellHeightPx = 30f,
            newViewportHeightPx = 400f,
            oldCellHeightPx = 20f,
        )
        assertEquals(870f, state.scrollOffsetPx, 0.001f)
        assertFalse(state.keepBottomAnchored)

        // 滑回底部后重新锚定；snapToBottom 也直接贴底。
        state = snapConsoleScrollToBottom(state)
        assertEquals(state.maxScrollOffsetPx, state.scrollOffsetPx, 0.001f)
        assertTrue(state.keepBottomAnchored)
        assertFalse(state.showScrollToBottom)
    }

    @Test
    fun verticalScrollModeRoutingAndStepAccumulation() {
        // 开启鼠标追踪：单指发滚轮，双指浏览本地 scrollback，离底时单指继续滑历史。
        assertEquals(
            ConsoleVerticalScrollMode.MOUSE_WHEEL,
            resolveVerticalScrollMode(
                mouseTrackingMode = TerminalScreenBuffer.MouseTrackingMode.NORMAL,
                alternateScreenActive = true,
                alternateScrollMode = false,
                hasLocalScrollback = true,
                atBottom = true,
                pointerCount = 1,
            ),
        )
        assertEquals(
            ConsoleVerticalScrollMode.LOCAL_SCROLLBACK,
            resolveVerticalScrollMode(
                mouseTrackingMode = TerminalScreenBuffer.MouseTrackingMode.BUTTON_MOTION,
                alternateScreenActive = true,
                alternateScrollMode = true,
                hasLocalScrollback = true,
                atBottom = true,
                pointerCount = 2,
            ),
        )
        assertEquals(
            ConsoleVerticalScrollMode.LOCAL_SCROLLBACK,
            resolveVerticalScrollMode(
                mouseTrackingMode = TerminalScreenBuffer.MouseTrackingMode.NORMAL,
                alternateScreenActive = false,
                alternateScrollMode = false,
                hasLocalScrollback = true,
                atBottom = false,
                pointerCount = 1,
            ),
        )
        assertEquals(
            ConsoleVerticalScrollMode.LOCAL_SCROLLBACK,
            resolveVerticalScrollMode(
                mouseTrackingMode = TerminalScreenBuffer.MouseTrackingMode.NORMAL,
                alternateScreenActive = true,
                alternateScrollMode = true,
                hasLocalScrollback = true,
                atBottom = true,
                pointerCount = 1,
                selectionActive = true,
            ),
        )

        // 备用屏：开启 alternateScrollMode 或无本地可滚历史时发方向键。
        assertEquals(
            ConsoleVerticalScrollMode.ALTERNATE_SCROLL_KEYS,
            resolveVerticalScrollMode(
                mouseTrackingMode = TerminalScreenBuffer.MouseTrackingMode.NONE,
                alternateScreenActive = true,
                alternateScrollMode = true,
                hasLocalScrollback = true,
                atBottom = true,
            ),
        )
        assertEquals(
            ConsoleVerticalScrollMode.ALTERNATE_SCROLL_KEYS,
            resolveVerticalScrollMode(
                mouseTrackingMode = TerminalScreenBuffer.MouseTrackingMode.NONE,
                alternateScreenActive = true,
                alternateScrollMode = false,
                hasLocalScrollback = false,
                atBottom = true,
            ),
        )
        assertEquals(
            ConsoleVerticalScrollMode.LOCAL_SCROLLBACK,
            resolveVerticalScrollMode(
                mouseTrackingMode = TerminalScreenBuffer.MouseTrackingMode.NONE,
                alternateScreenActive = false,
                alternateScrollMode = true,
                hasLocalScrollback = true,
                atBottom = true,
            ),
        )

        // 步进累计与余量传递。
        val step1 = accumulateScrollSteps(accumulatorPx = 0f, deltaYPx = 12f, stepHeightPx = 20f)
        assertEquals(0, step1.steps)
        assertEquals(12f, step1.remainderPx, 0.001f)
        val step2 = accumulateScrollSteps(accumulatorPx = step1.remainderPx, deltaYPx = 35f, stepHeightPx = 20f)
        assertEquals(2, step2.steps)
        assertEquals(7f, step2.remainderPx, 0.001f)
        val stepDown = accumulateScrollSteps(accumulatorPx = 0f, deltaYPx = -45f, stepHeightPx = 20f)
        assertEquals(-2, stepDown.steps)
        assertEquals(-5f, stepDown.remainderPx, 0.001f)
    }

    // --- 选区归一化、手柄拖拽、宽字符对齐、链接识别与悬浮条定位 ---

    @Test
    fun selectionNormalizationAndHandleCrossingWithWideChars() {
        val lines = bufferLines(cols = 20, rows = 3, input = "hello 世界 test\r\nsecond line")

        // 长按中文词段与宽字符边界对齐。
        val cjkSel = createWordSelectionAt(lines, ConsoleCellPos(row = 0, col = 7))!! // '世' 的 continuation 列
        assertEquals(ConsoleCellPos(0, 6), cjkSel.start)
        assertEquals(ConsoleCellPos(0, 9), cjkSel.end)
        assertEquals("世界", extractSelectionText(lines, cjkSel.start.row, cjkSel.start.col, cjkSel.end.row, cjkSel.end.col))

        // 把结束手柄拖到起始手柄之前：自动归一化并切换活跃手柄为 START。
        val crossed = updateSelectionByHandleDrag(
            current = cjkSel,
            draggingHandle = ConsoleSelectionHandle.END,
            targetPos = ConsoleCellPos(row = 0, col = 1),
            lines = lines,
        )
        assertEquals(ConsoleSelectionHandle.START, crossed.activeHandle)
        assertEquals(ConsoleCellPos(0, 1), crossed.selection.start)
        assertEquals(ConsoleCellPos(0, 7), crossed.selection.end) // '世' 的 lead(6) 自动扩到 continuation(7)

        // 把起始手柄拖到第二行越过结束手柄：自动切换为 END。
        val crossedDown = updateSelectionByHandleDrag(
            current = crossed.selection,
            draggingHandle = ConsoleSelectionHandle.START,
            targetPos = ConsoleCellPos(row = 1, col = 5),
            lines = lines,
        )
        assertEquals(ConsoleSelectionHandle.END, crossedDown.activeHandle)
        assertEquals(ConsoleCellPos(0, 6), crossedDown.selection.start)
        assertEquals(ConsoleCellPos(1, 5), crossedDown.selection.end)

        // 全选覆盖全部非空内容，跳过尾部空行。
        val selectAll = createSelectAllSelection(lines)!!
        assertEquals(ConsoleCellPos(0, 0), selectAll.start)
        assertEquals(ConsoleCellPos(1, 10), selectAll.end)
        assertEquals(
            "hello 世界 test\nsecond line",
            extractSelectionText(lines, selectAll.start.row, selectAll.start.col, selectAll.end.row, selectAll.end.col),
        )
    }

    @Test
    fun linkSanitizationAndSelectionLinkDetectionAllowOnlyHttpSchemes() {
        assertEquals("https://example.com/a", sanitizeHttpUrl("  https://example.com/a "))
        assertEquals("http://localhost:8080", sanitizeHttpUrl("http://localhost:8080"))
        assertNull(sanitizeHttpUrl("javascript:alert(1)"))
        assertNull(sanitizeHttpUrl("file:///etc/passwd"))
        assertNull(sanitizeHttpUrl("intent://foo#Intent;end"))
        assertNull(sanitizeHttpUrl("https://"))
        assertNull(sanitizeHttpUrl("https://bad\nurl"))

        // OSC 8 合法链接与危险协议链接。
        val lines = bufferLines(
            cols = 40,
            rows = 3,
            input = "\u001B]8;;https://eta.dev/docs\u0007Docs\u001B]8;;\u0007 " +
                "\u001B]8;;javascript:alert(1)\u0007Bad\u001B]8;;\u0007\r\n" +
                "visit http://example.org/test.",
        )
        val osc8Sel = createWordSelectionAt(lines, ConsoleCellPos(0, 1))!!
        assertEquals("https://eta.dev/docs", resolveSelectionLink(lines, osc8Sel))

        val badSel = createWordSelectionAt(lines, ConsoleCellPos(0, 6))!!
        assertNull(resolveSelectionLink(lines, badSel))

        val plainUrlSel = createWordSelectionAt(lines, ConsoleCellPos(1, 10))!!
        assertEquals("http://example.org/test", resolveSelectionLink(lines, plainUrlSel))

        // 软换行折断的长 URL 被选区拼接后仍可识别。
        val wrappedLines = bufferLines(cols = 15, rows = 3, input = "https://example.com/path")
        val wrappedSel = ConsoleSelection(ConsoleCellPos(0, 0), ConsoleCellPos(1, 8))
        assertEquals("https://example.com/path", resolveSelectionLink(wrappedLines, wrappedSel))
    }

    @Test
    fun remapSelectionByLineIdsFollowsScrollbackTrimAndClearsWhenEvicted() {
        val buf = TerminalScreenBuffer(cols = 10, rows = 2, maxScrollback = 3)
        buf.process("L0\r\nL1\r\nL2\r\nL3")
        val before = buf.renderLines()
        val sel = ConsoleSelection(ConsoleCellPos(1, 0), ConsoleCellPos(2, 1))
        val idStart = before[1].id
        val idEnd = before[2].id

        buf.process("\r\nL4\r\nL5")
        val afterTrim = buf.renderLines()
        val remapped = remapSelectionByLineIds(sel, idStart, idEnd, afterTrim)!!
        assertEquals("L1\nL2", extractSelectionText(afterTrim, remapped.start.row, remapped.start.col, remapped.end.row, remapped.end.col))

        // 继续刷屏直至选中行被淘汰出历史，应安全返回 null。
        buf.process("\r\nL6\r\nL7\r\nL8\r\nL9")
        assertNull(remapSelectionByLineIds(remapped, idStart, idEnd, buf.renderLines()))
    }

    @Test
    fun edgeAutoScrollAndActionBarSafePlacement() {
        assertEquals(0f, computeEdgeAutoScrollSpeedPxPerSec(200f, 500f, 50f, 400f), 0.001f)
        assertEquals(-400f, computeEdgeAutoScrollSpeedPxPerSec(0f, 500f, 50f, 400f), 0.001f)
        assertEquals(-200f, computeEdgeAutoScrollSpeedPxPerSec(25f, 500f, 50f, 400f), 0.001f)
        assertEquals(400f, computeEdgeAutoScrollSpeedPxPerSec(500f, 500f, 50f, 400f), 0.001f)

        val safe = ConsoleRectF(left = 16f, top = 80f, right = 384f, bottom = 720f)
        // 空间充足时优先在选区上方居中。
        val above = computeActionBarPlacement(
            selectionTopPx = 300f,
            selectionBottomPx = 330f,
            selectionCenterXPx = 200f,
            barWidthPx = 220f,
            barHeightPx = 44f,
            safeBounds = safe,
            gapPx = 10f,
            handleAllowancePx = 20f,
        )
        assertEquals(90, above.x)
        assertEquals(246, above.y)

        // 选区贴近顶部安全区时自动翻转到选区+手柄下方。
        val below = computeActionBarPlacement(
            selectionTopPx = 90f,
            selectionBottomPx = 120f,
            selectionCenterXPx = 20f,
            barWidthPx = 220f,
            barHeightPx = 44f,
            safeBounds = safe,
            gapPx = 10f,
            handleAllowancePx = 20f,
        )
        assertEquals(16, below.x) // 水平钳位到左安全边界
        assertEquals(150, below.y)
    }

    // --- 同行样式分段合并与 OSC 8 超链接跨度 ---

    @Test
    fun buildLineTextRunsMergesSameStyleAsciiAndSplitsWideBoxAndCursorCells() {
        val lines = bufferLines(
            cols = 30,
            rows = 2,
            input = "  hello world\u001B[1;32mOK\u001B[0m中文─│",
        )
        val cells = lines[0].cells
        val runs = buildLineTextRuns(cells, blockCursorCol = 4) // 落在 'l'（col 4）

        // 前导 2 个空白裁剪；col 2..3 ("he") 合并；col 4 ('l') 独立方块光标；col 5..12 ("lo world") 合并；
        // col 13..14 ("OK") 粗体绿合并；col 15..16 ('中')、col 17..18 ('文')、col 19 ('─')、col 20 ('│') 均不合并。
        assertEquals(8, runs.size)
        assertEquals(ConsoleTextRun(2, 2, "he", SgrStyle.PLAIN, mergeableAscii = true), runs[0])
        assertEquals(ConsoleTextRun(4, 1, "l", SgrStyle.PLAIN, mergeableAscii = false), runs[1])
        assertEquals(ConsoleTextRun(5, 8, "lo world", SgrStyle.PLAIN, mergeableAscii = true), runs[2])
        assertEquals(13, runs[3].startCol)
        assertEquals(2, runs[3].spanCols)
        assertEquals("OK", runs[3].text)
        assertTrue(runs[3].mergeableAscii)
        assertTrue(runs[3].style.bold)

        assertEquals(ConsoleTextRun(15, 2, "中", SgrStyle.PLAIN, mergeableAscii = false), runs[4])
        assertEquals(ConsoleTextRun(17, 2, "文", SgrStyle.PLAIN, mergeableAscii = false), runs[5])
        assertEquals(ConsoleTextRun(19, 1, "─", SgrStyle.PLAIN, mergeableAscii = false), runs[6])
        assertEquals(ConsoleTextRun(20, 1, "│", SgrStyle.PLAIN, mergeableAscii = false), runs[7])

        // 合并段宽度校验：等宽通过，比例偏差回退逐格。
        assertTrue(canDrawMergedRun(measuredWidthPx = 80.4f, spanCols = 8, cellWidthPx = 10f))
        assertFalse(canDrawMergedRun(measuredWidthPx = 74f, spanCols = 8, cellWidthPx = 10f))
        assertFalse(canDrawMergedRun(measuredWidthPx = 10f, spanCols = 1, cellWidthPx = 10f))
    }

    @Test
    fun buildHyperlinkSpansMergesAdjacentAndSkipsAlreadyUnderlinedCells() {
        val lines = bufferLines(
            cols = 30,
            rows = 1,
            input = "\u001B]8;;https://a.test\u0007link\u001B[4mUL\u001B[24m中\u001B]8;;\u0007",
        )
        val spans = buildHyperlinkSpans(lines[0].cells)
        assertEquals(2, spans.size)
        assertEquals(0, spans[0].startCol)
        assertEquals(4, spans[0].spanCols) // "link"
        // col 4..5 ("UL") 已有 SGR 下划线，跳过避免双重下划线；col 6..7 ('中' + continuation) 合并为 2 列。
        assertEquals(6, spans[1].startCol)
        assertEquals(2, spans[1].spanCols)
    }

    // --- ConsoleStore Wave 1 契约对接 ---

    @Test
    fun consoleStoreContractsScrollbackFrameSnapshotAndMouseEncoding() {
        assertEquals(3_000, ConsoleStore.SCROLLBACK_LINES)

        val buf = TerminalScreenBuffer(cols = 40, rows = 12, maxScrollback = ConsoleStore.SCROLLBACK_LINES)
        buf.process("\u001B[?1049h\u001B[?1002h\u001B[?1006h\u001B[?1007h\u001B[5 q")
        val frame = snapshotConsoleFrame(buf)
        assertEquals(TerminalScreenBuffer.CursorStyle.BAR, frame.cursorStyle)
        assertEquals(TerminalScreenBuffer.MouseTrackingMode.BUTTON_MOTION, frame.mouseTrackingMode)
        assertTrue(frame.sgrMouseMode)
        assertTrue(frame.alternateScreenActive)
        assertTrue(frame.alternateScrollMode)

        // NONE 模式下静默忽略鼠标事件；NORMAL 模式下不发送 DRAG。
        assertEquals(
            "",
            encodeConsoleMouseEvent(
                mode = TerminalScreenBuffer.MouseTrackingMode.NONE,
                sgrMouseMode = true,
                cols = 40,
                rows = 12,
                button = TerminalMouseButton.LEFT,
                action = TerminalMouseAction.PRESS,
                col1Based = 5,
                row1Based = 3,
            ),
        )
        assertEquals(
            "",
            encodeConsoleMouseEvent(
                mode = TerminalScreenBuffer.MouseTrackingMode.NORMAL,
                sgrMouseMode = true,
                cols = 40,
                rows = 12,
                button = TerminalMouseButton.LEFT,
                action = TerminalMouseAction.DRAG,
                col1Based = 5,
                row1Based = 3,
            ),
        )
        // BUTTON_MOTION + SGR 正确编码拖动并钳位越界坐标。
        assertEquals(
            "\u001B[<48;40;12M",
            encodeConsoleMouseEvent(
                mode = TerminalScreenBuffer.MouseTrackingMode.BUTTON_MOTION,
                sgrMouseMode = true,
                cols = 40,
                rows = 12,
                button = TerminalMouseButton.LEFT,
                action = TerminalMouseAction.DRAG,
                col1Based = 99,
                row1Based = 99,
                modifiers = TerminalModifiers(ctrl = true),
            ),
        )
        // X10 释放编码。
        assertEquals(
            "\u001B[M#!\"",
            encodeConsoleMouseEvent(
                mode = TerminalScreenBuffer.MouseTrackingMode.NORMAL,
                sgrMouseMode = false,
                cols = 40,
                rows = 12,
                button = TerminalMouseButton.LEFT,
                action = TerminalMouseAction.RELEASE,
                col1Based = 1,
                row1Based = 2,
            ),
        )
    }
}
