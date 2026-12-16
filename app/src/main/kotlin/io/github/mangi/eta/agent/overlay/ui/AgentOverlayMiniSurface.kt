package io.github.mangi.eta.agent.overlay.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.agent.overlay.AgentOverlayPhase
import io.github.mangi.eta.agent.overlay.OverlayDockEdge
import io.github.mangi.eta.agent.virtualdisplay.VirtualDisplaySnapshot
import io.github.mangi.eta.agent.virtualdisplay.VirtualTouchEffect
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 运行中是旋转的弧形光点，暂停为静止空心环，结束为实心点；只在运行时持有帧动画。 */
@Composable
internal fun OverlayPhaseIndicator(
    phase: AgentOverlayPhase,
    accent: Color,
    size: Dp = 14.dp,
) {
    if (phase != AgentOverlayPhase.RUNNING) {
        Box(
            modifier = Modifier
                .size(size)
                .drawBehind {
                    val radius = this.size.minDimension / 2f
                    if (phase == AgentOverlayPhase.PAUSED) {
                        drawCircle(accent, radius * 0.78f, style = Stroke(radius * 0.32f))
                    } else {
                        drawCircle(accent, radius * 0.6f)
                    }
                },
        )
        return
    }
    val transition = rememberInfiniteTransition(label = "overlay_phase_indicator")
    val rotationState = transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(1100, easing = LinearEasing)),
        label = "overlay_phase_rotation",
    )
    val breatheState = transition.animateFloat(
        initialValue = 0.55f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "overlay_phase_breathe",
    )
    Box(
        modifier = Modifier
            .size(size)
            .graphicsLayer { rotationZ = rotationState.value }
            .drawWithCache {
                val radius = this.size.minDimension / 2f
                val center = Offset(radius, radius)
                val sweepBrush = Brush.sweepGradient(listOf(Color.Transparent, accent), center)
                val arcStroke = Stroke(radius * 0.34f, cap = StrokeCap.Round)
                onDrawBehind {
                    drawCircle(accent.copy(alpha = 0.18f), radius)
                    drawArc(
                        brush = sweepBrush,
                        startAngle = 0f,
                        sweepAngle = 300f,
                        useCenter = false,
                        style = arcStroke,
                    )
                    drawCircle(accent.copy(alpha = breatheState.value), radius * 0.26f, center)
                }
            },
    )
}

/**
 * 侧边磁吸态下的微缩画中画挂件（Mini PiP Lens）。
 *
 * 采用同心圆角画廊衬边包裹实时虚拟屏画面，顶部悬浮微型状态灵动点，
 * 虚拟屏发生点击或滑动时同步传导水波纹脉冲与外圈呼吸微光。
 */
@Composable
internal fun VirtualDisplayMiniPip(
    snapshot: VirtualDisplaySnapshot,
    phase: AgentOverlayPhase,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    val pulse = remember { Animatable(0f) }
    LaunchedEffect(snapshot.touchEffect?.sequence) {
        if (snapshot.touchEffect != null) {
            pulse.snapTo(1f)
            pulse.animateTo(0f, tween(durationMillis = 460, easing = FastOutSlowInEasing))
        }
    }

    val innerShape = RoundedCornerShape(10.5.dp)
    val idleBorderColor = MiuixTheme.colorScheme.onSurface.copy(alpha = if (phase == AgentOverlayPhase.PAUSED) 0.28f else 0.12f)
    val activeBorderColor = accent.copy(alpha = 0.88f)
    val isPaused = phase == AgentOverlayPhase.PAUSED

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(3.dp)
            .clip(innerShape)
            .background(MiuixTheme.colorScheme.surfaceContainerHigh)
            .drawWithContent {
                drawContent()
                val borderColor = lerp(
                    idleBorderColor,
                    activeBorderColor,
                    if (isPaused) 0.65f else pulse.value,
                )
                val strokePx = 0.85.dp.toPx()
                val inset = strokePx / 2f
                val corner = CornerRadius(10.5.dp.toPx() - inset, 10.5.dp.toPx() - inset)
                drawRoundRect(
                    color = borderColor,
                    topLeft = Offset(inset, inset),
                    size = Size(size.width - strokePx, size.height - strokePx),
                    cornerRadius = corner,
                    style = Stroke(width = strokePx),
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        val frame = snapshot.frame
        if (frame != null) {
            Image(
                bitmap = frame,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            OverlayPhaseIndicator(
                phase = phase,
                accent = accent,
                size = 16.dp,
            )
        }

        val effect = snapshot.touchEffect
        if (effect != null) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val p = pulse.value
                if (p <= 0.02f) return@Canvas
                when (effect) {
                    is VirtualTouchEffect.Tap -> {
                        val center = Offset(effect.normalizedX * size.width, effect.normalizedY * size.height)
                        val r = (3.5.dp + 5.dp * (1f - p)).toPx()
                        drawCircle(
                            color = accent.copy(alpha = 0.24f * p),
                            radius = r,
                            center = center,
                        )
                        drawCircle(
                            color = accent.copy(alpha = 0.92f * p),
                            radius = 2.4.dp.toPx(),
                            center = center,
                        )
                        drawCircle(
                            color = Color.White.copy(alpha = 0.9f * p),
                            radius = 1.05.dp.toPx(),
                            center = center,
                        )
                    }
                    is VirtualTouchEffect.Swipe -> {
                        val start = Offset(effect.startX * size.width, effect.startY * size.height)
                        val end = Offset(effect.endX * size.width, effect.endY * size.height)
                        drawLine(
                            brush = Brush.linearGradient(
                                listOf(Color.Transparent, accent.copy(alpha = 0.72f * p)),
                                start = start,
                                end = end,
                            ),
                            start = start,
                            end = end,
                            strokeWidth = 1.8.dp.toPx(),
                            cap = StrokeCap.Round,
                        )
                        drawCircle(
                            color = accent.copy(alpha = 0.92f * p),
                            radius = 2.6.dp.toPx(),
                            center = end,
                        )
                    }
                }
            }
        }

        // 画面顶部微型状态岛，让用户余光一眼分辨运行态与暂停接管态。
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 3.5.dp)
                .width(14.dp)
                .height(5.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.45f)),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(width = if (phase == AgentOverlayPhase.PAUSED) 6.dp else 3.5.dp, height = 3.5.dp)
                    .clip(CircleShape)
                    .background(accent),
            )
        }
    }
}

/** 无虚拟屏时的侧边圆润灵动扣（Mini Orb）。 */
@Composable
internal fun OverlayMiniOrb(
    phase: AgentOverlayPhase,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        OverlayPhaseIndicator(
            phase = phase,
            accent = accent,
            size = 18.dp,
        )
    }
}

/**
 * 贴边半隐态下的流光耳标（Edge Peek Blade）。
 *
 * 仅占用屏幕边缘约 16.dp 宽度，内置柔和呼吸的纵向光刃；
 * 后台虚拟屏产生触控动作时同步泛起微光脉冲。
 */
@Composable
internal fun OverlayEdgePeekBlade(
    phase: AgentOverlayPhase,
    edge: OverlayDockEdge,
    accent: Color,
    touchSequence: Long,
    modifier: Modifier = Modifier,
) {
    val pulse = remember { Animatable(0f) }
    LaunchedEffect(touchSequence) {
        if (touchSequence > 0L) {
            pulse.snapTo(1f)
            pulse.animateTo(0f, tween(durationMillis = 480, easing = FastOutSlowInEasing))
        }
    }

    val breatheState = if (phase == AgentOverlayPhase.RUNNING) {
        val transition = rememberInfiniteTransition(label = "edge_peek_breathe")
        transition.animateFloat(
            initialValue = 0.48f,
            targetValue = 0.95f,
            animationSpec = infiniteRepeatable(tween(1200), RepeatMode.Reverse),
            label = "edge_peek_alpha",
        )
    } else {
        null
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(
                start = if (edge == OverlayDockEdge.LEFT) 3.dp else 5.dp,
                end = if (edge == OverlayDockEdge.RIGHT) 3.dp else 5.dp,
            )
            .drawBehind {
                val p = pulse.value
                val breathe = breatheState?.value ?: 0.88f
                val bladeW = (3.dp + 1.2.dp * p).toPx().coerceAtMost(size.width)
                val bladeH = (22.dp + 6.dp * p).toPx().coerceAtMost(size.height * 0.76f)
                val left = (size.width - bladeW) * 0.5f
                val top = (size.height - bladeH) * 0.5f
                val corner = CornerRadius(bladeW * 0.5f, bladeW * 0.5f)
                if (p > 0.02f) {
                    val glowW = (bladeW + 4.dp.toPx()).coerceAtMost(size.width)
                    val glowH = (bladeH + 6.dp.toPx()).coerceAtMost(size.height)
                    drawRoundRect(
                        color = accent.copy(alpha = 0.28f * p),
                        topLeft = Offset((size.width - glowW) * 0.5f, (size.height - glowH) * 0.5f),
                        size = Size(glowW, glowH),
                        cornerRadius = CornerRadius(glowW * 0.5f, glowW * 0.5f),
                    )
                }
                val alpha = (breathe + (1f - breathe) * p).coerceIn(0.3f, 1f)
                drawRoundRect(
                    color = accent.copy(alpha = alpha),
                    topLeft = Offset(left, top),
                    size = Size(bladeW, bladeH),
                    cornerRadius = corner,
                )
            },
    )
}
