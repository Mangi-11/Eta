package io.github.mangi.eta.agent.terminal.files

import io.github.mangi.eta.testing.PosixIntegrationTest
import org.junit.experimental.categories.Category
import java.io.File
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharsetDecoder
import java.nio.charset.CoderResult
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.PosixFilePermissions
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AgentFileOperationsTest {
    @get:Rule val temporary = TemporaryFolder()
    private fun operations(): AgentFileOperations = AgentFileOperations(LocalFileToolBackend(temporary.root))

    @Test fun bytePaginationNeverSkipsContentHiddenByOutputLimit() {
        val file = temporary.newFile("large.txt").apply { writeText("a".repeat(70_000)) }
        val operations = operations()
        val first = JSONObject(operations.readFile(file.name, maxBytes = 65_536))
        assertTrue(first.toString(), first.getBoolean("truncated"))
        assertEquals(51_200, first.getInt("bytes_read"))
        val second = JSONObject(operations.readFile(file.name, offsetBytes = first.getLong("next_offset_bytes")))
        assertFalse(second.getBoolean("truncated"))
        assertEquals(file.readText(), first.getString("content") + second.getString("content"))
    }

    @Test fun chineseAndSupplementaryCharactersSurviveByteBoundaries() {
        val original = "a".repeat(51_199) + "汉😀字"
        val file = temporary.newFile("utf8.txt").apply { writeText(original) }
        val first = JSONObject(operations().readFile(file.name))
        assertEquals(51_199, first.getInt("bytes_read"))
        val second = JSONObject(operations().readFile(file.name, offsetBytes = first.getLong("next_offset_bytes")))
        assertEquals(original, first.getString("content") + second.getString("content"))
        assertEquals(file.length(), second.getLong("next_offset_bytes"))
    }

    @Test fun mediumFileIsReadInOneCallWithExactLineMetadataAndNoDuplicateIo() {
        val original = (1..800).joinToString("\n", postfix = "\n") { "line $it " + "code".repeat(8) }
        val file = temporary.newFile("medium.kt").apply { writeText(original) }
        var reads = 0
        val local = LocalFileToolBackend(temporary.root)
        val backend = object : FileToolBackend by local {
            override fun readBytes(path: String, offset: Long, limit: Int): ByteArray {
                reads++
                return local.readBytes(path, offset, limit)
            }
        }
        val result = JSONObject(AgentFileOperations(backend).readFile(file.name))
        assertEquals(original, result.getString("content"))
        assertEquals(800, result.getInt("total_lines"))
        assertEquals(1, result.getInt("start_line"))
        assertEquals(800, result.getInt("end_line"))
        assertFalse(result.getBoolean("truncated"))
        assertEquals(1, reads)
        assertTrue(result.getString("message").contains("End of file"))
    }

    @Test fun defaultLineLimitAndContinuationCoverEveryLineWithKnownTotal() {
        val original = (1..2_105).joinToString("\n") { "line $it" }
        val file = temporary.newFile("many.kt").apply { writeText(original) }
        val first = JSONObject(operations().readFile(file.name))
        assertEquals(2_000, first.getInt("line_count"))
        assertEquals(2_105, first.getInt("total_lines"))
        assertEquals("line_limit", first.getString("stop_reason"))
        assertTrue(first.getString("message").contains("Showing lines 1-2000 of 2105"))
        val continuation = first.getJSONObject("continuation")
        assertFalse(continuation.has("start_line"))
        val second = JSONObject(FileToolDispatcher.execute(LocalFileToolBackend(temporary.root), "read_file", continuation))
        assertEquals(2_001, second.getInt("start_line"))
        assertEquals(2_105, second.getInt("end_line"))
        assertFalse(second.getBoolean("truncated"))
        assertEquals(original, first.getString("content") + second.getString("content"))
    }

    @Test fun emptyTrailingNewlineAndUnterminatedFilesHaveExactTotals() {
        for ((index, pair) in listOf("" to 0, "one" to 1, "one\n" to 1, "one\r\n" to 1, "\n\n" to 2).withIndex()) {
            val file = temporary.newFile("count-$index").apply { writeText(pair.first) }
            val result = JSONObject(operations().readFile(file.name))
            assertEquals(pair.second, result.getInt("total_lines"))
            assertEquals(pair.second, result.getInt("line_count"))
        }
    }

    @Test fun scanLimitGivesByteContinuationInsteadOfInvitingSameStartLineRetry() {
        val file = temporary.newFile("huge.kt").apply { writeText("long".repeat(75_000) + "\ntarget\n") }
        val operations = operations()
        val limited = JSONObject(operations.readFile(file.name, startLine = 2))
        assertEquals("scan_limit", limited.getString("stop_reason"))
        assertEquals(0, limited.getInt("bytes_read"))
        assertTrue(limited.isNull("total_lines"))
        assertFalse(limited.getBoolean("start_line_reached"))
        assertEquals(256 * 1024L, limited.getLong("next_offset_bytes"))
        assertTrue(limited.getString("message").contains("offset_bytes="))
        assertTrue(limited.getString("message").contains("勿重试同一 start_line"))
        val continuation = limited.getJSONObject("continuation")
        assertEquals(limited.getLong("next_offset_bytes"), continuation.getLong("offset_bytes"))
        assertEquals(limited.getString("revision"), continuation.getString("expected_revision"))
        val next = JSONObject(FileToolDispatcher.execute(LocalFileToolBackend(temporary.root), "read_file", continuation))
        assertTrue(next.toString(), next.getBoolean("ok"))
        assertTrue(next.getString("content").endsWith("\ntarget\n"))
        assertFalse(next.getBoolean("truncated"))
        assertTrue(next.isNull("total_lines")) // Never invent totals for an unscanned prefix.
        file.appendText("changed")
        assertEquals("FILE_CHANGED", JSONObject(FileToolDispatcher.execute(LocalFileToolBackend(temporary.root), "read_file", continuation)).getString("code"))
    }

    @Test fun invalidUtf8AndBinaryFilesHaveExplicitFailures() {
        val text = temporary.newFile("utf8.txt").apply { writeText("中文") }
        assertEquals("NOT_UTF8_TEXT", JSONObject(operations().readFile(text.name, offsetBytes = 1)).getString("code"))
        val binary = temporary.newFile("binary.dat").apply { writeBytes(byteArrayOf(65, 0, 66)) }
        assertEquals("BINARY_FILE", JSONObject(operations().readFile(binary.name)).getString("code"))
    }

    @Test fun customWorkingDirectoryDoesNotRedefineHome() {
        val cwd = temporary.newFolder("nested")
        File(temporary.root, "config.txt").writeText("home")
        File(cwd, "config.txt").writeText("cwd")
        val operations = AgentFileOperations(LocalFileToolBackend(
            workspace = cwd, home = temporary.root,
        ))
        assertEquals("home", JSONObject(operations.readFile("~/config.txt")).getString("content"))
        assertEquals("cwd", JSONObject(operations.readFile("config.txt")).getString("content"))
    }

    @Test fun lineRangeAndLargeSingleLineReturnRecoverableOffsets() {
        val file = temporary.newFile("lines.txt").apply { writeText("一\n二\n" + "长".repeat(20_000) + "\n四") }
        val second = JSONObject(operations().readFile(file.name, startLine = 2, maxLines = 1))
        assertEquals("二\n", second.getString("content"))
        assertEquals(3, second.getInt("next_line"))
        val longLine = JSONObject(operations().readFile(file.name, startLine = 3))
        assertTrue(longLine.getBoolean("line_truncated"))
        assertEquals(3, longLine.getInt("next_line"))
        val remainder = JSONObject(operations().readFile(file.name, offsetBytes = longLine.getLong("next_offset_bytes")))
        assertEquals("长".repeat(20_000) + "\n四", longLine.getString("content") + remainder.getString("content"))
    }

    @Test fun directoryPagesEnumerateEveryEntryAndRejectChangedDirectory() {
        repeat(241) { File(temporary.root, "entry-$it").writeText("") }
        val operations = operations()
        val names = mutableSetOf<String>()
        var offset = 0
        var revision: String? = null
        do {
            val page = JSONObject(operations.listDirectory("", limit = 80, offset = offset, expectedRevision = revision))
            assertTrue(page.toString(), page.getBoolean("ok"))
            revision = page.getString("revision")
            val entries = page.getJSONArray("entries")
            for (index in 0 until entries.length()) assertTrue(names.add(entries.getJSONObject(index).getString("name")))
            offset = page.getInt("next_offset")
        } while (page.getBoolean("has_more"))
        assertEquals(241, names.size)
        val oldTime = temporary.root.lastModified()
        Files.setLastModifiedTime(temporary.root.toPath(), FileTime.fromMillis(oldTime + 10_000))
        assertEquals("STALE_CURSOR", JSONObject(operations.listDirectory("", offset = offset, expectedRevision = revision)).getString("code"))
    }

    @Test fun deepDirectoryResumesAfterOutputBudgetWithoutLosingOrRepeatingNames() {
        var directory = temporary.root
        repeat(5) { level -> directory = File(directory, "directory-$level-" + "x".repeat(70)).apply { mkdir() } }
        val expected = (0 until 90).map { "文件-" + "x".repeat(80) + "-$it.txt" }.toSet()
        expected.forEach { File(directory, it).writeText("") }
        val operations = operations()
        var offset = 0
        var revision: String? = null
        val actual = mutableListOf<String>()
        var outputLimited = false
        var rounds = 0
        do {
            val raw = operations.listDirectory(directory.path, limit = 200, offset = offset, expectedRevision = revision)
            assertTrue("JSON exceeded output budget: ${raw.length}", raw.length <= 16_000)
            val result = JSONObject(raw)
            assertTrue(result.toString(), result.getBoolean("ok"))
            val entries = result.getJSONArray("entries")
            for (index in 0 until entries.length()) actual += entries.getJSONObject(index).getString("name")
            if (result.getBoolean("has_more")) assertTrue(result.getInt("next_offset") > offset)
            offset = result.getInt("next_offset")
            revision = result.getString("revision")
            outputLimited = outputLimited || result.getString("stop_reason") == "output_limit"
            assertTrue(++rounds < 20)
        } while (result.getBoolean("has_more"))
        assertTrue(outputLimited)
        assertEquals(expected, actual.toSet())
        assertEquals(expected.size, actual.size)
    }

    @Test fun editRequiresUniqueOldTextAndKeepsFileOnFailure() {
        val file = temporary.newFile("edit.txt").apply { writeText("one one") }
        val operations = operations()
        assertEquals("MATCH_NOT_FOUND", JSONObject(operations.editFile(file.name, "missing", "x")).getString("code"))
        assertEquals("AMBIGUOUS_MATCH", JSONObject(operations.editFile(file.name, "one", "x")).getString("code"))
        assertEquals("one one", file.readText())
        val result = JSONObject(operations.editFile(file.name, "one", "二", replaceAll = true))
        assertTrue(result.toString(), result.getBoolean("ok"))
        assertTrue(result.getBoolean("atomic"))
        assertEquals(2, result.getInt("replacements"))
        assertEquals("二 二", file.readText())
    }

    @Test fun staleRevisionAndOldContentDigestPreventOverwrite() {
        val file = temporary.newFile("edit.txt").apply { writeText("original") }
        val backend = LocalFileToolBackend(temporary.root)
        val initial = backend.stat(file.path)
        file.writeText("different")
        assertEquals("FILE_CHANGED", JSONObject(AgentFileOperations(backend).editFile(file.name, "different", "new", expectedRevision = initial.revision)).getString("code"))
        try {
            backend.write(file.path, "new".toByteArray(), false, expectedSha256 = "0".repeat(64))
            throw AssertionError("digest mismatch accepted")
        } catch (error: FileToolException) { assertEquals("FILE_CHANGED", error.code) }
        assertEquals("different", file.readText())
    }

    @Test fun editsPreserveMalformedBytesAndUtf8AcrossReadBoundaries() {
        val prefix = "a".repeat(15_999).toByteArray() + byteArrayOf(0xc3.toByte(), 0x28) + "\r\n中文😀\n".toByteArray()
        val suffix = "\r\n".toByteArray() + byteArrayOf(0xff.toByte()) + "z".repeat(100).toByteArray()
        val file = temporary.newFile("mixed.txt").apply { writeBytes(prefix + "target".toByteArray() + suffix) }
        val local = LocalFileToolBackend(temporary.root)
        val original = file.readBytes()
        var digestChecked = false
        val backend = object : FileToolBackend by local {
            override fun write(path: String, bytes: ByteArray, append: Boolean, expectedRevision: String?, expectedSha256: String?): FileToolWriteResult {
                val hash = java.security.MessageDigest.getInstance("SHA-256").digest(original)
                    .joinToString("") { "%02x".format(it.toInt() and 0xff) }
                assertEquals(hash, expectedSha256)
                digestChecked = true
                return local.write(path, bytes, append, expectedRevision, expectedSha256)
            }
        }
        val result = JSONObject(AgentFileOperations(backend).editFile(file.name, "target", "替换😀"))
        assertTrue(result.toString(), result.getBoolean("ok"))
        assertTrue(digestChecked)
        assertArrayEquals(prefix + "替换😀".toByteArray() + suffix, file.readBytes())
    }

    @Test fun replacementCharactersNeverMatchMalformedBytesAndFailuresLeaveBytesUntouched() {
        val original = "text ".repeat(30).toByteArray() + byteArrayOf(0xff.toByte()) + "\nreal �\n".toByteArray()
        val file = temporary.newFile("replacement.txt").apply { writeBytes(original) }
        assertEquals("MATCH_NOT_FOUND", JSONObject(operations().editFile(file.name, "�\nreal", "bad")).getString("code"))
        assertEquals("AMBIGUOUS_MATCH", JSONObject(operations().editFile(file.name, "text", "bad")).getString("code"))
        assertArrayEquals(original, file.readBytes())
        val result = JSONObject(operations().editFile(file.name, "�", "valid"))
        assertEquals(1, result.getInt("replacements"))
        assertArrayEquals("text ".repeat(30).toByteArray() + byteArrayOf(0xff.toByte()) + "\nreal valid\n".toByteArray(), file.readBytes())
    }

    @Test fun binaryAndMostlyInvalidFilesAreNeverEdited() {
        val cases = listOf("target\u0000text".toByteArray(), "target".toByteArray() + ByteArray(100) { 1 },
            "target".toByteArray() + ByteArray(100) { 0xff.toByte() })
        val file = temporary.newFile("binary.dat")
        cases.forEach { bytes ->
            file.writeBytes(bytes)
            assertEquals("BINARY_FILE", JSONObject(operations().editFile(file.name, "target", "changed")).getString("code"))
            assertArrayEquals(bytes, file.readBytes())
        }
    }

    @Test fun malformedAndControlByteToleranceStopsAboveFivePercent() {
        val file = temporary.newFile("threshold.txt")
        for (suspicious in listOf(0xff.toByte(), 1.toByte())) {
            val allowed = "target".toByteArray() + "a".repeat(13).toByteArray() + suspicious
            file.writeBytes(allowed)
            val edited = JSONObject(operations().editFile(file.name, "target", "change"))
            assertTrue(edited.toString(), edited.getBoolean("ok"))
            assertArrayEquals("change".toByteArray() + allowed.copyOfRange(6, allowed.size), file.readBytes())
            val rejected = allowed.copyOfRange(1, allowed.size)
            file.writeBytes(rejected)
            assertEquals("BINARY_FILE", JSONObject(operations().editFile(file.name, "arget", "change")).getString("code"))
            assertArrayEquals(rejected, file.readBytes())
        }
    }

    @Test fun malformedBytesArePreservedDuringReplaceAllAndOversizeOutputIsRejected() {
        val prefix = "a".repeat(100).toByteArray() + byteArrayOf(0xff.toByte())
        val file = temporary.newFile("all.txt").apply { writeBytes(prefix + "hit hit".toByteArray()) }
        val result = JSONObject(operations().editFile(file.name, "hit", "中", replaceAll = true))
        assertEquals(2, result.getInt("replacements"))
        assertArrayEquals(prefix + "中 中".toByteArray(), file.readBytes())
        val before = file.readBytes()
        assertEquals("CONTENT_TOO_LARGE", JSONObject(operations().editFile(file.name, "中", "x".repeat(300_000), replaceAll = true)).getString("code"))
        assertArrayEquals(before, file.readBytes())
    }

    @Category(PosixIntegrationTest::class)
    @Test fun atomicOverwriteRetainsExistingPosixPermissions() {
        val file = temporary.newFile("permissions.txt").apply { writeText("original") }
        val permissions = PosixFilePermissions.fromString("rwxr-----")
        Files.setPosixFilePermissions(file.toPath(), permissions)
        val result = JSONObject(operations().writeFile(file.name, "updated"))
        assertTrue(result.toString(), result.getBoolean("ok"))
        assertTrue(result.getBoolean("atomic"))
        assertEquals("updated", file.readText())
        assertEquals(permissions, Files.getPosixFilePermissions(file.toPath()))
    }

    @Test fun symlinksResolveToAccessibleFilesOutsideWorkingDirectory() {
        val workspace = temporary.newFolder("workspace")
        val outside = temporary.newFile("outside.txt").apply { writeText("outside") }
        Files.createSymbolicLink(File(workspace, "escape").toPath(), outside.toPath())
        val result = JSONObject(AgentFileOperations(LocalFileToolBackend(workspace)).readFile("escape"))
        assertTrue(result.toString(), result.getBoolean("ok"))
        assertEquals("outside", result.getString("content"))
        assertEquals(outside.canonicalPath, result.getString("path"))
    }

    @Test fun cancellationPropagatesInsteadOfBecomingFileError() {
        val file = temporary.newFile("cancel.txt").apply { writeText("data") }
        val operations = AgentFileOperations(LocalFileToolBackend(temporary.root, isCancelled = { true }))
        try {
            operations.readFile(file.name)
            throw AssertionError("cancelled read accepted")
        } catch (_: InterruptedException) { }
    }

    @Test fun editAndLimitCheckSurviveDecoderThatBuffersIncompleteTailBytes() {
        val original = "a".repeat(15_999) + "中文结尾"
        val file = temporary.newFile("icu_boundary.txt").apply { writeText(original) }
        val backend = LocalFileToolBackend(temporary.root)
        val reader = FileToolTextReader(backend) { IcuBufferingUtf8Decoder() }
        val stat = backend.stat(file.path)

        val firstChunk = reader.read(stat, offset = 0, maxBytes = 16_000)
        assertEquals("a".repeat(15_999), firstChunk.text)
        assertEquals(15_999, firstChunk.bytesConsumed)
        assertFalse(firstChunk.eof)

        val tiny = runCatching {
            reader.read(stat, offset = 15_999, maxBytes = 1)
        }.exceptionOrNull() as FileToolException
        assertEquals("READ_LIMIT_TOO_SMALL", tiny.code)

        val operations = AgentFileOperations(backend, reader)
        val editResult = JSONObject(operations.editFile(file.name, "中文结尾", "已替换"))
        assertTrue(editResult.toString(), editResult.getBoolean("ok"))
        assertEquals(1, editResult.getInt("replacements"))
        assertEquals("a".repeat(15_999) + "已替换", file.readText())
    }

    /** 模拟 Android ICU 解码器在非 EOF 块尾把半个 UTF-8 字符吞入内部缓冲的行为。 */
    private class IcuBufferingUtf8Decoder : CharsetDecoder(Charsets.UTF_8, 1f, 1f) {
        private val delegate = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        private var bufferedCount = 0

        override fun implReset() {
            delegate.reset()
            bufferedCount = 0
        }

        override fun decodeLoop(input: ByteBuffer, out: CharBuffer): CoderResult {
            val result = delegate.decode(input, out, false)
            if (result.isUnderflow && input.hasRemaining()) {
                val tail = input.remaining()
                if (bufferedCount + tail < 4) {
                    bufferedCount += tail
                    input.position(input.limit())
                }
            }
            return result
        }
    }
}
