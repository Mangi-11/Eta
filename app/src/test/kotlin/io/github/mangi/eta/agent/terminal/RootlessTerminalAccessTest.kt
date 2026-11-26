package io.github.mangi.eta.agent.terminal

import io.github.mangi.eta.testing.PosixIntegrationTest
import org.junit.experimental.categories.Category
import io.github.mangi.eta.core.AgentLogger
import java.io.File
import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RootlessTerminalAccessTest {
    @get:Rule val temporary = TemporaryFolder()

    @Category(PosixIntegrationTest::class)
    @Test fun ordinaryCommandUsesAppIdentityWithoutGrant() {
        val controller = RootShellTerminalController(NoopLogger, rootAvailable = { false })
        try {
            val result = JSONObject(controller.executeTool("terminal", JSONObject()
                .put("command", "printf hello").put("cwd", temporary.root.path)))
            assertTrue(result.toString(), result.getBoolean("ok"))
            assertEquals("user", result.getString("identity"))
            assertEquals("hello", result.getString("stdout"))
        } finally { controller.closeAll() }
    }

    @Test fun explicitRootCommandIsRejectedWithoutGrant() {
        val controller = RootShellTerminalController(NoopLogger, rootAvailable = { false })
        try {
            val result = JSONObject(controller.executeTool("terminal", JSONObject()
                .put("command", "id").put("cwd", "/").put("identity", "root")))
            assertFalse(result.getBoolean("ok"))
            assertEquals("ROOT_REQUIRED", result.getString("code"))
        } finally { controller.closeAll() }
    }

    @Category(PosixIntegrationTest::class)
    @Test fun ordinaryFileReadFollowsAccessibleLinksOutsideWorkspace() {
        val controller = RootShellTerminalController(NoopLogger, rootAvailable = { false })
        val workspace = File(TerminalRuntime.userWorkspacePath).apply { mkdirs() }
        val link = File(workspace, "test-link-${System.nanoTime()}")
        val outside = temporary.newFile("outside").apply { writeText("private") }
        try {
            Files.createSymbolicLink(link.toPath(), outside.toPath())
            val result = JSONObject(controller.fileTool("read_file", JSONObject()
                .put("path", link.path).put("max_bytes", 100)))
            assertTrue(result.toString(), result.getBoolean("ok"))
            assertEquals("private", result.getString("content"))
        } finally {
            controller.closeAll()
            Files.deleteIfExists(link.toPath())
        }
    }

    @Test fun fileToolsWriteAndReadAccessiblePathsOutsideWorkspace() {
        val controller = RootShellTerminalController(NoopLogger, rootAvailable = { false })
        val target = File(temporary.root, "notes/内存管理.md")
        try {
            val write = JSONObject(controller.fileTool("write_file", JSONObject()
                .put("path", target.path).put("content", "# 内存管理\n正文")
                .put("environment", "ANDROID").put("identity", "USER").put("unused", true)))
            assertTrue(write.toString(), write.getBoolean("ok"))
            assertEquals("# 内存管理\n正文", target.readText())
            val read = JSONObject(controller.fileTool("read_file", JSONObject()
                .put("cwd", temporary.root.path).put("path", "notes/内存管理.md")))
            assertTrue(read.toString(), read.getBoolean("ok"))
            assertEquals(target.readText(), read.getString("content"))
        } finally { controller.closeAll() }
    }

    @Test fun ordinaryReadsReportOffsetsForTheReturnedChunk() {
        val content = "a".repeat(70_000)
        val file = temporary.newFile("read-window.txt").apply { writeText(content) }
        val controller = RootShellTerminalController(
            NoopLogger,
            rootAvailable = { false },
            executionContext = TerminalExecutionContext(TerminalEnvironment.DEBIAN, null, temporary.root.path),
        )
        try {
            val first = JSONObject(controller.fileTool("read_file", JSONObject()
                .put("path", file.path).put("max_bytes", 200_000)))
            assertTrue(first.getBoolean("truncated"))
            assertEquals(first.getString("content").length, first.getInt("bytes_read"))
            val nextOffset = first.getInt("next_offset_bytes")
            assertEquals(first.getInt("bytes_read"), nextOffset)
            val second = JSONObject(controller.fileTool("read_file", JSONObject()
                .put("path", file.path).put("offset_bytes", nextOffset)
                .put("max_bytes", 200_000)))
            assertFalse(second.getBoolean("truncated"))
            assertEquals(nextOffset, second.getInt("offset_bytes"))
            assertEquals(content, first.getString("content") + second.getString("content"))
        } finally {
            controller.closeAll()
        }
    }

    private object NoopLogger : AgentLogger {
        override fun debug(message: () -> String) = Unit
        override fun info(message: String) = Unit
        override fun warn(message: String) = Unit
        override fun error(message: String, throwable: Throwable?) = Unit
    }
}
