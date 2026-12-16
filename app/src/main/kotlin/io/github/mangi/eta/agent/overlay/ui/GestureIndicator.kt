package io.github.mangi.eta.agent.overlay.ui

import android.content.Context
import android.graphics.Canvas as AndroidCanvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path as AndroidPath
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.util.lerp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.agent.accessibility.AgentAccessibilityService
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.hypot
import kotlin.math.pow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 物理屏手势视觉反馈描述。
 * 以创建时的单调纳秒时间戳 [startedAtNanos] 驱动帧时钟，确保首帧即与真实触摸严格对齐。
 */
@Immutable
internal sealed interface OverlayGestureCue {
    val id: Long
    val startedAtNanos: Long
    val totalDurationMs: Int

    val totalDurationNanos: Long
        get() = totalDurationMs.coerceAtLeast(1) * 1_000_000L

    fun progressAt(nowNanos: Long): Float {
        val elapsed = (nowNanos - startedAtNanos).coerceAtLeast(0L)
        return (elapsed.toDouble() / totalDurationNanos.toDouble()).toFloat().coerceIn(0f, 1f)
    }

    @Immutable
    data class Tap(
        override val id: Long,
        val x: Float,
        val y: Float,
        override val startedAtNanos: Long = System.nanoTime(),
    ) : OverlayGestureCue {
        override val totalDurationMs: Int = GestureMotionSpec.TAP_TOTAL_MS
    }

    @Immutable
    data class LongPress(
        override val id: Long,
        val x: Float,
        val y: Float,
        val holdDurationMs: Int,
        override val startedAtNanos: Long = System.nanoTime(),
    ) : OverlayGestureCue {
        override val totalDurationMs: Int = holdDurationMs + GestureMotionSpec.LONG_PRESS_RELEASE_MS
    }

    @Immutable
    data class Swipe(
        override val id: Long,
        val startX: Float,
        val startY: Float,
        val endX: Float,
        val endY: Float,
        val moveDurationMs: Int,
        val isScrollAction: Boolean = false,
        override val startedAtNanos: Long = System.nanoTime(),
    ) : OverlayGestureCue {
        override val totalDurationMs: Int = moveDurationMs + GestureMotionSpec.SWIPE_RELEASE_MS
    }
}

/**
 * 手势动效时序与缓动曲线常量，供 Compose 常驻舞台、回退视图及单元测试共同校验。
 */
internal object GestureMotionSpec {
    const val MAX_CONCURRENT_CUES = 4
    const val TAP_TOTAL_MS = 380
    const val LONG_PRESS_RELEASE_MS = 230
    const val SWIPE_RELEASE_MS = 220
    const val MIN_LONG_PRESS_HOLD_MS = 180
    const val MAX_LONG_PRESS_HOLD_MS = 3_000
    const val MIN_SWIPE_MOVE_MS = 100
    const val MAX_SWIPE_MOVE_MS = 2_000
    const val NODE_ACTION_LONG_PRESS_MS = 240
    const val NODE_ACTION_SCROLL_MS = 340

    fun easeOutExpo(t: Float): Float {
        val clamped = t.coerceIn(0f, 1f)
        return 1f - (1f - clamped).pow(3.2f)
    }

    fun easeOutCubic(t: Float): Float {
        val clamped = t.coerceIn(0f, 1f)
        val inv = 1f - clamped
        return 1f - inv * inv * inv
    }

    fun easeOutQuad(t: Float): Float {
        val clamped = t.coerceIn(0f, 1f)
        return 1f - (1f - clamped) * (1f - clamped)
    }

    fun clampLongPressHoldMs(durationMs: Int): Int =
        durationMs.coerceIn(MIN_LONG_PRESS_HOLD_MS, MAX_LONG_PRESS_HOLD_MS)

    fun clampSwipeMoveMs(durationMs: Int): Int =
        durationMs.coerceIn(MIN_SWIPE_MOVE_MS, MAX_SWIPE_MOVE_MS)

    /**
     * 计算滑动彗尾在规范化时间 `t ∈ [0, 1]` 下的头部进度、尾部进度与整体抬手淡出透明度。
     * 首帧 `enter` 即从 0.55 起步，确保触屏瞬间立即可见而不丢失起笔帧。
     */
    fun resolveSwipeKinematics(
        t: Float,
        moveDurationMs: Int,
        isScrollAction: Boolean,
    ): SwipeKinematics {
        val clamped = t.coerceIn(0f, 1f)
        val total = (moveDurationMs + SWIPE_RELEASE_MS).coerceAtLeast(1).toFloat()
        val moveFraction = (moveDurationMs / total).coerceIn(0.2f, 0.95f)
        val tailSpan = if (isScrollAction) 0.54f else 0.60f
        return if (clamped <= moveFraction) {
            val u = (clamped / moveFraction).coerceIn(0f, 1f)
            val head = if (isScrollAction) easeOutCubic(u) else u
            val tail = (head - tailSpan * easeOutQuad(head)).coerceAtLeast(0f)
            val enter = lerp(0.55f, 1f, easeOutCubic((u / 0.10f).coerceIn(0f, 1f)))
            SwipeKinematics(
                head = head,
                tail = tail,
                enter = enter,
                liftProgress = 0f,
                liftFade = 1f,
            )
        } else {
            val d = ((clamped - moveFraction) / (1f - moveFraction)).coerceIn(0f, 1f)
            val tailAtMoveEnd = (1f - tailSpan).coerceAtLeast(0f)
            SwipeKinematics(
                head = 1f,
                tail = lerp(tailAtMoveEnd, 1f, easeOutCubic(d)),
                enter = 1f,
                liftProgress = d,
                liftFade = (1f - d).pow(1.5f),
            )
        }
    }

    data class SwipeKinematics(
        val head: Float,
        val tail: Float,
        val enter: Float,
        val liftProgress: Float,
        val liftFade: Float,
    )
}

/**
 * 物理屏手势视觉反馈入口。
 *
 * 优先直接注入 [io.github.mangi.eta.agent.runtime.AgentRuntimeOverlayHost] 的常驻全屏 Compose 舞台：
 * 0 次 `WindowManager.addView`、0 次 Surface 重建、下一帧 VSync 即现，并自动跟随当前主题强调色；
 * 仅在未挂载常驻舞台的独立调用场景下，启用可复用的单窗口轻量回退渲染器。
 */
object GestureIndicator {
    private val cueIds = AtomicLong(0L)
    private val stageHostCount = AtomicInteger(0)
    private val mutableActiveCues = MutableStateFlow<List<OverlayGestureCue>>(emptyList())
    internal val activeCues: StateFlow<List<OverlayGestureCue>> = mutableActiveCues.asStateFlow()

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private var fallbackHost: FallbackOverlayHost? = null

    fun showTap(context: Context, x: Int, y: Int) {
        emit(
            context = context,
            cue = OverlayGestureCue.Tap(
                id = cueIds.incrementAndGet(),
                x = x.toFloat(),
                y = y.toFloat(),
            ),
        )
    }

    fun showLongPress(context: Context, x: Int, y: Int, durationMs: Int) {
        emit(
            context = context,
            cue = OverlayGestureCue.LongPress(
                id = cueIds.incrementAndGet(),
                x = x.toFloat(),
                y = y.toFloat(),
                holdDurationMs = GestureMotionSpec.clampLongPressHoldMs(durationMs),
            ),
        )
    }

    fun showSwipe(
        context: Context,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        durationMs: Int,
    ) {
        emit(
            context = context,
            cue = OverlayGestureCue.Swipe(
                id = cueIds.incrementAndGet(),
                startX = x1.toFloat(),
                startY = y1.toFloat(),
                endX = x2.toFloat(),
                endY = y2.toFloat(),
                moveDurationMs = GestureMotionSpec.clampSwipeMoveMs(durationMs),
                isScrollAction = false,
            ),
        )
    }

    fun showScroll(
        context: Context,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        durationMs: Int,
        isNodeAction: Boolean,
    ) {
        emit(
            context = context,
            cue = OverlayGestureCue.Swipe(
                id = cueIds.incrementAndGet(),
                startX = x1.toFloat(),
                startY = y1.toFloat(),
                endX = x2.toFloat(),
                endY = y2.toFloat(),
                moveDurationMs = GestureMotionSpec.clampSwipeMoveMs(durationMs),
                isScrollAction = isNodeAction,
            ),
        )
    }

    internal fun registerStageHost() {
        stageHostCount.incrementAndGet()
        mainHandler.post { detachFallbackHost() }
    }

    internal fun unregisterStageHost() {
        if (stageHostCount.decrementAndGet() <= 0) {
            stageHostCount.set(0)
            clearAll()
        }
    }

    internal fun pruneExpired(nowNanos: Long) {
        val snapshot = mutableActiveCues.value
        if (snapshot.isEmpty()) return
        val hasExpired = snapshot.any { cue -> nowNanos - cue.startedAtNanos >= cue.totalDurationNanos }
        if (!hasExpired) return
        mutableActiveCues.update { list ->
            list.filter { cue -> nowNanos - cue.startedAtNanos < cue.totalDurationNanos }
        }
    }

    internal fun completeCue(id: Long) {
        mutableActiveCues.update { list ->
            if (list.none { it.id == id }) list else list.filterNot { it.id == id }
        }
    }

    internal fun clearAll() {
        mutableActiveCues.value = emptyList()
    }

    internal fun enqueueForStage(cue: OverlayGestureCue) {
        mutableActiveCues.update { current ->
            val trimmed = if (current.size >= GestureMotionSpec.MAX_CONCURRENT_CUES) {
                current.drop(current.size - GestureMotionSpec.MAX_CONCURRENT_CUES + 1)
            } else {
                current
            }
            trimmed + cue
        }
    }

    private fun emit(context: Context, cue: OverlayGestureCue) {
        if (stageHostCount.get() > 0) {
            enqueueForStage(cue)
            return
        }
        val appContext = context.applicationContext ?: context
        mainHandler.post {
            if (stageHostCount.get() > 0) {
                enqueueForStage(cue)
                return@post
            }
            showInFallbackHost(appContext, cue)
        }
    }

    private fun showInFallbackHost(context: Context, cue: OverlayGestureCue) {
        val service = AgentAccessibilityService.current()
        val overlayContext = service ?: context
        val overlayType = if (service != null) {
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        }
        val current = fallbackHost
        if (current != null && current.overlayType == overlayType && current.view.isAttachedToWindow) {
            current.cancelIdleDetach()
            current.view.pushCue(cue)
            return
        }
        detachFallbackHost()
        val wm = overlayContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            windowAnimations = 0
            setFitInsetsTypes(0)
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        var hostRef: FallbackOverlayHost? = null
        val view = GestureFallbackCanvasView(overlayContext) {
            hostRef?.scheduleIdleDetach()
        }
        val added = try {
            wm.addView(view, lp)
            true
        } catch (_: RuntimeException) {
            false
        }
        if (added) {
            val host = FallbackOverlayHost(wm, overlayType, view, mainHandler) {
                if (fallbackHost === hostRef) {
                    detachFallbackHost()
                }
            }
            hostRef = host
            fallbackHost = host
            view.pushCue(cue)
        }
    }

    private fun detachFallbackHost() {
        val host = fallbackHost ?: return
        fallbackHost = null
        host.cancelIdleDetach()
        host.view.clearCues()
        try {
            host.windowManager.removeView(host.view)
        } catch (_: RuntimeException) {
            // 窗口可能已随系统服务断开提前脱离。
        }
    }

    private class FallbackOverlayHost(
        val windowManager: WindowManager,
        val overlayType: Int,
        val view: GestureFallbackCanvasView,
        private val handler: Handler,
        onIdleTimeout: () -> Unit,
    ) {
        private val detachRunnable = Runnable { onIdleTimeout() }

        fun scheduleIdleDetach() {
            handler.removeCallbacks(detachRunnable)
            handler.postDelayed(detachRunnable, FALLBACK_IDLE_DETACH_MS)
        }

        fun cancelIdleDetach() {
            handler.removeCallbacks(detachRunnable)
        }
    }

    private const val FALLBACK_IDLE_DETACH_MS = 2_000L
}

/**
 * 挂载在常驻全屏浮窗舞台内的单画布手势动效层。
 *
 * 画布常驻不反复拆装，避免首次滑动出现子组件挂载 + `LaunchedEffect` 启动的两帧空档；
 * 仅在存在活动手势时开启单一 `withFrameNanos` 帧时钟，空闲时 0 帧回调、播放期 0 重组。
 */
@Composable
internal fun AgentGestureOverlayLayer(
    accent: Color = MiuixTheme.colorScheme.primary,
    modifier: Modifier = Modifier,
) {
    DisposableEffect(Unit) {
        GestureIndicator.registerStageHost()
        onDispose { GestureIndicator.unregisterStageHost() }
    }

    val cues by GestureIndicator.activeCues.collectAsStateWithLifecycle()
    val hasCues = cues.isNotEmpty()
    var frameNanos by remember { mutableLongStateOf(0L) }
    val wakePath = remember { Path() }
    val corePath = remember { Path() }

    LaunchedEffect(hasCues) {
        if (!hasCues) return@LaunchedEffect
        while (true) {
            val now = withFrameNanos { it }
            frameNanos = now
            GestureIndicator.pruneExpired(now)
        }
    }

    Canvas(modifier = modifier.fillMaxSize()) {
        val active = cues
        if (active.isEmpty()) return@Canvas
        val clock = frameNanos
        for (cue in active) {
            val sampleNanos = if (clock > cue.startedAtNanos) clock else cue.startedAtNanos
            val t = cue.progressAt(sampleNanos)
            if (t >= 0.999f) continue
            when (cue) {
                is OverlayGestureCue.Tap -> drawMinimalTapCue(
                    center = Offset(cue.x, cue.y),
                    progress = t,
                    accent = accent,
                    scale = 1f,
                )
                is OverlayGestureCue.LongPress -> drawMinimalLongPressCue(
                    center = Offset(cue.x, cue.y),
                    progress = t,
                    holdDurationMs = cue.holdDurationMs,
                    accent = accent,
                    scale = 1f,
                )
                is OverlayGestureCue.Swipe -> drawMinimalSwipeCue(
                    start = Offset(cue.startX, cue.startY),
                    end = Offset(cue.endX, cue.endY),
                    progress = t,
                    moveDurationMs = cue.moveDurationMs,
                    isScrollAction = cue.isScrollAction,
                    accent = accent,
                    scale = 1f,
                    wakePath = wakePath,
                    corePath = corePath,
                )
            }
        }
    }
}

/**
 * 克制极简点击动效：触点微压高光核 + 柔和径向雾晕 + 渐细双层光学涟漪。
 */
internal fun DrawScope.drawMinimalTapCue(
    center: Offset,
    progress: Float,
    accent: Color,
    scale: Float = 1f,
) {
    val t = progress.coerceIn(0f, 1f)
    val dp = density * scale
    val exp = GestureMotionSpec.easeOutExpo(t)
    val fade = (1f - t).pow(1.65f)

    val mistRadius = lerp(7f, 26f, exp) * dp
    if (mistRadius > 0.5f && fade > 0.01f) {
        drawCircle(
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0f to accent.copy(alpha = 0.16f * fade),
                    0.62f to accent.copy(alpha = 0.05f * fade),
                    1f to Color.Transparent,
                ),
                center = center,
                radius = mistRadius,
            ),
            radius = mistRadius,
            center = center,
        )
    }

    val ringRadius = lerp(5.5f, 22.5f, exp) * dp
    val strokeW = lerp(1.9f, 0.55f, exp) * dp
    if (fade > 0.01f) {
        drawCircle(
            color = Color.Black.copy(alpha = 0.09f * fade),
            radius = ringRadius,
            center = center,
            style = Stroke(width = strokeW + 1.15f * dp),
        )
        drawCircle(
            color = accent.copy(alpha = 0.88f * fade),
            radius = ringRadius,
            center = center,
            style = Stroke(width = strokeW),
        )
    }

    if (t > 0.08f) {
        val t2 = ((t - 0.08f) / 0.92f).coerceIn(0f, 1f)
        val e2 = GestureMotionSpec.easeOutCubic(t2)
        val fade2 = (1f - t2).pow(1.85f)
        if (fade2 > 0.01f) {
            drawCircle(
                color = accent.copy(alpha = 0.34f * fade2),
                radius = lerp(4.5f, 15f, e2) * dp,
                center = center,
                style = Stroke(width = lerp(1.0f, 0.4f, e2) * dp),
            )
        }
    }

    if (t < 0.74f) {
        val coreT = (t / 0.74f).coerceIn(0f, 1f)
        val coreFade = (1f - coreT).pow(1.45f)
        val pressRatio = if (t < 0.14f) {
            lerp(1.08f, 0.88f, GestureMotionSpec.easeOutCubic(t / 0.14f))
        } else {
            lerp(0.88f, 0.74f, ((t - 0.14f) / 0.60f).coerceIn(0f, 1f))
        }
        val coreR = 4.3f * pressRatio * dp
        drawCircle(
            color = Color.Black.copy(alpha = 0.13f * coreFade),
            radius = coreR + 0.85f * dp,
            center = center,
        )
        drawCircle(
            color = accent.copy(alpha = 0.94f * coreFade),
            radius = coreR,
            center = center,
        )
        drawCircle(
            color = Color.White.copy(alpha = 0.92f * coreFade),
            radius = coreR * 0.44f,
            center = center,
        )
    }
}

/**
 * 克制极简长按动效：按住期间实时平滑填充圆头进度弧，蓄满瞬间轻弹收尾波纹。
 */
internal fun DrawScope.drawMinimalLongPressCue(
    center: Offset,
    progress: Float,
    holdDurationMs: Int,
    accent: Color,
    scale: Float = 1f,
) {
    val t = progress.coerceIn(0f, 1f)
    val dp = density * scale
    val total = (holdDurationMs + GestureMotionSpec.LONG_PRESS_RELEASE_MS).coerceAtLeast(1).toFloat()
    val holdFraction = (holdDurationMs / total).coerceIn(0.35f, 0.94f)

    if (t <= holdFraction) {
        val h = (t / holdFraction).coerceIn(0f, 1f)
        val enter = lerp(0.45f, 1f, GestureMotionSpec.easeOutCubic((h / 0.12f).coerceIn(0f, 1f)))
        val ringR = lerp(15f, 18.5f, enter) * dp
        val strokeW = 2.0f * dp

        drawCircle(
            color = accent.copy(alpha = 0.08f * enter),
            radius = ringR,
            center = center,
        )
        drawCircle(
            color = Color.Black.copy(alpha = 0.09f * enter),
            radius = ringR,
            center = center,
            style = Stroke(width = 1.85f * dp),
        )
        drawCircle(
            color = accent.copy(alpha = 0.24f * enter),
            radius = ringR,
            center = center,
            style = Stroke(width = 1.15f * dp),
        )

        val sweep = 360f * h
        if (sweep > 0.5f) {
            val topLeft = Offset(center.x - ringR, center.y - ringR)
            val arcSize = Size(ringR * 2f, ringR * 2f)
            drawArc(
                color = Color.Black.copy(alpha = 0.11f * enter),
                startAngle = -90f,
                sweepAngle = sweep,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = strokeW + 1.0f * dp, cap = StrokeCap.Round),
            )
            drawArc(
                color = accent.copy(alpha = 0.92f * enter),
                startAngle = -90f,
                sweepAngle = sweep,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = strokeW, cap = StrokeCap.Round),
            )
        }

        val coreR = lerp(4.8f, 3.8f, h) * dp
        val coreAlpha = lerp(0.84f, 0.96f, h) * enter
        drawCircle(
            color = Color.Black.copy(alpha = 0.13f * enter),
            radius = coreR + 0.8f * dp,
            center = center,
        )
        drawCircle(
            color = accent.copy(alpha = coreAlpha),
            radius = coreR,
            center = center,
        )
        drawCircle(
            color = Color.White.copy(alpha = 0.92f * enter),
            radius = coreR * 0.44f,
            center = center,
        )
    } else {
        val r = ((t - holdFraction) / (1f - holdFraction)).coerceIn(0f, 1f)
        val re = GestureMotionSpec.easeOutExpo(r)
        val rFade = (1f - r).pow(1.6f)
        val ringR = lerp(18.5f, 27.5f, re) * dp
        val strokeW = lerp(2.0f, 0.5f, re) * dp

        if (rFade > 0.01f) {
            drawCircle(
                brush = Brush.radialGradient(
                    colorStops = arrayOf(
                        0f to accent.copy(alpha = 0.14f * rFade),
                        1f to Color.Transparent,
                    ),
                    center = center,
                    radius = ringR,
                ),
                radius = ringR,
                center = center,
            )
            drawCircle(
                color = accent.copy(alpha = 0.84f * rFade),
                radius = ringR,
                center = center,
                style = Stroke(width = strokeW),
            )
        }

        val coreFade = (1f - r * 1.45f).coerceIn(0f, 1f)
        if (coreFade > 0.01f) {
            val coreR = lerp(3.8f, 2.8f, r) * dp
            drawCircle(
                color = accent.copy(alpha = 0.92f * coreFade),
                radius = coreR,
                center = center,
            )
            drawCircle(
                color = Color.White.copy(alpha = 0.9f * coreFade),
                radius = coreR * 0.44f,
                center = center,
            )
        }
    }
}

/**
 * 克制极简滑动/滚动动效：双独立 Path 锥形渐隐彗尾光带 + 贴合手势速度的高光指尖珠 + 轻盈起止涟漪。
 */
internal fun DrawScope.drawMinimalSwipeCue(
    start: Offset,
    end: Offset,
    progress: Float,
    moveDurationMs: Int,
    isScrollAction: Boolean,
    accent: Color,
    scale: Float = 1f,
    wakePath: Path = Path(),
    corePath: Path = Path(),
) {
    val t = progress.coerceIn(0f, 1f)
    val dp = density * scale
    val kinematics = GestureMotionSpec.resolveSwipeKinematics(t, moveDurationMs, isScrollAction)

    val headPos = Offset(
        x = lerp(start.x, end.x, kinematics.head),
        y = lerp(start.y, end.y, kinematics.head),
    )
    val tailPos = Offset(
        x = lerp(start.x, end.x, kinematics.tail),
        y = lerp(start.y, end.y, kinematics.tail),
    )

    if (t < 0.36f) {
        val originT = (t / 0.36f).coerceIn(0f, 1f)
        val originFade = (1f - originT).pow(1.8f)
        if (originFade > 0.01f) {
            drawCircle(
                color = accent.copy(alpha = 0.44f * originFade),
                radius = lerp(3.6f, 12f, GestureMotionSpec.easeOutCubic(originT)) * dp,
                center = start,
                style = Stroke(width = lerp(1.25f, 0.45f, originT) * dp),
            )
        }
    }

    val dx = headPos.x - tailPos.x
    val dy = headPos.y - tailPos.y
    val segLen = hypot(dx, dy)
    val overallFade = kinematics.enter * kinematics.liftFade
    if (segLen > 1.5f && overallFade > 0.01f) {
        val nx = -dy / segLen
        val ny = dx / segLen

        // 1. 外层极轻光晕尾迹 + 极淡暗色对比垫底，确保亮白与纯黑页面都清澈可读
        drawTaperedRibbon(
            path = wakePath,
            tail = tailPos,
            head = headPos,
            nx = nx,
            ny = ny,
            tailHalfWidth = 0.55f * dp,
            headHalfWidth = (if (isScrollAction) 4.8f else 5.4f) * dp,
            brush = Brush.linearGradient(
                colorStops = arrayOf(
                    0f to Color.Transparent,
                    0.45f to accent.copy(alpha = 0.11f * overallFade),
                    1f to accent.copy(alpha = 0.24f * overallFade),
                ),
                start = tailPos,
                end = headPos,
            ),
        )

        // 2. 核心锐利锥形光带（附细微对比边，避免纯白底上发虚）
        val coreHalfHead = (if (isScrollAction) 2.35f else 2.65f) * dp
        drawLine(
            brush = Brush.linearGradient(
                colorStops = arrayOf(
                    0f to Color.Transparent,
                    0.45f to Color.Black.copy(alpha = 0.05f * overallFade),
                    1f to Color.Black.copy(alpha = 0.11f * overallFade),
                ),
                start = tailPos,
                end = headPos,
            ),
            start = tailPos,
            end = headPos,
            strokeWidth = coreHalfHead * 2f + 1.1f * dp,
            cap = StrokeCap.Round,
        )
        drawTaperedRibbon(
            path = corePath,
            tail = tailPos,
            head = headPos,
            nx = nx,
            ny = ny,
            tailHalfWidth = 0.35f * dp,
            headHalfWidth = coreHalfHead,
            brush = Brush.linearGradient(
                colorStops = arrayOf(
                    0f to Color.Transparent,
                    0.30f to accent.copy(alpha = 0.28f * overallFade),
                    1f to accent.copy(alpha = 0.84f * overallFade),
                ),
                start = tailPos,
                end = headPos,
            ),
        )

        // 3. 头部高光丝，呈现通透细腻的玻璃/光学质感
        val glintStart = Offset(
            x = lerp(tailPos.x, headPos.x, 0.52f),
            y = lerp(tailPos.y, headPos.y, 0.52f),
        )
        drawLine(
            brush = Brush.linearGradient(
                colorStops = arrayOf(
                    0f to Color.Transparent,
                    1f to Color.White.copy(alpha = 0.48f * overallFade),
                ),
                start = glintStart,
                end = headPos,
            ),
            start = glintStart,
            end = headPos,
            strokeWidth = 1.0f * dp,
            cap = StrokeCap.Round,
        )
    }

    if (kinematics.liftProgress > 0.01f && kinematics.liftFade > 0.01f) {
        val le = GestureMotionSpec.easeOutExpo(kinematics.liftProgress)
        drawCircle(
            color = accent.copy(alpha = 0.48f * kinematics.liftFade),
            radius = lerp(5.5f, 15.5f, le) * dp,
            center = end,
            style = Stroke(width = lerp(1.25f, 0.45f, le) * dp),
        )
    }

    if (overallFade > 0.01f) {
        val headScale = lerp(0.76f, 1f, kinematics.enter) * lerp(1f, 0.72f, kinematics.liftProgress)
        val haloR = 13.5f * headScale * dp
        drawCircle(
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0f to accent.copy(alpha = 0.22f * overallFade),
                    1f to Color.Transparent,
                ),
                center = headPos,
                radius = haloR.coerceAtLeast(1f),
            ),
            radius = haloR,
            center = headPos,
        )
        val coreR = (if (isScrollAction) 5.1f else 5.6f) * headScale * dp
        drawCircle(
            color = Color.Black.copy(alpha = 0.14f * overallFade),
            radius = coreR + 0.9f * dp,
            center = headPos,
        )
        drawCircle(
            color = accent.copy(alpha = 0.95f * overallFade),
            radius = coreR,
            center = headPos,
        )
        drawCircle(
            color = Color.White.copy(alpha = 0.94f * overallFade),
            radius = coreR * 0.44f,
            center = headPos,
        )
    }
}

private fun DrawScope.drawTaperedRibbon(
    path: Path,
    tail: Offset,
    head: Offset,
    nx: Float,
    ny: Float,
    tailHalfWidth: Float,
    headHalfWidth: Float,
    brush: Brush,
) {
    path.reset()
    path.moveTo(tail.x + nx * tailHalfWidth, tail.y + ny * tailHalfWidth)
    path.lineTo(head.x + nx * headHalfWidth, head.y + ny * headHalfWidth)
    path.lineTo(head.x - nx * headHalfWidth, head.y - ny * headHalfWidth)
    path.lineTo(tail.x - nx * tailHalfWidth, tail.y - ny * tailHalfWidth)
    path.close()
    drawPath(path = path, brush = brush)
}

/**
 * 仅在未挂载常驻 Compose 全屏舞台时使用的单窗口轻量回退视图。
 * 复用与主舞台一致的单调纳秒时钟与极简光学绘制语言，并支持多手势自然重叠与空闲自动销毁。
 */
private class GestureFallbackCanvasView(
    context: Context,
    private val onAllFinished: () -> Unit,
) : View(context) {
    private val running = mutableListOf<OverlayGestureCue>()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ribbonPath = AndroidPath()
    private val arcRect = RectF()
    private val accentColor = resolveFallbackAccentColor(context)
    private val density = resources.displayMetrics.density

    fun pushCue(cue: OverlayGestureCue) {
        if (running.size >= GestureMotionSpec.MAX_CONCURRENT_CUES) {
            running.removeAt(0)
        }
        running += cue
        postInvalidateOnAnimation()
    }

    fun clearCues() {
        running.clear()
    }

    override fun onDraw(canvas: AndroidCanvas) {
        super.onDraw(canvas)
        if (running.isEmpty()) return
        val now = System.nanoTime()
        val iterator = running.iterator()
        while (iterator.hasNext()) {
            val cue = iterator.next()
            val t = cue.progressAt(now)
            if (t >= 1f) {
                iterator.remove()
                continue
            }
            when (cue) {
                is OverlayGestureCue.Tap -> drawTap(canvas, cue.x, cue.y, t)
                is OverlayGestureCue.LongPress -> drawLongPress(canvas, cue.x, cue.y, cue.holdDurationMs, t)
                is OverlayGestureCue.Swipe -> drawSwipe(canvas, cue, t)
            }
        }
        if (running.isNotEmpty()) {
            postInvalidateOnAnimation()
        } else {
            onAllFinished()
        }
    }

    private fun drawTap(canvas: AndroidCanvas, cx: Float, cy: Float, t: Float) {
        val exp = GestureMotionSpec.easeOutExpo(t)
        val fade = (1f - t).pow(1.65f)
        val mistR = lerp(7f, 26f, exp) * density
        paint.reset()
        paint.isAntiAlias = true
        paint.style = Paint.Style.FILL
        paint.shader = RadialGradient(
            cx, cy, mistR.coerceAtLeast(1f),
            intArrayOf(withAlpha(accentColor, 0.16f * fade), withAlpha(accentColor, 0f)),
            null,
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, mistR, paint)
        paint.shader = null

        val ringR = lerp(5.5f, 22.5f, exp) * density
        val strokeW = lerp(1.9f, 0.55f, exp) * density
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = strokeW
        paint.color = withAlpha(accentColor, 0.88f * fade)
        canvas.drawCircle(cx, cy, ringR, paint)

        if (t < 0.74f) {
            val coreFade = (1f - t / 0.74f).coerceIn(0f, 1f).pow(1.45f)
            val coreR = 4.0f * density
            paint.style = Paint.Style.FILL
            paint.color = withAlpha(accentColor, 0.94f * coreFade)
            canvas.drawCircle(cx, cy, coreR, paint)
            paint.color = withAlpha(0xFFFFFFFF.toInt(), 0.92f * coreFade)
            canvas.drawCircle(cx, cy, coreR * 0.44f, paint)
        }
    }

    private fun drawLongPress(canvas: AndroidCanvas, cx: Float, cy: Float, holdMs: Int, t: Float) {
        val total = (holdMs + GestureMotionSpec.LONG_PRESS_RELEASE_MS).coerceAtLeast(1).toFloat()
        val holdFraction = (holdMs / total).coerceIn(0.35f, 0.94f)
        paint.reset()
        paint.isAntiAlias = true
        if (t <= holdFraction) {
            val h = (t / holdFraction).coerceIn(0f, 1f)
            val enter = lerp(0.45f, 1f, GestureMotionSpec.easeOutCubic((h / 0.12f).coerceIn(0f, 1f)))
            val ringR = lerp(15f, 18.5f, enter) * density
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.15f * density
            paint.color = withAlpha(accentColor, 0.24f * enter)
            canvas.drawCircle(cx, cy, ringR, paint)

            paint.strokeWidth = 2.0f * density
            paint.strokeCap = Paint.Cap.ROUND
            paint.color = withAlpha(accentColor, 0.92f * enter)
            arcRect.set(cx - ringR, cy - ringR, cx + ringR, cy + ringR)
            canvas.drawArc(arcRect, -90f, 360f * h, false, paint)

            val coreR = lerp(4.8f, 3.8f, h) * density
            paint.style = Paint.Style.FILL
            paint.color = withAlpha(accentColor, 0.92f * enter)
            canvas.drawCircle(cx, cy, coreR, paint)
            paint.color = withAlpha(0xFFFFFFFF.toInt(), 0.92f * enter)
            canvas.drawCircle(cx, cy, coreR * 0.44f, paint)
        } else {
            val r = ((t - holdFraction) / (1f - holdFraction)).coerceIn(0f, 1f)
            val re = GestureMotionSpec.easeOutExpo(r)
            val fade = (1f - r).pow(1.6f)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = lerp(2.0f, 0.5f, re) * density
            paint.color = withAlpha(accentColor, 0.84f * fade)
            canvas.drawCircle(cx, cy, lerp(18.5f, 27.5f, re) * density, paint)
        }
    }

    private fun drawSwipe(canvas: AndroidCanvas, cue: OverlayGestureCue.Swipe, t: Float) {
        val k = GestureMotionSpec.resolveSwipeKinematics(t, cue.moveDurationMs, cue.isScrollAction)
        val hx = lerp(cue.startX, cue.endX, k.head)
        val hy = lerp(cue.startY, cue.endY, k.head)
        val tx = lerp(cue.startX, cue.endX, k.tail)
        val ty = lerp(cue.startY, cue.endY, k.tail)
        val fade = k.enter * k.liftFade
        val dx = hx - tx
        val dy = hy - ty
        val len = hypot(dx, dy)
        paint.reset()
        paint.isAntiAlias = true
        if (len > 1.5f && fade > 0.01f) {
            val nx = -dy / len
            val ny = dx / len
            val w0 = 0.35f * density
            val w1 = 2.5f * density
            ribbonPath.reset()
            ribbonPath.moveTo(tx + nx * w0, ty + ny * w0)
            ribbonPath.lineTo(hx + nx * w1, hy + ny * w1)
            ribbonPath.lineTo(hx - nx * w1, hy - ny * w1)
            ribbonPath.lineTo(tx - nx * w0, ty - ny * w0)
            ribbonPath.close()
            paint.style = Paint.Style.FILL
            paint.shader = LinearGradient(
                tx, ty, hx, hy,
                intArrayOf(withAlpha(accentColor, 0f), withAlpha(accentColor, 0.84f * fade)),
                null,
                Shader.TileMode.CLAMP,
            )
            canvas.drawPath(ribbonPath, paint)
            paint.shader = null
        }
        if (fade > 0.01f) {
            val coreR = 5.4f * lerp(0.76f, 1f, k.enter) * lerp(1f, 0.72f, k.liftProgress) * density
            paint.style = Paint.Style.FILL
            paint.color = withAlpha(accentColor, 0.95f * fade)
            canvas.drawCircle(hx, hy, coreR, paint)
            paint.color = withAlpha(0xFFFFFFFF.toInt(), 0.94f * fade)
            canvas.drawCircle(hx, hy, coreR * 0.44f, paint)
        }
    }

    private fun withAlpha(color: Int, alpha: Float): Int {
        val a = (alpha.coerceIn(0f, 1f) * 255f).toInt()
        return (a shl 24) or (color and 0x00FFFFFF)
    }

    private fun resolveFallbackAccentColor(context: Context): Int =
        runCatching { context.getColor(android.R.color.system_accent1_500) }
            .getOrDefault(0xFF3482FF.toInt())
}
