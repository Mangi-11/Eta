package io.github.mangi.eta.agent.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import java.io.File
import java.io.IOException
import java.util.UUID

internal data class RawToolImage(
    val bytes: ByteArray,
    val mimeHint: String = "image/png",
)

/**
 * 管理外部工具（如 MCP）返回图片的本地受管原图存储：
 * - 独立于 AI 生图画廊目录，避免污染用户生图作品集；
 * - 入库前严格校验文件头魔数、像素面积上限（防解压炸弹）并检测透明深色图；
 * - 原子写入并按总容量与文件数执行轻量 LRU 淘汰。
 */
internal object ToolImageStore {
    private const val DIR_NAME = "mcp_tool_images"
    internal const val MAX_SINGLE_IMAGE_BYTES = 5 * 1024 * 1024
    internal const val MAX_IMAGE_PIXELS = 36_000_000L
    internal const val MAX_IMAGE_EDGE_PX = 16_384
    internal const val MAX_TOTAL_STORAGE_BYTES = 120L * 1024L * 1024L
    internal const val MAX_STORED_FILES = 300
    private const val ALPHA_SAMPLE_MAX_EDGE = 64

    private val storageLock = Any()

    fun storageDir(context: Context): File =
        File(context.applicationContext.filesDir, DIR_NAME).apply { mkdirs() }

    /** 每次读取或分享前均验证 canonical path，防止备份导入篡改载荷读取私有目录其他文件。 */
    fun isManagedToolImageFile(context: Context, file: File): Boolean = runCatching {
        val root = storageDir(context).canonicalFile
        val target = file.canonicalFile
        target.isFile &&
            target.path.startsWith(root.path + File.separator) &&
            !target.name.endsWith(".tmp") &&
            !target.name.endsWith(".bak")
    }.getOrDefault(false)

    fun saveBatch(
        context: Context,
        inputs: List<RawToolImage>,
        maxTotalBytes: Long = MAX_TOTAL_STORAGE_BYTES,
        maxFiles: Int = MAX_STORED_FILES,
    ): List<ToolImageActivityPayload.ToolImageItem> {
        if (inputs.isEmpty()) return emptyList()
        val dir = storageDir(context)
        val saved = mutableListOf<ToolImageActivityPayload.ToolImageItem>()
        val protectedPaths = HashSet<String>(inputs.size)

        inputs.forEach { input ->
            val inspected = inspectAndValidate(input) ?: return@forEach
            val ext = extensionForMime(inspected.mimeType)
            val id = "mcpimg_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}"
            val tempFile = File(dir, ".$id.tmp")
            val targetFile = File(dir, "$id.$ext")
            try {
                if (!dir.exists()) dir.mkdirs()
                tempFile.writeBytes(input.bytes)
                val published = synchronized(storageLock) {
                    if (!dir.exists()) dir.mkdirs()
                    tempFile.renameTo(targetFile)
                }
                if (!published) {
                    try { tempFile.delete() } catch (_: Throwable) {}
                    throw IOException("Failed to publish tool image")
                }
                protectedPaths += targetFile.absolutePath
                saved += ToolImageActivityPayload.ToolImageItem(
                    id = id,
                    filePath = targetFile.absolutePath,
                    mimeType = inspected.mimeType,
                    width = inspected.width,
                    height = inspected.height,
                    bytes = input.bytes.size.toLong(),
                    preferLightCanvas = inspected.preferLightCanvas,
                )
            } catch (throwable: Throwable) {
                try { if (tempFile.exists()) tempFile.delete() } catch (_: Throwable) {}
                AndroidAgentLogger.warn("ToolImageStore save failed: type=${throwable.safeLogType()}")
            }
        }

        if (saved.isNotEmpty()) {
            synchronized(storageLock) {
                trimBudgetLocked(dir, protectedPaths, maxTotalBytes, maxFiles)
            }
        }
        return saved
    }

    private data class InspectedImage(
        val mimeType: String,
        val width: Int,
        val height: Int,
        val preferLightCanvas: Boolean,
    )

    private fun inspectAndValidate(input: RawToolImage): InspectedImage? {
        val bytes = input.bytes
        if (bytes.isEmpty() || bytes.size > MAX_SINGLE_IMAGE_BYTES) return null
        if (!bytes.hasSupportedImageMagic()) return null

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val width = bounds.outWidth
        val height = bounds.outHeight
        if (width <= 0 || height <= 0) return null
        if (width > MAX_IMAGE_EDGE_PX || height > MAX_IMAGE_EDGE_PX) return null
        if (width.toLong() * height.toLong() > MAX_IMAGE_PIXELS) return null

        val mimeType = sniffMimeType(bytes)
            ?: bounds.outMimeType?.takeIf { it.startsWith("image/", ignoreCase = true) }?.lowercase()
            ?: input.mimeHint.normalizedAgentImageMimeType()
        val preferLightCanvas = if (mimeType in ALPHA_CAPABLE_MIMES) {
            detectPreferLightCanvas(bytes, width, height)
        } else {
            false
        }
        return InspectedImage(
            mimeType = mimeType,
            width = width,
            height = height,
            preferLightCanvas = preferLightCanvas,
        )
    }

    /**
     * 对可能含透明通道的图片做极低开销缩略采样（最长边 <= 64px），识别“透明底 + 深色线条/文字”
     * （如 Mermaid、Matplotlib、LaTeX 公式、二维码），避免深色模式下完全隐身。
     */
    internal fun detectPreferLightCanvas(bytes: ByteArray, width: Int, height: Int): Boolean {
        var sample = 1
        val maxEdge = maxOf(width, height)
        while (maxEdge / (sample * 2) >= ALPHA_SAMPLE_MAX_EDGE) {
            sample *= 2
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bitmap = runCatching {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        }.getOrNull() ?: return false
        return try {
            val bw = bitmap.width
            val bh = bitmap.height
            val total = bw * bh
            if (total <= 0) return false
            val pixels = IntArray(total)
            bitmap.getPixels(pixels, 0, bw, 0, 0, bw, bh)
            var transparentCount = 0
            var opaqueCount = 0
            var opaqueLuminanceSum = 0.0
            for (pixel in pixels) {
                val alpha = Color.alpha(pixel)
                if (alpha < 200) {
                    transparentCount += 1
                } else {
                    opaqueCount += 1
                    val r = Color.red(pixel) / 255.0
                    val g = Color.green(pixel) / 255.0
                    val b = Color.blue(pixel) / 255.0
                    opaqueLuminanceSum += 0.2126 * r + 0.7152 * g + 0.0722 * b
                }
            }
            val transparentRatio = transparentCount.toDouble() / total.toDouble()
            if (transparentRatio < 0.12 || opaqueCount == 0) return false
            val avgLuminance = opaqueLuminanceSum / opaqueCount.toDouble()
            avgLuminance < 0.45 || (transparentRatio >= 0.35 && avgLuminance < 0.60)
        } finally {
            bitmap.recycle()
        }
    }

    private fun trimBudgetLocked(
        dir: File,
        protectedPaths: Set<String>,
        maxTotalBytes: Long,
        maxFiles: Int,
    ) {
        val managedFiles = dir.listFiles()
            ?.filter {
                it.isFile &&
                    !it.name.endsWith(".tmp") &&
                    !it.name.endsWith(".bak")
            }
            ?.sortedBy { it.lastModified() }
            ?: return
        var totalBytes = managedFiles.sumOf { it.length() }
        var remainingCount = managedFiles.size
        if (totalBytes <= maxTotalBytes && remainingCount <= maxFiles) return
        for (file in managedFiles) {
            if (totalBytes <= maxTotalBytes && remainingCount <= maxFiles) break
            if (file.absolutePath in protectedPaths) continue
            val size = file.length()
            if (runCatching { file.delete() }.getOrDefault(false)) {
                totalBytes = (totalBytes - size).coerceAtLeast(0L)
                remainingCount = (remainingCount - 1).coerceAtLeast(0)
            }
        }
    }

    internal fun sniffMimeType(bytes: ByteArray): String? {
        if (bytes.size >= 8 &&
            bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()
        ) return "image/png"
        if (bytes.size >= 3 &&
            bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()
        ) return "image/jpeg"
        if (bytes.size >= 6 &&
            bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte()
        ) return "image/gif"
        if (bytes.size >= 12 &&
            bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() && bytes[11] == 'P'.code.toByte()
        ) return "image/webp"
        if (bytes.size >= 12 &&
            bytes[4] == 'f'.code.toByte() && bytes[5] == 't'.code.toByte() &&
            bytes[6] == 'y'.code.toByte() && bytes[7] == 'p'.code.toByte()
        ) {
            val brand = String(bytes, 8, 4, Charsets.US_ASCII)
            if (brand in setOf("heic", "heix", "hevc", "hevx", "mif1", "msf1")) return "image/heif"
            if (brand in setOf("avif", "avis")) return "image/avif"
        }
        return null
    }

    private fun extensionForMime(mimeType: String): String = when (mimeType.lowercase()) {
        "image/jpeg", "image/jpg" -> "jpg"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        "image/heif", "image/heic" -> "heic"
        "image/avif" -> "avif"
        else -> "png"
    }

    private val ALPHA_CAPABLE_MIMES = setOf("image/png", "image/webp", "image/gif", "image/avif")
}
