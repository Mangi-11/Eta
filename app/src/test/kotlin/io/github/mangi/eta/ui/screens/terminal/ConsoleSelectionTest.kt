package io.github.mangi.eta.ui.screens.terminal

import io.github.mangi.eta.agent.terminal.TerminalScreenBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConsoleSelectionTest {
    @Test
    fun longPressSelectsAnAsciiWordOrAnEntirePath() {
        val buffer = TerminalScreenBuffer(cols = 40, rows = 1)
        buffer.process(" echo /tmp/中文/😀.txt done")
        val lines = buffer.renderLines()
        val line = lines.single()
        val word = ConsoleSelectionRange.token(line, ConsoleCellPosition(0, 3))
        assertEquals(ConsoleCellPosition(0, 1), word.start)
        assertEquals(ConsoleCellPosition(0, 4), word.end)
        assertEquals("echo", word.text(lines))

        val continuation = line.cells.indexOfFirst { it.text == "中" } + 1
        assertTrue(line.cells[continuation].continuation)
        val path = ConsoleSelectionRange.token(line, ConsoleCellPosition(0, continuation))
        assertEquals(ConsoleCellPosition(0, 6), path.start)
        assertEquals("/tmp/中文/😀.txt", path.text(lines))
    }

    @Test
    fun longPressOnWhitespaceSelectsLineContentOrOneBlankCell() {
        val buffer = TerminalScreenBuffer(cols = 18, rows = 2)
        buffer.process("  cat  dog")
        val lines = buffer.renderLines()
        val content = ConsoleSelectionRange.token(lines[0], ConsoleCellPosition(0, 17))
        assertEquals("  cat  dog", content.text(lines))

        val blankPosition = ConsoleCellPosition(1, 5)
        val blank = ConsoleSelectionRange.token(lines[1], blankPosition)
        assertEquals(ConsoleSelectionRange(blankPosition, blankPosition), blank)
        assertEquals("", blank.text(lines))
    }

    @Test
    fun singleLineExtractionSnapsWideEndpointsAndTrimsPadding() {
        val buffer = TerminalScreenBuffer(cols = 12, rows = 1)
        buffer.process("x中😀   ")
        val lines = buffer.renderLines()
        val range = ConsoleSelectionRange(ConsoleCellPosition(0, 9), ConsoleCellPosition(0, 2))
        assertEquals("中😀", range.text(lines))
        val emoji = ConsoleSelectionRange(ConsoleCellPosition(0, 4), ConsoleCellPosition(0, 4))
        assertEquals("😀", emoji.text(lines))
    }

    @Test
    fun reversedMultilineExtractionPreservesLeadingIndentationAndInternalSpaces() {
        val buffer = TerminalScreenBuffer(cols = 16, rows = 4)
        buffer.process("  keep  two  \r\n  中😀  end  \r\n\r\n    tail!")
        val lines = buffer.renderLines()
        val range = ConsoleSelectionRange(ConsoleCellPosition(3, 7), ConsoleCellPosition(0, 0))
        assertEquals("  keep  two\n  中😀  end\n\n    tail", range.text(lines))
        assertEquals("  keep  two\n  中😀  end\n\n    tail!", ConsoleSelectionRange.all(lines).text(lines))
    }

    @Test
    fun extendingATokenKeepsTheOppositeEndAndCopiesTheFrozenRenderSnapshot() {
        val buffer = TerminalScreenBuffer(cols = 16, rows = 2)
        buffer.process("before token\r\nafter")
        val frozen = buffer.renderLines()
        val token = ConsoleSelectionRange.token(frozen[0], ConsoleCellPosition(0, 9))
        assertEquals("before token", token.extendTokenTo(ConsoleCellPosition(0, 0)).text(frozen))
        val extended = token.extendTokenTo(ConsoleCellPosition(1, 4))

        buffer.process("\u001B[2J\u001B[Hreplacement")
        assertEquals("token\nafter", extended.text(frozen))
    }
}
