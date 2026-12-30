package io.github.mangi.eta.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlin.math.min
import kotlin.random.Random
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private val MascotBodyColor = Color(0xFF4285F4)
private val MascotEyeColor = Color(0xFF202124)

// 与 ic_splash_mascot.xml 保持一致的矢量轮廓与眼部轴心，裁去启动页安全留白以便空态紧凑居中。
private const val MascotViewportMinX = 62f
private const val MascotViewportMinY = 79f
private const val MascotViewportWidth = 164f
private const val MascotViewportHeight = 130f

private val LeftEyePivot = Offset(150.78f, 141.53f)
private const val LeftEyeTiltDegrees = -24.66f
private val RightEyePivot = Offset(191.32f, 128.04f)
private const val RightEyeTiltDegrees = -26.06f

private const val MascotBodyPathData =
    "M138.64,81.68 C148.16,81.05 157.82,82.19 166.90,84.96 C175.99,87.74 184.51,92.16 192.07,98.02 " +
        "C199.63,103.87 206.23,111.17 211.15,119.26 C216.07,127.35 219.30,136.24 221.26,145.66 " +
        "C223.22,155.08 223.90,165.03 221.30,174.14 C218.69,183.24 212.80,191.51 204.90,196.54 " +
        "C197.00,201.56 187.09,203.34 177.50,204.54 C167.91,205.74 158.64,206.36 149.19,206.47 " +
        "C139.74,206.58 130.12,206.18 120.56,205.57 C111.01,204.96 101.53,204.14 92.54,200.86 " +
        "C83.55,197.57 75.07,191.82 70.32,183.85 C65.57,175.88 64.56,165.68 65.15,156.01 " +
        "C65.75,146.35 67.95,137.21 71.80,128.58 C75.65,119.94 81.15,111.81 87.86,104.99 " +
        "C94.56,98.16 102.46,92.65 111.11,88.69 C119.75,84.73 129.12,82.32 138.64,81.68 Z"

private const val LeftEyePathData =
    "M144.26,118.80 C146.81,118.74 149.39,119.70 151.22,121.38 C153.05,123.06 154.14,125.46 155.25,127.78 " +
        "C156.37,130.10 157.52,132.34 158.55,134.64 C159.58,136.94 160.49,139.29 161.52,141.65 " +
        "C162.55,144.01 163.70,146.38 163.81,148.87 C163.93,151.37 163.02,153.98 161.33,155.87 " +
        "C159.63,157.76 157.15,158.93 154.60,159.00 C152.05,159.07 149.43,158.06 147.66,156.32 " +
        "C145.88,154.58 144.95,152.11 143.98,149.72 C143.01,147.33 142.00,145.03 140.96,142.73 " +
        "C139.93,140.44 138.87,138.16 137.69,135.86 C136.50,133.57 135.19,131.26 135.01,128.78 " +
        "C134.82,126.31 135.76,123.66 137.48,121.80 C139.21,119.94 141.72,118.86 144.26,118.80 Z"

private const val RightEyePathData =
    "M181.58,105.81 C183.89,105.55 186.39,106.86 188.28,108.45 C190.16,110.04 191.44,111.92 192.64,113.96 " +
        "C193.84,116.00 194.95,118.19 196.01,120.38 C197.07,122.56 198.07,124.74 199.01,126.91 " +
        "C199.95,129.09 200.82,131.27 201.57,133.60 C202.31,135.94 202.94,138.42 202.30,140.70 " +
        "C201.67,142.98 199.78,145.07 197.54,145.46 C195.31,145.85 192.72,144.55 191.03,142.78 " +
        "C189.33,141.00 188.51,138.77 187.68,136.54 C186.84,134.31 185.98,132.10 185.04,129.86 " +
        "C184.09,127.62 183.04,125.35 182.00,123.26 C180.95,121.16 179.90,119.23 178.73,117.00 " +
        "C177.55,114.78 176.26,112.25 176.69,110.07 C177.11,107.89 179.26,106.07 181.58,105.81 Z"

/**
 * 首页空态灵动品牌徽标：沿用启动页的微相位差自然眨眼节律，
 * 仅在前台 RESUMED 且系统允许动效时运行；轻触触发柔和微弹与双眨眼彩蛋。
 */
@Composable
internal fun EtaMascotLogo(
    compact: Boolean = false,
    logoWidth: Dp = if (compact) 38.dp else 48.dp,
    modifier: Modifier = Modifier,
) {
    val bodyPath = remember { PathParser().parsePathString(MascotBodyPathData).toPath() }
    val leftEyePath = remember { PathParser().parsePathString(LeftEyePathData).toPath() }
    val rightEyePath = remember { PathParser().parsePathString(RightEyePathData).toPath() }

    val leftEyeBlink = remember { Animatable(0f) }
    val rightEyeBlink = remember { Animatable(0f) }
    val tapScale = remember { Animatable(1f) }
    val tapTrigger = remember { Channel<Unit>(capacity = Channel.CONFLATED) }
    val interactionSource = remember { MutableInteractionSource() }
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current

    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val motionScale = currentCoroutineContext()[MotionDurationScale]?.scaleFactor ?: 1f
            if (motionScale <= 0f) {
                leftEyeBlink.snapTo(0f)
                rightEyeBlink.snapTo(0f)
                return@repeatOnLifecycle
            }
            try {
                // 进场略作停顿后轻轻眨眼一次，和启动页自然衔接。
                val earlyTap = withTimeoutOrNull(520L) { tapTrigger.receive() }
                blinkBothEyes(
                    leftEye = leftEyeBlink,
                    rightEye = rightEyeBlink,
                    doubleBlink = earlyTap != null,
                )
                while (true) {
                    val idleDelayMs = Random.nextLong(3_200L, 6_400L)
                    val tapped = withTimeoutOrNull(idleDelayMs) { tapTrigger.receive() } != null
                    val doubleBlink = tapped || Random.nextFloat() < 0.25f
                    blinkBothEyes(
                        leftEye = leftEyeBlink,
                        rightEye = rightEyeBlink,
                        doubleBlink = doubleBlink,
                    )
                }
            } finally {
                withContext(NonCancellable) {
                    leftEyeBlink.snapTo(0f)
                    rightEyeBlink.snapTo(0f)
                }
            }
        }
    }

    val logoHeight = logoWidth * (MascotViewportHeight / MascotViewportWidth)

    Canvas(
        modifier = modifier
            .size(width = logoWidth, height = logoHeight)
            .graphicsLayer {
                val s = tapScale.value
                scaleX = s
                scaleY = s
            }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
            ) {
                tapTrigger.trySend(Unit)
                scope.launch {
                    tapScale.animateTo(
                        targetValue = 0.92f,
                        animationSpec = tween(durationMillis = 85, easing = FastOutLinearInEasing),
                    )
                    tapScale.animateTo(
                        targetValue = 1f,
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioMediumBouncy,
                            stiffness = Spring.StiffnessMedium,
                        ),
                    )
                }
            },
    ) {
        val uniformScale = min(size.width / MascotViewportWidth, size.height / MascotViewportHeight)
        val offsetX = (size.width - MascotViewportWidth * uniformScale) / 2f
        val offsetY = (size.height - MascotViewportHeight * uniformScale) / 2f

        val leftProgress = leftEyeBlink.value
        val rightProgress = rightEyeBlink.value
        val leftScaleY = lerp(1f, 0.10f, leftProgress)
        val leftScaleX = lerp(1f, 1.07f, leftProgress)
        val rightScaleY = lerp(1f, 0.10f, rightProgress)
        val rightScaleX = lerp(1f, 1.07f, rightProgress)

        withTransform({
            translate(left = offsetX, top = offsetY)
            scale(scaleX = uniformScale, scaleY = uniformScale, pivot = Offset.Zero)
            translate(left = -MascotViewportMinX, top = -MascotViewportMinY)
        }) {
            drawPath(path = bodyPath, color = MascotBodyColor)
            withTransform({
                rotate(degrees = LeftEyeTiltDegrees, pivot = LeftEyePivot)
                scale(scaleX = leftScaleX, scaleY = leftScaleY, pivot = LeftEyePivot)
                rotate(degrees = -LeftEyeTiltDegrees, pivot = LeftEyePivot)
            }) {
                drawPath(path = leftEyePath, color = MascotEyeColor)
            }
            withTransform({
                rotate(degrees = RightEyeTiltDegrees, pivot = RightEyePivot)
                scale(scaleX = rightScaleX, scaleY = rightScaleY, pivot = RightEyePivot)
                rotate(degrees = -RightEyeTiltDegrees, pivot = RightEyePivot)
            }) {
                drawPath(path = rightEyePath, color = MascotEyeColor)
            }
        }
    }
}

private suspend fun blinkBothEyes(
    leftEye: Animatable<Float, AnimationVector1D>,
    rightEye: Animatable<Float, AnimationVector1D>,
    doubleBlink: Boolean,
) = coroutineScope {
    val leftJob = launch { performEyeBlink(leftEye, doubleBlink) }
    val rightJob = launch {
        delay(16L)
        performEyeBlink(rightEye, doubleBlink)
    }
    leftJob.join()
    rightJob.join()
}

private suspend fun performEyeBlink(
    eye: Animatable<Float, AnimationVector1D>,
    doubleBlink: Boolean,
) {
    eye.animateTo(1f, tween(durationMillis = 60, easing = FastOutLinearInEasing))
    delay(16L)
    eye.animateTo(0f, tween(durationMillis = 85, easing = LinearOutSlowInEasing))
    if (doubleBlink) {
        delay(95L)
        eye.animateTo(1f, tween(durationMillis = 95, easing = FastOutSlowInEasing))
        delay(20L)
        eye.animateTo(0f, tween(durationMillis = 125, easing = FastOutSlowInEasing))
    }
}
