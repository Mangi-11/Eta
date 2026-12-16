package io.github.mangi.eta.agent.overlay

import androidx.compose.runtime.Immutable
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/** 浮窗侧边吸附的左右边缘。 */
internal enum class OverlayDockEdge {
    LEFT,
    RIGHT,
}

/**
 * 浮窗在收起态下的三种空间多态锚点：
 * - [TopCenter]：状态栏下方水平居中，展示完整状态文字胶囊（虚拟屏激活时右侧嵌微缩镜）；
 * - [SideMini]：磁吸在左右边缘安全区，虚拟屏激活时展示微缩画中画挂件，否则展示圆润灵动扣；
 * - [EdgePeek]：向屏幕外侧轻拨后的贴边半隐光刃耳标，释放绝大部分可视面积。
 */
@Immutable
internal sealed interface OverlayAnchor {
    data object TopCenter : OverlayAnchor

    @Immutable
    data class SideMini(
        val edge: OverlayDockEdge,
        val verticalFraction: Float,
    ) : OverlayAnchor

    @Immutable
    data class EdgePeek(
        val edge: OverlayDockEdge,
        val verticalFraction: Float,
    ) : OverlayAnchor
}

/** 物理屏幕视口与实时系统安全区（全部以屏幕左上角为原点的像素值）。 */
@Immutable
internal data class OverlayViewport(
    val widthPx: Int,
    val heightPx: Int,
    val safeTopPx: Int,
    val safeBottomPx: Int,
    val safeLeftPx: Int = 0,
    val safeRightPx: Int = 0,
    val imeBottomPx: Int = 0,
    val density: Float = 3f,
) {
    fun dpToPx(dp: Float): Float = dp * density
}

/** 各形态卡片在当前像素密度下的精确实体尺寸（不含外围阴影出血区）。 */
@Immutable
internal data class OverlayCardMetrics(
    val topCapsuleWidthPx: Float,
    val topMicroLensCapsuleWidthPx: Float,
    val topCapsuleHeightPx: Float,
    val sidePipWidthPx: Float,
    val sidePipHeightPx: Float,
    val sideOrbSizePx: Float,
    val edgePeekWidthPx: Float,
    val edgePeekHeightPx: Float,
    val topMarginPx: Float,
    val sideMarginPx: Float,
    val verticalSafePaddingPx: Float,
    val shadowPadPx: Int,
) {
    companion object {
        fun fromDensity(density: Float): OverlayCardMetrics {
            fun px(dp: Float): Float = dp * density
            return OverlayCardMetrics(
                topCapsuleWidthPx = px(248f),
                topMicroLensCapsuleWidthPx = px(264f),
                topCapsuleHeightPx = px(48f),
                sidePipWidthPx = px(48f),
                sidePipHeightPx = px(86f),
                sideOrbSizePx = px(42f),
                edgePeekWidthPx = px(20f),
                edgePeekHeightPx = px(58f),
                topMarginPx = px(6f),
                sideMarginPx = px(8f),
                verticalSafePaddingPx = px(16f),
                shadowPadPx = px(12f).roundToInt().coerceAtLeast(4),
            )
        }
    }
}

/** 物理屏幕坐标系下的浮点矩形，用于连续弹簧插值与几何命中计算。 */
@Immutable
internal data class OverlayRect(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
) {
    val right: Float get() = left + width
    val bottom: Float get() = top + height
    val centerX: Float get() = left + width * 0.5f
    val centerY: Float get() = top + height * 0.5f

    fun contains(x: Float, y: Float, slopPx: Float = 0f): Boolean =
        x >= left - slopPx && x <= right + slopPx &&
            y >= top - slopPx && y <= bottom + slopPx

    companion object {
        fun lerp(start: OverlayRect, stop: OverlayRect, fraction: Float): OverlayRect {
            val t = fraction
            return OverlayRect(
                left = start.left + (stop.left - start.left) * t,
                top = start.top + (stop.top - start.top) * t,
                width = start.width + (stop.width - start.width) * t,
                height = start.height + (stop.height - start.height) * t,
            )
        }
    }
}

/** 稳态小窗在 WindowManager 中的整数像素框。 */
@Immutable
internal data class OverlayWindowBounds(
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
)

/** 收起态三层外壳（顶栏胶囊、侧边微缩件、贴边光刃耳标）的合成透明度。 */
@Immutable
internal data class OverlayCoverAlphas(
    val capsule: Float,
    val mini: Float,
    val peek: Float,
)

internal object AgentOverlayDockGeometry {
    /** 虚拟屏首次自动归边的默认右上黄金高度比例：避开顶栏 AppBar，同时远离下半屏侧滑返回热区。 */
    const val DEFAULT_SIDE_VERTICAL_FRACTION = 0.12f

    fun defaultSideAnchor(): OverlayAnchor.SideMini = OverlayAnchor.SideMini(
        edge = OverlayDockEdge.RIGHT,
        verticalFraction = DEFAULT_SIDE_VERTICAL_FRACTION,
    )

    fun topCapsuleWidth(metrics: OverlayCardMetrics, virtualDisplayActive: Boolean): Float =
        if (virtualDisplayActive) metrics.topMicroLensCapsuleWidthPx else metrics.topCapsuleWidthPx

    fun sideMiniSize(metrics: OverlayCardMetrics, virtualDisplayActive: Boolean): Pair<Float, Float> =
        if (virtualDisplayActive) {
            metrics.sidePipWidthPx to metrics.sidePipHeightPx
        } else {
            metrics.sideOrbSizePx to metrics.sideOrbSizePx
        }

    /**
     * 计算收起态锚点在物理屏幕上的目标矩形。
     *
     * 侧边停靠区底部同时避让系统导航栏与软键盘（IME）：当底部输入框激活弹出键盘时，
     * 若原停靠高度会被键盘遮挡，卡片自动被托举到键盘上方；键盘收起后按原比例归位。
     */
    fun resolveAnchorRect(
        anchor: OverlayAnchor,
        viewport: OverlayViewport,
        metrics: OverlayCardMetrics,
        virtualDisplayActive: Boolean,
    ): OverlayRect {
        val screenW = viewport.widthPx.toFloat().coerceAtLeast(1f)
        return when (anchor) {
            OverlayAnchor.TopCenter -> {
                val w = topCapsuleWidth(metrics, virtualDisplayActive)
                    .coerceAtMost((screenW - metrics.sideMarginPx * 2f).coerceAtLeast(1f))
                val h = metrics.topCapsuleHeightPx
                val x = (screenW - w) * 0.5f
                val y = viewport.safeTopPx + metrics.topMarginPx
                OverlayRect(left = x, top = y, width = w, height = h)
            }

            is OverlayAnchor.SideMini -> {
                val (w, h) = sideMiniSize(metrics, virtualDisplayActive)
                val (minY, maxYWithoutIme, maxYWithIme) = verticalTrackBounds(viewport, metrics, h)
                val nominalY = minY + (maxYWithoutIme - minY) * anchor.verticalFraction.coerceIn(0f, 1f)
                val y = nominalY.coerceIn(minY, maxYWithIme)
                val x = when (anchor.edge) {
                    OverlayDockEdge.LEFT -> viewport.safeLeftPx + metrics.sideMarginPx
                    OverlayDockEdge.RIGHT -> screenW - viewport.safeRightPx - metrics.sideMarginPx - w
                }
                OverlayRect(left = x, top = y, width = w, height = h)
            }

            is OverlayAnchor.EdgePeek -> {
                val w = metrics.edgePeekWidthPx
                val h = metrics.edgePeekHeightPx
                val (minY, maxYWithoutIme, maxYWithIme) = verticalTrackBounds(viewport, metrics, h)
                val nominalY = minY + (maxYWithoutIme - minY) * anchor.verticalFraction.coerceIn(0f, 1f)
                val y = nominalY.coerceIn(minY, maxYWithIme)
                // 贴边耳标紧贴屏幕物理边缘（越过 cutout 安全边贴住外框），确保视觉上真正从屏幕边沿长出。
                val x = when (anchor.edge) {
                    OverlayDockEdge.LEFT -> 0f
                    OverlayDockEdge.RIGHT -> (screenW - w).coerceAtLeast(0f)
                }
                OverlayRect(left = x, top = y, width = w, height = h)
            }
        }
    }

    /**
     * 计算展开态舞台（控制面板 / 画廊装裱虚拟屏 / 补充输入框）在屏幕上的目标矩形。
     *
     * - 从 [OverlayAnchor.TopCenter] 展开时：保持在状态栏下方顺滑向下展开；
     * - 从侧边展开时：飞向屏幕水平居中、垂直偏上的黄金舞台区；
     * - 软键盘弹起时（如补充输入模式）：舞台底边自动上移避开键盘遮挡。
     */
    fun resolveExpandedStageRect(
        originAnchor: OverlayAnchor,
        viewport: OverlayViewport,
        metrics: OverlayCardMetrics,
        stageWidthPx: Float,
        stageHeightPx: Float,
    ): OverlayRect {
        val screenW = viewport.widthPx.toFloat().coerceAtLeast(1f)
        val screenH = viewport.heightPx.toFloat().coerceAtLeast(1f)
        val w = stageWidthPx.coerceAtMost((screenW - metrics.sideMarginPx * 2f).coerceAtLeast(1f))
        val h = stageHeightPx
        val x = (screenW - w) * 0.5f

        val minTop = viewport.safeTopPx + metrics.topMarginPx
        val bottomInset = maxOf(viewport.safeBottomPx, viewport.imeBottomPx) + metrics.verticalSafePaddingPx
        val maxTop = (screenH - bottomInset - h).coerceAtLeast(minTop)

        val preferredTop = when (originAnchor) {
            OverlayAnchor.TopCenter -> minTop
            is OverlayAnchor.SideMini, is OverlayAnchor.EdgePeek -> {
                // 侧边飞入时落在可用视口黄金偏上位（38% 余量在上方），既优雅居中又方便单手触达底部控制按钮。
                val availableFreeSpace = (maxTop - minTop).coerceAtLeast(0f)
                minTop + availableFreeSpace * 0.34f
            }
        }
        return OverlayRect(
            left = x,
            top = preferredTop.coerceIn(minTop, maxTop),
            width = w,
            height = h,
        )
    }

    /**
     * 拖拽过程中根据当前手指位置距 [OverlayAnchor.TopCenter] 的偏离距离，
     * 计算胶囊向微缩挂件连续可逆变形的归一化进度（0f = 完整胶囊，1f = 微缩挂件）。
     * 使用三次 Hermite Smoothstep 消除阈值拐点处的一阶导数突变，避免临界区宽度跳动。
     */
    fun computeDragMiniProgress(
        currentCenterX: Float,
        currentCenterY: Float,
        topCenterRect: OverlayRect,
        viewport: OverlayViewport,
    ): Float {
        val dx = currentCenterX - topCenterRect.centerX
        val dy = (currentCenterY - topCenterRect.centerY) * 1.12f
        val distance = hypot(dx, dy)
        val startPx = viewport.dpToPx(20f)
        val rangePx = viewport.dpToPx(88f).coerceAtLeast(1f)
        val t = ((distance - startPx) / rangePx).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /**
     * 松手瞬间综合当前卡片位置与脱手初速度矢量 `(velocityX, velocityY)`（px/s），
     * 裁决磁吸落点锚点。
     */
    fun resolveReleaseAnchor(
        startAnchor: OverlayAnchor,
        currentRect: OverlayRect,
        velocityX: Float,
        velocityY: Float,
        viewport: OverlayViewport,
        metrics: OverlayCardMetrics,
        virtualDisplayActive: Boolean,
    ): OverlayAnchor {
        val screenW = viewport.widthPx.toFloat().coerceAtLeast(1f)
        val topRect = resolveAnchorRect(OverlayAnchor.TopCenter, viewport, metrics, virtualDisplayActive)
        val fastFlingPxPerSec = viewport.dpToPx(620f)
        val outwardPeekFlingPxPerSec = viewport.dpToPx(480f)

        // 1. 从顶部胶囊快速上推（或直接推进状态栏上方）-> 贴边半隐为光刃耳标，瞬间释放顶栏。
        if (startAnchor is OverlayAnchor.TopCenter) {
            val pushedAboveTop = currentRect.top < viewport.safeTopPx - viewport.dpToPx(12f)
            val flungUpward = velocityY < -fastFlingPxPerSec && abs(velocityY) > abs(velocityX) * 0.9f &&
                currentRect.centerY < topRect.bottom + viewport.dpToPx(48f)
            if (pushedAboveTop || flungUpward) {
                val edge = if (currentRect.centerX + velocityX * 0.08f < screenW * 0.5f) {
                    OverlayDockEdge.LEFT
                } else {
                    OverlayDockEdge.RIGHT
                }
                return OverlayAnchor.EdgePeek(
                    edge = edge,
                    verticalFraction = DEFAULT_SIDE_VERTICAL_FRACTION,
                )
            }
        }

        // 2. 速度矢量投掷落点预测（模仿 iOS 画中画的惯性滑行预判）。
        val projectedCenterX = currentRect.centerX + velocityX * 0.13f
        val projectedCenterY = currentRect.centerY + velocityY * 0.09f

        // 3. 落回顶部中央磁吸漏斗区 -> 舒展恢复为顶部文字胶囊。
        val inTopHorizontalFunnel = abs(projectedCenterX - topRect.centerX) <= viewport.dpToPx(76f)
        val inTopVerticalFunnel = projectedCenterY <= topRect.bottom + viewport.dpToPx(38f) &&
            velocityY <= fastFlingPxPerSec
        if (inTopHorizontalFunnel && inTopVerticalFunnel) {
            return OverlayAnchor.TopCenter
        }

        // 4. 侧边裁决：先确定停靠左边缘还是右边缘，以及对应的归一化高度比例。
        val targetEdge = if (projectedCenterX < screenW * 0.5f) {
            OverlayDockEdge.LEFT
        } else {
            OverlayDockEdge.RIGHT
        }
        val (_, miniH) = sideMiniSize(metrics, virtualDisplayActive)
        val verticalFraction = yToVerticalFraction(
            centerY = projectedCenterY,
            cardHeight = miniH,
            viewport = viewport,
            metrics = metrics,
        )

        // 5. 判断是否触发向屏幕外侧的“贴边半隐（EdgePeek）”：
        // 条件 A：卡片在屏幕近边处被手指以明显向外侧的速度拨出；
        // 条件 B：用户直接把卡片超过 38% 的宽度推进了屏幕左/右外边缘。
        val nearLeftEdge = currentRect.left <= viewport.safeLeftPx + viewport.dpToPx(36f)
        val nearRightEdge = currentRect.right >= screenW - viewport.safeRightPx - viewport.dpToPx(36f)
        val flungOutLeft = targetEdge == OverlayDockEdge.LEFT && nearLeftEdge &&
            velocityX < -outwardPeekFlingPxPerSec && abs(velocityX) > abs(velocityY) * 0.8f
        val flungOutRight = targetEdge == OverlayDockEdge.RIGHT && nearRightEdge &&
            velocityX > outwardPeekFlingPxPerSec && abs(velocityX) > abs(velocityY) * 0.8f
        val draggedPastLeft = currentRect.left < -currentRect.width * 0.32f
        val draggedPastRight = currentRect.right > screenW + currentRect.width * 0.32f

        if (flungOutLeft || flungOutRight || draggedPastLeft || draggedPastRight) {
            return OverlayAnchor.EdgePeek(edge = targetEdge, verticalFraction = verticalFraction)
        }

        return OverlayAnchor.SideMini(edge = targetEdge, verticalFraction = verticalFraction)
    }

    /**
     * 计算稳态紧凑小窗的精确 WindowManager 边界。
     *
     * - [OverlayAnchor.TopCenter] 与 [OverlayAnchor.SideMini] 四周留出 [OverlayCardMetrics.shadowPadPx] 供柔和投影自然衰减；
     * - [OverlayAnchor.EdgePeek] 贴靠屏幕边的一侧出血为 0，朝内一侧仅留 4dp 余量，将边缘触摸区压缩到极致，绝不干扰侧滑返回。
     */
    fun resolveCompactWindowBounds(
        cardRect: OverlayRect,
        anchor: OverlayAnchor,
        viewport: OverlayViewport,
        metrics: OverlayCardMetrics,
    ): OverlayWindowBounds {
        val screenW = viewport.widthPx.coerceAtLeast(1)
        val screenH = viewport.heightPx.coerceAtLeast(1)
        val peekInnerPad = viewport.dpToPx(6f).roundToInt().coerceAtLeast(3)
        val padLeft: Int
        val padRight: Int
        val padVertical: Int
        when (anchor) {
            is OverlayAnchor.EdgePeek -> {
                padVertical = peekInnerPad
                if (anchor.edge == OverlayDockEdge.LEFT) {
                    padLeft = 0
                    padRight = peekInnerPad
                } else {
                    padLeft = peekInnerPad
                    padRight = 0
                }
            }
            else -> {
                padLeft = metrics.shadowPadPx
                padRight = metrics.shadowPadPx
                padVertical = metrics.shadowPadPx
            }
        }
        val left = (cardRect.left.roundToInt() - padLeft).coerceIn(0, (screenW - 1).coerceAtLeast(0))
        val top = (cardRect.top.roundToInt() - padVertical).coerceIn(0, (screenH - 1).coerceAtLeast(0))
        val right = (cardRect.right.roundToInt() + padRight).coerceIn(left + 1, screenW)
        val bottom = (cardRect.bottom.roundToInt() + padVertical).coerceIn(top + 1, screenH)
        return OverlayWindowBounds(
            x = left,
            y = top,
            width = (right - left).coerceAtLeast(1),
            height = (bottom - top).coerceAtLeast(1),
        )
    }

    fun anchorToMiniProgress(anchor: OverlayAnchor): Float = when (anchor) {
        OverlayAnchor.TopCenter -> 0f
        is OverlayAnchor.SideMini, is OverlayAnchor.EdgePeek -> 1f
    }

    fun anchorToPeekProgress(anchor: OverlayAnchor): Float = when (anchor) {
        is OverlayAnchor.EdgePeek -> 1f
        OverlayAnchor.TopCenter, is OverlayAnchor.SideMini -> 0f
    }

    /**
     * 计算收起态三层内容在当前变形与展开进度下的透明度。
     *
     * 各衰减因子必须先独立截断到 `[0f, 1f]` 再相乘，避免 `miniProgress` 与 `peekProgress`
     * 同时超过淡出阈值时负负得正、导致顶栏胶囊或微缩层在贴边耳标中泄漏。
     */
    fun resolveCoverAlphas(
        miniProgress: Float,
        peekProgress: Float,
        expandProgress: Float,
    ): OverlayCoverAlphas {
        val miniP = miniProgress.coerceIn(0f, 1f)
        val peekP = peekProgress.coerceIn(0f, 1f)
        val exp = expandProgress.coerceIn(0f, 1f)
        val coverVisibility = (1f - exp * 1.65f).coerceIn(0f, 1f)
        val capsuleAlpha = (1f - miniP * 1.45f).coerceIn(0f, 1f) *
            (1f - peekP * 2f).coerceIn(0f, 1f) *
            coverVisibility
        val miniAlpha = ((miniP - 0.12f) / 0.88f).coerceIn(0f, 1f) *
            (1f - peekP * 1.35f).coerceIn(0f, 1f) *
            coverVisibility
        val peekAlpha = ((peekP - 0.18f) / 0.82f).coerceIn(0f, 1f) * coverVisibility
        return OverlayCoverAlphas(
            capsule = capsuleAlpha,
            mini = miniAlpha,
            peek = peekAlpha,
        )
    }

    private fun verticalTrackBounds(
        viewport: OverlayViewport,
        metrics: OverlayCardMetrics,
        cardHeight: Float,
    ): Triple<Float, Float, Float> {
        val screenH = viewport.heightPx.toFloat().coerceAtLeast(1f)
        val minY = viewport.safeTopPx + metrics.topMarginPx
        val maxYWithoutIme = (screenH - viewport.safeBottomPx - metrics.verticalSafePaddingPx - cardHeight)
            .coerceAtLeast(minY)
        val effectiveBottomInset = maxOf(viewport.safeBottomPx, viewport.imeBottomPx)
        val maxYWithIme = (screenH - effectiveBottomInset - metrics.verticalSafePaddingPx - cardHeight)
            .coerceAtLeast(minY)
        return Triple(minY, maxYWithoutIme, maxYWithIme)
    }

    private fun yToVerticalFraction(
        centerY: Float,
        cardHeight: Float,
        viewport: OverlayViewport,
        metrics: OverlayCardMetrics,
    ): Float {
        val (minY, maxYWithoutIme, _) = verticalTrackBounds(viewport, metrics, cardHeight)
        val span = maxYWithoutIme - minY
        if (span <= 1f) return DEFAULT_SIDE_VERTICAL_FRACTION
        val top = centerY - cardHeight * 0.5f
        return ((top - minY) / span).coerceIn(0f, 1f)
    }
}
