package io.github.mangi.eta.agent.browser

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 浏览器离线截图后处理：
 * - Set-of-Marks 编号标注：直接在截图副本 Canvas 上叠绘，绝不污染真实网页 DOM；
 * - 局部区域裁剪（crop）：让视觉模型放大看清小按钮、表格或图表细节；
 * - 操作回执缩略图裁剪：自动居中目标元素，避开敏感区域。
 */
internal object BrowserScreenshotRenderer {

    private val BADGE_COLORS = intArrayOf(
        Color.rgb(21, 101, 192),
        Color.rgb(198, 40, 40),
        Color.rgb(46, 125, 50),
        Color.rgb(106, 27, 154),
        Color.rgb(230, 81, 0),
        Color.rgb(0, 105, 92),
    )

    /**
     * 在位图副本上叠绘 Set-of-Marks 边框与编号徽章，调用方负责回收原图与返回副本。
     */
    fun annotateSetOfMarks(
        source: Bitmap,
        elements: List<BrowserSnapshotElement>,
        maxMarks: Int = 60,
    ): Bitmap {
        val annotated = source.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(annotated)
        val width = annotated.width.toFloat().coerceAtLeast(1f)
        val height = annotated.height.toFloat().coerceAtLeast(1f)
        val densityScale = (width / 390f).coerceIn(0.8f, 3.2f)

        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.6f * densityScale
        }
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 11f * densityScale
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
        val badgePadH = 4f * densityScale
        val badgePadV = 2.5f * densityScale
        val corner = 3f * densityScale

        var drawn = 0
        for (element in elements) {
            if (drawn >= maxMarks) break
            if (!element.inViewport) continue
            val norm = element.normalizedRect ?: continue
            val left = (norm.x * width).coerceIn(0f, width - 1f)
            val top = (norm.y * height).coerceIn(0f, height - 1f)
            val right = ((norm.x + norm.width) * width).coerceIn(left + 1f, width)
            val bottom = ((norm.y + norm.height) * height).coerceIn(top + 1f, height)
            if (right - left < 4f || bottom - top < 4f) continue

            val baseColor = BADGE_COLORS[drawn % BADGE_COLORS.size]
            borderPaint.color = baseColor
            fillPaint.color = Color.argb(26, Color.red(baseColor), Color.green(baseColor), Color.blue(baseColor))
            badgePaint.color = baseColor

            val boxRect = RectF(left, top, right, bottom)
            canvas.drawRoundRect(boxRect, corner, corner, fillPaint)
            canvas.drawRoundRect(boxRect, corner, corner, borderPaint)

            val tag = element.ref
            val textWidth = textPaint.measureText(tag)
            val fm = textPaint.fontMetrics
            val badgeH = (fm.descent - fm.ascent) + badgePadV * 2f
            val badgeW = textWidth + badgePadH * 2f
            val badgeLeft = left.coerceIn(0f, max(0f, width - badgeW))
            val badgeTop = if (top >= badgeH) top - badgeH else top.coerceIn(0f, max(0f, height - badgeH))
            val badgeRect = RectF(badgeLeft, badgeTop, badgeLeft + badgeW, badgeTop + badgeH)
            canvas.drawRoundRect(badgeRect, corner, corner, badgePaint)
            canvas.drawText(tag, badgeLeft + badgePadH, badgeTop + badgePadV - fm.ascent, textPaint)
            drawn++
        }
        return annotated
    }

    /**
     * 统计在裁剪区域内实际可见的 Set-of-Marks 标注数量，使 `marks_count` 与返回的裁剪图一致。
     */
    fun countMarksInRegion(
        elements: List<BrowserSnapshotElement>,
        sourceWidth: Int,
        sourceHeight: Int,
        x: Float,
        y: Float,
        width: Float,
        height: Float,
        normalized: Boolean,
        maxMarks: Int = 60,
    ): Int {
        if (sourceWidth <= 0 || sourceHeight <= 0) return 0
        val px = (if (normalized) x * sourceWidth else x).roundToInt().coerceIn(0, max(0, sourceWidth - 1))
        val py = (if (normalized) y * sourceHeight else y).roundToInt().coerceIn(0, max(0, sourceHeight - 1))
        val pw = (if (normalized) width * sourceWidth else width).roundToInt().coerceIn(1, max(1, sourceWidth - px))
        val ph = (if (normalized) height * sourceHeight else height).roundToInt().coerceIn(1, max(1, sourceHeight - py))
        val cropLeft = px.toFloat() / sourceWidth
        val cropTop = py.toFloat() / sourceHeight
        val cropRight = (px + pw).toFloat() / sourceWidth
        val cropBottom = (py + ph).toFloat() / sourceHeight

        var drawn = 0
        var inCrop = 0
        for (element in elements) {
            if (drawn >= maxMarks) break
            if (!element.inViewport) continue
            val rect = element.normalizedRect ?: continue
            val left = (rect.x * sourceWidth).coerceIn(0f, sourceWidth - 1f)
            val top = (rect.y * sourceHeight).coerceIn(0f, sourceHeight - 1f)
            val right = ((rect.x + rect.width) * sourceWidth).coerceIn(left + 1f, sourceWidth.toFloat())
            val bottom = ((rect.y + rect.height) * sourceHeight).coerceIn(top + 1f, sourceHeight.toFloat())
            if (right - left < 3f || bottom - top < 3f) continue
            drawn++
            val intersects = (rect.x + rect.width) > cropLeft &&
                rect.x < cropRight &&
                (rect.y + rect.height) > cropTop &&
                rect.y < cropBottom
            if (intersects) inCrop++
        }
        return inCrop
    }

    /**
     * 按归一化区域或像素区域裁剪截图副本，调用方负责回收原图与返回图。
     */
    fun cropRegion(
        source: Bitmap,
        x: Float,
        y: Float,
        width: Float,
        height: Float,
        normalized: Boolean,
    ): Bitmap {
        val sw = source.width
        val sh = source.height
        val px = (if (normalized) x * sw else x).roundToInt().coerceIn(0, max(0, sw - 1))
        val py = (if (normalized) y * sh else y).roundToInt().coerceIn(0, max(0, sh - 1))
        val pw = (if (normalized) width * sw else width).roundToInt().coerceIn(1, max(1, sw - px))
        val ph = (if (normalized) height * sh else height).roundToInt().coerceIn(1, max(1, sh - py))
        return Bitmap.createBitmap(source, px, py, pw, ph)
    }

    /**
     * 生成回执胶片带缩略图（居中聚焦目标操作点，并缩放到轻量尺寸）。
     */
    fun buildReceiptThumbnail(
        source: Bitmap,
        focusPoint: BrowserNormalizedPoint?,
        maxWidth: Int = 320,
        maxHeight: Int = 200,
    ): ImageBitmap? {
        if (source.width <= 0 || source.height <= 0) return null
        val cropped = if (focusPoint != null) {
            val targetAspect = maxWidth.toFloat() / maxHeight.toFloat()
            val cropW = min(source.width, max(maxWidth, (source.width * 0.72f).roundToInt()))
            val cropH = min(source.height, max(maxHeight, (cropW / targetAspect).roundToInt()))
            val cx = (focusPoint.x * source.width).roundToInt()
            val cy = (focusPoint.y * source.height).roundToInt()
            val left = (cx - cropW / 2).coerceIn(0, max(0, source.width - cropW))
            val top = (cy - cropH / 2).coerceIn(0, max(0, source.height - cropH))
            Bitmap.createBitmap(source, left, top, cropW, cropH)
        } else {
            source
        }
        return try {
            val scale = min(1f, min(maxWidth.toFloat() / cropped.width, maxHeight.toFloat() / cropped.height))
            val outW = (cropped.width * scale).roundToInt().coerceAtLeast(1)
            val outH = (cropped.height * scale).roundToInt().coerceAtLeast(1)
            val scaled = if (outW == cropped.width && outH == cropped.height) {
                cropped.copy(Bitmap.Config.ARGB_8888, false)
            } else {
                Bitmap.createScaledBitmap(cropped, outW, outH, true)
            }
            scaled.asImageBitmap()
        } finally {
            if (cropped !== source) cropped.recycle()
        }
    }
}
