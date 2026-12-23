package io.github.mangi.eta.agent.voice.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.HoverInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChangedIgnoreConsumed
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.layout.BottomSheetDefaults
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Immutable
internal data class EtaVoicePanelColors(
    val dark: Boolean,
    val accent: Color,
    val onAccent: Color,
    val error: Color,
    val content: Color,
    val cardBorder: Color,
    val userBubble: Color,
    val input: Color,
    val focusedInput: Color,
    val chipBackground: Color,
    val controlSurface: Color,
    val inputPrimary: Color,
    val inputSecondary: Color,
    val inputTertiary: Color,
    val tertiary: Color,
    val chipStroke: Color,
    val idleScrim: Color,
    val cardScrim: Color,
    val voiceBottomCushion: Color,
    val textBottomCushion: Color,
)

@Composable
internal fun rememberEtaVoicePanelColors(): EtaVoicePanelColors {
    val scheme = MiuixTheme.colorScheme
    val dark = scheme.background.luminance() < 0.5f
    val dragHandle = BottomSheetDefaults.dragHandleColor()
    val userBubble = when {
        dark -> scheme.surfaceContainerHigh
        scheme.surfaceContainer == scheme.surface -> Color(0xFFF3F4F6)
        else -> scheme.surfaceContainer
    }
    return remember(dark, scheme, dragHandle, userBubble) {
        if (dark) {
            EtaVoicePanelColors(
                dark = true,
                accent = scheme.primary,
                onAccent = Color.White,
                error = scheme.error,
                content = scheme.surfaceContainer,
                cardBorder = Color.White.copy(alpha = 0.09f),
                userBubble = userBubble,
                input = scheme.surfaceContainer,
                focusedInput = scheme.surfaceContainerHigh,
                chipBackground = scheme.surfaceContainer,
                controlSurface = scheme.surfaceContainerHigh,
                inputPrimary = scheme.onSurface,
                inputSecondary = scheme.onSurfaceVariantSummary,
                inputTertiary = scheme.onSurfaceVariantSummary.copy(alpha = 0.65f),
                tertiary = dragHandle,
                chipStroke = Color.White.copy(alpha = 0.10f),
                idleScrim = Color(0x16000000),
                cardScrim = Color(0x38000000),
                voiceBottomCushion = Color(0xBA060810),
                textBottomCushion = Color(0x640D1017),
            )
        } else {
            EtaVoicePanelColors(
                dark = false,
                accent = scheme.primary,
                onAccent = Color.White,
                error = scheme.error,
                content = scheme.surface,
                cardBorder = Color.Black.copy(alpha = 0.055f),
                userBubble = userBubble,
                input = scheme.surface,
                focusedInput = scheme.surface,
                chipBackground = scheme.surface,
                controlSurface = scheme.surfaceContainerHigh,
                inputPrimary = scheme.onSurface,
                inputSecondary = scheme.onSurfaceVariantSummary,
                inputTertiary = scheme.onSurfaceVariantSummary.copy(alpha = 0.68f),
                tertiary = dragHandle,
                chipStroke = Color.Black.copy(alpha = 0.06f),
                idleScrim = Color(0x08000000),
                cardScrim = Color(0x24000000),
                voiceBottomCushion = Color(0x98080B14),
                textBottomCushion = Color(0x16000000),
            )
        }
    }
}

/** 为需要与录音或进入动画叠加的悬浮控件提供独立的按压缩放进度。 */
internal class AssistantPressMotion(private val scope: CoroutineScope, private val density: Float) {
    private val animation = Animatable(1f)
    private var motion: Job? = null
    val scale = animation.asState()

    fun press(size: IntSize) {
        if (size.width <= 0 || size.height <= 0) return
        val shortestSide = minOf(size.width, size.height) / density
        val progress = ((shortestSide - 20f) / 130f).coerceIn(0f, 1f)
        animate(0.85f + 0.12f * progress, dampingRatio = 1f, stiffness = PressStiffness)
    }

    fun release() = animate(1f, dampingRatio = 0.45f, stiffness = ReleaseStiffness)

    private fun animate(target: Float, dampingRatio: Float, stiffness: Float) {
        motion?.cancel()
        motion = scope.launch {
            animation.animateTo(
                targetValue = target,
                animationSpec = spring(dampingRatio = dampingRatio, stiffness = stiffness),
            )
        }
    }

    private companion object {
        // 等价于 response = 0.25s 与 response = 0.50s 的自然角频率平方 (2π / T)^2。
        const val PressStiffness = 631.6547f
        const val ReleaseStiffness = 157.9137f
    }
}

@Composable
internal fun rememberAssistantPressMotion(): AssistantPressMotion {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current.density
    return remember(scope, density) { AssistantPressMotion(scope, density) }
}

internal fun Modifier.assistantPressMotion(
    motion: AssistantPressMotion,
    enabled: Boolean = true,
    cancelOnConsumedMove: Boolean = false,
): Modifier {
    if (!enabled) return this
    return pointerInput(motion, cancelOnConsumedMove) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            motion.press(size)
            try {
                do {
                    val event = awaitPointerEvent(PointerEventPass.Final)
                    val stolen = cancelOnConsumedMove && event.changes.any {
                        it.isConsumed && it.pressed && it.positionChangedIgnoreConsumed()
                    }
                } while (!stolen && event.changes.any { it.pressed })
            } finally {
                motion.release()
            }
        }
    }
}

@Composable
internal fun Modifier.assistantButtonFeedback(
    dark: Boolean,
    interactionSource: MutableInteractionSource,
    enabled: Boolean,
): Modifier {
    if (!enabled) return this
    val ink = if (dark) Color.White else Color.Black
    val indication = remember(dark, ink) {
        AssistantOverlayIndication(
            pressColor = ink.copy(alpha = if (dark) 0.16f else 0.08f),
            hoverColor = ink.copy(alpha = if (dark) 0.08f else 0.04f),
            focusColor = ink.copy(alpha = if (dark) 0.12f else 0.06f),
        )
    }
    return indication(interactionSource, indication)
}

private data class AssistantOverlayIndication(
    val pressColor: Color,
    val hoverColor: Color,
    val focusColor: Color,
) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode =
        AssistantOverlayIndicationNode(interactionSource, pressColor, hoverColor, focusColor)
}

private class AssistantOverlayIndicationNode(
    private val interactionSource: InteractionSource,
    private val pressColor: Color,
    private val hoverColor: Color,
    private val focusColor: Color,
) : Modifier.Node(), DrawModifierNode {
    private var isPressed = false
    private var isHovered = false
    private var isFocused = false

    override fun onAttach() {
        coroutineScope.launch {
            var pressCount = 0
            var hoverCount = 0
            var focusCount = 0
            interactionSource.interactions.collect { interaction ->
                when (interaction) {
                    is PressInteraction.Press -> pressCount++
                    is PressInteraction.Release, is PressInteraction.Cancel -> pressCount--
                    is HoverInteraction.Enter -> hoverCount++
                    is HoverInteraction.Exit -> hoverCount--
                    is FocusInteraction.Focus -> focusCount++
                    is FocusInteraction.Unfocus -> focusCount--
                }
                val pressedNow = pressCount > 0
                val hoveredNow = hoverCount > 0
                val focusedNow = focusCount > 0
                if (pressedNow != isPressed || hoveredNow != isHovered || focusedNow != isFocused) {
                    isPressed = pressedNow
                    isHovered = hoveredNow
                    isFocused = focusedNow
                    invalidateDraw()
                }
            }
        }
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        val overlay = when {
            isPressed -> pressColor
            isHovered -> hoverColor
            isFocused -> focusColor
            else -> Color.Transparent
        }
        if (overlay.alpha > 0f) {
            drawRect(color = overlay, size = size)
        }
    }
}

internal enum class AssistantCapsuleElevation {
    Composer,
    Chip,
}

/**
 * 独立悬浮回复卡片表面：四角大圆角、纯色 Miuix 表面、原生硬件 RenderNode 落影与 0.5dp 细描边。
 *
 * 采用 `graphicsLayer { shadowElevation }` 而非按尺寸重算离屏模糊的 DropShadowPainter，
 * 使流式输出期间 120Hz 连续长高零离屏纹理分配与缓存抖动，软件画布回退时由细描边维持清晰边界。
 */
@Composable
internal fun Modifier.assistantFloatingCard(
    surfaceColor: Color,
    borderColor: Color,
    dark: Boolean,
    cornerRadius: Dp = 28.dp,
): Modifier {
    val shape = remember(cornerRadius) { RoundedCornerShape(cornerRadius) }
    val elevation = if (dark) 12.dp else 14.dp
    val ambientColor = Color.Black.copy(alpha = if (dark) 0.42f else 0.14f)
    val spotColor = Color.Black.copy(alpha = if (dark) 0.50f else 0.18f)
    return this
        .graphicsLayer {
            shadowElevation = elevation.toPx()
            this.shape = shape
            clip = true
            ambientShadowColor = ambientColor
            spotShadowColor = spotColor
        }
        .drawBehind {
            drawRect(surfaceColor)
        }
        .drawWithContent {
            drawContent()
            if (borderColor.alpha > 0f) {
                val outline = shape.createOutline(size, layoutDirection, this)
                drawOutline(outline, borderColor, style = Stroke(width = 0.5.dp.toPx()))
            }
        }
}

/**
 * 语音助手胶囊表面：悬浮态在硬件画布上绘制克制柔和的落影与细描边，保持纯色层级。
 */
@Composable
internal fun Modifier.assistantCapsule(
    surfaceColor: Color,
    strokeColor: Color,
    dark: Boolean,
    elevation: AssistantCapsuleElevation = AssistantCapsuleElevation.Composer,
    highlightProgress: Float = 0f,
    highlightColor: Color = Color.Unspecified,
    interactive: Boolean = false,
    interactionSource: MutableInteractionSource? = null,
    pressMotion: AssistantPressMotion? = null,
): Modifier {
    val shadow = when (elevation) {
        AssistantCapsuleElevation.Composer -> Shadow(
            radius = if (dark) 14.dp else 20.dp,
            color = Color.Black,
            offset = DpOffset(0.dp, 4.dp),
            alpha = if (dark) 0.34f else 0.11f,
        )
        AssistantCapsuleElevation.Chip -> Shadow(
            radius = if (dark) 8.dp else 12.dp,
            color = Color.Black,
            offset = DpOffset(0.dp, 2.dp),
            alpha = if (dark) 0.24f else 0.08f,
        )
    }
    val feedback = if (interactive && interactionSource != null) {
        Modifier.assistantButtonFeedback(dark, interactionSource, enabled = true)
    } else {
        Modifier
    }
    val shadowContext = LocalGraphicsContext.current.shadowContext
    val shadowPainter = remember(shadowContext, shadow) {
        shadowContext.createDropShadowPainter(CircleShape, shadow)
    }
    return this
        .then(if (pressMotion == null) Modifier else Modifier.graphicsLayer {
            scaleX = pressMotion.scale.value
            scaleY = pressMotion.scale.value
        })
        .drawBehind {
            if (drawContext.canvas.nativeCanvas.isHardwareAccelerated) {
                with(shadowPainter) { draw(size) }
            }
            val outline = CircleShape.createOutline(size, layoutDirection, this)
            drawOutline(outline, surfaceColor)
            if (strokeColor.alpha > 0f) {
                drawOutline(outline, strokeColor, style = Stroke(width = 0.5.dp.toPx()))
            }
            if (highlightProgress > 0.01f && highlightColor != Color.Unspecified) {
                drawOutline(
                    outline = outline,
                    color = highlightColor.copy(alpha = highlightColor.alpha * highlightProgress),
                    style = Stroke(width = 1.dp.toPx()),
                )
            }
        }
        .clip(CircleShape)
        .then(feedback)
}

/**
 * 克制的单色循环进度环，供底栏处理态使用，避免多余炫彩渐变。
 *
 * 静态圆环与弧线只在独立 RenderNode 绘制一次，帧间仅在 `graphicsLayer` 上旋转 `rotationZ`，
 * 避免长思考等待期间每帧牵连重绘父级底栏胶囊与输入框。
 */
@Composable
internal fun AssistantBusySpinner(
    color: Color,
    modifier: Modifier = Modifier.size(15.dp),
) {
    val transition = rememberInfiniteTransition(label = "assistant_busy_spinner")
    val angle = transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 920, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "assistant_busy_spinner_angle",
    )
    Canvas(
        modifier = modifier.graphicsLayer {
            rotationZ = angle.value
        },
    ) {
        val strokePx = 1.8.dp.toPx()
        val inset = strokePx * 0.5f
        val diameter = size.minDimension - strokePx
        drawCircle(
            color = color.copy(alpha = 0.16f),
            radius = diameter * 0.5f,
            center = Offset(size.width * 0.5f, size.height * 0.5f),
            style = Stroke(width = strokePx),
        )
        drawArc(
            color = color,
            startAngle = -90f,
            sweepAngle = 220f,
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = Size(diameter, diameter),
            style = Stroke(width = strokePx, cap = StrokeCap.Round),
        )
    }
}

internal enum class AssistantGlyphKind {
    Voice,
    Send,
    Stop,
    Keyboard,
}

/**
 * 助手胶囊内部动作图标，避免旧矢量自带实心外圈放进圆形按钮后形成双层套环。
 */
@Composable
internal fun AssistantActionGlyph(
    kind: AssistantGlyphKind,
    tint: Color,
    modifier: Modifier = Modifier.size(20.dp),
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val u = minOf(w, h) / 24f
        when (kind) {
            AssistantGlyphKind.Voice -> {
                val stroke = 2.15f * u
                val centerY = h * 0.5f
                val bars = floatArrayOf(
                    6.2f, 3.0f,
                    10.1f, 6.6f,
                    13.9f, 4.8f,
                    17.8f, 2.6f,
                )
                for (i in bars.indices step 2) {
                    val x = bars[i] * u
                    val halfSpan = bars[i + 1] * u
                    drawLine(
                        color = tint,
                        start = Offset(x, centerY - halfSpan),
                        end = Offset(x, centerY + halfSpan),
                        strokeWidth = stroke,
                        cap = StrokeCap.Round,
                    )
                }
            }
            AssistantGlyphKind.Send -> {
                val stroke = 2.25f * u
                val centerX = w * 0.5f
                val topY = 5.6f * u
                val bottomY = 18.4f * u
                drawLine(
                    color = tint,
                    start = Offset(centerX, bottomY),
                    end = Offset(centerX, topY + 0.6f * u),
                    strokeWidth = stroke,
                    cap = StrokeCap.Round,
                )
                val wing = Path().apply {
                    moveTo(6.8f * u, 11.0f * u)
                    lineTo(centerX, topY)
                    lineTo(17.2f * u, 11.0f * u)
                }
                drawPath(
                    path = wing,
                    color = tint,
                    style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }
            AssistantGlyphKind.Stop -> {
                val side = 9.4f * u
                val topLeft = Offset((w - side) * 0.5f, (h - side) * 0.5f)
                drawRoundRect(
                    color = tint,
                    topLeft = topLeft,
                    size = Size(side, side),
                    cornerRadius = CornerRadius(2.5f * u, 2.5f * u),
                )
            }
            AssistantGlyphKind.Keyboard -> {
                val stroke = 1.75f * u
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(3.0f * u, 5.2f * u),
                    size = Size(18.0f * u, 13.6f * u),
                    cornerRadius = CornerRadius(3.4f * u, 3.4f * u),
                    style = Stroke(width = stroke),
                )
                val keyRadius = 1.05f * u
                for (rowY in floatArrayOf(9.2f, 12.2f)) {
                    for (colX in floatArrayOf(7.2f, 10.4f, 13.6f, 16.8f)) {
                        drawCircle(color = tint, radius = keyRadius, center = Offset(colX * u, rowY * u))
                    }
                }
                drawLine(
                    color = tint,
                    start = Offset(8.2f * u, 15.5f * u),
                    end = Offset(15.8f * u, 15.5f * u),
                    strokeWidth = 1.7f * u,
                    cap = StrokeCap.Round,
                )
            }
        }
    }
}

private val AiOrbColors = listOf(
    Color(0xFF3B82F6),
    Color(0xFF8B5CF6),
    Color(0xFFEC4899),
    Color(0xFFF59E0B),
    Color(0xFF3B82F6),
)

/**
 * 语音胶囊前导流体律动指示器：在绘制阶段直接读取麦克风电平，聆听时驱动四根多彩声波柱，
 * 识别阶段平滑切入旋转光环，不叠加浑浊底圈。
 */
@Composable
internal fun AssistantVoiceOrb(
    phase: EtaSpeechPhase,
    level: () -> Float,
    modifier: Modifier = Modifier.size(22.dp),
) {
    val transition = rememberInfiniteTransition(label = "assistant_voice_orb")
    val orbitPhase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1500, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "assistant_voice_orb_phase",
    )
    val spinDegrees by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1150, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "assistant_voice_orb_spin",
    )
    Canvas(modifier = modifier) {
        val center = Offset(size.width * 0.5f, size.height * 0.5f)
        val radius = size.minDimension * 0.5f
        val gradient = Brush.linearGradient(
            colors = listOf(Color(0xFF3B82F6), Color(0xFF8B5CF6), Color(0xFFEC4899)),
            start = Offset(0f, size.height),
            end = Offset(size.width, 0f),
        )
        if (phase == EtaSpeechPhase.RECOGNIZING) {
            val arcRadius = radius * 0.72f
            drawCircle(
                color = Color(0xFF8B5CF6).copy(alpha = 0.18f),
                radius = arcRadius,
                center = center,
                style = Stroke(width = 2.0.dp.toPx()),
            )
            drawArc(
                brush = Brush.sweepGradient(AiOrbColors, center),
                startAngle = spinDegrees,
                sweepAngle = 250f,
                useCenter = false,
                topLeft = Offset(center.x - arcRadius, center.y - arcRadius),
                size = Size(arcRadius * 2f, arcRadius * 2f),
                style = Stroke(width = 2.1.dp.toPx(), cap = StrokeCap.Round),
            )
        } else {
            val energy = level().coerceIn(0f, 1f)
            val stroke = 2.2.dp.toPx()
            val spacing = 4.0.dp.toPx()
            val startX = center.x - spacing * 1.5f
            val baseSpans = floatArrayOf(0.24f, 0.44f, 0.34f, 0.22f)
            val phaseOffsets = floatArrayOf(0f, 1.15f, 2.35f, 3.6f)
            for (index in 0 until 4) {
                val idleWave = (sin(orbitPhase + phaseOffsets[index]) * 0.5f + 0.5f) * 0.16f
                val voiceBoost = energy * (if (index == 1 || index == 2) 0.46f else 0.30f)
                val halfSpan = (radius * (baseSpans[index] + idleWave + voiceBoost))
                    .coerceIn(stroke * 0.65f, radius * 0.86f)
                val x = startX + index * spacing
                drawLine(
                    brush = gradient,
                    start = Offset(x, center.y - halfSpan),
                    end = Offset(x, center.y + halfSpan),
                    strokeWidth = stroke,
                    cap = StrokeCap.Round,
                )
            }
        }
    }
}
