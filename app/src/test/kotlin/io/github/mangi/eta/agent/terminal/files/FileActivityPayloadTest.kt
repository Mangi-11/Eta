package io.github.mangi.eta.agent.terminal.files

import android.app.Application
import io.github.mangi.eta.agent.runtime.ipc.AgentEvent
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeWire
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class FileActivityPayloadTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun computeEditDiffTracksLineNumbersContextAndReplaceAllDelta() {
        val original = (1..15).joinToString("\n") { idx ->
            when (idx) {
                3 -> "val alpha = OLD_TOKEN"
                12 -> "val beta = OLD_TOKEN"
                else -> "line $idx"
            }
        }
        val diff = FileActivityDiff.computeEditDiff(
            original = original,
            oldText = "OLD_TOKEN",
            newText = "NEW_ONE\nNEW_TWO",
            replaceAll = true,
        )

        assertFalse(diff.truncated)
        assertEquals(4, diff.addedLines)
        assertEquals(2, diff.removedLines)
        assertTrue(diff.lines.any { it.kind == DiffLineKind.HUNK_GAP })

        val removed = diff.lines.filter { it.kind == DiffLineKind.REMOVE }
        assertEquals(listOf(3, 12), removed.map { it.oldLine })

        val added = diff.lines.filter { it.kind == DiffLineKind.ADD }
        // 第一次替换把行 3 扩为 2 行（+1 行偏移），因此原行 12 的新增行落在行 13、14。
        assertEquals(listOf(3, 4, 13, 14), added.map { it.newLine })
    }

    @Test
    fun computeEditDiffPreservesUnchangedInnerLinesViaLcs() {
        val original = """
            |fun demo() {
            |    val first = "old1"
            |    val keepMiddle = 1
            |    val second = "old2"
            |}
        """.trimMargin()
        val oldBlock = """
            |    val first = "old1"
            |    val keepMiddle = 1
            |    val second = "old2"
        """.trimMargin()
        val newBlock = """
            |    val first = "new1"
            |    val keepMiddle = 1
            |    val second = "new2"
        """.trimMargin()

        val diff = FileActivityDiff.computeEditDiff(
            original = original,
            oldText = oldBlock,
            newText = newBlock,
            replaceAll = false,
        )

        assertEquals(2, diff.addedLines)
        assertEquals(2, diff.removedLines)
        assertTrue(diff.lines.any { it.kind == DiffLineKind.CONTEXT && it.text.contains("keepMiddle") && it.oldLine == 3 && it.newLine == 3 })
        assertTrue(diff.lines.any { it.kind == DiffLineKind.REMOVE && it.text.contains("\"old1\"") && it.oldLine == 2 })
        assertTrue(diff.lines.any { it.kind == DiffLineKind.ADD && it.text.contains("\"new1\"") && it.newLine == 2 })
        assertTrue(diff.lines.any { it.kind == DiffLineKind.REMOVE && it.text.contains("\"old2\"") && it.oldLine == 4 })
        assertTrue(diff.lines.any { it.kind == DiffLineKind.ADD && it.text.contains("\"new2\"") && it.newLine == 4 })
    }

    @Test
    fun encodeForWireShrinksOversizedPayloadWithoutCorruptingJson() {
        val hugeLines = (1..300).map { i ->
            FileActivityPayload.TextLine(lineNumber = i, text = "line-$i-" + "x".repeat(180))
        }
        val payload = FileActivityPayload(
            tool = "read_file",
            path = "/storage/emulated/0/workspace/demo/LongFile.kt",
            startLine = 1,
            lineCount = 300,
            bytes = 60_000L,
            lines = hugeLines,
        )

        val encoded = payload.encodeForWire(maxChars = 4_000)
        assertTrue("encoded length ${encoded.length} should stay within budget", encoded.length <= 4_000)
        val decoded = FileActivityPayload.decode(encoded)
        assertNotNull(decoded)
        assertTrue(decoded!!.truncated)
        assertEquals("LongFile.kt", decoded.fileName)
        assertTrue(decoded.lines.isNotEmpty())
        assertEquals(1, decoded.lines.first().lineNumber)
        assertEquals(300, decoded.lines.last().lineNumber)
    }

    @Test
    fun dispatcherExecuteDetailedCoversAllSevenFileTools() {
        val backend = LocalFileToolBackend(temporary.root)
        val sub = temporary.newFolder("src")
        val targetPath = "${sub.name}/Sample.kt"

        // 1. write_file
        val writeRes = FileToolDispatcher.executeDetailed(
            backend = backend,
            name = "write_file",
            args = JSONObject()
                .put("path", targetPath)
                .put("content", "package demo\n\nfun greet() = \"hi\"\nval flag = false\n"),
        )
        assertTrue(JSONObject(writeRes.content).getBoolean("ok"))
        val writePayload = writeRes.activityPayload!!
        assertEquals("write_file", writePayload.tool)
        assertEquals("Sample.kt", writePayload.fileName)
        assertEquals(4, writePayload.lineCount)
        assertEquals(4, writePayload.lines.size)

        // 2. read_file
        val readRes = FileToolDispatcher.executeDetailed(
            backend = backend,
            name = "read_file",
            args = JSONObject()
                .put("path", targetPath)
                .put("start_line", 2)
                .put("max_lines", 3),
        )
        assertTrue(JSONObject(readRes.content).getBoolean("ok"))
        val readPayload = readRes.activityPayload!!
        assertEquals("read_file", readPayload.tool)
        assertEquals(2, readPayload.startLine)
        assertEquals(3, readPayload.lineCount)
        assertEquals(4, readPayload.endLine)
        assertEquals(2, readPayload.lines.first().lineNumber)

        // 3. edit_file
        val editRes = FileToolDispatcher.executeDetailed(
            backend = backend,
            name = "edit_file",
            args = JSONObject()
                .put("path", targetPath)
                .put("old_text", "val flag = false")
                .put("new_text", "val flag = true\nval extra = 42"),
        )
        assertTrue(JSONObject(editRes.content).getBoolean("ok"))
        val editPayload = editRes.activityPayload!!
        assertEquals("edit_file", editPayload.tool)
        assertEquals(2, editPayload.addedLines)
        assertEquals(1, editPayload.removedLines)
        assertEquals(1, editPayload.replacements)
        assertTrue(editPayload.diffLines.any { it.kind == DiffLineKind.ADD && it.newLine == 5 })

        // 4. grep_files
        val grepRes = FileToolDispatcher.executeDetailed(
            backend = backend,
            name = "grep_files",
            args = JSONObject()
                .put("path", sub.name)
                .put("query", "flag"),
        )
        assertTrue(JSONObject(grepRes.content).getBoolean("ok"))
        val grepPayload = grepRes.activityPayload!!
        assertEquals("grep_files", grepPayload.tool)
        assertEquals("flag", grepPayload.query)
        assertEquals(1, grepPayload.totalCount)
        assertEquals(1, grepPayload.fileCount)
        assertEquals(1, grepPayload.grepGroups.size)

        // 5. glob_files
        val globRes = FileToolDispatcher.executeDetailed(
            backend = backend,
            name = "glob_files",
            args = JSONObject()
                .put("path", ".")
                .put("pattern", "**/*.kt"),
        )
        assertTrue(JSONObject(globRes.content).getBoolean("ok"))
        val globPayload = globRes.activityPayload!!
        assertEquals("glob_files", globPayload.tool)
        assertEquals(1, globPayload.totalCount)
        assertTrue(globPayload.entries.single().name.endsWith("Sample.kt"))

        // 6. list_directory
        val listRes = FileToolDispatcher.executeDetailed(
            backend = backend,
            name = "list_directory",
            args = JSONObject().put("path", sub.name),
        )
        assertTrue(JSONObject(listRes.content).getBoolean("ok"))
        val listPayload = listRes.activityPayload!!
        assertEquals("list_directory", listPayload.tool)
        assertEquals(1, listPayload.totalCount)
        assertEquals("Sample.kt", listPayload.entries.single().name)

        // 7. stat_file
        val statRes = FileToolDispatcher.executeDetailed(
            backend = backend,
            name = "stat_file",
            args = JSONObject().put("path", targetPath),
        )
        assertTrue(JSONObject(statRes.content).getBoolean("ok"))
        val statPayload = statRes.activityPayload!!
        assertEquals("stat_file", statPayload.tool)
        assertEquals("file", statPayload.fileKind)
        assertTrue((statPayload.bytes ?: 0L) > 0L)
    }

    @Test
    fun runtimeWirePreservesValidFilePayloadAcrossBundleRoundTrip() {
        val hugePayload = FileActivityPayload(
            tool = "read_file",
            path = "/workspace/Big.kt",
            startLine = 1,
            lineCount = 250,
            lines = (1..250).map { i -> FileActivityPayload.TextLine(i, "val item$i = \"${"a".repeat(150)}\"") },
        )
        // 故意用放宽上限的编码传入，验证 AgentRuntimeWire 会在 IPC 边界做结构化收缩而不是截断字符串。
        val rawOversized = hugePayload.encodeForWire(maxChars = 40_000)
        val finished = AgentEvent.ToolFinished(
            round = 1,
            toolCallId = "call-1",
            name = "read_file",
            resultSummary = "已读取 38 KB",
            imageCount = 0,
            imageBytes = 0,
            command = rawOversized,
            success = true,
        )

        val bundle = AgentRuntimeWire.eventToBundle(finished)
        val restored = AgentRuntimeWire.eventFromBundle(bundle) as AgentEvent.ToolFinished
        val decoded = FileActivityPayload.decode(restored.command)

        assertNotNull("wire round-trip must preserve decodable FileActivityPayload JSON", decoded)
        assertEquals("Big.kt", decoded!!.fileName)
        assertTrue(decoded.truncated)
        assertTrue(decoded.lines.isNotEmpty())
    }

    @Test
    fun initialFromArgumentsProducesPreviewForEditFile() {
        val payload = FileActivityPayload.initialFromArguments(
            toolName = "edit_file",
            argumentsJson = JSONObject()
                .put("path", "/workspace/App.kt")
                .put("old_text", "oldValue")
                .put("new_text", "newValue")
                .toString(),
        )

        assertNotNull(payload)
        assertEquals("App.kt", payload!!.fileName)
        assertEquals(1, payload.addedLines)
        assertEquals(1, payload.removedLines)
        assertEquals("App.kt +1 -1", payload.oneLineSummary())
        assertTrue(payload.toMarkdownBlock().contains("```diff"))
    }
}
