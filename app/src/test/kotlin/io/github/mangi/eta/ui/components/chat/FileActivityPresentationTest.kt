package io.github.mangi.eta.ui.components.chat

import io.github.mangi.eta.agent.terminal.files.DiffLine
import io.github.mangi.eta.agent.terminal.files.DiffLineKind
import io.github.mangi.eta.agent.terminal.files.FileActivityPayload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FileActivityPresentationTest {

    @Test
    fun sliceDiffForInlineFoldsMiddleAndAvoidsAdjacentHunkGaps() {
        val lines = buildList {
            for (i in 1..4) add(DiffLine(DiffLineKind.CONTEXT, i, i, "head $i"))
            add(DiffLine(DiffLineKind.HUNK_GAP, null, null, ""))
            for (i in 10..15) add(DiffLine(DiffLineKind.ADD, null, i, "mid $i"))
            add(DiffLine(DiffLineKind.HUNK_GAP, null, null, ""))
            for (i in 20..23) add(DiffLine(DiffLineKind.REMOVE, i, null, "tail $i"))
        }

        val slice = sliceDiffForInline(lines, head = 5, tail = 5)
        assertEquals(6, slice.hiddenLines)
        val foldIndex = slice.items.indexOfFirst { it is InlineDiffItem.Fold }
        assertTrue(foldIndex > 0)
        // Fold 前后不应残留 HUNK_GAP，避免出现双层分隔条。
        assertTrue((slice.items[foldIndex - 1] as InlineDiffItem.Line).diffLine.kind != DiffLineKind.HUNK_GAP)
        assertTrue((slice.items[foldIndex + 1] as InlineDiffItem.Line).diffLine.kind != DiffLineKind.HUNK_GAP)
    }

    @Test
    fun sliceTextLinesForInlineDetectsWireTruncationLineJump() {
        val wireShrunk = listOf(
            FileActivityPayload.TextLine(1, "line 1"),
            FileActivityPayload.TextLine(2, "line 2"),
            FileActivityPayload.TextLine(101, "line 101"),
            FileActivityPayload.TextLine(102, "line 102"),
        )
        val slice = sliceTextLinesForInline(wireShrunk, head = 5, tail = 5)
        assertEquals(0, slice.hiddenLines)
        assertEquals(5, slice.items.size)
        assertEquals(InlineTextLineItem.Gap(98), slice.items[2])
    }

    @Test
    fun sliceGrepForInlineRestoresFileHeaderAcrossMultiFileFold() {
        val groups = listOf(
            FileActivityPayload.GrepFileGroup(
                path = "src/A.kt",
                matches = (1L..5L).map { FileActivityPayload.GrepMatch(it, "a$it") },
            ),
            FileActivityPayload.GrepFileGroup(
                path = "src/B.kt",
                matches = (10L..15L).map { FileActivityPayload.GrepMatch(it, "b$it") },
            ),
        )

        val slice = sliceGrepForInline(groups, head = 4, tail = 4)
        assertEquals(3, slice.hiddenMatches)
        val foldIdx = slice.items.indexOfFirst { it is InlineGrepItem.Fold }
        assertTrue(foldIdx > 0)
        val afterFold = slice.items[foldIdx + 1] as InlineGrepItem.FileHeader
        assertEquals("src/B.kt", afterFold.path)
        assertEquals(6, afterFold.matchCount)
    }

    @Test
    fun compactDisplayPathKeepsFileNameVisible() {
        val longPath = "/storage/emulated/0/Android/data/io.github.mangi.eta/files/workspace/project-f2b223/AgentFileOperations.kt"
        val compact = compactDisplayPath(longPath, maxChars = 44)
        assertTrue(compact.endsWith("AgentFileOperations.kt"))
        assertTrue(compact.startsWith("…/"))
        assertTrue(compact.length <= 44)
    }

    @Test
    fun terminalCommandAndExitCodeExtractionSupportsAllLocales() {
        val script = """
            # inspect bluetooth state
            
            dumpsys   bluetooth_manager | head -n 5
            echo done
        """.trimIndent()
        assertEquals("dumpsys bluetooth_manager | head -n 5", extractTerminalFirstCommand(script))
        assertNull(extractTerminalFirstCommand("   \n  "))

        assertEquals(255, extractTerminalExitCode("失败 · 退出码 255\npermission denied"))
        assertEquals(127, extractTerminalExitCode("失敗 · 結束代碼 127"))
        assertEquals(2, extractTerminalExitCode("Failed · Exit code 2\nno such file"))
        assertNull(extractTerminalExitCode("失败 · 执行超时"))
        assertEquals("permission denied", terminalFailureDetailLine("失败 · 退出码 255\npermission denied\n…"))
        assertNull(terminalFailureDetailLine("失败 · 退出码 255"))
    }
}
