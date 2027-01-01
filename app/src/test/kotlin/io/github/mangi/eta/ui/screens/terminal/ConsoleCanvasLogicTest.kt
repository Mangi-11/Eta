package io.github.mangi.eta.ui.screens.terminal

import io.github.mangi.eta.agent.terminal.FallbackTerminalEngine
import io.github.mangi.eta.agent.terminal.GhosttyFrameDecoder
import io.github.mangi.eta.agent.terminal.GhosttyVtConstants
import io.github.mangi.eta.agent.terminal.TerminalCellWide
import io.github.mangi.eta.agent.terminal.TerminalCursorStyle
import io.github.mangi.eta.agent.terminal.TerminalFrame
import io.github.mangi.eta.agent.terminal.TerminalModifiers
import io.github.mangi.eta.agent.terminal.TerminalMouseAction
import io.github.mangi.eta.agent.terminal.TerminalMouseButton
import io.github.mangi.eta.agent.terminal.TerminalMouseTrackingMode
import io.github.mangi.eta.agent.terminal.TerminalUnderlineStyle
import io.github.mangi.eta.ui.state.ConsoleStore
import io.github.mangi.eta.ui.state.snapshotConsoleFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConsoleCanvasLogicTest {

    private fun engineWithInput(
        cols: Int,
        rows: Int,
        input: String,
        scrollback: Int = 500,
    ): FallbackTerminalEngine {
        val engine = FallbackTerminalEngine(cols, rows, maxScrollbackLines = scrollback)
        engine.write(input.toByteArray(Charsets.UTF_8))
        return engine
    }

    private fun frameOf(
        cols: Int,
        rows: Int,
        input: String,
        scrollback: Int = 500,
        overscan: Int = 64,
    ): Pair<FallbackTerminalEngine, TerminalFrame> {
        val engine = engineWithInput(cols, rows, input, scrollback)
        val frame = engine.snapshotFrame(overscanAbove = overscan, overscanBelow = overscan, onlyIfDirty = false)!!
        return engine to frame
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

    @Test
    fun computeImeTargetViewportHeightPxPredictsConstantHeightAcrossImeAnimation() {
        // 键盘弹出全过程（imeBottom: 0 -> 400 -> 900, imeTarget = 900, nav = 56）预测目标高度保持恒定。
        assertEquals(
            1102f,
            computeImeTargetViewportHeightPx(currentViewportHeightPx = 1946f, imeBottomPx = 0, imeTargetBottomPx = 900, navBottomPx = 56),
            0.001f,
        )
        assertEquals(
            1102f,
            computeImeTargetViewportHeightPx(currentViewportHeightPx = 1602f, imeBottomPx = 400, imeTargetBottomPx = 900, navBottomPx = 56),
            0.001f,
        )
        assertEquals(
            1102f,
            computeImeTargetViewportHeightPx(currentViewportHeightPx = 1102f, imeBottomPx = 900, imeTargetBottomPx = 900, navBottomPx = 56),
            0.001f,
        )

        // 键盘收起全过程（imeBottom: 900 -> 300 -> 0, imeTarget = 0, nav = 56）预测目标高度保持恒定。
        assertEquals(
            1946f,
            computeImeTargetViewportHeightPx(currentViewportHeightPx = 1102f, imeBottomPx = 900, imeTargetBottomPx = 0, navBottomPx = 56),
            0.001f,
        )
        assertEquals(
            1946f,
            computeImeTargetViewportHeightPx(currentViewportHeightPx = 1702f, imeBottomPx = 300, imeTargetBottomPx = 0, navBottomPx = 56),
            0.001f,
        )
        assertEquals(
            1946f,
            computeImeTargetViewportHeightPx(currentViewportHeightPx = 1946f, imeBottomPx = 0, imeTargetBottomPx = 0, navBottomPx = 56),
            0.001f,
        )

        // 非法或溢出输入安全归零。
        assertEquals(0f, computeImeTargetViewportHeightPx(0f, 0, 900, 56), 0.001f)
        assertEquals(0f, computeImeTargetViewportHeightPx(500f, 0, 900, 56), 0.001f)
    }

    // --- 坐标 <-> 行列映射与可视切片 ---

    @Test
    fun visibleRowRangeAndTargetViewportTopRowMapDeterministically() {
        assertEquals(IntRange.EMPTY, visibleRowRange(0, 0f, 500f, 20f))
        assertEquals(0..24, visibleRowRange(100, scrollOffsetPx = 0f, viewportHeightPx = 500f, cellHeightPx = 20f))
        assertEquals(0..25, visibleRowRange(100, scrollOffsetPx = 5f, viewportHeightPx = 500f, cellHeightPx = 20f))
        assertEquals(75..99, visibleRowRange(100, scrollOffsetPx = 1500f, viewportHeightPx = 500f, cellHeightPx = 20f))
        val slice = visibleRowRange(3024, scrollOffsetPx = 60_000f, viewportHeightPx = 480f, cellHeightPx = 20f)
        assertEquals(3000..3023, slice)

        assertEquals(0, computeTargetViewportTopRow(0f, 20f, 100))
        assertEquals(2, computeTargetViewportTopRow(59.9f, 20f, 100))
        assertEquals(100, computeTargetViewportTopRow(9999f, 20f, 100))
    }

    @Test
    fun effectiveScrollableRowCountSkipsTrailingBlankRowsDuringImeShrink() {
        // 仅有前 2 行内容、光标在行 1，视口临时从 26 行收缩到 12 行（键盘弹起动画中）：
        // 有效行数应只算到第 2 行，避免将提示符顶出屏幕上方显示空白。
        val (freshEngine, freshFrame) = frameOf(cols = 40, rows = 26, input = "line0\r\nprompt $ ")
        assertEquals(2, effectiveScrollableRowCount(freshFrame, viewportHeightPx = 12f * 20f, cellHeightPx = 20f))
        // 稳态高度下保持完整 totalRows。
        assertEquals(26, effectiveScrollableRowCount(freshFrame, viewportHeightPx = 26f * 20f, cellHeightPx = 20f))
        freshEngine.close()

        // 已有 16 行输出（超过收缩后的 12 行）：有效行数为 16，键盘越过第 16 行后自然平滑托起。
        val halfText = (1..15).joinToString("\r\n") { "row $it" } + "\r\nprompt $ "
        val (halfEngine, halfFrame) = frameOf(cols = 40, rows = 26, input = halfText)
        assertEquals(16, effectiveScrollableRowCount(halfFrame, viewportHeightPx = 12f * 20f, cellHeightPx = 20f))
        halfEngine.close()

        // 备用屏全屏 TUI 在视口临时收缩时保持顶对齐（不触发底部锚定滚屏，防止顶栏被顶出屏幕），稳态下保留完整视口行数。
        val (altEngine, altFrame) = frameOf(cols = 40, rows = 26, input = "\u001B[?1049hhello")
        assertEquals(12, effectiveScrollableRowCount(altFrame, viewportHeightPx = 12f * 20f, cellHeightPx = 20f))
        assertEquals(26, effectiveScrollableRowCount(altFrame, viewportHeightPx = 26f * 20f, cellHeightPx = 20f))
        altEngine.close()
    }

    @Test
    fun pixelToDocumentCellAndCellTopLeftRoundTrip() {
        val (engine, frame) = frameOf(cols = 20, rows = 10, input = "0123456789\r\nabcdefghij")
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

        val mapped = pixelToDocumentCell(x + 3f, y + 10f, scrollOffset, viewport, frame)
        assertEquals(ConsoleCellPos(row = 5, col = 7), mapped)

        // 越界像素钳位到合法单元格范围。
        assertEquals(ConsoleCellPos(row = 0, col = 0), pixelToDocumentCell(-50f, -100f, 0f, viewport, frame))
        assertEquals(ConsoleCellPos(row = 9, col = 19), pixelToDocumentCell(999f, 999f, 0f, viewport, frame))
        assertNull(pixelToDocumentCell(10f, 10f, 0f, viewport, TerminalFrame.EMPTY))
        engine.close()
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

    @Test
    fun computeMousePixelGeometryIncludesPaddingSoRightAndBottomEdgeClicksAreNotDropped() {
        // 80 列 * 10px = 800px，左右各 8px padding，画布宽 816px、高 495px（24 行 * 20px = 480px，顶部或底部留白 15px）
        val viewport = ConsoleViewportMetrics(
            viewportWidthPx = 816f,
            viewportHeightPx = 495f,
            horizontalPaddingPx = 8f,
            cellWidthPx = 10f,
            cellHeightPx = 20f,
        )
        // 无滚动历史时 activeTopPx = 0，padT = 0；screenWidthPx 覆盖 padL + cols * cellW = 808 且保留画布全宽 816
        val geomAtTop = computeMousePixelGeometry(
            viewport = viewport,
            cols = 80,
            screenRows = 24,
            totalRows = 24,
            scrollOffsetPx = 0f,
        )
        assertEquals(8, geomAtTop.paddingLeftPx)
        assertEquals(0, geomAtTop.paddingTopPx)
        assertEquals(816, geomAtTop.screenWidthPx)
        assertEquals(495, geomAtTop.screenHeightPx)
        assertTrue(8f + 79 * 10f + 5f <= geomAtTop.screenWidthPx) // 最右侧列点击不越界
        assertTrue(0f + 23 * 20f + 15f <= geomAtTop.screenHeightPx) // 最底部行点击不越界

        // 当有滚动历史且画布存在顶部偏移（padT > 0）时，screenHeightPx 至少覆盖 padT + screenRows * cellH
        val geomWithTopPad = computeMousePixelGeometry(
            viewport = viewport,
            cols = 80,
            screenRows = 24,
            totalRows = 30,
            scrollOffsetPx = 100f, // activeTopPx = (30 - 24) * 20 - 100 = 20px
        )
        assertEquals(20, geomWithTopPad.paddingTopPx)
        assertEquals(500, geomWithTopPad.screenHeightPx) // max(495, 20 + 480) = 500
        assertTrue(20f + 23 * 20f + 19f <= geomWithTopPad.screenHeightPx)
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

        state = reconcileConsoleScrollAfterLayout(state, newLineCount = 60, newCellHeightPx = 20f, newViewportHeightPx = 400f)
        assertEquals(800f, state.scrollOffsetPx, 0.001f)
        assertTrue(state.keepBottomAnchored)

        state = applyConsoleUserScrollDelta(state, deltaScrollOffsetPx = -120f)
        assertEquals(680f, state.scrollOffsetPx, 0.001f)
        assertFalse(state.keepBottomAnchored)
        assertFalse(state.isAtBottom)
        assertTrue(state.showScrollToBottom)

        state = reconcileConsoleScrollAfterLayout(state, newLineCount = 80, newCellHeightPx = 20f, newViewportHeightPx = 400f)
        assertEquals(680f, state.scrollOffsetPx, 0.001f)
        assertEquals(1200f, state.maxScrollOffsetPx, 0.001f)
        assertFalse(state.keepBottomAnchored)

        state = reconcileConsoleScrollAfterLayout(
            current = state,
            newLineCount = 80,
            newCellHeightPx = 20f,
            newViewportHeightPx = 400f,
            anchorLineIndexDelta = -5,
        )
        assertEquals(580f, state.scrollOffsetPx, 0.001f)
        assertFalse(state.keepBottomAnchored)

        state = reconcileConsoleScrollAfterLayout(
            current = state,
            newLineCount = 80,
            newCellHeightPx = 30f,
            newViewportHeightPx = 400f,
            oldCellHeightPx = 20f,
        )
        assertEquals(870f, state.scrollOffsetPx, 0.001f)
        assertFalse(state.keepBottomAnchored)

        state = snapConsoleScrollToBottom(state)
        assertEquals(state.maxScrollOffsetPx, state.scrollOffsetPx, 0.001f)
        assertTrue(state.keepBottomAnchored)
        assertFalse(state.showScrollToBottom)
    }

    @Test
    fun verticalScrollModeRoutingAndStepAccumulation() {
        assertEquals(
            ConsoleVerticalScrollMode.MOUSE_WHEEL,
            resolveVerticalScrollMode(
                mouseTrackingMode = TerminalMouseTrackingMode.NORMAL,
                alternateScreenActive = true,
                alternateScrollMode = false,
                hasLocalScrollback = true,
                atBottom = true,
                pointerCount = 1,
            ),
        )
        assertEquals(
            ConsoleVerticalScrollMode.MOUSE_WHEEL,
            resolveVerticalScrollMode(
                mouseTrackingMode = TerminalMouseTrackingMode.X10,
                alternateScreenActive = false,
                alternateScrollMode = false,
                hasLocalScrollback = true,
                atBottom = true,
                pointerCount = 1,
            ),
        )
        assertEquals(
            ConsoleVerticalScrollMode.LOCAL_SCROLLBACK,
            resolveVerticalScrollMode(
                mouseTrackingMode = TerminalMouseTrackingMode.BUTTON_MOTION,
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
                mouseTrackingMode = TerminalMouseTrackingMode.NORMAL,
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
                mouseTrackingMode = TerminalMouseTrackingMode.NORMAL,
                alternateScreenActive = true,
                alternateScrollMode = true,
                hasLocalScrollback = true,
                atBottom = true,
                pointerCount = 1,
                selectionActive = true,
            ),
        )
        assertEquals(
            ConsoleVerticalScrollMode.ALTERNATE_SCROLL_KEYS,
            resolveVerticalScrollMode(
                mouseTrackingMode = TerminalMouseTrackingMode.NONE,
                alternateScreenActive = true,
                alternateScrollMode = true,
                hasLocalScrollback = true,
                atBottom = true,
            ),
        )
        assertEquals(
            ConsoleVerticalScrollMode.ALTERNATE_SCROLL_KEYS,
            resolveVerticalScrollMode(
                mouseTrackingMode = TerminalMouseTrackingMode.NONE,
                alternateScreenActive = true,
                alternateScrollMode = false,
                hasLocalScrollback = false,
                atBottom = true,
            ),
        )
        assertEquals(
            ConsoleVerticalScrollMode.LOCAL_SCROLLBACK,
            resolveVerticalScrollMode(
                mouseTrackingMode = TerminalMouseTrackingMode.NONE,
                alternateScreenActive = false,
                alternateScrollMode = true,
                hasLocalScrollback = true,
                atBottom = true,
            ),
        )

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
        val (engine, frame) = frameOf(cols = 20, rows = 3, input = "hello 世界 test\r\nsecond line")
        val extract: (Int, Int, Int, Int) -> String = { r0, c0, r1, c1 ->
            engine.extractSelectionText(GhosttyVtConstants.COORD_SCREEN, r0, c0, r1, c1)
        }

        // 长按中文词段与宽字符边界对齐。
        val cjkSel = createWordSelectionAt(frame, ConsoleCellPos(row = 0, col = 7))!! // '世' 的 SPACER_TAIL 列
        assertEquals(ConsoleCellPos(0, 6), cjkSel.start)
        assertEquals(ConsoleCellPos(0, 9), cjkSel.end)
        assertEquals("世界", extract(cjkSel.start.row, cjkSel.start.col, cjkSel.end.row, cjkSel.end.col))

        // 把结束手柄拖到起始手柄之前：自动归一化并切换活跃手柄为 START。
        val crossed = updateSelectionByHandleDrag(
            current = cjkSel,
            draggingHandle = ConsoleSelectionHandle.END,
            targetPos = ConsoleCellPos(row = 0, col = 1),
            frame = frame,
            extractText = extract,
        )
        assertEquals(ConsoleSelectionHandle.START, crossed.activeHandle)
        assertEquals(ConsoleCellPos(0, 1), crossed.selection.start)
        assertEquals(ConsoleCellPos(0, 7), crossed.selection.end)

        // 把起始手柄拖到第二行越过结束手柄：自动切换为 END。
        val crossedDown = updateSelectionByHandleDrag(
            current = crossed.selection,
            draggingHandle = ConsoleSelectionHandle.START,
            targetPos = ConsoleCellPos(row = 1, col = 5),
            frame = frame,
            extractText = extract,
        )
        assertEquals(ConsoleSelectionHandle.END, crossedDown.activeHandle)
        assertEquals(ConsoleCellPos(0, 6), crossedDown.selection.start)
        assertEquals(ConsoleCellPos(1, 5), crossedDown.selection.end)

        // 全选覆盖全部非空内容，跳过尾部空行。
        val selectAll = createSelectAllSelection(frame)!!
        assertEquals(ConsoleCellPos(0, 0), selectAll.start)
        assertEquals(ConsoleCellPos(1, 10), selectAll.end)
        assertEquals(
            "hello 世界 test\nsecond line",
            extract(selectAll.start.row, selectAll.start.col, selectAll.end.row, selectAll.end.col),
        )
        engine.close()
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

        val (engine, frame) = frameOf(
            cols = 40,
            rows = 3,
            input = "\u001B]8;;https://eta.dev/docs\u0007Docs\u001B]8;;\u0007 " +
                "\u001B]8;;javascript:alert(1)\u0007Bad\u001B]8;;\u0007\r\n" +
                "visit http://example.org/test.",
        )
        val extract: (Int, Int, Int, Int) -> String = { r0, c0, r1, c1 ->
            engine.extractSelectionText(GhosttyVtConstants.COORD_SCREEN, r0, c0, r1, c1)
        }
        val osc8Sel = createWordSelectionAt(frame, ConsoleCellPos(0, 1))!!
        assertEquals("https://eta.dev/docs", resolveSelectionLink(frame, osc8Sel, extract))

        val badSel = createWordSelectionAt(frame, ConsoleCellPos(0, 6))!!
        assertNull(resolveSelectionLink(frame, badSel, extract))

        val plainUrlSel = createWordSelectionAt(frame, ConsoleCellPos(1, 10))!!
        assertEquals("http://example.org/test", resolveSelectionLink(frame, plainUrlSel, extract))
        engine.close()

        // 软换行折断的长 URL 被选区拼接后仍可识别。
        val (wrappedEngine, wrappedFrame) = frameOf(cols = 15, rows = 3, input = "https://example.com/path")
        val wrappedSel = ConsoleSelection(ConsoleCellPos(0, 0), ConsoleCellPos(1, 8))
        assertEquals(
            "https://example.com/path",
            resolveSelectionLink(
                frame = wrappedFrame,
                selection = wrappedSel,
                extractText = { r0, c0, r1, c1 ->
                    wrappedEngine.extractSelectionText(GhosttyVtConstants.COORD_SCREEN, r0, c0, r1, c1)
                },
            ),
        )
        wrappedEngine.close()
    }

    @Test
    fun remapSelectionByRowIdsFollowsScrollbackTrimAndClearsWhenEvicted() {
        val engine = engineWithInput(cols = 10, rows = 2, input = "L0\r\nL1\r\nL2\r\nL3", scrollback = 3)
        val before = engine.snapshotFrame(overscanAbove = 10, overscanBelow = 10, onlyIfDirty = false)!!
        val sel = ConsoleSelection(ConsoleCellPos(1, 0), ConsoleCellPos(2, 1))
        val idStart = before.rowByAbsoluteRow(1)!!.rowId
        val idEnd = before.rowByAbsoluteRow(2)!!.rowId

        engine.write("\r\nL4\r\nL5".toByteArray())
        val afterTrim = engine.snapshotFrame(overscanAbove = 10, overscanBelow = 10, onlyIfDirty = false)!!
        val remapped = remapSelectionByRowIds(sel, idStart, idEnd, afterTrim)!!
        assertEquals(
            "L1\nL2",
            engine.extractSelectionText(
                GhosttyVtConstants.COORD_SCREEN,
                remapped.start.row,
                remapped.start.col,
                remapped.end.row,
                remapped.end.col,
            ),
        )

        engine.write("\r\nL6\r\nL7\r\nL8\r\nL9".toByteArray())
        val afterEvict = engine.snapshotFrame(overscanAbove = 10, overscanBelow = 10, onlyIfDirty = false)!!
        assertNull(remapSelectionByRowIds(remapped, idStart, idEnd, afterEvict))
        engine.close()
    }

    @Test
    fun edgeAutoScrollAndActionBarSafePlacement() {
        assertEquals(0f, computeEdgeAutoScrollSpeedPxPerSec(200f, 500f, 50f, 400f), 0.001f)
        assertEquals(-400f, computeEdgeAutoScrollSpeedPxPerSec(0f, 500f, 50f, 400f), 0.001f)
        assertEquals(-200f, computeEdgeAutoScrollSpeedPxPerSec(25f, 500f, 50f, 400f), 0.001f)
        assertEquals(400f, computeEdgeAutoScrollSpeedPxPerSec(500f, 500f, 50f, 400f), 0.001f)

        val safe = ConsoleRectF(left = 16f, top = 80f, right = 384f, bottom = 720f)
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
        assertEquals(16, below.x)
        assertEquals(150, below.y)
    }

    // --- 同行样式分段合并与 OSC 8 超链接跨度 ---

    @Test
    fun buildLineTextRunsMergesSameStyleAsciiAndSplitsWideBoxCursorAndCurlyUnderlineCells() {
        val (engine, frame) = frameOf(
            cols = 30,
            rows = 2,
            input = "  hello world\u001B[1;32mOK\u001B[0m中文─│",
        )
        val row = frame.rows[0]
        val runs = buildLineTextRuns(row, blockCursorCol = 4) // 落在 'l'（col 4）

        assertEquals(8, runs.size)
        assertEquals(ConsoleTextRun(2, 2, "he", TerminalCellStyleKey.PLAIN, mergeableAscii = true), runs[0])
        assertEquals(ConsoleTextRun(4, 1, "l", TerminalCellStyleKey.PLAIN, mergeableAscii = false), runs[1])
        assertEquals(ConsoleTextRun(5, 8, "lo world", TerminalCellStyleKey.PLAIN, mergeableAscii = true), runs[2])
        assertEquals(13, runs[3].startCol)
        assertEquals(2, runs[3].spanCols)
        assertEquals("OK", runs[3].text)
        assertTrue(runs[3].mergeableAscii)
        assertTrue(runs[3].style.isBold)

        assertEquals(ConsoleTextRun(15, 2, "中", TerminalCellStyleKey.PLAIN, mergeableAscii = false), runs[4])
        assertEquals(ConsoleTextRun(17, 2, "文", TerminalCellStyleKey.PLAIN, mergeableAscii = false), runs[5])
        assertEquals(ConsoleTextRun(19, 1, "─", TerminalCellStyleKey.PLAIN, mergeableAscii = false), runs[6])
        assertEquals(ConsoleTextRun(20, 1, "│", TerminalCellStyleKey.PLAIN, mergeableAscii = false), runs[7])

        assertTrue(canDrawMergedRun(measuredWidthPx = 80.4f, spanCols = 8, cellWidthPx = 10f))
        assertFalse(canDrawMergedRun(measuredWidthPx = 74f, spanCols = 8, cellWidthPx = 10f))
        assertFalse(canDrawMergedRun(measuredWidthPx = 10f, spanCols = 1, cellWidthPx = 10f))
        engine.close()
    }

    @Test
    fun buildLineTextRunsPreservesCurlyUnderlineColorInvisibleAndGraphemeCells() {
        val cols = 6
        val cells = IntArray(cols * GhosttyVtConstants.CELL_STRIDE)
        val zwj = "👨\u200D👩\u200D👧".toByteArray(Charsets.UTF_8)

        // col 0..1: 'E','R' with curly underline + custom red underline color
        for (c in 0..1) {
            val base = c * GhosttyVtConstants.CELL_STRIDE
            cells[base + 2] = 0xFFFF3344.toInt()
            cells[base + 3] = (TerminalUnderlineStyle.CURLY.code shl GhosttyVtConstants.CELL_UNDERLINE_SHIFT) or
                GhosttyVtConstants.CELL_HAS_TEXT
            cells[base + 4] = if (c == 0) 'E'.code else 'R'.code
        }
        // col 2: invisible 'X' with overline -> empty text but still emits run for overline
        val b2 = 2 * GhosttyVtConstants.CELL_STRIDE
        cells[b2 + 3] = GhosttyVtConstants.CELL_INVISIBLE or GhosttyVtConstants.CELL_OVERLINE or GhosttyVtConstants.CELL_HAS_TEXT
        cells[b2 + 4] = 'X'.code
        // col 3..4: ZWJ emoji + SPACER_TAIL
        val b3 = 3 * GhosttyVtConstants.CELL_STRIDE
        cells[b3 + 3] = (TerminalCellWide.WIDE.code shl GhosttyVtConstants.CELL_WIDE_SHIFT) or
            GhosttyVtConstants.CELL_HAS_TEXT or
            GhosttyVtConstants.CELL_GRAPHEME
        cells[b3 + 4] = 0
        cells[b3 + 5] = zwj.size
        val b4 = 4 * GhosttyVtConstants.CELL_STRIDE
        cells[b4 + 3] = (TerminalCellWide.SPACER_TAIL.code shl GhosttyVtConstants.CELL_WIDE_SHIFT)

        val meta = IntArray(GhosttyVtConstants.META_LEN)
        meta[GhosttyVtConstants.META_DIRTY] = GhosttyVtConstants.DIRTY_FULL
        meta[GhosttyVtConstants.META_COLS] = cols
        meta[GhosttyVtConstants.META_VIEWPORT_ROWS] = 1
        meta[GhosttyVtConstants.META_CAPTURED_ROWS] = 1
        meta[GhosttyVtConstants.META_TOTAL_ROWS] = 1
        meta[GhosttyVtConstants.META_TEXT_BYTES_LEN] = zwj.size
        val bundle = arrayOf<Any>(
            meta,
            longArrayOf(1L, 0L),
            intArrayOf(GhosttyVtConstants.ROW_FLAG_DIRTY or GhosttyVtConstants.ROW_FLAG_HAS_GRAPHEME, 0),
            cells,
            zwj,
            intArrayOf(0),
            ByteArray(0),
        )
        val decoded = GhosttyFrameDecoder.decode(bundle)!!
        val runs = buildLineTextRuns(decoded.rows[0])
        assertEquals(3, runs.size)
        assertEquals("ER", runs[0].text)
        assertEquals(TerminalUnderlineStyle.CURLY, runs[0].style.underlineStyle)
        assertEquals(0xFFFF3344.toInt(), runs[0].style.ulArgb)
        assertTrue(runs[0].mergeableAscii)

        assertEquals("", runs[1].text)
        assertTrue(runs[1].style.isInvisible)
        assertTrue(runs[1].style.isOverline)

        assertEquals("👨\u200D👩\u200D👧", runs[2].text)
        assertEquals(2, runs[2].spanCols)
        assertFalse(runs[2].mergeableAscii)
    }

    @Test
    fun buildHyperlinkSpansMergesAdjacentAndSkipsAlreadyUnderlinedCells() {
        val (engine, frame) = frameOf(
            cols = 30,
            rows = 1,
            input = "\u001B]8;;https://a.test\u0007link\u001B[4mUL\u001B[24m中\u001B]8;;\u0007",
        )
        val spans = buildHyperlinkSpans(frame.rows[0])
        assertEquals(2, spans.size)
        assertEquals(0, spans[0].startCol)
        assertEquals(4, spans[0].spanCols)
        assertEquals(6, spans[1].startCol)
        assertEquals(2, spans[1].spanCols)
        engine.close()
    }

    // --- ConsoleStore 与视口级引擎契约对接 ---

    @Test
    fun consoleStoreContractsViewportSnapshotAndMouseEncoding() {
        assertEquals(3_000, ConsoleStore.SCROLLBACK_LINES)

        val engine = FallbackTerminalEngine(cols = 40, rows = 12, maxScrollbackLines = ConsoleStore.SCROLLBACK_LINES)
        engine.write("\u001B[?1049h\u001B[?1002h\u001B[?1006h\u001B[?1007h\u001B[5 q".toByteArray())
        val frame = snapshotConsoleFrame(engine)!!
        assertEquals(TerminalCursorStyle.BAR, frame.cursorStyle)
        assertEquals(TerminalMouseTrackingMode.BUTTON_MOTION, frame.mouseTrackingMode)
        assertTrue(frame.sgrMouseMode)
        assertTrue(frame.alternateScreenActive)
        assertTrue(frame.alternateScrollMode)

        // BUTTON_MOTION + SGR 正确编码拖动并钳位越界坐标。
        assertEquals(
            "\u001B[<48;40;12M",
            engine.encodeMouseCell(
                button = TerminalMouseButton.LEFT,
                action = TerminalMouseAction.DRAG,
                col1Based = 99,
                row1Based = 99,
                modifiers = TerminalModifiers(ctrl = true),
            )?.decodeToString(),
        )

        // 切换 NORMAL + X10：忽略 DRAG，正确编码 RELEASE。
        engine.write("\u001B[?1002l\u001B[?1000h\u001B[?1006l".toByteArray())
        assertNull(
            engine.encodeMouseCell(
                button = TerminalMouseButton.LEFT,
                action = TerminalMouseAction.DRAG,
                col1Based = 5,
                row1Based = 3,
            ),
        )
        assertEquals(
            "\u001B[M#!\"",
            engine.encodeMouseCell(
                button = TerminalMouseButton.LEFT,
                action = TerminalMouseAction.RELEASE,
                col1Based = 1,
                row1Based = 2,
            )?.decodeToString(),
        )
        engine.close()
    }
}
