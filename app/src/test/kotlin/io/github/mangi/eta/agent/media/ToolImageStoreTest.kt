package io.github.mangi.eta.agent.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ToolImageStoreTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        ToolImageStore.storageDir(context).listFiles()?.forEach { it.delete() }
    }

    @Test
    fun saveBatchPersistsValidImagesAndRejectsInvalidOrSvgPayloads() {
        val opaquePng = encodePng(width = 120, height = 80, bgColor = Color.WHITE, fgColor = Color.BLUE)
        val svgBytes = "<svg xmlns='http://www.w3.org/2000/svg'><rect width='10' height='10'/></svg>".toByteArray()
        val junkBytes = "not-an-image".toByteArray()

        val saved = ToolImageStore.saveBatch(
            context = context,
            inputs = listOf(
                RawToolImage(opaquePng, "image/png"),
                RawToolImage(svgBytes, "image/svg+xml"),
                RawToolImage(junkBytes, "image/png"),
            ),
        )

        assertEquals(1, saved.size)
        val item = saved.single()
        assertEquals("image/png", item.mimeType)
        assertEquals(120, item.width)
        assertEquals(80, item.height)
        assertFalse(item.preferLightCanvas)
        assertTrue(ToolImageStore.isManagedToolImageFile(context, File(item.filePath)))
    }

    @Test
    fun detectsTransparentDarkInkVersusTransparentLightInk() {
        val darkOnTransparent = encodePng(
            width = 64,
            height = 64,
            bgColor = Color.TRANSPARENT,
            fgColor = Color.rgb(20, 24, 28),
        )
        val lightOnTransparent = encodePng(
            width = 64,
            height = 64,
            bgColor = Color.TRANSPARENT,
            fgColor = Color.rgb(245, 248, 250),
        )
        val opaqueDark = encodePng(
            width = 64,
            height = 64,
            bgColor = Color.rgb(18, 18, 22),
            fgColor = Color.rgb(40, 40, 48),
        )

        val saved = ToolImageStore.saveBatch(
            context = context,
            inputs = listOf(
                RawToolImage(darkOnTransparent, "image/png"),
                RawToolImage(lightOnTransparent, "image/png"),
                RawToolImage(opaqueDark, "image/png"),
            ),
        )

        assertEquals(3, saved.size)
        assertTrue(saved[0].preferLightCanvas)
        assertFalse(saved[1].preferLightCanvas)
        assertFalse(saved[2].preferLightCanvas)
    }

    @Test
    fun managedFileCheckBlocksOutsideDirectoriesAndTraversal() {
        val outside = File(context.filesDir, "outside.png").apply {
            writeBytes(encodePng(16, 16, Color.WHITE, Color.BLACK))
        }
        val traversal = File(ToolImageStore.storageDir(context), "../outside.png")

        assertFalse(ToolImageStore.isManagedToolImageFile(context, outside))
        assertFalse(ToolImageStore.isManagedToolImageFile(context, traversal))
    }

    @Test
    fun saveBatchTrimsOldestFilesWhenExceedingFileCountBudget() {
        val png = encodePng(32, 32, Color.WHITE, Color.RED)
        val first = ToolImageStore.saveBatch(context, listOf(RawToolImage(png)), maxFiles = 2).single()
        File(first.filePath).setLastModified(1_000L)
        val second = ToolImageStore.saveBatch(context, listOf(RawToolImage(png)), maxFiles = 2).single()
        File(second.filePath).setLastModified(2_000L)
        val third = ToolImageStore.saveBatch(context, listOf(RawToolImage(png)), maxFiles = 2).single()

        assertFalse(File(first.filePath).exists())
        assertTrue(File(second.filePath).exists())
        assertTrue(File(third.filePath).exists())
    }

    @Test
    fun payloadRoundTripAndWireSanitizationAlwaysProduceValidJson() {
        val payload = ToolImageActivityPayload(
            serverName = "ChartServer",
            toolName = "render_line",
            toolTitle = "折线图",
            images = (1..5).map { idx ->
                ToolImageActivityPayload.ToolImageItem(
                    id = "mcpimg_$idx",
                    filePath = "/data/user/0/io.github.mangi.eta/files/mcp_tool_images/mcpimg_$idx.png",
                    mimeType = "image/png",
                    width = 800,
                    height = 600,
                    bytes = 12_345L,
                    preferLightCanvas = idx == 1,
                )
            },
        )
        val encoded = payload.encode()

        assertTrue(ToolImageActivityPayload.isEncoded(encoded))
        val decoded = ToolImageActivityPayload.decode(encoded)
        assertNotNull(decoded)
        assertEquals("ChartServer · 折线图", decoded!!.displaySourceLabel())
        assertEquals(5, decoded.images.size)
        assertTrue(decoded.images.first().preferLightCanvas)

        val trimmed = ToolImageActivityPayload.sanitizeForWire(encoded, maxChars = 460)
        assertNotNull(trimmed)
        assertTrue(trimmed!!.length <= 460)
        val trimmedDecoded = ToolImageActivityPayload.decode(trimmed)
        assertNotNull(trimmedDecoded)
        assertTrue(trimmedDecoded!!.images.size in 1..4)

        assertNull(ToolImageActivityPayload.decode("""{"schema":"other","images":[]}"""))

        val localWithoutTitle = ToolImageActivityPayload(
            sourceKind = ToolImageActivityPayload.SOURCE_LOCAL,
            toolName = "show_image",
            toolTitle = "",
            images = listOf(
                ToolImageActivityPayload.ToolImageItem(
                    id = "mcpimg_local",
                    filePath = "/data/user/0/io.github.mangi.eta/files/mcp_tool_images/mcpimg_local.png",
                ),
            ),
        )
        assertEquals("", localWithoutTitle.displaySourceLabel())
        assertEquals("1 image", localWithoutTitle.toMarkdownSummary())
    }

    private fun encodePng(width: Int, height: Int, bgColor: Int, fgColor: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(bgColor)
        val paint = Paint().apply { color = fgColor }
        canvas.drawRect(
            width * 0.25f,
            height * 0.25f,
            width * 0.75f,
            height * 0.75f,
            paint,
        )
        return ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            bitmap.recycle()
            out.toByteArray()
        }
    }
}
