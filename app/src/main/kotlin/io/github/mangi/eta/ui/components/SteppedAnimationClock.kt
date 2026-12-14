package io.github.mangi.eta.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.util.lerp
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.flow.collectLatest

/** 装饰动画步进：约 30fps，与刷新率无关；屏幕低于 30Hz 时随屏逐帧推进，不再二次降频。 */
internal const val DecorativeStepNanos = 1_000_000_000L / 30
internal const val PulsePeriodMs = 1_640

/**
 * 窗口内共享的装饰动画时钟。任一节点失效都会让整个窗口重绘，因此呼吸、扫光等运行期循环动画共用一个帧源：
 * 有订阅者时单个帧循环按帧时钟差值累计（随系统动画时长缩放），每跨过一个步进才发布新值，所有订阅者同帧失效；
 * 无订阅者即停表。系统移除动画（缩放为 0）时 [timeNanos] 为 null，订阅方显示静态值。
 */
@Stable
internal class SteppedAnimationClock {
    var timeNanos: Long? by mutableStateOf(0L)
        private set
    private var subscribers by mutableIntStateOf(0)
    private var elapsedNanos = 0L

    @Composable
    fun Subscribe() {
        DisposableEffect(this) {
            subscribers += 1
            onDispose { subscribers -= 1 }
        }
    }

    suspend fun run() {
        // 时长缩放是快照状态：系统切换「移除动画」时立即停表或恢复
        val durationScale = coroutineContext[MotionDurationScale]
        // 首次读取会启动系统缩放监听并写入状态，必须在 snapshotFlow 的只读快照之外先读一次
        durationScale?.scaleFactor
        snapshotFlow { (subscribers > 0) to (durationScale?.scaleFactor ?: 1f) }.collectLatest { (active, scale) ->
            if (!active) return@collectLatest
            if (scale <= 0f) {
                timeNanos = null
                return@collectLatest
            }
            var lastFrame = withInfiniteAnimationFrameNanos { it }
            while (true) {
                val frame = withInfiniteAnimationFrameNanos { it }
                elapsedNanos += ((frame - lastFrame).coerceAtLeast(0L) / scale).toLong()
                lastFrame = frame
                // 同一步进内写入相同值不会使读取方失效
                timeNanos = elapsedNanos - elapsedNanos % DecorativeStepNanos
            }
        }
    }
}

internal val LocalSteppedAnimationClock = staticCompositionLocalOf<SteppedAnimationClock?> { null }

/** 每个 Compose 根（Activity、浮层）提供一个时钟。 */
@Composable
internal fun rememberSteppedAnimationClock(): SteppedAnimationClock {
    val clock = remember { SteppedAnimationClock() }
    LaunchedEffect(clock) { clock.run() }
    return clock
}

/**
 * 订阅共享时钟的循环相位 [0, 1)，系统关闭动画时为 null。只应在绘制阶段读取，避免逐步重组。
 */
@Composable
internal fun rememberSteppedPhase(periodMs: Int): State<Float?> {
    val clock = LocalSteppedAnimationClock.current ?: rememberSteppedAnimationClock()
    clock.Subscribe()
    return remember(clock, periodMs) {
        derivedStateOf { clock.timeNanos?.let { steppedPhase(it, periodMs) } }
    }
}

/** 往返呼吸，只在 [active] 时订阅时钟；返回值在绘制阶段读取，关闭动画时停在 [maxAlpha]。 */
@Composable
internal fun rememberDrawPhasePulse(
    active: Boolean,
    minAlpha: Float = 0.55f,
    maxAlpha: Float = 1f,
    periodMs: Int = PulsePeriodMs,
): State<Float>? {
    if (!active) return null
    val phase = rememberSteppedPhase(periodMs)
    return remember(phase, minAlpha, maxAlpha) {
        derivedStateOf { phase.value?.let { pulseAlpha(it, minAlpha, maxAlpha) } ?: maxAlpha }
    }
}

internal fun steppedPhase(timeNanos: Long, periodMs: Int): Float {
    val periodNanos = periodMs * 1_000_000L
    return Math.floorMod(timeNanos, periodNanos).toFloat() / periodNanos
}

/** 往返呼吸：相位前半程渐亮、后半程渐暗，与 Reverse 模式的 tween 曲线一致。 */
internal fun pulseAlpha(phase: Float, minAlpha: Float, maxAlpha: Float = 1f): Float {
    val forward = if (phase < 0.5f) phase * 2f else 2f - phase * 2f
    return lerp(minAlpha, maxAlpha, FastOutSlowInEasing.transform(forward))
}
