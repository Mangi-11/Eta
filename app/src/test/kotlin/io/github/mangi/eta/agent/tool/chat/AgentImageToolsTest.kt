package io.github.mangi.eta.agent.tool.chat

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import io.github.mangi.eta.agent.device.BoundedRootCommandExecutor
import io.github.mangi.eta.agent.media.ToolImageActivityPayload
import io.github.mangi.eta.agent.media.ToolImageStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AgentImageToolsTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun rootFallbackFileReadsImageWhenAllowanceExceedsSigned32BitInt() {
        val samplePng = createPngBytes()
        val largeAllowances = listOf(
            2_147_483_648L, // 2^31，mksh 32 位下回绕为 -2147483648
            8_589_934_591L, // 0x1_FFFF_FFFF，mksh 32 位下回绕为 -1
            200_000_000_000L, // ~186 GiB，mksh 32 位下回绕为负数
        )
        val context = RuntimeEnvironment.getApplication()
        val unreadableSource = "/storage/emulated/0/Documents/test.png"

        largeAllowances.forEach { allowance ->
            val commands = mutableListOf<String>()
            var stagedDestination: File? = null
            val tools = AgentImageTools(
                context = context,
                executeRoot = { command ->
                    commands += command
                    when (commands.size) {
                        1 -> ok("${samplePng.size}\n")
                        2 -> {
                            val destination = extractDestinationFile(command)
                            stagedDestination = destination
                            destination.writeBytes(samplePng)
                            ok("")
                        }
                        else -> error("不应执行多余的 Root 命令：$command")
                    }
                },
                rootAvailable = { true },
                availableWriteAllowance = { allowance },
            )

            val toolResult = tools.readImage(JSONObject().put("path", unreadableSource))
            val payload = JSONObject(toolResult.content)

            assertTrue("allowance=$allowance 应读取成功，实际：${toolResult.content}", payload.getBoolean("ok"))
            assertFalse("read_image 应明确标注不对用户展示", payload.getBoolean("user_visible"))
            assertTrue(payload.getString("display_note").contains("show_image"))
            assertEquals(1, toolResult.images.size)
            assertEquals(2, commands.size)
            commands.forEach { cmd ->
                assertFalse("不应依赖 mksh 32 位比较：$cmd", cmd.contains(" -le "))
                assertFalse("不应依赖 mksh 32 位算术：$cmd", cmd.contains("$(("))
            }
            assertFalse("临时缓存文件应在返回前删除", stagedDestination!!.exists())
        }
    }

    @Test
    fun rootFallbackFileRejectsBeforeCopyWhenFileSizeExceedsLargeAllowance() {
        val context = RuntimeEnvironment.getApplication()
        val commands = mutableListOf<String>()
        val tools = AgentImageTools(
            context = context,
            executeRoot = { command ->
                commands += command
                ok("6000000000\n")
            },
            rootAvailable = { true },
            availableWriteAllowance = { 5_000_000_000L },
        )

        val payload = JSONObject(
            tools.readImage(JSONObject().put("path", "/storage/emulated/0/Documents/huge.png")).content,
        )

        assertFalse(payload.getBoolean("ok"))
        assertEquals("IMAGE_INSUFFICIENT_STORAGE", payload.getString("code"))
        assertEquals("预检超限时不应执行 cp 写入磁盘", 1, commands.size)
        assertTrue(commands.single().contains("stat -c %s -- "))
    }

    @Test
    fun rootFallbackFileRejectsInvalidStatOutputAndPostCopyGrowth() {
        val context = RuntimeEnvironment.getApplication()
        listOf("", "not-a-number\n", "-12\n").forEach { badStatStdout ->
            val commands = mutableListOf<String>()
            val tools = AgentImageTools(
                context = context,
                executeRoot = { command ->
                    commands += command
                    ok(badStatStdout)
                },
                rootAvailable = { true },
                availableWriteAllowance = { 200_000_000_000L },
            )
            val payload = JSONObject(
                tools.readImage(JSONObject().put("path", "/storage/emulated/0/Documents/test.png")).content,
            )
            assertEquals("IMAGE_STAGE_FAILED", payload.getString("code"))
            assertEquals(1, commands.size)
        }

        var stagedFile: File? = null
        var call = 0
        val growingTools = AgentImageTools(
            context = context,
            executeRoot = { command ->
                if (++call == 1) {
                    ok("1024\n")
                } else {
                    val destination = extractDestinationFile(command)
                    stagedFile = destination
                    destination.writeBytes(ByteArray(4096))
                    ok("")
                }
            },
            rootAvailable = { true },
            availableWriteAllowance = { 2048L },
        )
        val growingPayload = JSONObject(
            growingTools.readImage(JSONObject().put("path", "/storage/emulated/0/Documents/growing.png")).content,
        )
        assertEquals("IMAGE_INSUFFICIENT_STORAGE", growingPayload.getString("code"))
        assertFalse(stagedFile!!.exists())
    }

    @Test
    fun rootFallbackContentUriSupportsLargeAllowanceAndMapsPipeFailures() {
        val samplePng = createPngBytes()
        val context = RuntimeEnvironment.getApplication()
        val uri = "content://com.example.provider/images/42"
        shadowOf(context.contentResolver).registerInputStream(
            Uri.parse(uri),
            object : InputStream() {
                override fun read(): Int = throw SecurityException("permission denied")
            },
        )

        var capturedCommand = ""
        val successTools = AgentImageTools(
            context = context,
            executeRoot = { command ->
                capturedCommand = command
                extractRedirectDestinationFile(command).writeBytes(samplePng)
                ok("")
            },
            rootAvailable = { true },
            availableWriteAllowance = { 200_000_000_000L },
        )
        val okResult = successTools.readImage(JSONObject().put("path", uri))
        assertTrue(JSONObject(okResult.content).getBoolean("ok"))
        assertEquals(1, okResult.images.size)
        assertTrue(capturedCommand.contains("set -o pipefail 2>/dev/null;"))
        assertTrue(capturedCommand.contains("head -c 200000000001"))
        assertFalse(capturedCommand.contains(" -le "))
        assertFalse(capturedCommand.contains("$(("))

        // 流超出可用空间导致 head -c 截断并触发上游 SIGPIPE 时，仍按暂存文件长度报空间不足。
        val overflowTools = AgentImageTools(
            context = context,
            executeRoot = { command ->
                extractRedirectDestinationFile(command).writeBytes(ByteArray(1025))
                failed(exitCode = AgentImageTools.EXIT_STAGE_FAILED)
            },
            rootAvailable = { true },
            availableWriteAllowance = { 1024L },
        )
        val overflowPayload = JSONObject(overflowTools.readImage(JSONObject().put("path", uri)).content)
        assertEquals("IMAGE_INSUFFICIENT_STORAGE", overflowPayload.getString("code"))

        // content read 失败（0 字节 + 管道非零退出）时返回 IMAGE_STAGE_FAILED，不误报 IMAGE_UNSUPPORTED。
        val pipeFailedTools = AgentImageTools(
            context = context,
            executeRoot = { failed(exitCode = AgentImageTools.EXIT_STAGE_FAILED) },
            rootAvailable = { true },
            availableWriteAllowance = { 200_000_000_000L },
        )
        val pipeFailedPayload = JSONObject(pipeFailedTools.readImage(JSONObject().put("path", uri)).content)
        assertEquals("IMAGE_STAGE_FAILED", pipeFailedPayload.getString("code"))
    }

    @Test
    fun rootFallbackMapsRootRevocationTimeoutMissingSourceAndNoRoot() {
        val context = RuntimeEnvironment.getApplication()
        val path = "/storage/emulated/0/Documents/missing.png"

        var executedWhenNoRoot = false
        val noRootTools = AgentImageTools(
            context = context,
            executeRoot = {
                executedWhenNoRoot = true
                ok("")
            },
            rootAvailable = { false },
        )
        assertEquals(
            "IMAGE_ACCESS_DENIED",
            JSONObject(noRootTools.readImage(JSONObject().put("path", path)).content).getString("code"),
        )
        assertFalse(executedWhenNoRoot)

        val cases = listOf(
            BoundedRootCommandExecutor.Result.failed("ROOT_REQUIRED") to "IMAGE_ACCESS_DENIED",
            BoundedRootCommandExecutor.Result.failed("ROOT_UNAVAILABLE") to "IMAGE_ACCESS_DENIED",
            failed(exitCode = AgentImageTools.EXIT_SOURCE_UNAVAILABLE) to "IMAGE_SOURCE_UNAVAILABLE",
            failed(exitCode = -2, timedOut = true) to "IMAGE_STAGE_TIMEOUT",
        )
        cases.forEach { (rootResult, expectedCode) ->
            val tools = AgentImageTools(
                context = context,
                executeRoot = { rootResult },
                rootAvailable = { true },
                availableWriteAllowance = { 200_000_000_000L },
            )
            val actualCode = JSONObject(tools.readImage(JSONObject().put("path", path)).content).getString("code")
            assertEquals(expectedCode, actualCode)
        }
    }

    @Test
    fun generatedCommandsQuoteSpecialPathsAndPassShellSyntaxCheck() {
        val context = RuntimeEnvironment.getApplication()
        val tools = AgentImageTools(
            context = context,
            executeRoot = { ok("") },
            rootAvailable = { true },
        )
        val trickyPath = "/storage/emulated/0/a b'\"\$(touch pwn)`id`\n-leading.png"
        val destination = temporaryFolder.newFile("dest.img")

        val commands = listOf(
            tools.imageProbeCommand(trickyPath),
            tools.imageCopyCommand(trickyPath, AgentImageTools.ImageSourceKind.File, destination, 200_000_000_000L),
            tools.imageCopyCommand(
                "content://com.example/a'b \$(id)",
                AgentImageTools.ImageSourceKind.ContentUri,
                destination,
                200_000_000_000L,
            ),
            tools.imageCopyCommand(
                "content://com.example/plain",
                AgentImageTools.ImageSourceKind.ContentUri,
                destination,
                null,
            ),
        )

        commands.forEach { command ->
            assertFalse("命令不应出现 32 位 shell 数值比较：$command", command.contains(" -le "))
            assertShellSyntaxValid(command)
        }
        assertTrue(commands[0].contains("'/storage/emulated/0/a b'\\''\"\$(touch pwn)`id`\n-leading.png'"))
    }

    @Test
    fun showImagePersistsLocalImageAndEmitsDisplayPayloadWithoutModelAttachment() {
        val context = RuntimeEnvironment.getApplication()
        val imageFile = temporaryFolder.newFile("wolf-1.png").apply {
            writeBytes(createPngBytes())
        }
        val tools = AgentImageTools(
            context = context,
            executeRoot = { error("直接可读文件不应走 Root") },
            rootAvailable = { false },
        )

        val result = tools.showImage(JSONObject().put("path", "file://${imageFile.absolutePath}"))
        val json = JSONObject(result.content)
        val payload = ToolImageActivityPayload.decode(result.command)

        assertTrue(json.getBoolean("ok"))
        assertTrue(json.getBoolean("user_visible"))
        assertEquals(1, json.getInt("count"))
        assertTrue("show_image 不应回传视觉附件给模型", result.images.isEmpty())
        assertEquals(ToolImageActivityPayload.SOURCE_LOCAL, payload?.sourceKind)
        assertEquals("wolf-1.png", payload?.toolTitle)
        assertEquals(1, payload?.images?.size)
        val savedFile = File(payload!!.images.single().filePath)
        assertTrue(ToolImageStore.isManagedToolImageFile(context, savedFile))
    }

    @Test
    fun showImageRejectsOversizedLocalAndRootFiles() {
        val context = RuntimeEnvironment.getApplication()
        val tooLargeBytes = ToolImageStore.MAX_SINGLE_IMAGE_BYTES + 1
        val oversizedFile = temporaryFolder.newFile("huge.png").apply {
            writeBytes(ByteArray(tooLargeBytes))
        }
        val directTools = AgentImageTools(
            context = context,
            executeRoot = { error("直接可读文件不应走 Root") },
            rootAvailable = { false },
        )
        val directPayload = JSONObject(
            directTools.showImage(JSONObject().put("path", oversizedFile.absolutePath)).content,
        )
        assertFalse(directPayload.getBoolean("ok"))
        assertEquals("IMAGE_TOO_LARGE", directPayload.getString("code"))

        val commands = mutableListOf<String>()
        val rootTools = AgentImageTools(
            context = context,
            executeRoot = { command ->
                commands += command
                ok("$tooLargeBytes\n")
            },
            rootAvailable = { true },
            availableWriteAllowance = { 200_000_000_000L },
        )
        val rootPayload = JSONObject(
            rootTools.showImage(JSONObject().put("path", "/storage/emulated/0/Pictures/huge.png")).content,
        )
        assertFalse(rootPayload.getBoolean("ok"))
        assertEquals("IMAGE_TOO_LARGE", rootPayload.getString("code"))
        assertEquals("超限文件应在 cp 前被拒绝", 1, commands.size)
    }

    @Test
    fun showImageSupportsRootFallbackForUnreadableFile() {
        val context = RuntimeEnvironment.getApplication()
        val samplePng = createPngBytes()
        val commands = mutableListOf<String>()
        var stagedDestination: File? = null
        val tools = AgentImageTools(
            context = context,
            executeRoot = { command ->
                commands += command
                when (commands.size) {
                    1 -> ok("${samplePng.size}\n")
                    2 -> {
                        stagedDestination = extractDestinationFile(command)
                        stagedDestination.writeBytes(samplePng)
                        ok("")
                    }
                    else -> error("不应执行多余的 Root 命令：$command")
                }
            },
            rootAvailable = { true },
            availableWriteAllowance = { 200_000_000_000L },
        )

        val result = tools.showImage(JSONObject().put("path", "/storage/emulated/0/Pictures/Magpie/wolf-1.png"))
        val json = JSONObject(result.content)
        val payload = ToolImageActivityPayload.decode(result.command)

        assertTrue(json.getBoolean("ok"))
        assertTrue(json.getBoolean("user_visible"))
        assertTrue(result.images.isEmpty())
        assertEquals("wolf-1.png", payload?.toolTitle)
        assertTrue(ToolImageStore.isManagedToolImageFile(context, File(payload!!.images.single().filePath)))
        assertFalse("临时缓存文件应在返回前删除", stagedDestination!!.exists())
    }

    @Test
    fun showImageRejectsOversizedContentUriDuringAppCopyWithoutReadingPastLimit() {
        val context = RuntimeEnvironment.getApplication()
        val uri = Uri.parse("content://com.example.provider/media/oversized")
        var totalRead = 0L
        val endlessStream = object : InputStream() {
            override fun read(): Int {
                totalRead += 1
                return 0
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                totalRead += len
                return len
            }
        }
        shadowOf(context.contentResolver).registerInputStream(uri, endlessStream)
        val tools = AgentImageTools(
            context = context,
            executeRoot = { error("App 侧已识别超限时不应降级调用 Root") },
            rootAvailable = { true },
        )

        val payload = JSONObject(tools.showImage(JSONObject().put("path", uri.toString())).content)

        assertFalse(payload.getBoolean("ok"))
        assertEquals("IMAGE_TOO_LARGE", payload.getString("code"))
        assertTrue(
            "超限 content:// 流应在刚超过上限时中止，实际读取=$totalRead",
            totalRead <= ToolImageStore.MAX_SINGLE_IMAGE_BYTES + 128L * 1024L,
        )
    }

    @Test
    fun showImageHandlesMediaStoreContentUriWithoutExposingRawToolNameAndRejectsNonImage() {
        val context = RuntimeEnvironment.getApplication()
        val uri = Uri.parse("content://media/external/images/media/12345")
        shadowOf(context.contentResolver).registerInputStream(uri, createPngBytes().inputStream())
        val tools = AgentImageTools(
            context = context,
            executeRoot = { error("直接可读 content URI 不应走 Root") },
            rootAvailable = { false },
        )

        val result = tools.showImage(JSONObject().put("path", uri.toString()))
        val json = JSONObject(result.content)
        val payload = ToolImageActivityPayload.decode(result.command)

        assertTrue(json.getBoolean("ok"))
        assertEquals(ToolImageActivityPayload.SOURCE_LOCAL, payload?.sourceKind)
        assertEquals("", payload?.toolTitle)
        assertEquals("", payload?.displaySourceLabel())

        val textFile = temporaryFolder.newFile("note.txt").apply {
            writeText("not an image")
        }
        val invalid = JSONObject(tools.showImage(JSONObject().put("path", textFile.absolutePath)).content)
        assertFalse(invalid.getBoolean("ok"))
        assertEquals("IMAGE_UNSUPPORTED", invalid.getString("code"))
    }

    private fun createPngBytes(): ByteArray {
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.rgb(42, 128, 220))
        return try {
            ByteArrayOutputStream().use { output ->
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
                output.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun assertShellSyntaxValid(script: String) {
        val process = ProcessBuilder("/bin/sh", "-n", "-c", script)
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().readText()
        val exitCode = process.waitFor()
        assertEquals("shell 语法校验失败：$output\n脚本：$script", 0, exitCode)
    }

    private fun extractDestinationFile(cpCommand: String): File {
        val match = Regex("cp -- '.*?' '([^']+)'").find(cpCommand)
            ?: error("无法从 cp 命令解析目标路径：$cpCommand")
        return File(match.groupValues[1])
    }

    private fun extractRedirectDestinationFile(contentCommand: String): File {
        val match = Regex("> '([^']+)'").find(contentCommand)
            ?: error("无法从重定向命令解析目标路径：$contentCommand")
        return File(match.groupValues[1])
    }

    private fun ok(stdout: String) = BoundedRootCommandExecutor.Result(
        exitCode = 0,
        stdout = stdout,
        stderr = "",
        timedOut = false,
        truncated = false,
    )

    private fun failed(exitCode: Int, timedOut: Boolean = false) = BoundedRootCommandExecutor.Result(
        exitCode = exitCode,
        stdout = "",
        stderr = "",
        timedOut = timedOut,
        truncated = false,
    )
}
