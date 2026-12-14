package io.github.mangi.eta.ui.screens.terminal

import io.github.mangi.eta.ui.state.TerminalBlockUi
import io.github.mangi.eta.ui.state.appendTerminalBlockOutput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalAutoFollowTest {

    @Test
    fun unmeasuredViewportNeverScrolls() {
        assertEquals(
            TerminalFollowAction.None,
            resolveTerminalFollowAction(
                enabled = true,
                layout = TerminalBottomLayout(
                    totalItemsCount = 5,
                    lastVisibleIndex = 0,
                    lastVisibleBottom = 1200,
                    viewportContentEnd = 0,
                    viewportMeasured = false,
                ),
            ),
        )
    }

    @Test
    fun tallSingleBlockExceedingViewportScrollsByRemainingOverflowToBottom() {
        assertEquals(
            TerminalFollowAction.ScrollBy(2200),
            resolveTerminalFollowAction(
                enabled = true,
                layout = TerminalBottomLayout(
                    totalItemsCount = 1,
                    lastVisibleIndex = 0,
                    lastVisibleBottom = 3000,
                    viewportContentEnd = 800,
                    viewportMeasured = true,
                ),
            ),
        )
    }

    @Test
    fun appendedItemsBelowViewportJumpToLastItem() {
        assertEquals(
            TerminalFollowAction.JumpToItem(104),
            resolveTerminalFollowAction(
                enabled = true,
                layout = TerminalBottomLayout(
                    totalItemsCount = 105,
                    lastVisibleIndex = 99,
                    lastVisibleBottom = 800,
                    viewportContentEnd = 800,
                    viewportMeasured = true,
                ),
            ),
        )
    }

    @Test
    fun alignedBottomProducesNoFollowAction() {
        assertEquals(
            TerminalFollowAction.None,
            resolveTerminalFollowAction(
                enabled = true,
                layout = TerminalBottomLayout(
                    totalItemsCount = 24,
                    lastVisibleIndex = 23,
                    lastVisibleBottom = 720,
                    viewportContentEnd = 720,
                    viewportMeasured = true,
                ),
            ),
        )
    }

    @Test
    fun newOutputOrResizeWhileNotDraggingPreservesBottomAnchor() {
        assertTrue(
            resolveTerminalKeepBottomAnchored(
                current = true,
                isUserDragging = false,
                isAtBottom = false,
            ),
        )
    }

    @Test
    fun draggingAwayFromBottomDetachesAndPreventsPullingReaderBack() {
        val detached = resolveTerminalKeepBottomAnchored(
            current = true,
            isUserDragging = true,
            isAtBottom = false,
        )
        assertFalse(detached)
        // 松手后停留在历史位置时保持脱离，不被后续输出拉回底部。
        assertFalse(
            resolveTerminalKeepBottomAnchored(
                current = detached,
                isUserDragging = false,
                isAtBottom = false,
            ),
        )
        assertEquals(
            TerminalFollowAction.None,
            resolveTerminalFollowAction(
                enabled = false,
                layout = TerminalBottomLayout(
                    totalItemsCount = 50,
                    lastVisibleIndex = 20,
                    lastVisibleBottom = 800,
                    viewportContentEnd = 800,
                    viewportMeasured = true,
                ),
            ),
        )
    }

    @Test
    fun returningToBottomReanchorsAutoFollow() {
        assertTrue(
            resolveTerminalKeepBottomAnchored(
                current = false,
                isUserDragging = false,
                isAtBottom = true,
            ),
        )
    }

    @Test
    fun outputWithinLimitAppendsAndIncrementsRevisionWithoutTruncation() {
        val initial = TerminalBlockUi(id = 1L, command = "echo hi")
        val first = appendTerminalBlockOutput(initial, "hello\n", maxChars = 64)
        val second = appendTerminalBlockOutput(first, "world\n", maxChars = 64)

        assertEquals("hello\nworld\n", second.output)
        assertFalse(second.truncated)
        assertEquals(1L, first.revision)
        assertEquals(2L, second.revision)
    }

    @Test
    fun outputExceedingLimitKeepsLatestTailMarksTruncatedAndAdvancesRevisionOnSubsequentChunks() {
        var block = TerminalBlockUi(id = 1L, command = "seq 1 500")
        val limit = 64
        block = appendTerminalBlockOutput(block, "line 1\nline 2\nline 3\nline 4\nline 5\nline 6\nline 7\nline 8\nline 9\nline 10\n", maxChars = limit)
        assertTrue(block.truncated)
        assertTrue(block.output.length <= limit)
        assertTrue(block.output.endsWith("line 10\n"))
        assertFalse(block.output.startsWith("line 1\n"))
        val revAfterFirst = block.revision

        block = appendTerminalBlockOutput(block, "line 11\nline 12\n", maxChars = limit)
        assertTrue(block.truncated)
        assertTrue(block.output.length <= limit)
        assertTrue(block.output.endsWith("line 11\nline 12\n"))
        assertEquals(revAfterFirst + 1, block.revision)
    }

    @Test
    fun tailTruncationAlignsToNewlineWhenAvailable() {
        val initial = TerminalBlockUi(id = 2L, command = "logcat")
        val result = appendTerminalBlockOutput(
            initial,
            "old-header-line\nsecond-line\nthird-line\nlatest-line\n",
            maxChars = 30,
        )
        assertTrue(result.truncated)
        assertEquals("third-line\nlatest-line\n", result.output)
    }

    @Test
    fun tailTruncationAvoidsSplittingAnsiCsiAndUtf16SurrogatePairs() {
        val ansiPrefix = "aaaa\u001B[31;1mTARGET"
        // 取最后 10 个字符会切在 "31;1mTARGET" 处（CSI 序列中间），应跳过半截控制码保留纯文本。
        val ansiResult = appendTerminalBlockOutput(
            TerminalBlockUi(id = 3L),
            ansiPrefix,
            maxChars = 10,
        )
        assertTrue(ansiResult.truncated)
        assertEquals("TARGET", ansiResult.output)

        val emoji = "\uD83D\uDE80" // 🚀 (2 UTF-16 chars)
        val surrogateInput = "abcdef" + emoji + "tail"
        // length = 12, maxChars = 5 -> start = 7 落在 low surrogate 上，应前进到 't'。
        val surrogateResult = appendTerminalBlockOutput(
            TerminalBlockUi(id = 4L),
            surrogateInput,
            maxChars = 5,
        )
        assertTrue(surrogateResult.truncated)
        assertEquals("tail", surrogateResult.output)
        assertFalse(surrogateResult.output.first().isLowSurrogate())
    }
}
