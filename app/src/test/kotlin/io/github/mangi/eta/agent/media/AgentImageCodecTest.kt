package io.github.mangi.eta.agent.media

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.util.Base64
import io.github.mangi.eta.data.model.ProviderTypes
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AgentImageCodecTest {
    @Test
    fun screenBitmapUsesFullResolutionPngWithoutChangingPixels() {
        val bitmap = patternedBitmap(width = 1_200, height = 2_400)
        try {
            val image = AgentImageCodec.fromScreenBitmap(bitmap, source = "screen")
            val width = image.width ?: error("缺少图片宽度")
            val height = image.height ?: error("缺少图片高度")
            val decoded = BitmapFactory.decodeByteArray(
                image.reference.decodeDataUrl(),
                0,
                image.bytes,
            ) ?: error("无法解码模型截图")

            assertEquals("image/png", image.mimeType)
            assertTrue(image.reference.startsWith("data:image/png;base64,"))
            assertTrue(image.preserveOriginal)
            assertEquals(bitmap.width, width)
            assertEquals(bitmap.height, height)
            assertTrue(bitmap.sameAs(decoded))
            decoded.recycle()
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun assistantScreenContextPreservesFullResolutionAndPixels() {
        val bitmap = patternedBitmap(width = 1_440, height = 3_200)
        try {
            val image = AgentImageCodec.fromScreenContextBitmap(
                bitmap,
                source = "screen_context",
            )
            val width = image.width ?: error("缺少图片宽度")
            val height = image.height ?: error("缺少图片高度")

            assertEquals("image/png", image.mimeType)
            assertTrue(image.reference.startsWith("data:image/png;base64,"))
            assertTrue(image.preserveOriginal)
            assertEquals(bitmap.width, width)
            assertEquals(bitmap.height, height)
            val bytes = image.reference.decodeDataUrl()
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: error("截图无法解码")
            try { assertTrue(bitmap.sameAs(decoded)) } finally { decoded.recycle() }
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun encodedScreenBytesNeverLosePixelsOrDimensions() {
        val bitmap = patternedBitmap(width = 900, height = 1_800)
        val png = ByteArrayOutputStream().use { output ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
            output.toByteArray()
        }
        try {
            val image = AgentImageCodec.fromScreenBytes(png, source = "screen")
            val encoded = image.reference.decodeDataUrl()
            assertArrayEquals(png, encoded)
            assertEquals("image/png", image.mimeType)
            assertTrue(image.preserveOriginal)
            val decoded = BitmapFactory.decodeByteArray(encoded, 0, encoded.size)
                ?: error("无法解码模型截图")

            assertEquals(bitmap.width, image.width)
            assertEquals(bitmap.height, image.height)
            assertTrue(bitmap.sameAs(decoded))
            decoded.recycle()
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun guiScreenBitmapScalesToCompactJpegWithinBudget() {
        val bitmap = patternedBitmap(width = 1_440, height = 3_200)
        try {
            val fullPng = AgentImageCodec.fromScreenBitmap(bitmap, source = "screen")
            val guiImage = AgentImageCodec.fromGuiScreenBitmap(bitmap, source = "screen")
            val width = guiImage.width ?: error("缺少图片宽度")
            val height = guiImage.height ?: error("缺少图片高度")

            assertEquals("image/jpeg", guiImage.mimeType)
            assertTrue(guiImage.reference.startsWith("data:image/jpeg;base64,"))
            org.junit.Assert.assertFalse(guiImage.preserveOriginal)
            assertEquals(705, width)
            assertEquals(1_568, height)
            assertTrue(guiImage.bytes <= ModelImageBudget.GUI_SCREEN_MAX_BYTES)
            assertTrue("GUI 截图应显著小于无损 PNG：gui=${guiImage.bytes}, png=${fullPng.bytes}", guiImage.bytes < fullPng.bytes)
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun guiScreenBytesDecodesAndCompressesToCompactJpeg() {
        val bitmap = patternedBitmap(width = 1_440, height = 3_200)
        val rawPng = ByteArrayOutputStream().use { output ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
            output.toByteArray()
        }
        bitmap.recycle()

        val guiImage = AgentImageCodec.fromGuiScreenBytes(rawPng, source = "screen")
        assertEquals("image/jpeg", guiImage.mimeType)
        org.junit.Assert.assertFalse(guiImage.preserveOriginal)
        assertTrue(maxOf(guiImage.width!!, guiImage.height!!) <= ModelImageBudget.GUI_SCREEN_MAX_EDGE_PX)
        assertTrue(guiImage.bytes <= ModelImageBudget.GUI_SCREEN_MAX_BYTES)
    }

    @Test
    fun ordinaryAttachmentStillUsesJpegAndKeepsDimensions() {
        val bitmap = patternedBitmap(width = 2_400, height = 1_600)
        val original = ByteArrayOutputStream().use { output ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 100, output)
            output.toByteArray()
        }
        bitmap.recycle()

        val image = AgentImageCodec.fromAttachmentBytes(
            bytes = original,
            source = "user_attach",
            mimeHint = "image/jpeg",
        )
        val width = image.width ?: error("缺少图片宽度")
        val height = image.height ?: error("缺少图片高度")

        assertEquals("image/jpeg", image.mimeType)
        assertEquals(2_400, width)
        assertEquals(1_600, height)
        val encoded = image.reference.decodeDataUrl()
        assertEquals(encoded.size, image.bytes)
        val decoded = BitmapFactory.decodeByteArray(encoded, 0, encoded.size) ?: error("附件无法解码")
        try {
            assertEquals(2_400, decoded.width)
            assertEquals(1_600, decoded.height)
        } finally { decoded.recycle() }
        org.junit.Assert.assertFalse(image.preserveOriginal)
    }

    @Test
    fun ordinaryPngAttachmentStillUsesJpegCompatibilityEncoding() {
        val bitmap = patternedBitmap(width = 96, height = 96)
        val original = ByteArrayOutputStream().use { output ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
            output.toByteArray()
        }
        bitmap.recycle()

        val image = AgentImageCodec.fromAttachmentBytes(
            bytes = original,
            source = "user_attach",
            mimeHint = "image/png",
        )

        assertEquals("image/jpeg", image.mimeType)
        assertTrue(image.reference.startsWith("data:image/jpeg;base64,"))
        assertEquals(image.reference.decodeDataUrl().size, image.bytes)
        org.junit.Assert.assertFalse(image.preserveOriginal)
        assertEquals(96, image.width)
        assertEquals(96, image.height)
    }

    @Test
    fun fileToolImageUsesJpegAndKeepsDimensions() {
        val context = RuntimeEnvironment.getApplication()
        val sourceFile = File(context.cacheDir, "tool-image-${System.nanoTime()}.jpg")
        val bitmap = patternedBitmap(width = 3_200, height = 2_400)
        FileOutputStream(sourceFile).use { output ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 100, output)
        }
        bitmap.recycle()

        try {
            val image = AgentImageCodec.fromToolFile(sourceFile, "tool_read_image")
                ?: error("无法压缩文件工具图片")
            val width = image.width ?: error("缺少图片宽度")
            val height = image.height ?: error("缺少图片高度")

            assertEquals("image/jpeg", image.mimeType)
            assertEquals(3_200, width)
            assertEquals(2_400, height)
            assertTrue(image.bytes < sourceFile.length())
        } finally {
            sourceFile.delete()
        }
    }

    @Test
    fun chatPreviewIsIndependentFromTheOriginalFile() {
        val context = RuntimeEnvironment.getApplication()
        val sourceFile = File(context.cacheDir, "image-preview-${System.nanoTime()}.jpg")
        val bitmap = patternedBitmap(width = 2_400, height = 1_600)
        FileOutputStream(sourceFile).use { output ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 100, output)
        }
        bitmap.recycle()
        val originalSize = sourceFile.length()
        try {
            val source = AgentImageCodec.fromTransferReference(
                context = context,
                value = sourceFile.absolutePath,
                source = "user_attach",
            ) ?: error("无法读取测试图片")
            val preview = AgentImageCodec.previewFromReference(context, source)
                ?: error("无法生成测试预览")

            assertEquals(sourceFile.absolutePath, source.reference)
            assertEquals("image/jpeg", preview.mimeType)
            assertTrue(maxOf(preview.width!!, preview.height!!) <= CHAT_PREVIEW_MAX_LONG_EDGE)
            assertTrue(preview.width < 2_400)
            assertEquals(originalSize, sourceFile.length())
        } finally {
            sourceFile.delete()
        }
    }

    @Test
    fun pickedAttachmentPreviewDoesNotReopenThePickerUri() {
        val context = RuntimeEnvironment.getApplication()
        val sourceFile = File(context.cacheDir, "picked-image-${System.nanoTime()}.jpg")
        val bitmap = patternedBitmap(width = 2_400, height = 1_600)
        FileOutputStream(sourceFile).use { output ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 100, output)
        }
        bitmap.recycle()

        val attachment = AgentImageCodec.fromReference(
            context = context,
            value = sourceFile.absolutePath,
            source = "user_attach",
        ) ?: error("无法读取测试图片")
        assertTrue(sourceFile.delete())

        val preview = AgentImageCodec.previewFromReference(context, attachment)
            ?: error("无法从已读取的附件生成预览")

        assertEquals("image/jpeg", preview.mimeType)
        assertTrue(maxOf(preview.width!!, preview.height!!) <= CHAT_PREVIEW_MAX_LONG_EDGE)
    }

    @Test
    fun pickerUriFallsBackToTypedAssetStream() {
        val context = RuntimeEnvironment.getApplication()
        val sourceFile = File(context.cacheDir, "typed-picker-${System.nanoTime()}.jpg")
        val bitmap = patternedBitmap(width = 873, height = 1_920)
        FileOutputStream(sourceFile).use { output ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 90, output)
        }
        bitmap.recycle()
        val authority = "io.github.mangi.eta.test.picker.${System.nanoTime()}"
        val provider = TypedImageProvider(sourceFile)
        provider.attachInfo(
            context,
            ProviderInfo().apply { this.authority = authority },
        )
        ShadowContentResolver.registerProviderInternal(authority, provider)

        try {
            val uri = Uri.parse("content://$authority/image")
            val image = AgentImageCodec.fromReference(
                context = context,
                value = uri.toString(),
                source = "user_attach",
            ) ?: error("无法通过 typed asset 读取测试图片")

            assertEquals("image/jpeg", image.mimeType)
            assertEquals(873, image.width)
            assertEquals(1_920, image.height)
        } finally {
            sourceFile.delete()
        }
    }

    @Test
    fun stageAttachmentPersistsLocalFileOutsidePickerLifecycleAndGeneratesPreview() {
        val context = RuntimeEnvironment.getApplication()
        val sourceFile = File(context.cacheDir, "stage-src-${System.nanoTime()}.png")
        val bitmap = patternedBitmap(width = 2_400, height = 1_600)
        FileOutputStream(sourceFile).use { output ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
        }
        bitmap.recycle()

        val result = AgentImageCodec.stageAttachment(
            context = context,
            value = sourceFile.absolutePath,
            source = "user_attach",
        ) as AgentImageCodec.StageResult.Success
        assertTrue(sourceFile.delete())

        val stagedFile = File(result.image.reference)
        try {
            assertTrue("暂存引用应为本地文件路径而非 Base64", result.image.reference.startsWith("/"))
            assertTrue(stagedFile.isFile)
            assertEquals(2_400, result.image.width)
            assertEquals(1_600, result.image.height)

            val preview = AgentImageCodec.previewFromReference(context, result.image)
                ?: error("无法从暂存文件生成预览")
            assertEquals("image/jpeg", preview.mimeType)
            assertTrue(preview.reference.startsWith("data:image/jpeg;base64,"))
            assertTrue(maxOf(preview.width!!, preview.height!!) <= CHAT_PREVIEW_MAX_LONG_EDGE)
        } finally {
            stagedFile.delete()
        }
    }

    @Test
    fun adaptiveBudgetMonotonicallyConvergesNoisyImageWithinByteLimit() {
        val bitmap = noisyBitmap(width = 1_200, height = 900)
        val rawPng = ByteArrayOutputStream().use { output ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
            output.toByteArray()
        }
        bitmap.recycle()

        val tightBudget = ModelImageBudget(maxEncodedBytes = 48 * 1024)
        val image = AgentImageCodec.fromAttachmentBytes(
            bytes = rawPng,
            source = "user_attach",
            mimeHint = "image/png",
            budget = tightBudget,
        )
        assertEquals("image/jpeg", image.mimeType)
        assertTrue(
            "编码结果应单调收敛到预算以内，实际=${image.bytes}",
            image.bytes <= tightBudget.maxEncodedBytes,
        )
        val decoded = BitmapFactory.decodeByteArray(image.reference.decodeDataUrl(), 0, image.bytes)
            ?: error("收敛后的图片应可正常解码")
        try {
            assertEquals(image.width, decoded.width)
            assertEquals(image.height, decoded.height)
        } finally {
            decoded.recycle()
        }
    }

    @Test
    fun providerBudgetsRespectAnthropicBase64Ceiling() {
        val anthropic = ModelImageBudget.forProviderType(ProviderTypes.ANTHROPIC)
        val openAi = ModelImageBudget.forProviderType(ProviderTypes.OPENAI_COMPATIBLE)
        assertTrue(anthropic.maxEncodedBytes < openAi.maxEncodedBytes)
        // Base64 膨胀约 4/3，确保仍在 Anthropic / Bedrock 5 MB 硬上限以内
        val estimatedBase64Bytes = (anthropic.maxEncodedBytes.toLong() * 4L) / 3L + 4L
        assertTrue(estimatedBase64Bytes < 5L * 1024L * 1024L)
    }

    @Test
    fun attachmentDescriptorStreamsSeekableFdWithoutFullByteRead() {
        val context = RuntimeEnvironment.getApplication()
        val sourceFile = File(context.cacheDir, "fd-stream-${System.nanoTime()}.png")
        val bitmap = patternedBitmap(width = 640, height = 480)
        FileOutputStream(sourceFile).use { output ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
        }
        bitmap.recycle()

        try {
            val pfd = ParcelFileDescriptor.open(sourceFile, ParcelFileDescriptor.MODE_READ_ONLY)
            val image = ParcelFileDescriptor.AutoCloseInputStream(pfd).use { fis ->
                AgentImageCodec.fromAttachmentDescriptor(
                    inputStream = fis,
                    source = "user_attach",
                    mimeHint = "image/png",
                    budget = ModelImageBudget.ANTHROPIC,
                )
            }
            assertEquals("image/jpeg", image.mimeType)
            assertEquals(640, image.width)
            assertEquals(480, image.height)
            assertTrue(image.bytes <= ModelImageBudget.ANTHROPIC.maxEncodedBytes)
        } finally {
            sourceFile.delete()
        }
    }

    private fun noisyBitmap(width: Int, height: Int): Bitmap =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmap ->
            val pixels = IntArray(width * height)
            var state = 0x1234567
            for (index in pixels.indices) {
                state = state * 1664525 + 1013904223
                val r = (state ushr 16) and 0xFF
                val g = (state ushr 8) and 0xFF
                val b = state and 0xFF
                pixels[index] = Color.rgb(r, g, b)
            }
            bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
        }

    private fun patternedBitmap(width: Int, height: Int): Bitmap =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmap ->
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.WHITE)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(32, 92, 180)
                strokeWidth = 7f
            }
            val step = (minOf(width, height) / 12).coerceAtLeast(8)
            for (offset in 0 until maxOf(width, height) step step) {
                canvas.drawLine(0f, offset.toFloat(), width.toFloat(), (offset / 2).toFloat(), paint)
                canvas.drawLine(offset.toFloat(), 0f, (offset / 2).toFloat(), height.toFloat(), paint)
            }
        }

    private fun String.decodeDataUrl(): ByteArray =
        Base64.decode(substringAfter("base64,"), Base64.DEFAULT)

    private class TypedImageProvider(
        private val sourceFile: File,
    ) : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun getType(uri: Uri): String = "image/jpeg"

        override fun openTypedAssetFile(
            uri: Uri,
            mimeTypeFilter: String,
            opts: Bundle?,
        ): AssetFileDescriptor {
            if (mimeTypeFilter != "image/*") {
                throw FileNotFoundException("only typed images are available")
            }
            val descriptor = ParcelFileDescriptor.open(
                sourceFile,
                ParcelFileDescriptor.MODE_READ_ONLY,
            )
            return AssetFileDescriptor(descriptor, 0L, sourceFile.length())
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? = null

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0
    }
}
