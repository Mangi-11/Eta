package io.github.mangi.eta.agent.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TerminalSelectionTextTest {

    @Test
    fun extractSelectionTextNormalizesReverseSelectionAndTrimsTrailingSpaces() {
        val buffer = TerminalScreenBuffer(cols = 10, rows = 3)
        buffer.process("hello\r\nworld")
        val lines = buffer.renderLines()

        assertEquals("hello\nworld", extractSelectionText(lines, 0, 0, 1, 9))
        assertEquals("hello\nworld", extractSelectionText(lines, 1, 9, 0, 0))
        assertEquals("ell", extractSelectionText(lines, 0, 3, 0, 1))
        // 行内有意选中两个词之间的空格时不被误裁。
        val spaced = TerminalScreenBuffer(cols = 10, rows = 1)
        spaced.process("a b")
        assertEquals("a ", extractSelectionText(spaced.renderLines(), 0, 0, 0, 1))
    }

    @Test
    fun extractSelectionTextJoinsSoftWrappedLinesWithoutFakeNewline() {
        val buffer = TerminalScreenBuffer(cols = 6, rows = 4)
        // "hello " 恰好 6 列后软换行接 "world"，再显式换行接 "end"。
        buffer.process("hello world\r\nend")
        val lines = buffer.renderLines()

        assertEquals("hello world\nend", extractSelectionText(lines, 0, 0, 2, 5))
    }

    @Test
    fun extractSelectionTextHandlesWideCharsContinuationAndWideWrapSpacer() {
        val buffer = TerminalScreenBuffer(cols = 5, rows = 3)
        // "abcd" 占 4 格，宽字符 "中" 折行到第 2 行。
        buffer.process("abcd中x")
        val lines = buffer.renderLines()

        assertEquals("abcd中x", extractSelectionText(lines, 0, 0, 1, 4))
        // 起止点落在宽字符第二格（continuation）也能完整提取。
        assertEquals("中", extractSelectionText(lines, 1, 1, 1, 1))
        assertEquals("中x", extractSelectionText(lines, 1, 1, 1, 2))
        assertEquals("中", extractSelectionText(lines, 1, 1, 1, 0))
    }

    @Test
    fun wordRangeAtSelectsIdentifiersPathsUrlsCjkRunsAndOsc8Links() {
        val buffer = TerminalScreenBuffer(cols = 60, rows = 5)
        buffer.process("run ./scripts/build_all.sh for foo_bar.\r\n")
        buffer.process("打开Terminal终端，你好世界！\r\n")
        buffer.process("see (https://example.com/a(b)).\r\n")
        buffer.process("\u001B]8;;https://eta.dev\u0007点击这里\u001B]8;;\u0007 end")
        val lines = buffer.renderLines()

        // 路径与英文标识符（自动剔除句末句点）。
        val pathRange = wordRangeAt(lines[0], 10)!!
        assertEquals("./scripts/build_all.sh", extractSelectionText(lines, 0, pathRange.first, 0, pathRange.last))
        val identRange = wordRangeAt(lines[0], 33)!!
        assertEquals("foo_bar", extractSelectionText(lines, 0, identRange.first, 0, identRange.last))
        // 直接点在句末句点上时只选句点。
        val dotCol = "run ./scripts/build_all.sh for foo_bar".length
        assertEquals(dotCol..dotCol, wordRangeAt(lines[0], dotCol))

        // 中英混排与中文标点分界：每个宽字符占 2 列，范围包含尾字符 continuation 列。
        assertEquals(0..3, wordRangeAt(lines[1], 1)) // "打开"
        assertEquals(4..11, wordRangeAt(lines[1], 6)) // "Terminal"
        assertEquals(12..15, wordRangeAt(lines[1], 13)) // "终端"
        assertEquals(16..17, wordRangeAt(lines[1], 16)) // "，"
        assertEquals(18..25, wordRangeAt(lines[1], 21)) // "你好世界"

        // 纯文本 URL 选区不包含外层括号与句点。
        val urlRange = wordRangeAt(lines[2], 12)!!
        assertEquals("https://example.com/a(b)", extractSelectionText(lines, 2, urlRange.first, 2, urlRange.last))

        // OSC 8 超链接整段选中。
        val oscRange = wordRangeAt(lines[3], 3)!!
        assertEquals(0..7, oscRange)
        assertEquals("点击这里", extractSelectionText(lines, 3, oscRange.first, 3, oscRange.last))

        // 空白格与越界返回 null。
        assertNull(wordRangeAt(lines[0], 3))
        assertNull(wordRangeAt(lines[0], -1))
        assertNull(wordRangeAt(lines[0], 99))
    }

    @Test
    fun linkAtPrefersOsc8AndExtractsPlainUrlsAcrossWideCharsAndPunctuation() {
        val buffer = TerminalScreenBuffer(cols = 80, rows = 4)
        buffer.process("\u001B]8;;https://osc8.target/docs\u0007https://visible.text/foo\u001B]8;;\u0007\r\n")
        buffer.process("访问 (https://example.org/wiki/Kotlin_(programming_language)).\r\n")
        buffer.process("API http://[::1]:8080/v1?ok=1, myhttp://ignored.example\r\n")
        buffer.process("中文后紧跟https://eta.dev/guide。结束")
        val lines = buffer.renderLines()

        // OSC 8 优先于单元格中可见的 URL 文本。
        assertEquals("https://osc8.target/docs", linkAt(lines[0], 5))

        // 宽字符前缀 + 成对括号保留 + 外层括号与句点剥离。
        // "访问 (" 占列 0..1("访"), 2..3("问"), 4(" "), 5("(")，URL 从列 6 开始。
        val wikiUrl = "https://example.org/wiki/Kotlin_(programming_language)"
        assertNull(linkAt(lines[1], 5)) // '('
        assertEquals(wikiUrl, linkAt(lines[1], 6))
        assertEquals(wikiUrl, linkAt(lines[1], 6 + wikiUrl.length - 1)) // 内层 ')'
        assertNull(linkAt(lines[1], 6 + wikiUrl.length)) // 外层 ')'
        assertNull(linkAt(lines[1], 6 + wikiUrl.length + 1)) // '.'

        // IPv6 括号保留、尾部逗号剔除；嵌入标识符中的 scheme 不误识别。
        assertEquals("http://[::1]:8080/v1?ok=1", linkAt(lines[2], 10))
        assertNull(linkAt(lines[2], 40))

        // 中文前后紧跟 URL。
        // "中文后紧跟" 占 10 列（0..9），URL 从列 10 开始。
        assertEquals("https://eta.dev/guide", linkAt(lines[3], 10))
        assertEquals("https://eta.dev/guide", linkAt(lines[3], 30))
        assertNull(linkAt(lines[3], 31)) // '。'
    }
}
