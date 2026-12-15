package io.github.mangi.eta.ui.components.browser

import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.AndroidEmbeddedExternalSurface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.browser.AgentBrowserSession
import io.github.mangi.eta.agent.browser.BrowserLiveVisualEffect
import io.github.mangi.eta.agent.browser.BrowserNormalizedPoint
import io.github.mangi.eta.agent.browser.BrowserNormalizedRect
import io.github.mangi.eta.agent.browser.BrowserPendingDialogState
import io.github.mangi.eta.agent.browser.BrowserSessionSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.GlobalVpn
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 统一活体浏览器画面承接组件：
 * - 优先使用 `AndroidEmbeddedExternalSurface` 零拷贝直通私有 VirtualDisplay 硬件渲染帧；
 * - 任一设备或后台暂不可用时自动无缝回退到内存直传 `ImageBitmap` 流（零 JPEG/Base64 编解码）；
 * - 叠绘 120fps Compose 原生矢量轨迹层（游走光标、目标锁定框、阻尼水波纹、流光尾迹、扫描光带）；
 * - 当 [allowInlineTouch] 开启时（平板伴随分屏），支持用户手指原位直接操控网页，无需切页。
 */
@Composable
internal fun BrowserLiveCanvas(
    session: AgentBrowserSession,
    snapshot: BrowserSessionSnapshot,
    cornerRadius: Dp,
    useLiveSurface: Boolean = true,
    allowInlineTouch: Boolean = false,
    onCanvasClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val liveFrame by session.liveFrames.collectAsStateWithLifecycle()
    val accent = MiuixTheme.colorScheme.primary
    val shape = RoundedCornerShape(cornerRadius)
    var liveSurfaceReady by remember(session) { mutableStateOf(false) }

    // 仅在未能绑定 GPU 活体 Surface 且页面活跃时，使用低开销内存帧流兜底刷新；空闲立即停刷。
    LaunchedEffect(session, snapshot.available, snapshot.isLoading, snapshot.isAgentActive, liveSurfaceReady) {
        if (!snapshot.available || liveSurfaceReady) return@LaunchedEffect
        withContext(Dispatchers.IO) { session.refreshLiveFrame() }
        while (snapshot.isLoading || snapshot.isAgentActive) {
            delay(if (snapshot.isLoading) 420L else 320L)
            withContext(Dispatchers.IO) { session.refreshLiveFrame() }
        }
    }

    val touchModifier = if (allowInlineTouch) {
        Modifier.pointerInput(session, snapshot.isUserControlling) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val downTime = SystemClock.uptimeMillis()
                val w = size.width.toFloat().coerceAtLeast(1f)
                val h = size.height.toFloat().coerceAtLeast(1f)
                if (!snapshot.isUserControlling) {
                    session.setInlineUserControl(true)
                }
                session.forwardInlineTouch(
                    action = MotionEvent.ACTION_DOWN,
                    normalizedX = (down.position.x / w).coerceIn(0f, 1f),
                    normalizedY = (down.position.y / h).coerceIn(0f, 1f),
                    downTime = downTime,
                    eventTime = downTime,
                )
                down.consume()

                var lastPos = down.position
                do {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == down.id } ?: event.changes.firstOrNull()
                    if (change != null) {
                        lastPos = change.position
                        if (change.pressed) {
                            session.forwardInlineTouch(
                                action = MotionEvent.ACTION_MOVE,
                                normalizedX = (lastPos.x / w).coerceIn(0f, 1f),
                                normalizedY = (lastPos.y / h).coerceIn(0f, 1f),
                                downTime = downTime,
                                eventTime = SystemClock.uptimeMillis(),
                            )
                        }
                        change.consume()
                    }
                } while (event.changes.any { it.pressed })

                session.forwardInlineTouch(
                    action = MotionEvent.ACTION_UP,
                    normalizedX = (lastPos.x / w).coerceIn(0f, 1f),
                    normalizedY = (lastPos.y / h).coerceIn(0f, 1f),
                    downTime = downTime,
                    eventTime = SystemClock.uptimeMillis(),
                )
            }
        }
    } else if (onCanvasClick != null) {
        Modifier.clickable(onClick = onCanvasClick)
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .clip(shape)
            .background(Color.White)
            .then(touchModifier),
        contentAlignment = Alignment.Center,
    ) {
        // 1. 兜底/首帧占位（内存直传 ImageBitmap，确保 Surface 重建或切换瞬间零白屏闪烁）
        val frame = liveFrame
        if (frame != null) {
            Image(
                bitmap = frame.bitmap,
                contentDescription = snapshot.title.ifBlank { stringResource(R.string.tool_browser_preview) },
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopCenter,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MiuixTheme.colorScheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = rememberSymbolPainter(MiuixIcons.Symbol.GlobalVpn),
                    contentDescription = null,
                    modifier = Modifier.size(24.dp),
                    tint = MiuixTheme.colorScheme.outline,
                )
            }
        }

        // 2. 前台零拷贝 GPU 活体 Surface（60/120fps，完整硬件加速与 rAF）
        if (useLiveSurface && snapshot.available) {
            val densityDpi = context.resources.displayMetrics.densityDpi
            AndroidEmbeddedExternalSurface(
                modifier = Modifier.fillMaxSize(),
                isOpaque = true,
            ) {
                onSurface { surface, _, _ ->
                    val bound = runCatching {
                        session.attachLivePreviewSurface(context, surface, densityDpi)
                    }.getOrDefault(false)
                    liveSurfaceReady = bound
                    surface.onDestroyed {
                        liveSurfaceReady = false
                        session.detachLivePreviewSurface()
                    }
                }
            }
        }

        // 3. 120fps Compose 矢量操作轨迹层（完全在绘制阶段读取 Animatable，不触发外层重组）
        BrowserTrajectoryOverlay(
            snapshot = snapshot,
            accent = accent,
            cornerRadius = cornerRadius,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/**
 * 镶嵌在 48dp 收起态微缩胶囊左侧的实时微缩镜（MicroLens）。
 *
 * 与后台虚拟屏微缩镜沿用同一视觉家族：平时安静展示实时缩略画面，
 * 当 AI 执行点击、扫描或滑动时外圈泛起呼吸微光并标出落点。
 */
@Composable
internal fun BrowserMicroLens(
    session: AgentBrowserSession,
    snapshot: BrowserSessionSnapshot,
    modifier: Modifier = Modifier,
) {
    val liveFrame by session.liveFrames.collectAsStateWithLifecycle()
    val accent = MiuixTheme.colorScheme.primary
    val pulse = remember { Animatable(0f) }

    LaunchedEffect(snapshot.lastVisualEffect?.sequence) {
        if (snapshot.lastVisualEffect != null) {
            pulse.snapTo(1f)
            pulse.animateTo(0f, tween(durationMillis = 440, easing = FastOutSlowInEasing))
        }
    }

    val shape = RoundedCornerShape(7.dp)
    val borderColor = lerpColor(
        MiuixTheme.colorScheme.onSurface.copy(alpha = 0.14f),
        accent.copy(alpha = 0.82f),
        pulse.value,
    )

    Box(
        modifier = modifier
            .size(width = 24.dp, height = 36.dp)
            .graphicsLayer {
                val scale = 1f + 0.05f * pulse.value
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .background(MiuixTheme.colorScheme.surfaceContainerHigh)
            .border(width = 0.9.dp, color = borderColor, shape = shape),
        contentAlignment = Alignment.Center,
    ) {
        val frame = liveFrame
        if (frame != null) {
            Image(
                bitmap = frame.bitmap,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopCenter,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(
                painter = rememberSymbolPainter(MiuixIcons.Symbol.GlobalVpn),
                contentDescription = null,
                modifier = Modifier.size(12.dp),
                tint = if (snapshot.isAgentActive) accent else MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }

        val effect = snapshot.lastVisualEffect
        if (effect != null && pulse.value > 0.02f) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val pt = when (effect) {
                    is BrowserLiveVisualEffect.CursorMove -> effect.target
                    is BrowserLiveVisualEffect.TapRipple -> effect.point
                    is BrowserLiveVisualEffect.SwipeTrail -> effect.end
                    is BrowserLiveVisualEffect.InputPulse -> effect.point
                    else -> null
                }
                if (pt != null) {
                    drawCircle(
                        color = accent.copy(alpha = 0.9f * pulse.value),
                        radius = 2.4.dp.toPx(),
                        center = Offset(pt.x * size.width, pt.y * size.height),
                    )
                }
            }
        }
    }
}

/**
 * 120fps 矢量轨迹动效叠层：游走光标、目标锁定框、阻尼水波纹、滑动流光尾迹、扫描光带与操控边缘呼吸微光。
 */
@Composable
internal fun BrowserTrajectoryOverlay(
    snapshot: BrowserSessionSnapshot,
    accent: Color,
    cornerRadius: Dp,
    modifier: Modifier = Modifier,
) {
    val effect = snapshot.lastVisualEffect
    val cursorPos = remember { Animatable(Offset(0.5f, 0.45f), Offset.VectorConverter) }
    val cursorAlpha = remember { Animatable(0f) }
    val highlightAlpha = remember { Animatable(0f) }
    val rippleProgress = remember { Animatable(1f) }
    val swipeProgress = remember { Animatable(1f) }
    val scanProgress = remember { Animatable(1f) }

    var activeRect by remember { mutableStateOf<BrowserNormalizedRect?>(null) }
    var activeTap by remember { mutableStateOf<BrowserLiveVisualEffect.TapRipple?>(null) }
    var activeSwipe by remember { mutableStateOf<BrowserLiveVisualEffect.SwipeTrail?>(null) }
    var pointerTag by remember { mutableStateOf("") }

    // 仅在 AI 活跃操控期间挂载边缘呼吸动画，空闲态自动停止零后台空转。
    val aiGlowAlpha = if (snapshot.isAgentActive && !snapshot.isUserControlling) {
        val infinite = rememberInfiniteTransition(label = "browser_ai_glow")
        val value by infinite.animateFloat(
            initialValue = 0.24f,
            targetValue = 0.62f,
            animationSpec = infiniteRepeatable(
                animation = tween(1_600, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "browser_ai_glow_alpha",
        )
        value
    } else {
        0f
    }

    LaunchedEffect(effect?.sequence) {
        if (effect == null) return@LaunchedEffect
        when (effect) {
            is BrowserLiveVisualEffect.CursorMove -> {
                pointerTag = effect.label
                activeRect = effect.rect
                launch { cursorAlpha.animateTo(1f, tween(140)) }
                launch {
                    cursorPos.animateTo(
                        targetValue = Offset(effect.target.x, effect.target.y),
                        animationSpec = spring(dampingRatio = 0.86f, stiffness = 380f),
                    )
                }
                if (effect.rect != null) {
                    launch {
                        highlightAlpha.snapTo(1f)
                        delay(520)
                        highlightAlpha.animateTo(0f, tween(260))
                    }
                }
            }
            is BrowserLiveVisualEffect.TapRipple -> {
                activeTap = effect
                pointerTag = effect.label
                if (effect.rect != null) activeRect = effect.rect
                launch { cursorAlpha.animateTo(1f, tween(100)) }
                launch {
                    cursorPos.animateTo(
                        targetValue = Offset(effect.point.x, effect.point.y),
                        animationSpec = spring(dampingRatio = 0.88f, stiffness = 460f),
                    )
                }
                launch {
                    rippleProgress.snapTo(0f)
                    rippleProgress.animateTo(
                        targetValue = 1f,
                        animationSpec = tween(
                            durationMillis = if (effect.longPress) 580 else 420,
                            easing = FastOutSlowInEasing,
                        ),
                    )
                }
                launch {
                    delay(1_100)
                    cursorAlpha.animateTo(0f, tween(320))
                }
            }
            is BrowserLiveVisualEffect.SwipeTrail -> {
                activeSwipe = effect
                pointerTag = effect.label
                launch {
                    swipeProgress.snapTo(0f)
                    swipeProgress.animateTo(
                        targetValue = 1f,
                        animationSpec = tween(
                            durationMillis = effect.durationMs.coerceIn(220, 900),
                            easing = LinearEasing,
                        ),
                    )
                }
            }
            is BrowserLiveVisualEffect.ScanBeam -> {
                pointerTag = effect.label
                launch {
                    scanProgress.snapTo(0f)
                    scanProgress.animateTo(1f, tween(durationMillis = 680, easing = FastOutSlowInEasing))
                }
            }
            is BrowserLiveVisualEffect.InputPulse -> {
                pointerTag = if (effect.sensitive) "" else effect.label
                activeRect = effect.rect
                effect.point?.let { pt ->
                    launch { cursorAlpha.animateTo(1f, tween(120)) }
                    launch {
                        cursorPos.animateTo(
                            Offset(pt.x, pt.y),
                            spring(dampingRatio = 0.86f, stiffness = 400f),
                        )
                    }
                }
                if (effect.rect != null) {
                    launch {
                        highlightAlpha.snapTo(1f)
                        delay(760)
                        highlightAlpha.animateTo(0f, tween(320))
                    }
                }
                launch {
                    delay(1_300)
                    cursorAlpha.animateTo(0f, tween(320))
                }
            }
            is BrowserLiveVisualEffect.TargetHighlight -> {
                activeRect = effect.rect
                highlightAlpha.snapTo(1f)
                delay(600)
                highlightAlpha.animateTo(0f, tween(280))
            }
        }
    }

    LaunchedEffect(snapshot.isUserControlling) {
        if (snapshot.isUserControlling) {
            cursorAlpha.snapTo(0f)
            highlightAlpha.snapTo(0f)
        }
    }

    Box(modifier = modifier) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val crPx = cornerRadius.toPx()

            // 1. AI 活跃内缘克制呼吸微光
            if (aiGlowAlpha > 0.01f) {
                drawRoundRect(
                    color = accent.copy(alpha = aiGlowAlpha * 0.55f),
                    cornerRadius = CornerRadius(crPx, crPx),
                    style = Stroke(width = 2.dp.toPx()),
                )
            }

            // 2. 页面加载顶部细光进度条
            if (snapshot.isLoading && snapshot.progress in 1..99) {
                val barW = w * (snapshot.progress / 100f).coerceIn(0.06f, 1f)
                drawRect(
                    brush = Brush.horizontalGradient(
                        colors = listOf(accent.copy(alpha = 0.45f), accent),
                        startX = 0f,
                        endX = barW,
                    ),
                    topLeft = Offset.Zero,
                    size = Size(barW, 2.2.dp.toPx()),
                )
            }

            // 3. 扫描读页光带
            val scanP = scanProgress.value
            if (scanP < 0.99f) {
                val bandH = h * 0.24f
                val bandTop = lerp(-bandH, h, scanP)
                val edgeAlpha = (1f - kotlin.math.abs(scanP - 0.5f) * 1.4f).coerceIn(0f, 1f)
                drawRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color.Transparent,
                            accent.copy(alpha = 0.16f * edgeAlpha),
                            accent.copy(alpha = 0.36f * edgeAlpha),
                        ),
                        startY = bandTop,
                        endY = bandTop + bandH,
                    ),
                    topLeft = Offset(0f, bandTop),
                    size = Size(w, bandH),
                )
                drawLine(
                    color = accent.copy(alpha = 0.65f * edgeAlpha),
                    start = Offset(0f, bandTop + bandH),
                    end = Offset(w, bandTop + bandH),
                    strokeWidth = 1.4.dp.toPx(),
                )
            }

            // 4. 目标锁定高亮框
            val rect = activeRect
            val hlAlpha = highlightAlpha.value
            if (rect != null && hlAlpha > 0.01f) {
                val left = (rect.x * w).coerceIn(0f, w)
                val top = (rect.y * h).coerceIn(0f, h)
                val rw = (rect.width * w).coerceIn(4f, w - left)
                val rh = (rect.height * h).coerceIn(4f, h - top)
                val r = CornerRadius(6.dp.toPx(), 6.dp.toPx())
                drawRoundRect(
                    color = accent.copy(alpha = 0.14f * hlAlpha),
                    topLeft = Offset(left, top),
                    size = Size(rw, rh),
                    cornerRadius = r,
                )
                drawRoundRect(
                    color = accent.copy(alpha = 0.88f * hlAlpha),
                    topLeft = Offset(left, top),
                    size = Size(rw, rh),
                    cornerRadius = r,
                    style = Stroke(width = 1.6.dp.toPx()),
                )
            }

            // 5. 点击双层阻尼水波纹
            val tap = activeTap
            val rp = rippleProgress.value
            if (tap != null && rp < 0.99f) {
                val center = Offset(tap.point.x * w, tap.point.y * h)
                val maxR = (if (tap.longPress) 24.dp else 18.dp).toPx()
                val minR = 4.dp.toPx()
                val radius = lerp(minR, maxR, rp)
                val fade = (1f - rp).coerceIn(0f, 1f)
                drawCircle(color = accent.copy(alpha = 0.2f * fade), radius = radius, center = center)
                drawCircle(
                    color = accent.copy(alpha = 0.9f * fade),
                    radius = radius,
                    center = center,
                    style = Stroke(width = 1.6.dp.toPx()),
                )
                if (tap.doubleTap && rp > 0.2f) {
                    val rp2 = ((rp - 0.2f) / 0.8f).coerceIn(0f, 1f)
                    val radius2 = lerp(minR, maxR * 0.85f, rp2)
                    drawCircle(
                        color = accent.copy(alpha = 0.72f * (1f - rp2)),
                        radius = radius2,
                        center = center,
                        style = Stroke(width = 1.2.dp.toPx()),
                    )
                }
                drawCircle(
                    color = accent.copy(alpha = 0.95f * (1f - rp * 0.65f)),
                    radius = 3.dp.toPx(),
                    center = center,
                )
            }

            // 6. 滑动流光尾迹
            val swipe = activeSwipe
            val sp = swipeProgress.value
            if (swipe != null && sp < 0.99f) {
                val startPx = Offset(swipe.start.x * w, swipe.start.y * h)
                val curPx = Offset(
                    lerp(swipe.start.x, swipe.end.x, sp) * w,
                    lerp(swipe.start.y, swipe.end.y, sp) * h,
                )
                val fade = if (sp < 0.72f) 1f else (1f - (sp - 0.72f) / 0.28f).coerceIn(0f, 1f)
                drawLine(
                    brush = Brush.linearGradient(
                        colors = listOf(accent.copy(alpha = 0.08f * fade), accent.copy(alpha = 0.78f * fade)),
                        start = startPx,
                        end = curPx,
                    ),
                    start = startPx,
                    end = curPx,
                    strokeWidth = 2.6.dp.toPx(),
                    cap = StrokeCap.Round,
                )
                drawCircle(color = accent.copy(alpha = 0.92f * fade), radius = 4.2.dp.toPx(), center = curPx)
                drawCircle(
                    color = accent.copy(alpha = 0.34f * fade),
                    radius = 9.dp.toPx(),
                    center = curPx,
                    style = Stroke(width = 1.2.dp.toPx()),
                )
            }

            // 7. 游走 AI 矢量光标
            val cAlpha = cursorAlpha.value
            if (cAlpha > 0.02f) {
                val px = (cursorPos.value.x * w).coerceIn(4f, w - 4f)
                val py = (cursorPos.value.y * h).coerceIn(4f, h - 4f)
                val s = 13.dp.toPx()
                val pointerPath = Path().apply {
                    moveTo(px, py)
                    lineTo(px, py + s)
                    lineTo(px + s * 0.28f, py + s * 0.74f)
                    lineTo(px + s * 0.56f, py + s * 1.12f)
                    lineTo(px + s * 0.74f, py + s * 1.02f)
                    lineTo(px + s * 0.46f, py + s * 0.66f)
                    lineTo(px + s * 0.82f, py + s * 0.62f)
                    close()
                }
                drawPath(path = pointerPath, color = Color.White.copy(alpha = 0.95f * cAlpha), style = Stroke(width = 2.2.dp.toPx()))
                drawPath(path = pointerPath, color = accent.copy(alpha = 0.96f * cAlpha))
            }
        }

        // 光标活跃动作迷你浮标（顶部居中安静展示，不遮挡落点本身）
        AnimatedVisibility(
            visible = snapshot.isAgentActive && pointerTag.isNotBlank() && !snapshot.isUserControlling,
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(180)),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 8.dp),
        ) {
            Box(
                modifier = Modifier
                    .squircleSurface(
                        color = MiuixTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.92f),
                        cornerRadius = 12.dp,
                    )
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text(
                    text = pointerTag,
                    style = MiuixTheme.textStyles.footnote2,
                    fontWeight = FontWeight.Medium,
                    color = MiuixTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * 网页挂起 JS 弹窗的内联处理条（供手机舞台、平板分屏与全屏接管页复用）。
 */
@Composable
internal fun BrowserPendingDialogBanner(
    dialog: BrowserPendingDialogState,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MiuixTheme.colorScheme
    Row(
        modifier = modifier
            .fillMaxWidth()
            .squircleSurface(
                color = colors.primary.copy(alpha = 0.10f),
                cornerRadius = 12.dp,
            )
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.browser_stage_dialog_title),
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.primary,
                maxLines = 1,
            )
            Text(
                text = dialog.message.ifBlank { dialog.kind },
                style = MiuixTheme.textStyles.footnote2,
                color = colors.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (dialog.kind != "alert") {
            BrowserStageActionPill(
                label = stringResource(R.string.browser_stage_dialog_cancel),
                highlighted = false,
                onClick = onCancel,
            )
        }
        BrowserStageActionPill(
            label = stringResource(R.string.browser_stage_dialog_confirm),
            highlighted = true,
            onClick = onConfirm,
        )
    }
}

@Composable
internal fun BrowserStageActionPill(
    label: String,
    highlighted: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MiuixTheme.colorScheme
    val bg = if (highlighted) colors.primary.copy(alpha = 0.16f) else colors.surfaceContainerHighest
    val fg = if (highlighted) colors.primary else colors.onSurface
    Box(
        modifier = modifier
            .height(28.dp)
            .squircleSurface(color = bg, cornerRadius = 14.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            color = fg,
            maxLines = 1,
        )
    }
}
