package io.github.mangi.eta.ui.components

import android.widget.Toast
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.NavigationEventTransitionState
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.imagegen.GeneratedImageStore
import io.github.mangi.eta.ui.components.chat.rememberChatImageBitmap
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.AiWriting
import top.yukonga.miuix.kmp.icon.symbol.Download
import top.yukonga.miuix.kmp.icon.symbol.Share
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Stable
internal class ChatImagePreviewer {
    internal var request by mutableStateOf<ChatImagePreviewRequest?>(null)
        private set
    internal var targetOpen by mutableStateOf(false)
        private set
    internal var activePage by mutableIntStateOf(0)
    private var sessionId by mutableIntStateOf(0)

    fun open(
        images: List<String>,
        initialIndex: Int = 0,
        groupKey: Any? = null,
        sourceBoundsProvider: ((Int) -> Rect?)? = null,
        placeholderBitmapProvider: ((Int) -> ImageBitmap?)? = null,
        sourceTopAlignedProvider: ((Int) -> Boolean)? = null,
        preferLightCanvasProvider: ((Int) -> Boolean)? = null,
        sourceCornerRadius: Dp = 16.dp,
        editActionLabel: String? = null,
        onEditImage: ((String) -> Unit)? = null,
    ) {
        if (images.isEmpty()) return
        val safeIndex = initialIndex.coerceIn(0, images.lastIndex)
        sessionId += 1
        activePage = safeIndex
        request = ChatImagePreviewRequest(
            id = sessionId,
            images = images.toList(),
            initialIndex = safeIndex,
            groupKey = groupKey,
            sourceBoundsProvider = sourceBoundsProvider,
            placeholderBitmapProvider = placeholderBitmapProvider,
            sourceTopAlignedProvider = sourceTopAlignedProvider,
            preferLightCanvasProvider = preferLightCanvasProvider,
            sourceCornerRadius = sourceCornerRadius,
            editActionLabel = editActionLabel,
            onEditImage = onEditImage,
        )
        targetOpen = true
    }

    fun dismiss() {
        targetOpen = false
    }

    /** 路由切换或导航重置时立即关闭，避免飞回已销毁页面的旧缩略图位置。 */
    fun closeImmediately() {
        targetOpen = false
        request = null
    }

    /** 绘制阶段读取：当前正在飞行或全屏展示的缩略图隐藏原位，避免开合过渡出现重影。 */
    fun isPresenting(groupKey: Any?, index: Int): Boolean {
        val current = request ?: return false
        return groupKey != null && current.groupKey == groupKey && activePage == index
    }

    /** 用于多图折叠槽位（如 2×2 的第 4 格 +N）：任意归属页飞行时统一隐藏该槽位。 */
    fun isPresentingInRange(groupKey: Any?, range: IntRange): Boolean {
        val current = request ?: return false
        return groupKey != null && current.groupKey == groupKey && activePage in range
    }

    internal fun clearIfClosed(id: Int) {
        if (!targetOpen && request?.id == id) {
            request = null
        }
    }
}

internal class ChatImagePreviewRequest(
    val id: Int,
    val images: List<String>,
    val initialIndex: Int,
    val groupKey: Any?,
    val sourceBoundsProvider: ((Int) -> Rect?)?,
    val placeholderBitmapProvider: ((Int) -> ImageBitmap?)?,
    val sourceTopAlignedProvider: ((Int) -> Boolean)? = null,
    val preferLightCanvasProvider: ((Int) -> Boolean)? = null,
    val sourceCornerRadius: Dp,
    val editActionLabel: String? = null,
    val onEditImage: ((String) -> Unit)? = null,
)

internal val LocalChatImagePreviewer = compositionLocalOf<ChatImagePreviewer?> { null }

/**
 * 壳层顶部的全屏图片查看器宿主。
 *
 * 采用单 Animatable 驱动的原位共享边界过渡，叠加预测性返回与下拉跟手退出：
 * 全程只在绘制阶段读取动画与手势进度，不创建 Dialog 子窗口、不改动系统栏触发整树重排。
 */
@Composable
internal fun ChatImagePreviewHost(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val previewer = remember { ChatImagePreviewer() }
    var hostWindowOffset by remember { mutableStateOf(Offset.Zero) }
    CompositionLocalProvider(LocalChatImagePreviewer provides previewer) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .onGloballyPositioned { coords ->
                    if (coords.isAttached) {
                        hostWindowOffset = coords.positionInWindow()
                    }
                },
        ) {
            content()
            val activeRequest = previewer.request
            if (activeRequest != null) {
                key(activeRequest.id) {
                    ChatImageViewerOverlay(
                        request = activeRequest,
                        previewer = previewer,
                        hostWindowOffset = hostWindowOffset,
                    )
                }
            }
        }
    }
}

/** 关闭开始瞬间锁存当前帧几何态，保证缩放、下拉、预测性返回松手后沿单一路径飞回缩略图。 */
private class DismissStartPose {
    var captured = false
    var startProgress = 1f
    var centerOffsetX = 0f
    var centerOffsetY = 0f
    var scale = 1f
    var clipLeft = 0f
    var clipTop = 0f
    var clipRight = 0f
    var clipBottom = 0f
    var cornerPx = 0f
}

@Composable
private fun ChatImageViewerOverlay(
    request: ChatImagePreviewRequest,
    previewer: ChatImagePreviewer,
    hostWindowOffset: Offset,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()
    val progress = remember { Animatable(0f) }
    val backProgress = remember { Animatable(0f) }
    val dragDismissProgress = remember { mutableFloatStateOf(0f) }
    var backSwipeEdge by remember { mutableIntStateOf(NavigationEvent.EDGE_NONE) }
    var backCommitted by remember { mutableStateOf(false) }
    var capturedBackdropAlpha by remember { mutableStateOf<Float?>(null) }

    val targetOpen = previewer.targetOpen
    val backState = rememberNavigationEventState(NavigationEventInfo.None)
    NavigationBackHandler(
        state = backState,
        isBackEnabled = targetOpen,
        onBackCancelled = {
            if (!backCommitted) {
                scope.launch {
                    backProgress.animateTo(
                        targetValue = 0f,
                        animationSpec = spring(
                            dampingRatio = INTERACTIVE_RESET_DAMPING,
                            stiffness = INTERACTIVE_RESET_STIFFNESS,
                        ),
                    )
                }
            }
        },
        onBackCompleted = {
            backCommitted = true
            previewer.dismiss()
        },
    )

    // 实时同步预测性返回手势进度；仅更新 Animatable，不触发整树重组。
    LaunchedEffect(backState.transitionState, targetOpen) {
        val transition = backState.transitionState
        if (targetOpen && transition is NavigationEventTransitionState.InProgress &&
            transition.direction == NavigationEventTransitionState.TRANSITIONING_BACK
        ) {
            backSwipeEdge = transition.latestEvent.swipeEdge
            backProgress.snapTo(transition.latestEvent.progress.coerceIn(0f, 1f))
        }
    }

    LaunchedEffect(targetOpen) {
        if (targetOpen) {
            backCommitted = false
            capturedBackdropAlpha = null
            keyboard?.hide()
            progress.animateTo(
                targetValue = 1f,
                animationSpec = spring(
                    dampingRatio = OPEN_SPRING_DAMPING,
                    stiffness = OPEN_SPRING_STIFFNESS,
                ),
            )
        } else {
            val interactive = maxOf(backProgress.value, dragDismissProgress.floatValue).coerceIn(0f, 1f)
            val startOpenProgress = progress.value.coerceIn(0.001f, 1f)
            capturedBackdropAlpha = BACKDROP_MAX_ALPHA * startOpenProgress * (1f - interactive * BACKDROP_GESTURE_FADE)
            progress.animateTo(
                targetValue = 0f,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = CLOSE_SPRING_STIFFNESS,
                ),
            )
            previewer.clearIfClosed(request.id)
        }
    }

    var zoomedPage by remember { mutableIntStateOf(-1) }
    val density = LocalDensity.current
    val sourceCornerPx = with(density) { request.sourceCornerRadius.toPx() }
    val gestureCornerPx = with(density) { GESTURE_CARD_CORNER.toPx() }
    val chromeOffsetTopPx = with(density) { (-12).dp.toPx() }
    val chromeOffsetBottomPx = with(density) { 18.dp.toPx() }
    val interactiveDismiss = { maxOf(backProgress.value, dragDismissProgress.floatValue).coerceIn(0f, 1f) }
    val chromeAlpha = {
        val openFactor = ((progress.value - 0.35f) / 0.65f).coerceIn(0f, 1f)
        val gestureFactor = (1f - interactiveDismiss() * 3.2f).coerceIn(0f, 1f)
        openFactor * gestureFactor
    }
    val closeStartProgress = remember(targetOpen) { if (!targetOpen) progress.value.coerceIn(0.001f, 1f) else 1f }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawBehind {
                val captured = capturedBackdropAlpha
                val alpha = if (!targetOpen && captured != null) {
                    captured * (progress.value / closeStartProgress).coerceIn(0f, 1f)
                } else {
                    val interactive = interactiveDismiss()
                    BACKDROP_MAX_ALPHA * progress.value.coerceIn(0f, 1f) * (1f - interactive * BACKDROP_GESTURE_FADE)
                }
                drawRect(Color.Black.copy(alpha = alpha.coerceIn(0f, BACKDROP_MAX_ALPHA)))
            },
    ) {
        if (request.images.size == 1) {
            val fullBitmap = rememberChatImageBitmap(request.images[0], maxDimensionPx = 2560)
            val placeholder = remember(request.id) { request.placeholderBitmapProvider?.invoke(0) }
            val sourceRect = request.sourceBoundsProvider?.invoke(0)?.translate(
                translateX = -hostWindowOffset.x,
                translateY = -hostWindowOffset.y,
            )
            val sourceTopAligned = request.sourceTopAlignedProvider?.invoke(0) == true
            val preferLightCanvas = request.preferLightCanvasProvider?.invoke(0) == true
            HeroZoomableImageCanvas(
                bitmap = fullBitmap ?: placeholder,
                progress = { progress.value },
                closing = !targetOpen,
                backProgress = { backProgress.value },
                backSwipeEdge = backSwipeEdge,
                gestureCornerPx = gestureCornerPx,
                sourceRect = sourceRect,
                sourceCornerPx = sourceCornerPx,
                sourceTopAligned = sourceTopAligned,
                preferLightCanvas = preferLightCanvas,
                isActivePage = true,
                onDragDismissProgress = { dragDismissProgress.floatValue = it },
                onZoomedChange = {},
                onDismiss = previewer::dismiss,
            )
        } else {
            val pagerState = rememberPagerState(
                initialPage = request.initialIndex,
                pageCount = { request.images.size },
            )
            LaunchedEffect(pagerState.currentPage) {
                previewer.activePage = pagerState.currentPage
            }
            val pagerScrollEnabled by remember {
                derivedStateOf {
                    zoomedPage != pagerState.currentPage &&
                        targetOpen &&
                        progress.value > 0.96f &&
                        backProgress.value < 0.01f &&
                        dragDismissProgress.floatValue < 0.01f
                }
            }
            HorizontalPager(
                state = pagerState,
                beyondViewportPageCount = 0,
                pageSpacing = 16.dp,
                userScrollEnabled = pagerScrollEnabled,
                modifier = Modifier.fillMaxSize(),
            ) { page ->
                val fullBitmap = rememberChatImageBitmap(request.images[page], maxDimensionPx = 2560)
                val placeholder = remember(request.id, page) { request.placeholderBitmapProvider?.invoke(page) }
                val sourceRect = if (pagerState.currentPage == page) {
                    request.sourceBoundsProvider?.invoke(page)?.translate(
                        translateX = -hostWindowOffset.x,
                        translateY = -hostWindowOffset.y,
                    )
                } else {
                    null
                }
                val sourceTopAligned = request.sourceTopAlignedProvider?.invoke(page) == true
                val preferLightCanvas = request.preferLightCanvasProvider?.invoke(page) == true
                HeroZoomableImageCanvas(
                    bitmap = fullBitmap ?: placeholder,
                    progress = { progress.value },
                    closing = !targetOpen,
                    backProgress = { if (pagerState.currentPage == page) backProgress.value else 0f },
                    backSwipeEdge = backSwipeEdge,
                    gestureCornerPx = gestureCornerPx,
                    sourceRect = sourceRect,
                    sourceCornerPx = sourceCornerPx,
                    sourceTopAligned = sourceTopAligned,
                    preferLightCanvas = preferLightCanvas,
                    isActivePage = pagerState.settledPage == page,
                    onDragDismissProgress = { value ->
                        if (pagerState.currentPage == page) {
                            dragDismissProgress.floatValue = value
                        }
                    },
                    onZoomedChange = { zoomed ->
                        if (zoomed) {
                            zoomedPage = page
                        } else if (zoomedPage == page) {
                            zoomedPage = -1
                        }
                    },
                    onDismiss = previewer::dismiss,
                )
            }
        }

        if (request.images.size > 1) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .graphicsLayer {
                        val a = chromeAlpha()
                        alpha = a
                        translationY = lerp(chromeOffsetTopPx, 0f, a)
                    }
                    .statusBarsPadding()
                    .padding(top = 12.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.16f))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text(
                    text = "${previewer.activePage + 1} / ${request.images.size}",
                    style = MiuixTheme.textStyles.footnote1.copy(
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = Color.White.copy(alpha = 0.94f),
                )
            }
        }

        val currentSource = request.images.getOrNull(previewer.activePage)
        if (!currentSource.isNullOrBlank()) {
            val viewerContext = LocalContext.current
            val viewerResources = LocalResources.current
            val viewerScope = rememberCoroutineScope()
            val viewerHaptic = LocalHapticFeedback.current
            var saving by remember { mutableStateOf(false) }
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .graphicsLayer {
                        val a = chromeAlpha()
                        alpha = a
                        translationY = lerp(chromeOffsetBottomPx, 0f, a)
                        val barScale = lerp(0.94f, 1f, a)
                        scaleX = barScale
                        scaleY = barScale
                    }
                    .navigationBarsPadding()
                    .padding(bottom = 20.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.56f))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ViewerActionPill(
                    icon = MiuixIcons.Symbol.Download,
                    label = stringResource(if (saving) R.string.ui_misc_saving else R.string.action_save),
                    enabled = !saving,
                    onClick = {
                        if (saving) return@ViewerActionPill
                        saving = true
                        viewerScope.launch {
                            val result = withContext(Dispatchers.IO) {
                                GeneratedImageStore.saveToSystemGallery(viewerContext, currentSource)
                            }
                            saving = false
                            if (result.isSuccess) {
                                viewerHaptic.performHapticFeedback(HapticFeedbackType.Confirm)
                                Toast.makeText(
                                    viewerContext,
                                    viewerResources.getString(R.string.ui_misc_image_saved_gallery),
                                    Toast.LENGTH_SHORT,
                                ).show()
                            } else {
                                Toast.makeText(
                                    viewerContext,
                                    viewerResources.getString(R.string.ui_misc_save_failed_retry),
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                        }
                    },
                )
                ViewerActionPill(
                    icon = MiuixIcons.Symbol.Share,
                    label = stringResource(R.string.ui_misc_share),
                    onClick = {
                        viewerScope.launch {
                            val result = withContext(Dispatchers.IO) {
                                GeneratedImageStore.shareImage(viewerContext, currentSource)
                            }
                            if (result.isFailure) {
                                Toast.makeText(
                                    viewerContext,
                                    viewerResources.getString(R.string.ui_misc_share_failed),
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                        }
                    },
                )
                request.onEditImage?.let { onEdit ->
                    ViewerActionPill(
                        icon = MiuixIcons.Symbol.AiWriting,
                        label = request.editActionLabel ?: stringResource(R.string.ui_misc_continue_editing),
                        onClick = {
                            viewerHaptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            previewer.dismiss()
                            onEdit(currentSource)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ViewerActionPill(
    icon: VariableSymbol,
    label: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painter = rememberSymbolPainter(icon),
            contentDescription = label,
            tint = Color.White.copy(alpha = if (enabled) 0.94f else 0.45f),
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote1.copy(
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = Color.White.copy(alpha = if (enabled) 0.94f else 0.45f),
        )
    }
}

@Composable
private fun HeroZoomableImageCanvas(
    bitmap: ImageBitmap?,
    progress: () -> Float,
    closing: Boolean,
    backProgress: () -> Float,
    backSwipeEdge: Int,
    gestureCornerPx: Float,
    sourceRect: Rect?,
    sourceCornerPx: Float,
    sourceTopAligned: Boolean = false,
    preferLightCanvas: Boolean = false,
    isActivePage: Boolean,
    onDragDismissProgress: (Float) -> Unit,
    onZoomedChange: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val scale = remember { Animatable(1f) }
    val offsetX = remember { Animatable(0f) }
    val offsetY = remember { Animatable(0f) }
    val dragX = remember { Animatable(0f) }
    val dragY = remember { Animatable(0f) }
    val dismissPose = remember { DismissStartPose() }
    val clipPath = remember { Path() }
    val imageDescription = stringResource(R.string.chat_image_attachment)
    val isZoomed by remember { derivedStateOf { scale.value > 1.02f } }
    val dismissDistanceMinPx = with(density) { PULL_DISMISS_DISTANCE_DP.toPx() }
    val dismissVelocityPx = with(density) { PULL_DISMISS_VELOCITY_DP.toPx() }

    LaunchedEffect(isZoomed) {
        onZoomedChange(isZoomed)
    }

    LaunchedEffect(isActivePage) {
        if (!isActivePage) {
            if (scale.value != 1f) scale.snapTo(1f)
            if (offsetX.value != 0f) offsetX.snapTo(0f)
            if (offsetY.value != 0f) offsetY.snapTo(0f)
            if (dragX.value != 0f) dragX.snapTo(0f)
            if (dragY.value != 0f) dragY.snapTo(0f)
            onDragDismissProgress(0f)
        }
    }

    LaunchedEffect(closing) {
        if (!closing) {
            dismissPose.captured = false
        }
    }

    if (bitmap == null) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ),
        )
        return
    }

    val bmpW = bitmap.width.coerceAtLeast(1)
    val bmpH = bitmap.height.coerceAtLeast(1)
    val imageAspect = bmpW.toFloat() / bmpH.toFloat()
    val currentImageAspect by rememberUpdatedState(imageAspect)
    val zoomSpring = spring<Float>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = ZOOM_SPRING_STIFFNESS,
    )
    val resetSpring = spring<Float>(
        dampingRatio = INTERACTIVE_RESET_DAMPING,
        stiffness = INTERACTIVE_RESET_STIFFNESS,
    )

    fun fittedDimensions(viewW: Float, viewH: Float, aspect: Float = imageAspect): Pair<Float, Float> {
        val viewAspect = viewW / viewH.coerceAtLeast(1f)
        return if (aspect > viewAspect) {
            viewW to (viewW / aspect)
        } else {
            (viewH * aspect) to viewH
        }
    }

    fun maxPan(viewW: Float, viewH: Float, targetScale: Float, aspect: Float = currentImageAspect): Pair<Float, Float> {
        val (fitW, fitH) = fittedDimensions(viewW, viewH, aspect)
        val maxX = ((fitW * targetScale - viewW) / 2f).coerceAtLeast(0f)
        val maxY = ((fitH * targetScale - viewH) / 2f).coerceAtLeast(0f)
        return maxX to maxY
    }

    Canvas(
        modifier = Modifier
            .fillMaxSize()
            .semantics { contentDescription = imageDescription }
            .pointerInput(closing) {
                if (closing) return@pointerInput
                detectTapGestures(
                    onTap = { onDismiss() },
                    onDoubleTap = { tapOffset ->
                        val viewW = size.width.toFloat().coerceAtLeast(1f)
                        val viewH = size.height.toFloat().coerceAtLeast(1f)
                        scope.launch {
                            if (scale.value > 1.05f) {
                                launch { scale.animateTo(1f, zoomSpring) }
                                launch { offsetX.animateTo(0f, zoomSpring) }
                                launch { offsetY.animateTo(0f, zoomSpring) }
                            } else {
                                val targetScale = DOUBLE_TAP_ZOOM_SCALE
                                val (maxX, maxY) = maxPan(viewW, viewH, targetScale)
                                val targetX = ((viewW / 2f - tapOffset.x) * (targetScale - 1f))
                                    .coerceIn(-maxX, maxX)
                                val targetY = ((viewH / 2f - tapOffset.y) * (targetScale - 1f))
                                    .coerceIn(-maxY, maxY)
                                launch { scale.animateTo(targetScale, zoomSpring) }
                                launch { offsetX.animateTo(targetX, zoomSpring) }
                                launch { offsetY.animateTo(targetY, zoomSpring) }
                            }
                        }
                    },
                )
            }
            .pointerInput(closing) {
                if (closing) return@pointerInput
                val touchSlop = viewConfiguration.touchSlop
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val viewW = size.width.toFloat().coerceAtLeast(1f)
                    val viewH = size.height.toFloat().coerceAtLeast(1f)
                    val velocityTracker = VelocityTracker()
                    velocityTracker.addPosition(down.uptimeMillis, down.position)

                    var draggingToDismiss = false
                    var totalDx = 0f
                    var totalDy = 0f
                    var multitouchUsed = false

                    do {
                        val event = awaitPointerEvent()
                        val pressedChanges = event.changes.filter { it.pressed }
                        val pointerCount = pressedChanges.size
                        if (pointerCount >= 2) {
                            multitouchUsed = true
                            if (draggingToDismiss) {
                                draggingToDismiss = false
                                onDragDismissProgress(0f)
                                scope.launch {
                                    launch { dragX.animateTo(0f, resetSpring) }
                                    launch { dragY.animateTo(0f, resetSpring) }
                                }
                            }
                        }
                        val currentlyZoomed = scale.value > 1.02f

                        if (pointerCount >= 2 || currentlyZoomed) {
                            val zoomChange = event.calculateZoom()
                            val panChange = event.calculatePan()
                            if (zoomChange != 1f || panChange != Offset.Zero) {
                                val nextScale = (scale.value * zoomChange).coerceIn(MIN_PINCH_SCALE, MAX_ZOOM_SCALE)
                                val (maxX, maxY) = maxPan(viewW, viewH, nextScale.coerceAtLeast(1f))
                                val nextX = if (nextScale <= 1f) {
                                    0f
                                } else {
                                    (offsetX.value + panChange.x).coerceIn(-maxX, maxX)
                                }
                                val nextY = if (nextScale <= 1f) {
                                    0f
                                } else {
                                    (offsetY.value + panChange.y).coerceIn(-maxY, maxY)
                                }
                                val canConsume = pointerCount >= 2 ||
                                    (panChange.x != 0f && nextX != offsetX.value) ||
                                    abs(panChange.y) > abs(panChange.x)
                                scope.launch {
                                    scale.snapTo(nextScale)
                                    offsetX.snapTo(nextX)
                                    offsetY.snapTo(nextY)
                                }
                                if (canConsume) {
                                    event.changes.forEach { change ->
                                        if (change.positionChanged()) change.consume()
                                    }
                                }
                            }
                        } else if (!multitouchUsed && pointerCount == 1 && progress() > 0.85f) {
                            val change = pressedChanges.first()
                            velocityTracker.addPosition(change.uptimeMillis, change.position)
                            val delta = change.positionChange()
                            totalDx += delta.x
                            totalDy += delta.y

                            if (!draggingToDismiss &&
                                totalDy > touchSlop &&
                                abs(totalDy) > abs(totalDx) * PULL_DISMISS_SLOPE_RATIO
                            ) {
                                draggingToDismiss = true
                            }
                            if (draggingToDismiss) {
                                val nextY = if (totalDy >= 0f) totalDy else totalDy * 0.22f
                                val nextX = totalDx * 0.82f
                                val dragRatio = (nextY / (viewH * PULL_FADE_HEIGHT_RATIO)).coerceIn(0f, 1f)
                                scope.launch {
                                    dragX.snapTo(nextX)
                                    dragY.snapTo(nextY)
                                }
                                onDragDismissProgress(dragRatio)
                                if (change.positionChanged()) change.consume()
                            }
                        }
                    } while (event.changes.any { it.pressed })

                    if (draggingToDismiss) {
                        val velocityY = velocityTracker.calculateVelocity().y
                        val threshold = minOf(dismissDistanceMinPx, viewH * PULL_DISMISS_HEIGHT_RATIO)
                        if (dragY.value > threshold || (dragY.value > 0f && velocityY > dismissVelocityPx)) {
                            onDismiss()
                        } else {
                            onDragDismissProgress(0f)
                            scope.launch {
                                launch { dragX.animateTo(0f, resetSpring) }
                                launch { dragY.animateTo(0f, resetSpring) }
                            }
                        }
                    } else if (scale.value < 1f) {
                        scope.launch {
                            launch { scale.animateTo(1f, zoomSpring) }
                            launch { offsetX.animateTo(0f, zoomSpring) }
                            launch { offsetY.animateTo(0f, zoomSpring) }
                        }
                    }
                }
            },
    ) {
        val viewW = size.width
        val viewH = size.height
        if (viewW <= 0f || viewH <= 0f) return@Canvas

        val p = progress().coerceIn(0f, 1f)
        val (fitW, fitH) = fittedDimensions(viewW, viewH)
        val targetLeft = (viewW - fitW) / 2f
        val targetTop = (viewH - fitH) / 2f
        val targetRight = targetLeft + fitW
        val targetBottom = targetTop + fitH
        val src = sourceRect?.takeIf { it.width > 1f && it.height > 1f }

        // 计算当前交互态（预测性返回 + 下拉拖拽）的几何参数，未关闭前直接驱动绘制。
        val backP = backProgress().coerceIn(0f, 1f)
        val edgeSign = when (backSwipeEdge) {
            NavigationEvent.EDGE_LEFT -> 1f
            NavigationEvent.EDGE_RIGHT -> -1f
            else -> 0f
        }
        val pullDownPx = dragY.value.coerceAtLeast(0f)
        val pullScale = lerp(1f, PULL_MIN_SCALE, (pullDownPx / (viewH * 0.65f)).coerceIn(0f, 1f))
        val backScale = lerp(1f, BACK_MIN_SCALE, backP)
        val interactiveRatio = maxOf(backP, (pullDownPx / (viewH * PULL_FADE_HEIGHT_RATIO)).coerceIn(0f, 1f))
        val interactiveCorner = lerp(0f, gestureCornerPx, (interactiveRatio / 0.25f).coerceIn(0f, 1f))
        val liveCenterOffsetX = offsetX.value + dragX.value + edgeSign * viewW * BACK_MAX_SHIFT_X_RATIO * backP
        val liveCenterOffsetY = offsetY.value + dragY.value + viewH * BACK_MAX_SHIFT_Y_RATIO * backP
        val liveScale = scale.value * pullScale * backScale

        if (closing && !dismissPose.captured) {
            dismissPose.captured = true
            dismissPose.startProgress = p.coerceAtLeast(0.001f)
            if (src != null && p < 0.999f) {
                val cropScale = maxOf(src.width / fitW, src.height / fitH)
                val startCenterY = if (sourceTopAligned) src.top + (fitH * cropScale) / 2f else src.center.y
                dismissPose.centerOffsetX = lerp(src.center.x, viewW / 2f, p) - viewW / 2f + liveCenterOffsetX * p
                dismissPose.centerOffsetY = lerp(startCenterY, viewH / 2f, p) - viewH / 2f + liveCenterOffsetY * p
                dismissPose.scale = lerp(cropScale, liveScale, p)
                dismissPose.clipLeft = lerp(src.left, targetLeft, p)
                dismissPose.clipTop = lerp(src.top, targetTop, p)
                dismissPose.clipRight = lerp(src.right, targetRight, p)
                dismissPose.clipBottom = lerp(src.bottom, targetBottom, p)
                dismissPose.cornerPx = lerp(sourceCornerPx, interactiveCorner, p)
            } else {
                dismissPose.centerOffsetX = liveCenterOffsetX
                dismissPose.centerOffsetY = liveCenterOffsetY
                dismissPose.scale = liveScale
                val halfW = (fitW * liveScale) / 2f
                val halfH = (fitH * liveScale) / 2f
                val cx = viewW / 2f + liveCenterOffsetX
                val cy = viewH / 2f + liveCenterOffsetY
                dismissPose.clipLeft = cx - halfW
                dismissPose.clipTop = cy - halfH
                dismissPose.clipRight = cx + halfW
                dismissPose.clipBottom = cy + halfH
                dismissPose.cornerPx = interactiveCorner
            }
        }

        if (closing && dismissPose.captured) {
            val normT = (p / dismissPose.startProgress).coerceIn(0f, 1f)
            if (src != null) {
                val cropScale = maxOf(src.width / fitW, src.height / fitH)
                val startCenterY = if (sourceTopAligned) src.top + (fitH * cropScale) / 2f else src.center.y
                val currentScale = lerp(cropScale, dismissPose.scale, normT)
                val centerX = lerp(src.center.x, viewW / 2f + dismissPose.centerOffsetX, normT)
                val centerY = lerp(startCenterY, viewH / 2f + dismissPose.centerOffsetY, normT)
                val clipLeft = lerp(src.left, dismissPose.clipLeft, normT)
                val clipTop = lerp(src.top, dismissPose.clipTop, normT)
                val clipRight = lerp(src.right, dismissPose.clipRight, normT)
                val clipBottom = lerp(src.bottom, dismissPose.clipBottom, normT)
                val corner = lerp(sourceCornerPx, dismissPose.cornerPx, normT)
                drawClippedBitmap(
                    bitmap = bitmap,
                    bmpW = bmpW,
                    bmpH = bmpH,
                    fitW = fitW,
                    fitH = fitH,
                    currentScale = currentScale,
                    centerX = centerX,
                    centerY = centerY,
                    clipLeft = clipLeft,
                    clipTop = clipTop,
                    clipRight = clipRight,
                    clipBottom = clipBottom,
                    cornerPx = corner,
                    alpha = 1f,
                    preferLightCanvas = preferLightCanvas,
                    clipPath = clipPath,
                )
            } else {
                val currentScale = lerp(dismissPose.scale * 0.88f, dismissPose.scale, normT)
                val centerX = lerp(viewW / 2f + dismissPose.centerOffsetX * 0.6f, viewW / 2f + dismissPose.centerOffsetX, normT)
                val centerY = lerp(viewH / 2f + dismissPose.centerOffsetY + viewH * 0.04f, viewH / 2f + dismissPose.centerOffsetY, normT)
                val corner = lerp(gestureCornerPx, dismissPose.cornerPx, normT)
                val halfW = (fitW * currentScale) / 2f
                val halfH = (fitH * currentScale) / 2f
                drawClippedBitmap(
                    bitmap = bitmap,
                    bmpW = bmpW,
                    bmpH = bmpH,
                    fitW = fitW,
                    fitH = fitH,
                    currentScale = currentScale,
                    centerX = centerX,
                    centerY = centerY,
                    clipLeft = centerX - halfW,
                    clipTop = centerY - halfH,
                    clipRight = centerX + halfW,
                    clipBottom = centerY + halfH,
                    cornerPx = corner,
                    alpha = normT,
                    preferLightCanvas = preferLightCanvas,
                    clipPath = clipPath,
                )
            }
            return@Canvas
        }

        if (src != null && p < 0.999f) {
            // 从缩略图的 Crop 矩形连续插值到全屏 Fit 矩形，亚像素浮点矩阵变换无抖动。
            val cropScale = maxOf(src.width / fitW, src.height / fitH)
            val startCenterY = if (sourceTopAligned) src.top + (fitH * cropScale) / 2f else src.center.y
            val currentScale = lerp(cropScale, 1f, p) * liveScale
            val centerX = lerp(src.center.x, viewW / 2f, p) + liveCenterOffsetX * p
            val centerY = lerp(startCenterY, viewH / 2f, p) + liveCenterOffsetY * p
            val clipLeft = lerp(src.left, targetLeft, p)
            val clipTop = lerp(src.top, targetTop, p)
            val clipRight = lerp(src.right, targetRight, p)
            val clipBottom = lerp(src.bottom, targetBottom, p)
            val corner = lerp(sourceCornerPx, interactiveCorner, p)
            drawClippedBitmap(
                bitmap = bitmap,
                bmpW = bmpW,
                bmpH = bmpH,
                fitW = fitW,
                fitH = fitH,
                currentScale = currentScale,
                centerX = centerX,
                centerY = centerY,
                clipLeft = clipLeft,
                clipTop = clipTop,
                clipRight = clipRight,
                clipBottom = clipBottom,
                cornerPx = corner,
                alpha = 1f,
                preferLightCanvas = preferLightCanvas,
                clipPath = clipPath,
            )
        } else {
            val fallbackAlpha = if (src == null) p else 1f
            val fallbackScale = if (src == null) lerp(0.92f, 1f, p) else 1f
            val currentScale = fallbackScale * liveScale
            val centerX = viewW / 2f + liveCenterOffsetX
            val centerY = viewH / 2f + liveCenterOffsetY
            if (interactiveCorner > 0.5f) {
                val halfW = (fitW * currentScale) / 2f
                val halfH = (fitH * currentScale) / 2f
                drawClippedBitmap(
                    bitmap = bitmap,
                    bmpW = bmpW,
                    bmpH = bmpH,
                    fitW = fitW,
                    fitH = fitH,
                    currentScale = currentScale,
                    centerX = centerX,
                    centerY = centerY,
                    clipLeft = centerX - halfW,
                    clipTop = centerY - halfH,
                    clipRight = centerX + halfW,
                    clipBottom = centerY + halfH,
                    cornerPx = interactiveCorner,
                    alpha = fallbackAlpha,
                    preferLightCanvas = preferLightCanvas,
                    clipPath = clipPath,
                )
            } else {
                val totalScaleX = (fitW / bmpW.toFloat()) * currentScale
                val totalScaleY = (fitH / bmpH.toFloat()) * currentScale
                val drawW = bmpW * totalScaleX
                val drawH = bmpH * totalScaleY
                val drawLeft = centerX - drawW / 2f
                val drawTop = centerY - drawH / 2f
                if (preferLightCanvas) {
                    drawRect(
                        color = LightImageCanvasColor.copy(alpha = fallbackAlpha),
                        topLeft = Offset(drawLeft, drawTop),
                        size = Size(drawW, drawH),
                    )
                }
                withTransform({
                    translate(left = drawLeft, top = drawTop)
                    scale(scaleX = totalScaleX, scaleY = totalScaleY, pivot = Offset.Zero)
                }) {
                    drawImage(
                        image = bitmap,
                        dstSize = IntSize(bmpW, bmpH),
                        alpha = fallbackAlpha,
                        filterQuality = FilterQuality.High,
                    )
                }
            }
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawClippedBitmap(
    bitmap: ImageBitmap,
    bmpW: Int,
    bmpH: Int,
    fitW: Float,
    fitH: Float,
    currentScale: Float,
    centerX: Float,
    centerY: Float,
    clipLeft: Float,
    clipTop: Float,
    clipRight: Float,
    clipBottom: Float,
    cornerPx: Float,
    alpha: Float,
    preferLightCanvas: Boolean,
    clipPath: Path,
) {
    clipPath.reset()
    clipPath.addRoundRect(
        RoundRect(
            left = clipLeft,
            top = clipTop,
            right = clipRight,
            bottom = clipBottom,
            cornerRadius = CornerRadius(cornerPx, cornerPx),
        ),
    )
    val totalScaleX = (fitW / bmpW.toFloat()) * currentScale
    val totalScaleY = (fitH / bmpH.toFloat()) * currentScale
    clipPath(clipPath) {
        if (preferLightCanvas) {
            drawRect(
                color = LightImageCanvasColor.copy(alpha = alpha),
                topLeft = Offset(clipLeft, clipTop),
                size = Size((clipRight - clipLeft).coerceAtLeast(0f), (clipBottom - clipTop).coerceAtLeast(0f)),
            )
        }
        withTransform({
            translate(
                left = centerX - (bmpW * totalScaleX) / 2f,
                top = centerY - (bmpH * totalScaleY) / 2f,
            )
            scale(scaleX = totalScaleX, scaleY = totalScaleY, pivot = Offset.Zero)
        }) {
            drawImage(
                image = bitmap,
                dstSize = IntSize(bmpW, bmpH),
                alpha = alpha,
                filterQuality = FilterQuality.High,
            )
        }
    }
}

internal val LightImageCanvasColor = Color(0xFFF5F6F8)

private const val OPEN_SPRING_DAMPING = 0.9f
private const val OPEN_SPRING_STIFFNESS = 400f
private const val CLOSE_SPRING_STIFFNESS = 460f
private const val ZOOM_SPRING_STIFFNESS = 460f
private const val INTERACTIVE_RESET_DAMPING = 0.84f
private const val INTERACTIVE_RESET_STIFFNESS = 420f
private const val DOUBLE_TAP_ZOOM_SCALE = 2.5f
private const val MIN_PINCH_SCALE = 0.85f
private const val MAX_ZOOM_SCALE = 4f
private const val BACKDROP_MAX_ALPHA = 0.94f
private const val BACKDROP_GESTURE_FADE = 0.78f
private const val BACK_MIN_SCALE = 0.84f
private const val BACK_MAX_SHIFT_X_RATIO = 0.08f
private const val BACK_MAX_SHIFT_Y_RATIO = 0.025f
private const val PULL_MIN_SCALE = 0.72f
private const val PULL_FADE_HEIGHT_RATIO = 0.34f
private const val PULL_DISMISS_HEIGHT_RATIO = 0.22f
private const val PULL_DISMISS_SLOPE_RATIO = 1.15f
private val PULL_DISMISS_DISTANCE_DP = 140.dp
private val PULL_DISMISS_VELOCITY_DP = 1_100.dp
private val GESTURE_CARD_CORNER = 24.dp
