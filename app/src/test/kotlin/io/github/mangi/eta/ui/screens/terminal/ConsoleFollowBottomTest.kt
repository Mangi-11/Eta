package io.github.mangi.eta.ui.screens.terminal

import io.github.mangi.eta.agent.terminal.TerminalScreenBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConsoleFollowBottomTest {
    @Test
    fun userScrollUnlocksAndReturningToBottomOrSendingInputRelocks() {
        val following = ConsoleFollowBottom.FOLLOWING
        assertEquals(following, following.onUserScroll(deltaY = 8f, atBottom = true))
        val reading = following.onUserScroll(deltaY = 8f, atBottom = false)
        assertEquals(ConsoleFollowBottom.READING_HISTORY, reading)
        assertEquals(reading, reading.onUserScroll(deltaY = -8f, atBottom = false))
        assertEquals(following, reading.onUserScroll(deltaY = -8f, atBottom = true))
        assertEquals(following, reading.onTerminalInput())
    }

    @Test
    fun followingAnchorsThroughBurstHistoryClearResizeAndAlternateScreen() {
        val buffer = TerminalScreenBuffer(cols = 12, rows = 4, maxScrollback = 40)
        val following = ConsoleFollowBottom.FOLLOWING
        fun anchor() = following.anchorIndex(buffer.renderLines().size, buffer.altScreenActive, selecting = false)

        assertEquals(3, anchor())
        buffer.process("line\r\n".repeat(100))
        assertEquals(43, anchor())
        buffer.process("\u001B[3J")
        assertEquals(3, anchor())
        buffer.resize(newCols = 12, newRows = 2)
        assertEquals(buffer.renderLines().lastIndex, anchor())
        buffer.process("\u001B[?1049h")
        assertEquals(0, anchor())
        buffer.process("\u001B[?1049l")
        assertEquals(buffer.renderLines().lastIndex, anchor())
    }

    @Test
    fun readingIsPreservedAcrossFramesAndSelectionSuspendsAnchoring() {
        val reading = ConsoleFollowBottom.FOLLOWING.onUserScroll(deltaY = 8f, atBottom = false)
        assertNull(reading.anchorIndex(20, altScreenActive = false, selecting = false))
        assertNull(reading.anchorIndex(350, altScreenActive = false, selecting = false))
        assertEquals(0, reading.anchorIndex(20, altScreenActive = true, selecting = false))
        assertNull(reading.anchorIndex(350, altScreenActive = false, selecting = false))
        assertNull(ConsoleFollowBottom.FOLLOWING.anchorIndex(20, altScreenActive = false, selecting = true))
        assertNull(ConsoleFollowBottom.FOLLOWING.anchorIndex(20, altScreenActive = true, selecting = true))
        assertNull(ConsoleFollowBottom.FOLLOWING.anchorIndex(0, altScreenActive = false, selecting = false))
    }
}
