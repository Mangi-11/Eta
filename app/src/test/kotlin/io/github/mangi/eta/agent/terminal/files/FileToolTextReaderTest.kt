package io.github.mangi.eta.agent.terminal.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileToolTextReaderTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun resumedReadStartsAtTheCompleteCharacterBeforeTheByteBoundary() {
        val prefix = "a".repeat(FileToolReadLimits.MAX_BYTES - 2)
        val tail = "😀終\n"
        folder.newFile("multibyte.txt").writeText(prefix + tail)
        val backend = LocalFileToolBackend(folder.root)
        val stat = backend.stat("multibyte.txt")
        val reader = FileToolTextReader(backend)

        val first = reader.read(stat, offset = 0, maxBytes = FileToolReadLimits.MAX_BYTES)
        assertEquals(prefix, first.text)
        assertEquals(prefix.length, first.bytesConsumed)
        assertFalse(first.eof)

        val second = reader.read(stat, offset = first.bytesConsumed.toLong(), maxBytes = FileToolReadLimits.MAX_BYTES)
        assertEquals(tail, second.text)
        assertEquals(tail.toByteArray(Charsets.UTF_8).size, second.bytesConsumed)
        assertTrue(second.eof)
    }
}
