package io.github.mangi.eta.agent.terminal

import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalScreenBufferTest {

    @Test
    fun plainTextWritesFromHomeAndTracksCursor() {
        val buffer = TerminalScreenBuffer(cols = 10, rows = 3)
        buffer.process("hello")
        assertEquals("hello", buffer.dump()[0])
        assertEquals(0, buffer.cursorRow)
        assertEquals(5, buffer.cursorCol)
    }

    @Test
    fun deferredWrapMovesToNextLineOnOverflow() {
        val buffer = TerminalScreenBuffer(cols = 5, rows = 3)
        buffer.process("abcde")
        assertEquals(0, buffer.cursorRow)
        assertEquals(4, buffer.cursorCol)
        buffer.process("f")
        assertEquals(listOf("abcde", "f", ""), buffer.dump())
        assertEquals(1, buffer.cursorRow)
        assertEquals(1, buffer.cursorCol)
    }

    @Test
    fun linefeedAtBottomScrollsIntoScrollback() {
        val buffer = TerminalScreenBuffer(cols = 10, rows = 3)
        buffer.process("one\r\ntwo\r\nthree\r\nfour\r\nfive")
        assertEquals(listOf("three", "four", "five"), buffer.dump())
        val all = buffer.lines()
        assertEquals(5, all.size)
        assertEquals("one", all[0].snapshot().joinToString("") { it.text }.trimEnd())
        assertEquals("two", all[1].snapshot().joinToString("") { it.text }.trimEnd())
    }

    @Test
    fun carriageReturnAndLinefeedAreIndependent() {
        val buffer = TerminalScreenBuffer(cols = 10, rows = 3)
        buffer.process("ab\rcd")
        assertEquals("cd", buffer.dump()[0])
    }

    @Test
    fun cupPositionsCursor() {
        val buffer = TerminalScreenBuffer(cols = 10, rows = 5)
        buffer.process("\u001B[2;3HX")
        assertEquals("", buffer.dump()[0])
        assertEquals("  X", buffer.dump()[1])
    }

    @Test
    fun eraseInLineAndDisplay() {
        val buffer = TerminalScreenBuffer(cols = 10, rows = 3)
        buffer.process("aaaaaaaaaabbbbbbbbbbcccccccccc")
        buffer.process("\u001B[1;5H\u001B[K")
        assertEquals("aaaa", buffer.dump()[0])
        buffer.process("\u001B[2J")
        assertEquals(listOf("", "", ""), buffer.dump())
    }

    @Test
    fun sgrColorsAttachToCellsAndReset() {
        val buffer = TerminalScreenBuffer(cols = 10, rows = 3)
        buffer.process("\u001B[31mred\u001B[0mplain")
        val line = buffer.screenLine(0).snapshot()
        assertEquals(AnsiSgr.STANDARD[1], line[0].style.fg)
        assertEquals(AnsiSgr.STANDARD[1], line[2].style.fg)
        assertEquals(SgrStyle.PLAIN, line[3].style)
    }

    @Test
    fun eraseInheritsBackgroundColor() {
        val buffer = TerminalScreenBuffer(cols = 10, rows = 3)
        buffer.process("\u001B[41m\u001B[2J")
        val line = buffer.screenLine(0).snapshot()
        assertEquals(AnsiSgr.STANDARD[1], line[0].style.bg)
    }

    @Test
    fun altScreenSwitchesAndRestores() {
        val buffer = TerminalScreenBuffer(cols = 10, rows = 3)
        buffer.process("main")
        buffer.process("\u001B[?1049h")
        assertEquals(listOf("", "", ""), buffer.dump())
        buffer.process("alt")
        assertEquals("alt", buffer.dump()[0])
        buffer.process("\u001B[?1049l")
        assertEquals("main", buffer.dump()[0])
    }

    @Test
    fun scrollRegionScrollsOnlyInsideRegion() {
        val buffer = TerminalScreenBuffer(cols = 10, rows = 4)
        buffer.process("\u001B[2;3r")
        buffer.process("\u001B[1;1Hheader")
        buffer.process("\u001B[2;1Ha\r\nb\r\nc\r\nd")
        val dump = buffer.dump()
        assertEquals("header", dump[0])
        assertEquals("c", dump[1])
        assertEquals("d", dump[2])
    }

    @Test
    fun wideCharOccupiesTwoCells() {
        val buffer = TerminalScreenBuffer(cols = 10, rows = 3)
        buffer.process("中x")
        val line = buffer.screenLine(0).snapshot()
        assertEquals("中", line[0].text)
        assertTrue(line[1].continuation)
        assertEquals("x", line[2].text)
        assertEquals(3, buffer.cursorCol)
    }

    @Test
    fun cursorVisibilityToggles() {
        val buffer = TerminalScreenBuffer(cols = 10, rows = 3)
        buffer.process("\u001B[?25l")
        assertFalse(buffer.cursorVisible)
        buffer.process("\u001B[?25h")
        assertTrue(buffer.cursorVisible)
    }

    @Test
    fun deleteAndInsertCharsShiftLineContent() {
        val buffer = TerminalScreenBuffer(cols = 10, rows = 3)
        buffer.process("abcdef")
        buffer.process("\u001B[1;2H\u001B[2P")
        assertEquals("adef", buffer.dump()[0])
        buffer.process("\u001B[1;1H\u001B[2@")
        assertEquals("  adef", buffer.dump()[0])
    }

    @Test
    fun versionBumpsOnProcess() {
        val buffer = TerminalScreenBuffer(cols = 10, rows = 3)
        val before = buffer.version
        buffer.process("x")
        assertTrue(buffer.version > before)
    }

    @Test
    fun escapeSequenceSplitAcrossChunksIsResumed() {
        val buffer = TerminalScreenBuffer(cols = 10, rows = 3)
        buffer.process("ab\u001B[")
        buffer.process("2;3")
        buffer.process("HX")
        assertEquals(listOf("ab", "  X", ""), buffer.dump())
    }

    @Test
    fun utf8SplitAcrossChunksDecodesOnce() {
        val buffer = TerminalScreenBuffer(cols = 10, rows = 3)
        val bytes = "中文".toByteArray(Charsets.UTF_8)
        buffer.feed(bytes.copyOfRange(0, 2))
        buffer.feed(bytes.copyOfRange(2, 4))
        buffer.feed(bytes.copyOfRange(4, bytes.size))
        assertEquals("中文", buffer.dump()[0])
        assertEquals(4, buffer.cursorCol)
    }

    @Test
    fun prefixedCsiSequencesLeaveNoResidue() {
        val buffer = TerminalScreenBuffer(cols = 20, rows = 3)
        buffer.process("\u001B[>4;1m\u001B[>1u\u001B[<u\u001B[?u\u001B[ q\u001B[=0cok")
        assertEquals("ok", buffer.dump()[0])
    }

    @Test
    fun controlStringsAreSkippedAcrossChunks() {
        val buffer = TerminalScreenBuffer(cols = 20, rows = 3)
        buffer.process("a\u001B]0;window ti")
        buffer.process("tle\u0007b\u001BPq#0;2\u001B")
        buffer.process("\\c")
        assertEquals("abc", buffer.dump()[0])
    }

    @Test
    fun cursorPositionAndDeviceAttributesAreAnswered() {
        val buffer = TerminalScreenBuffer(cols = 20, rows = 5)
        buffer.process("\u001B[3;7H\u001B[6n\u001B[c\u001B[>c\u001B[5n\u001B[18t")
        assertEquals(
            "\u001B[3;7R\u001B[?62;22c\u001B[>1;10;0c\u001B[0n\u001B[8;5;20t",
            buffer.drainResponses(),
        )
        assertEquals(null, buffer.drainResponses())
    }

    @Test
    fun keyAndPasteModesAreTrackedAndReported() {
        val buffer = TerminalScreenBuffer(cols = 20, rows = 3)
        buffer.process("\u001B[?1;2004;2026h")
        assertTrue(buffer.applicationCursorKeys)
        assertTrue(buffer.bracketedPaste)
        assertTrue(buffer.synchronizedOutput)
        buffer.process("\u001B[?2026l\u001B[?2026\$p\u001B[?9999\$p")
        assertFalse(buffer.synchronizedOutput)
        assertEquals("\u001B[?2026;2\$y\u001B[?9999;0\$y", buffer.drainResponses())
    }

    @Test
    fun decSpecialGraphicsDrawsBoxCharacters() {
        val buffer = TerminalScreenBuffer(cols = 10, rows = 3)
        buffer.process("\u001B(0lqqk\u001B(Bx")
        assertEquals("┌──┐x", buffer.dump()[0])
    }

    @Test
    fun repeatRepeatsLastPrintedCharacter() {
        val buffer = TerminalScreenBuffer(cols = 10, rows = 3)
        buffer.process("-\u001B[4b")
        assertEquals("-----", buffer.dump()[0])
    }

    @Test
    fun combiningMarkJoinsPreviousCell() {
        val buffer = TerminalScreenBuffer(cols = 10, rows = 3)
        buffer.process("e\u0301x")
        assertEquals("e\u0301", buffer.screenLine(0).snapshot()[0].text)
        assertEquals(2, buffer.cursorCol)
    }

    @Test
    fun shrinkingDropsBlankRowsBeforeHistory() {
        val buffer = TerminalScreenBuffer(cols = 10, rows = 5)
        buffer.process("one\r\ntwo")
        buffer.resize(newCols = 10, newRows = 3)
        assertEquals(listOf("one", "two", ""), buffer.dump())
        assertEquals(1, buffer.cursorRow)
    }

    @Test
    fun shrinkThenGrowRestoresRowsFromHistory() {
        val buffer = TerminalScreenBuffer(cols = 10, rows = 4)
        buffer.process("a\r\nb\r\nc\r\nd")
        buffer.resize(newCols = 10, newRows = 2)
        assertEquals(listOf("c", "d"), buffer.dump())
        assertEquals(1, buffer.cursorRow)
        buffer.resize(newCols = 10, newRows = 4)
        assertEquals(listOf("a", "b", "c", "d"), buffer.dump())
        assertEquals(3, buffer.cursorRow)
    }

    @Test
    fun narrowingMainScreenReflowsWideCharAndRelocatesCursor() {
        val buffer = TerminalScreenBuffer(cols = 6, rows = 2)
        buffer.process("abc中")
        buffer.resize(newCols = 4, newRows = 2)
        assertEquals(listOf("abc", "中"), buffer.dump())
        assertTrue(buffer.screenLine(0).wrapped)
        assertFalse(buffer.screenLine(1).wrapped)
        assertEquals(1, buffer.cursorRow)
        assertEquals(2, buffer.cursorCol)
        buffer.process("\u001B[18t")
        assertEquals("\u001B[8;2;4t", buffer.drainResponses())
    }

    @Test
    fun narrowingAltScreenResizesInPlaceAndClearsSplitWideChar() {
        val buffer = TerminalScreenBuffer(cols = 6, rows = 2)
        buffer.process("\u001B[?1049h")
        buffer.process("abc中")
        buffer.resize(newCols = 4, newRows = 2)
        assertEquals(listOf("abc", ""), buffer.dump())
        assertEquals(0, buffer.cursorRow)
        assertEquals(3, buffer.cursorCol)
    }

    @Test
    fun inverseAndColonSubparametersParse() {
        val style = AnsiSgr.apply("7;4:3;38:2::1:2:3", SgrStyle.PLAIN)
        assertTrue(style.inverse)
        assertTrue(style.underline)
        assertFalse(style.italic)
        assertEquals(0xFF010203, style.fg)
        assertFalse(AnsiSgr.apply("27;24", style).inverse)
    }

    @Test
    fun defaultColorQueriesAnswerWithThemeAndOriginalTerminator() {
        val buffer = TerminalScreenBuffer(cols = 10, rows = 3)
        buffer.defaultForeground = 0xFF1A2B3C
        buffer.defaultBackground = 0xFFFFFFFF
        buffer.process("\u001B]11;?\u0007\u001B]10;?\u001B")
        buffer.process("\\x")
        assertEquals(
            "\u001B]11;rgb:ffff/ffff/ffff\u0007\u001B]10;rgb:1a1a/2b2b/3c3c\u001B\\",
            buffer.drainResponses(),
        )
        assertEquals("x", buffer.dump()[0])
    }

    @Test
    fun inPlaceRewriteProducesDistinctRenderSnapshot() {
        val buffer = TerminalScreenBuffer(cols = 10, rows = 3)
        buffer.process("old")
        val before = buffer.renderLines()
        // 整屏清除后在原位重写：行对象不变，光标也回到同一位置。
        buffer.process("\u001B[2J\u001B[Hnew")
        val after = buffer.renderLines()

        assertFalse(before == after)
        assertEquals("old", before[0].cells.joinToString("") { it.text }.trimEnd())
        assertEquals("new", after[0].cells.joinToString("") { it.text }.trimEnd())
        assertTrue(after[1] === buffer.renderLines()[1])
    }

    @Test
    fun wrappedFlagDistinguishesAutoWrapFromExplicitNewline() {
        val buffer = TerminalScreenBuffer(cols = 5, rows = 4)
        buffer.process("abcdef\r\nxy")
        val render = buffer.renderLines()
        assertTrue(buffer.screenLine(0).wrapped)
        assertTrue(render[0].wrapped)
        assertFalse(buffer.screenLine(1).wrapped)
        assertFalse(render[1].wrapped)
        assertFalse(buffer.screenLine(2).wrapped)

        // 擦除至行尾应清除软换行标记。
        buffer.process("\u001B[1;4H\u001B[K")
        assertFalse(buffer.screenLine(0).wrapped)
        assertFalse(buffer.renderLines()[0].wrapped)
    }

    @Test
    fun reflowRejoinsWrappedLinesAcrossScrollbackAndPreservesStyleAndHyperlink() {
        val buffer = TerminalScreenBuffer(cols = 5, rows = 2)
        buffer.process("\u001B]8;;https://example.com\u0007\u001B[31mabcdefghij\u001B[0m\u001B]8;;\u0007\r\n12")
        // 5 列下 "abcde"(w) 进入滚动历史，屏幕保留 "fghij" 与 "12"。
        assertEquals(3, buffer.lines().size)
        assertTrue(buffer.lines()[0].wrapped)
        assertEquals(listOf("fghij", "12"), buffer.dump())

        // 放宽到 10 列后跨滚动历史与当前屏无缝拼回一整行，样式与超链接完整保留。
        buffer.resize(newCols = 10, newRows = 2)
        assertEquals(2, buffer.lines().size)
        assertEquals(listOf("abcdefghij", "12"), buffer.dump())
        assertFalse(buffer.screenLine(0).wrapped)
        assertEquals(1, buffer.cursorRow)
        assertEquals(2, buffer.cursorCol)
        val row0 = buffer.screenLine(0).snapshot()
        assertEquals(AnsiSgr.STANDARD[1], row0[0].style.fg)
        assertEquals(AnsiSgr.STANDARD[1], row0[9].style.fg)
        assertEquals("https://example.com", row0[0].hyperlink)
        assertEquals("https://example.com", row0[9].hyperlink)
    }

    @Test
    fun reflowRoundTripsWideCharWrapWithoutPhantomSpacesAndTracksCursor() {
        val buffer = TerminalScreenBuffer(cols = 5, rows = 3)
        // "abcd" 占 4 格，宽字符 "中" 放不下而提前折行。
        buffer.process("abcd中x")
        assertEquals(listOf("abcd", "中x", ""), buffer.dump())
        assertTrue(buffer.screenLine(0).wrapped)
        assertEquals(1, buffer.cursorRow)
        assertEquals(3, buffer.cursorCol)

        // 放宽到 8 列应无缝拼成 "abcd中x"，不引入多余空格。
        buffer.resize(newCols = 8, newRows = 3)
        assertEquals(listOf("abcd中x", "", ""), buffer.dump())
        assertFalse(buffer.screenLine(0).wrapped)
        assertEquals(0, buffer.cursorRow)
        assertEquals(7, buffer.cursorCol)

        // 缩窄到 1 列不崩溃，放宽回 8 列仍保留宽字符占位格。
        buffer.resize(newCols = 1, newRows = 8)
        buffer.resize(newCols = 8, newRows = 3)
        assertEquals("abcd中x", buffer.dump()[0])
        assertTrue(buffer.screenLine(0).snapshot()[5].continuation)
    }

    @Test
    fun reflowRelocatesCursorInsideWrappedLogicalLineAndHandlesExactRightEdge() {
        val buffer = TerminalScreenBuffer(cols = 4, rows = 4)
        buffer.process("abcdefghij")
        // 光标移动到第 2 行第 3 列（即 'g'，逻辑偏移 6）。
        buffer.process("\u001B[2;3H")
        assertEquals(1, buffer.cursorRow)
        assertEquals(2, buffer.cursorCol)

        buffer.resize(newCols = 6, newRows = 4)
        assertEquals(listOf("abcdef", "ghij", "", ""), buffer.dump())
        assertEquals(1, buffer.cursorRow)
        assertEquals(0, buffer.cursorCol)

        // 精确填满右边界（wrapPending = true）放宽后继续书写不覆盖末字符。
        val edge = TerminalScreenBuffer(cols = 5, rows = 2)
        edge.process("abcde")
        edge.resize(newCols = 10, newRows = 2)
        assertEquals(0, edge.cursorRow)
        assertEquals(5, edge.cursorCol)
        edge.process("f")
        assertEquals("abcdef", edge.dump()[0])
    }

    @Test
    fun reflowTrimsOldestScrollbackBeyondMaxLimit() {
        val buffer = TerminalScreenBuffer(cols = 10, rows = 2, maxScrollback = 2)
        buffer.process("0123456789\r\nabcdefghij")
        // 缩窄到 2 列后每条逻辑行拆成 5 行，共 10 行；屏幕 2 行 + 滚动历史最多 2 行 = 4 行。
        buffer.resize(newCols = 2, newRows = 2)
        assertEquals(4, buffer.lines().size)
        assertEquals(listOf("gh", "ij"), buffer.dump())
        assertEquals("cd", buffer.lines()[0].snapshot().joinToString("") { it.text }.trimEnd())
        assertEquals("ef", buffer.lines()[1].snapshot().joinToString("") { it.text }.trimEnd())
    }

    @Test
    fun altScreenPreservesMainBackupAndReflowsMainOnExit() {
        val buffer = TerminalScreenBuffer(cols = 10, rows = 3)
        buffer.process("abcdefgh")
        assertEquals(0, buffer.cursorRow)
        assertEquals(8, buffer.cursorCol)

        buffer.process("\u001B[?1049h")
        assertTrue(buffer.alternateScreenActive)
        buffer.process("alt1234567")

        // 备用屏缩窄到 5 列：备用屏原地截断不重排，主屏备份不受破坏。
        buffer.resize(newCols = 5, newRows = 3)
        assertEquals(listOf("alt12", "", ""), buffer.dump())

        // 退出备用屏后主屏按当前 5 列重排，且光标准确落在 "fgh" 末尾。
        buffer.process("\u001B[?1049l")
        assertFalse(buffer.alternateScreenActive)
        assertEquals(listOf("abcde", "fgh", ""), buffer.dump())
        assertTrue(buffer.screenLine(0).wrapped)
        assertEquals(1, buffer.cursorRow)
        assertEquals(3, buffer.cursorCol)
    }

    @Test
    fun mouseTrackingModesAndAlternateScrollTrackReportAndReset() {
        val buffer = TerminalScreenBuffer(cols = 10, rows = 3)
        assertEquals(TerminalScreenBuffer.MouseTrackingMode.NONE, buffer.mouseTrackingMode)
        assertFalse(buffer.sgrMouseMode)
        assertFalse(buffer.alternateScreenActive)
        assertFalse(buffer.alternateScrollMode)

        buffer.process("\u001B[?1000;1006;1007h")
        assertEquals(TerminalScreenBuffer.MouseTrackingMode.NORMAL, buffer.mouseTrackingMode)
        assertTrue(buffer.sgrMouseMode)
        assertTrue(buffer.alternateScrollMode)

        // 切换到 1002 后关闭 1000 不应误关 1002。
        buffer.process("\u001B[?1002h\u001B[?1000l")
        assertEquals(TerminalScreenBuffer.MouseTrackingMode.BUTTON_MOTION, buffer.mouseTrackingMode)

        buffer.process("\u001B[?1003h")
        assertEquals(TerminalScreenBuffer.MouseTrackingMode.ANY_MOTION, buffer.mouseTrackingMode)

        buffer.process("\u001B[?1000\$p\u001B[?1003\$p\u001B[?1006\$p\u001B[?1007\$p")
        assertEquals(
            "\u001B[?1000;2\$y\u001B[?1003;1\$y\u001B[?1006;1\$y\u001B[?1007;1\$y",
            buffer.drainResponses(),
        )

        // 退出备用屏时自动复原鼠标追踪、SGR 鼠标与备用屏滚动模式。
        buffer.process("\u001B[?1049h\u001B[?1002;1006;1007h")
        assertTrue(buffer.alternateScreenActive)
        buffer.process("\u001B[?1049l")
        assertFalse(buffer.alternateScreenActive)
        assertEquals(TerminalScreenBuffer.MouseTrackingMode.NONE, buffer.mouseTrackingMode)
        assertFalse(buffer.sgrMouseMode)
        assertFalse(buffer.alternateScrollMode)

        // 硬重置同样复原所有鼠标与光标形态状态。
        buffer.process("\u001B[?1000;1006;1007h\u001B[5 q\u001Bc")
        assertEquals(TerminalScreenBuffer.MouseTrackingMode.NONE, buffer.mouseTrackingMode)
        assertFalse(buffer.sgrMouseMode)
        assertFalse(buffer.alternateScrollMode)
        assertEquals(TerminalScreenBuffer.CursorStyle.BLOCK, buffer.cursorStyle)
    }

    @Test
    fun decscusrUpdatesCursorStyleAndIgnoresUnknownValues() {
        val buffer = TerminalScreenBuffer(cols = 10, rows = 3)
        assertEquals(TerminalScreenBuffer.CursorStyle.BLOCK, buffer.cursorStyle)

        buffer.process("\u001B[3 q")
        assertEquals(TerminalScreenBuffer.CursorStyle.UNDERLINE, buffer.cursorStyle)
        buffer.process("\u001B[4 q")
        assertEquals(TerminalScreenBuffer.CursorStyle.UNDERLINE, buffer.cursorStyle)

        buffer.process("\u001B[5 q")
        assertEquals(TerminalScreenBuffer.CursorStyle.BAR, buffer.cursorStyle)
        buffer.process("\u001B[6 q")
        assertEquals(TerminalScreenBuffer.CursorStyle.BAR, buffer.cursorStyle)

        // 未知值保持当前形态不变。
        buffer.process("\u001B[9 q")
        assertEquals(TerminalScreenBuffer.CursorStyle.BAR, buffer.cursorStyle)

        buffer.process("\u001B[2 q")
        assertEquals(TerminalScreenBuffer.CursorStyle.BLOCK, buffer.cursorStyle)
        buffer.process("\u001B[5 q\u001B[ q")
        assertEquals(TerminalScreenBuffer.CursorStyle.BLOCK, buffer.cursorStyle)
    }

    @Test
    fun osc8HyperlinkAttachesAcrossSgrResetAndClearsOnEmptyUri() {
        val buffer = TerminalScreenBuffer(cols = 20, rows = 3)
        buffer.process("\u001B]8;id=1;https://eta.dev/docs\u0007\u001B[34m点击\u001B[0mme\u001B]8;;\u001B\\ plain")

        val cells = buffer.screenLine(0).snapshot()
        assertEquals("https://eta.dev/docs", cells[0].hyperlink) // '点'
        assertEquals("https://eta.dev/docs", cells[1].hyperlink) // '点' continuation
        assertEquals("https://eta.dev/docs", cells[2].hyperlink) // '击'
        assertEquals("https://eta.dev/docs", cells[3].hyperlink) // '击' continuation
        assertEquals("https://eta.dev/docs", cells[4].hyperlink) // 'm' (after SGR 0!)
        assertEquals("https://eta.dev/docs", cells[5].hyperlink) // 'e'
        assertNull(cells[6].hyperlink) // ' '
        assertNull(cells[7].hyperlink) // 'p'
    }

    @Test
    fun osc52ClipboardWriteDecodesUtf8IgnoresReadQueryAndEnforcesSizeLimit() {
        val buffer = TerminalScreenBuffer(cols = 20, rows = 3)
        val encoded = Base64.getEncoder().encodeToString("你好 Eta 🚀".toByteArray(Charsets.UTF_8))
        val splitPoint = encoded.length / 2

        // 跨分块写入（BEL 与 ST 两种结束符）。
        buffer.process("\u001B]52;c;${encoded.substring(0, splitPoint)}")
        buffer.process("${encoded.substring(splitPoint)}\u0007")
        val second = Base64.getEncoder().encodeToString("line1\nline2".toByteArray(Charsets.UTF_8))
        buffer.process("\u001B]52;c;$second\u001B\\")

        assertEquals(listOf("你好 Eta 🚀", "line1\nline2"), buffer.drainClipboardWrites())
        assertEquals(emptyList<String>(), buffer.drainClipboardWrites())

        // 读取查询 `?` 与非法 Base64 必须忽略且不产生响应。
        buffer.process("\u001B]52;c;?\u0007\u001B]52;c;***not-base64***\u0007")
        assertEquals(emptyList<String>(), buffer.drainClipboardWrites())
        assertNull(buffer.drainResponses())

        // 256 KiB 边界（含 76 列换行折行的 Base64）允许写入；超过 256 KiB 直接丢弃防 OOM。
        val atLimit = "a".repeat(256 * 1024)
        val atLimitEncoded = Base64.getMimeEncoder(76, byteArrayOf('\n'.code.toByte()))
            .encodeToString(atLimit.toByteArray(Charsets.UTF_8))
        buffer.process("\u001B]52;c;$atLimitEncoded\u0007")
        assertEquals(listOf(atLimit), buffer.drainClipboardWrites())

        val overLimit = "b".repeat(256 * 1024 + 1)
        val overLimitEncoded = Base64.getEncoder().encodeToString(overLimit.toByteArray(Charsets.UTF_8))
        buffer.process("\u001B]52;c;$overLimitEncoded\u0007ok")
        assertEquals(emptyList<String>(), buffer.drainClipboardWrites())
        assertEquals("ok", buffer.dump()[0])
    }
}
