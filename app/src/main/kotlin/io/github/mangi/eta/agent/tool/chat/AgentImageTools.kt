package io.github.mangi.eta.agent.tool.chat

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import io.github.mangi.eta.agent.device.BoundedFileCopy
import io.github.mangi.eta.agent.device.BoundedRootCommandExecutor
import io.github.mangi.eta.agent.device.RootAccess
import io.github.mangi.eta.agent.media.AgentImageCodec
import io.github.mangi.eta.agent.media.ModelImageBudget
import io.github.mangi.eta.agent.media.RawToolImage
import io.github.mangi.eta.agent.media.ToolImageActivityPayload
import io.github.mangi.eta.agent.media.ToolImageStore
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import org.json.JSONObject

/** 读取或展示用户已明确指定的单张图片：read_image 仅作模型视觉输入，show_image 落盘受管目录并渲染到聊天卡片。 */
internal class AgentImageTools internal constructor(
    private val context: Context,
    private val executeRoot: (String) -> BoundedRootCommandExecutor.Result,
    private val rootAvailable: () -> Boolean = { RootAccess.isGranted },
    private val imageBudgetProvider: () -> ModelImageBudget = { ModelImageBudget.DEFAULT },
    private val availableWriteAllowance: (File) -> Long? = { BoundedFileCopy.availableWriteAllowance(it) },
) {
    constructor(
        context: Context,
        root: BoundedRootCommandExecutor,
        rootAvailable: () -> Boolean = { RootAccess.isGranted },
        imageBudgetProvider: () -> ModelImageBudget = { ModelImageBudget.DEFAULT },
    ) : this(
        context = context,
        executeRoot = { command ->
            root.execute(
                command = command,
                timeoutMillis = READ_TIMEOUT_MS,
                maxOutputBytes = ROOT_COMMAND_MAX_OUTPUT_BYTES,
            )
        },
        rootAvailable = rootAvailable,
        imageBudgetProvider = imageBudgetProvider,
    )

    fun readImage(args: JSONObject): AgentModelClient.ToolResult {
        val (source, sourceKind) = parseImageSource(args)
            ?: return result(error("IMAGE_PATH_DENIED", "图片路径必须是绝对路径、file URI 或已授权的 content URI"))
        val budget = imageBudgetProvider()
        return withImageFile(source, sourceKind, maxSourceBytes = null) { file ->
            val image = AgentImageCodec.fromToolFile(
                file = file,
                source = "tool_read_image",
                budget = budget,
            ) ?: return@withImageFile result(error("IMAGE_UNSUPPORTED", "文件不是可识别的图片"))
            successReadResult(source, image)
        }
    }

    fun showImage(args: JSONObject): AgentModelClient.ToolResult {
        val (source, sourceKind) = parseImageSource(args)
            ?: return result(error("IMAGE_PATH_DENIED", "图片路径必须是绝对路径、file URI 或已授权的 content URI"))
        val maxBytes = ToolImageStore.MAX_SINGLE_IMAGE_BYTES.toLong()
        return withImageFile(source, sourceKind, maxSourceBytes = maxBytes) { file ->
            val bytes = when (val read = readBytesUpTo(file, maxBytes)) {
                is ReadBytesResult.Success -> read.bytes
                ReadBytesResult.TooLarge -> return@withImageFile result(imageTooLargeError())
                ReadBytesResult.AccessDenied -> return@withImageFile result(accessDeniedError())
                ReadBytesResult.Failed -> return@withImageFile result(error("IMAGE_UNAVAILABLE", "图片读取失败"))
            }
            val saved = ToolImageStore.saveBatch(context, listOf(RawToolImage(bytes = bytes)))
            if (saved.isEmpty()) {
                return@withImageFile result(error("IMAGE_UNSUPPORTED", "文件不是可识别或受支持的图片"))
            }
            val payload = ToolImageActivityPayload(
                sourceKind = ToolImageActivityPayload.SOURCE_LOCAL,
                toolName = "show_image",
                toolTitle = displayLabelForSource(source, sourceKind),
                images = saved,
            )
            AgentModelClient.ToolResult(
                content = JSONObject()
                    .put("ok", true)
                    .put("tool", "show_image")
                    .put("path", source)
                    .put("count", saved.size)
                    .put("user_visible", true)
                    .put("display_note", "图片已直接以图片卡片渲染在用户聊天界面中，无需输出 Markdown 图片链接或本地路径。")
                    .toString(),
                command = payload.encode(),
            )
        }
    }

    private fun parseImageSource(args: JSONObject): Pair<String, ImageSourceKind>? {
        val source = args.getString("path").removePrefix("file://")
        val sourceKind = when {
            source.startsWith("content://") && !source.contains('\u0000') -> ImageSourceKind.ContentUri
            source.startsWith("/") && !source.contains('\u0000') -> ImageSourceKind.File
            else -> return null
        }
        return source to sourceKind
    }

    private fun withImageFile(
        source: String,
        sourceKind: ImageSourceKind,
        maxSourceBytes: Long?,
        block: (File) -> AgentModelClient.ToolResult,
    ): AgentModelClient.ToolResult {
        // 应用可直接读取的本地图片零拷贝流式读取，不落地额外副本。
        if (sourceKind == ImageSourceKind.File) {
            val directFile = File(source)
            if (directFile.isFile && directFile.canRead()) {
                if (maxSourceBytes != null && directFile.length() > maxSourceBytes) {
                    return result(imageTooLargeError())
                }
                return block(directFile)
            }
        }

        val cacheDir = imageCacheDirectory()
        val temporaryFile = runCatching {
            File.createTempFile("eta-read-image-", ".img", cacheDir)
        }.getOrElse {
            return result(error("IMAGE_TEMPORARY_FILE_FAILED", "无法创建图片临时文件"))
        }
        return try {
            val staged = copyAsApp(source, sourceKind, temporaryFile, cacheDir, maxSourceBytes)
            if (!staged) {
                stageWithRoot(source, sourceKind, temporaryFile, cacheDir, maxSourceBytes)?.let { failure ->
                    return result(failure)
                }
            }
            if (maxSourceBytes != null && temporaryFile.length() > maxSourceBytes) {
                return result(imageTooLargeError())
            }
            block(temporaryFile)
        } catch (_: BoundedFileCopy.TooLargeException) {
            result(imageTooLargeError())
        } catch (_: BoundedFileCopy.InsufficientStorageException) {
            result(error("IMAGE_INSUFFICIENT_STORAGE", "设备可用存储空间不足，无法暂存图片"))
        } finally {
            temporaryFile.delete()
        }
    }

    private fun stageWithRoot(
        source: String,
        sourceKind: ImageSourceKind,
        temporaryFile: File,
        cacheDir: File,
        maxSourceBytes: Long?,
    ): String? {
        if (!rootAvailable()) return accessDeniedError()
        val copyAllowance = availableWriteAllowance(cacheDir)
        if (copyAllowance != null && copyAllowance <= 0L) {
            throw BoundedFileCopy.InsufficientStorageException()
        }
        val effectiveCopyLimit = when {
            copyAllowance != null && maxSourceBytes != null -> minOf(copyAllowance, maxSourceBytes)
            copyAllowance != null -> copyAllowance
            else -> maxSourceBytes
        }
        if (sourceKind == ImageSourceKind.File) {
            // Android /system/bin/sh (mksh) 的 [ -le ] 与 $(( )) 均为 32 位有符号整数，
            // 大于 2 GiB 的可用空间或文件大小会回绕，因此仅在 shell 取字节数、在 Kotlin 侧以 64 位 Long 校验。
            val probeResult = executeRoot(imageProbeCommand(source))
            if (!probeResult.ok) return copyFailure(probeResult)
            val sourceBytes = probeResult.stdout.trim().toLongOrNull()
                ?.takeIf { it >= 0L }
                ?: return error("IMAGE_STAGE_FAILED", "Root 无法读取图片文件大小")
            if (maxSourceBytes != null && sourceBytes > maxSourceBytes) {
                return imageTooLargeError()
            }
            if (copyAllowance != null && sourceBytes > copyAllowance) {
                throw BoundedFileCopy.InsufficientStorageException()
            }
        }
        val copyResult = executeRoot(imageCopyCommand(source, sourceKind, temporaryFile, effectiveCopyLimit))
        if (isRootAccessFailure(copyResult)) return copyFailure(copyResult)
        if (maxSourceBytes != null && temporaryFile.length() > maxSourceBytes) {
            return imageTooLargeError()
        }
        if (copyAllowance != null && temporaryFile.length() > copyAllowance) {
            throw BoundedFileCopy.InsufficientStorageException()
        }
        return if (copyResult.ok) null else copyFailure(copyResult)
    }

    private fun readBytesUpTo(file: File, maxBytes: Long): ReadBytesResult = try {
        val buffer = ByteArray(8 * 1024)
        val out = ByteArrayOutputStream()
        var total = 0L
        file.inputStream().use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > maxBytes) return ReadBytesResult.TooLarge
                out.write(buffer, 0, read)
            }
        }
        ReadBytesResult.Success(out.toByteArray())
    } catch (interrupted: InterruptedIOException) {
        throw interrupted
    } catch (_: SecurityException) {
        ReadBytesResult.AccessDenied
    } catch (_: IOException) {
        ReadBytesResult.Failed
    }

    private fun displayLabelForSource(source: String, sourceKind: ImageSourceKind): String = when (sourceKind) {
        ImageSourceKind.File -> File(source).name.take(80)
        ImageSourceKind.ContentUri -> {
            val uri = Uri.parse(source)
            val queried = runCatching {
                context.contentResolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
            }.getOrNull()
                ?.substringAfterLast('/')
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.take(80)
            queried ?: uri.lastPathSegment
                ?.substringAfterLast('/')
                ?.takeIf { '.' in it }
                ?.take(80)
                .orEmpty()
        }
    }

    private fun successReadResult(
        source: String,
        image: AgentModelClient.ModelImage,
    ): AgentModelClient.ToolResult = result(
        content = JSONObject()
            .put("ok", true)
            .put("tool", "read_image")
            .put("path", source)
            .put("image_attached", true)
            .put("user_visible", false)
            .put("display_note", "此图片仅作为你的视觉输入，不会显示在用户聊天界面中；如需向用户展示请调用 show_image。")
            .toString(),
        images = listOf(image),
    )

    private fun copyAsApp(
        source: String,
        sourceKind: ImageSourceKind,
        destination: File,
        cacheDir: File,
        maxSourceBytes: Long?,
    ): Boolean = try {
        val input = when (sourceKind) {
            ImageSourceKind.File -> File(source).takeIf { it.isFile && it.canRead() }?.inputStream()
            ImageSourceKind.ContentUri -> context.contentResolver.openInputStream(Uri.parse(source))
        }
        if (input == null) {
            false
        } else {
            val declaredBytes = if (sourceKind == ImageSourceKind.File) File(source).length() else -1L
            input.use { sourceStream ->
                destination.outputStream().use { target ->
                    BoundedFileCopy.copyWithStorageReserve(
                        input = sourceStream,
                        output = target,
                        targetDirectory = cacheDir,
                        declaredBytes = declaredBytes,
                        maxBytes = maxSourceBytes,
                    )
                }
            }
            true
        }
    } catch (tooLarge: BoundedFileCopy.TooLargeException) {
        throw tooLarge
    } catch (storage: BoundedFileCopy.InsufficientStorageException) {
        throw storage
    } catch (interrupted: InterruptedIOException) {
        throw interrupted
    } catch (_: SecurityException) {
        false
    } catch (_: IOException) {
        false
    }

    internal fun imageProbeCommand(source: String): String {
        val quotedSource = shellQuote(source)
        return "[ -f $quotedSource ] || exit $EXIT_SOURCE_UNAVAILABLE; " +
            "stat -c %s -- $quotedSource || exit $EXIT_STAGE_FAILED"
    }

    internal fun imageCopyCommand(
        source: String,
        sourceKind: ImageSourceKind,
        destination: File,
        maxCopyBytes: Long?,
    ): String = when (sourceKind) {
        ImageSourceKind.File ->
            "cp -- ${shellQuote(source)} ${shellQuote(destination.absolutePath)} || exit $EXIT_STAGE_FAILED"
        ImageSourceKind.ContentUri -> if (maxCopyBytes != null) {
            val readLimit = maxCopyBytes.coerceAtMost(Long.MAX_VALUE - 1L) + 1L
            // pipefail 防止 content read 失败被 head -c 的 0 退出码吞掉；超限时即使上游因 SIGPIPE 退出，
            // Kotlin 侧仍优先按暂存文件长度识别为空间不足。
            "set -o pipefail 2>/dev/null; " +
                "content read --uri ${shellQuote(source)} 2>/dev/null | " +
                "head -c $readLimit > ${shellQuote(destination.absolutePath)} || exit $EXIT_STAGE_FAILED"
        } else {
            "content read --uri ${shellQuote(source)} 2>/dev/null > ${shellQuote(destination.absolutePath)} || exit $EXIT_STAGE_FAILED"
        }
    }

    private fun imageCacheDirectory(): File =
        context.externalCacheDir
            ?.takeIf { it.isDirectory || it.mkdirs() }
            ?: context.cacheDir

    private fun isRootAccessFailure(result: BoundedRootCommandExecutor.Result): Boolean =
        result.errorCode == "ROOT_REQUIRED" || result.errorCode == "ROOT_UNAVAILABLE"

    private fun imageTooLargeError(): String = error(
        "IMAGE_TOO_LARGE",
        "图片超过 ${ToolImageStore.MAX_SINGLE_IMAGE_BYTES / (1024 * 1024)} MiB 上限，无法在对话中展示",
    )

    private fun accessDeniedError(): String =
        error("IMAGE_ACCESS_DENIED", "Eta 无法读取此图片；请先通过文件选择器导入或授予读取权限")

    private fun copyFailure(result: BoundedRootCommandExecutor.Result): String = when {
        isRootAccessFailure(result) -> accessDeniedError()
        result.exitCode == EXIT_SOURCE_UNAVAILABLE ->
            error("IMAGE_SOURCE_UNAVAILABLE", "图片源文件不存在或当前不可读")
        result.exitCode == EXIT_STAGE_FAILED ->
            error("IMAGE_STAGE_FAILED", "Root 无法将图片复制到 Eta 临时缓存")
        result.timedOut ->
            error("IMAGE_STAGE_TIMEOUT", "读取图片超时")
        else ->
            error("IMAGE_UNAVAILABLE", "图片读取失败")
    }

    private fun error(code: String, message: String): String =
        JSONObject().put("ok", false).put("code", code).put("message", message).toString()

    private fun result(
        content: String,
        images: List<AgentModelClient.ModelImage> = emptyList(),
    ) = AgentModelClient.ToolResult(content = content, images = images)

    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    private sealed interface ReadBytesResult {
        data class Success(val bytes: ByteArray) : ReadBytesResult
        data object TooLarge : ReadBytesResult
        data object AccessDenied : ReadBytesResult
        data object Failed : ReadBytesResult
    }

    internal enum class ImageSourceKind {
        File,
        ContentUri,
    }

    internal companion object {
        const val READ_TIMEOUT_MS = 15_000L
        const val ROOT_COMMAND_MAX_OUTPUT_BYTES = 8 * 1024
        const val EXIT_SOURCE_UNAVAILABLE = 21
        const val EXIT_STAGE_FAILED = 23
    }
}
