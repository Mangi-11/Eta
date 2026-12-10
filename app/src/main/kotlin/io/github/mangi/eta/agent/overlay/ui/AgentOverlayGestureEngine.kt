package io.github.mangi.eta.agent.overlay.ui

import android.annotation.SuppressLint
import android.content.Context
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.util.lerp
import io.github.mangi.eta.agent.overlay.AgentOverlayDockGeometry
import io.github.mangi.eta.agent.overlay.OverlayAnchor
import io.github.mangi.eta.agent.overlay.OverlayDockEdge
import io.github.mangi.eta.agent.overlay.OverlayRect
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * 绑定在隐形触控热区代理窗口上的屏幕绝对坐标（`rawX / rawY`）物理手势与惯性弹簧飞行引擎。
 *
 * - 拖拽全程不修改任何窗口尺寸或位置（零 `WindowManager` IPC），所有视觉位移与形变均在常驻全屏画布中完成；
 * - 位置零延迟锚定指腹，形态伸缩因子经指数时间阻尼平滑融合，消除跨越顶中阈值边界时的宽度抽动；
 * - 全程安静无马达震动，保持纯粹丝滑的流体阻尼手感。
 */
internal class AgentOverlayGestureEngine(
    private val context: Context,
    private val spatialState: AgentOverlaySpatialState,
    private val isVirtualDisplayActive: () -> Boolean,
    private val shouldInterceptCollapsedTouch: () -> Boolean,
    private val onInteractionStarted: () -> Unit,
    private val onTouchProxySyncRequired: () -> Unit,
    private val onExpandRequested: () -> Unit,
    private val onUserAnchorCommitted: (OverlayAnchor) -> Unit,
) {
    private val motionScope = CoroutineScope(SupervisorJob() + AndroidUiDispatcher.Main)
    private var flightJob: Job? = null

    var isDragging: Boolean = false
        private set

    var isAnimatingFlight: Boolean = false
        private set

    fun cancelActiveMotion() {
        flightJob?.cancel()
        flightJob = null
        isDragging = false
        isAnimatingFlight = false
        spatialState.isPressed = false
    }

    fun destroy() {
        cancelActiveMotion()
        motionScope.cancel()
    }

    @SuppressLint("ClickableViewAccessibility")
    fun installOn(touchProxyView: View) {
        val viewConfig = ViewConfiguration.get(context)
        val touchSlopPx = viewConfig.scaledTouchSlop.toFloat()
        val maxFlingVelocityPx = viewConfig.scaledMaximumFlingVelocity.toFloat()

        var activePointerId = MotionEvent.INVALID_POINTER_ID
        var downRawX = 0f
        var downRawY = 0f
        var grabRatioX = 0.5f
        var grabRatioY = 0.5f
        var smoothedMiniP = 0f
        var smoothedPeekP = 0f
        var lastMoveEventTimeMs = 0L
        var startAnchor: OverlayAnchor = OverlayAnchor.TopCenter
        var velocityTracker: VelocityTracker? = null

        fun addRawMovement(tracker: VelocityTracker, event: MotionEvent, pointerIndex: Int = 0) {
            val rawEvent = MotionEvent.obtain(
                event.downTime,
                event.eventTime,
                event.actionMasked,
                event.getRawX(pointerIndex),
                event.getRawY(pointerIndex),
                event.metaState,
            )
            tracker.addMovement(rawEvent)
            rawEvent.recycle()
        }

        fun recycleTracker() {
            velocityTracker?.recycle()
            velocityTracker = null
        }

        touchProxyView.setOnTouchListener { _, event ->
            if (!shouldInterceptCollapsedTouch()) {
                if (spatialState.isPressed) spatialState.isPressed = false
                return@setOnTouchListener false
            }

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val rawX = event.getRawX(0)
                    val rawY = event.getRawY(0)
                    val rect = spatialState.collapsedRect
                    onInteractionStarted()
                    flightJob?.cancel()
                    isAnimatingFlight = false

                    activePointerId = event.getPointerId(0)
                    downRawX = rawX
                    downRawY = rawY
                    lastMoveEventTimeMs = event.eventTime
                    startAnchor = spatialState.anchor
                    smoothedMiniP = spatialState.miniProgress
                    smoothedPeekP = spatialState.peekProgress
                    grabRatioX = ((rawX - rect.left) / rect.width.coerceAtLeast(1f)).coerceIn(0f, 1f)
                    grabRatioY = ((rawY - rect.top) / rect.height.coerceAtLeast(1f)).coerceIn(0f, 1f)
                    isDragging = false
                    spatialState.isPressed = true

                    recycleTracker()
                    velocityTracker = VelocityTracker.obtain().also { addRawMovement(it, event, 0) }
                    true
                }

                MotionEvent.ACTION_POINTER_UP -> {
                    val pointerIndex = event.actionIndex
                    if (event.getPointerId(pointerIndex) == activePointerId) {
                        val nextIndex = if (pointerIndex == 0) 1 else 0
                        if (nextIndex < event.pointerCount) {
                            val newRawX = event.getRawX(nextIndex)
                            val newRawY = event.getRawY(nextIndex)
                            val cur = spatialState.collapsedRect
                            activePointerId = event.getPointerId(nextIndex)
                            downRawX = newRawX
                            downRawY = newRawY
                            lastMoveEventTimeMs = event.eventTime
                            grabRatioX = ((newRawX - cur.left) / cur.width.coerceAtLeast(1f)).coerceIn(0f, 1f)
                            grabRatioY = ((newRawY - cur.top) / cur.height.coerceAtLeast(1f)).coerceIn(0f, 1f)
                        }
                    }
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val idx = event.findPointerIndex(activePointerId).takeIf { it >= 0 } ?: 0
                    val rawX = event.getRawX(idx)
                    val rawY = event.getRawY(idx)
                    velocityTracker?.let { addRawMovement(it, event, idx) }

                    val dx = rawX - downRawX
                    val dy = rawY - downRawY
                    if (!isDragging && hypot(dx, dy) > touchSlopPx) {
                        isDragging = true
                        spatialState.isPressed = false
                        lastMoveEventTimeMs = event.eventTime
                    }
                    if (isDragging) {
                        val dtMs = (event.eventTime - lastMoveEventTimeMs).coerceIn(1L, 48L).toFloat()
                        lastMoveEventTimeMs = event.eventTime
                        val morphBlend = 1f - exp(-dtMs / MORPH_DAMPING_TAU_MS)
                        val (nextMiniP, nextPeekP) = updateDragGeometry(
                            rawX = rawX,
                            rawY = rawY,
                            grabRatioX = grabRatioX,
                            grabRatioY = grabRatioY,
                            prevMiniP = smoothedMiniP,
                            prevPeekP = smoothedPeekP,
                            morphBlend = morphBlend,
                        )
                        smoothedMiniP = nextMiniP
                        smoothedPeekP = nextPeekP
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    val idx = event.findPointerIndex(activePointerId).takeIf { it >= 0 } ?: 0
                    velocityTracker?.let { addRawMovement(it, event, idx) }
                    spatialState.isPressed = false

                    if (!isDragging) {
                        recycleTracker()
                        activePointerId = MotionEvent.INVALID_POINTER_ID
                        val currentAnchor = spatialState.anchor
                        if (currentAnchor is OverlayAnchor.EdgePeek) {
                            val restored = OverlayAnchor.SideMini(
                                edge = currentAnchor.edge,
                                verticalFraction = currentAnchor.verticalFraction,
                            )
                            onUserAnchorCommitted(restored)
                            animateFlightToAnchor(
                                targetAnchor = restored,
                                isWindowAttached = true,
                            )
                        } else {
                            onExpandRequested()
                        }
                    } else {
                        val tracker = velocityTracker
                        tracker?.computeCurrentVelocity(1000, maxFlingVelocityPx)
                        val vx = tracker?.getXVelocity(activePointerId) ?: 0f
                        val vy = tracker?.getYVelocity(activePointerId) ?: 0f
                        recycleTracker()
                        activePointerId = MotionEvent.INVALID_POINTER_ID
                        isDragging = false

                        val targetAnchor = AgentOverlayDockGeometry.resolveReleaseAnchor(
                            startAnchor = startAnchor,
                            currentRect = spatialState.collapsedRect,
                            velocityX = vx,
                            velocityY = vy,
                            viewport = spatialState.viewport,
                            metrics = spatialState.metrics,
                            virtualDisplayActive = isVirtualDisplayActive(),
                        )
                        onUserAnchorCommitted(targetAnchor)
                        animateFlightToAnchor(
                            targetAnchor = targetAnchor,
                            isWindowAttached = true,
                            initialVx = vx,
                            initialVy = vy,
                        )
                    }
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    spatialState.isPressed = false
                    recycleTracker()
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    if (isDragging) {
                        isDragging = false
                        animateFlightToAnchor(
                            targetAnchor = spatialState.anchor,
                            isWindowAttached = true,
                        )
                    }
                    true
                }

                else -> false
            }
        }
    }

    fun animateFlightToAnchor(
        targetAnchor: OverlayAnchor,
        isWindowAttached: Boolean,
        initialVx: Float = 0f,
        initialVy: Float = 0f,
    ) {
        flightJob?.cancel()
        val vp = spatialState.viewport
        val metrics = spatialState.metrics
        val vdActive = isVirtualDisplayActive()
        val targetRect = AgentOverlayDockGeometry.resolveAnchorRect(
            anchor = targetAnchor,
            viewport = vp,
            metrics = metrics,
            virtualDisplayActive = vdActive,
        )
        val targetMini = AgentOverlayDockGeometry.anchorToMiniProgress(targetAnchor)
        val targetPeek = AgentOverlayDockGeometry.anchorToPeekProgress(targetAnchor)

        spatialState.anchor = targetAnchor
        if (targetAnchor !is OverlayAnchor.TopCenter) {
            spatialState.activeEdge = AgentOverlaySpatialState.resolveEdge(targetAnchor)
        }
        spatialState.compactBounds = AgentOverlayDockGeometry.resolveCompactWindowBounds(
            cardRect = targetRect,
            anchor = targetAnchor,
            viewport = vp,
            metrics = metrics,
        )

        if (!isWindowAttached) {
            spatialState.snapToAnchor(targetAnchor, vdActive)
            return
        }

        val startRect = spatialState.collapsedRect
        val startMini = spatialState.miniProgress
        val startPeek = spatialState.peekProgress

        isAnimatingFlight = true
        onTouchProxySyncRequired()

        val posSpec: SpringSpec<Float> = spring(
            dampingRatio = 0.86f,
            stiffness = 380f,
            visibilityThreshold = 0.4f,
        )
        val morphSpec: SpringSpec<Float> = spring(
            dampingRatio = 0.92f,
            stiffness = 440f,
            visibilityThreshold = 0.002f,
        )

        var selfJob: Job? = null
        selfJob = motionScope.launch {
            try {
                val animX = Animatable(startRect.left)
                val animY = Animatable(startRect.top)
                val animW = Animatable(startRect.width)
                val animH = Animatable(startRect.height)
                val animMini = Animatable(startMini)
                val animPeek = Animatable(startPeek)

                fun syncSnapshot() {
                    spatialState.collapsedRect = OverlayRect(
                        left = animX.value,
                        top = animY.value,
                        width = animW.value.coerceAtLeast(1f),
                        height = animH.value.coerceAtLeast(1f),
                    )
                    spatialState.miniProgress = animMini.value
                    spatialState.peekProgress = animPeek.value
                }

                coroutineScope {
                    launch {
                        animX.animateTo(targetRect.left, posSpec, initialVelocity = initialVx) { syncSnapshot() }
                    }
                    launch {
                        animY.animateTo(targetRect.top, posSpec, initialVelocity = initialVy) { syncSnapshot() }
                    }
                    launch {
                        animW.animateTo(targetRect.width, morphSpec) { syncSnapshot() }
                    }
                    launch {
                        animH.animateTo(targetRect.height, morphSpec) { syncSnapshot() }
                    }
                    launch {
                        animMini.animateTo(targetMini, morphSpec) { syncSnapshot() }
                    }
                    launch {
                        animPeek.animateTo(targetPeek, morphSpec) { syncSnapshot() }
                    }
                }

                spatialState.snapToAnchor(targetAnchor, isVirtualDisplayActive())
                isAnimatingFlight = false
                onTouchProxySyncRequired()
            } finally {
                if (isAnimatingFlight && flightJob === selfJob) {
                    isAnimatingFlight = false
                    onTouchProxySyncRequired()
                }
            }
        }
        flightJob = selfJob
    }

    private fun updateDragGeometry(
        rawX: Float,
        rawY: Float,
        grabRatioX: Float,
        grabRatioY: Float,
        prevMiniP: Float,
        prevPeekP: Float,
        morphBlend: Float,
    ): Pair<Float, Float> {
        val vp = spatialState.viewport
        val metrics = spatialState.metrics
        val vdActive = isVirtualDisplayActive()
        val topRect = AgentOverlayDockGeometry.resolveAnchorRect(
            anchor = OverlayAnchor.TopCenter,
            viewport = vp,
            metrics = metrics,
            virtualDisplayActive = vdActive,
        )
        val targetMiniP = AgentOverlayDockGeometry.computeDragMiniProgress(
            currentCenterX = rawX,
            currentCenterY = rawY,
            topCenterRect = topRect,
            viewport = vp,
        )
        val miniP = (prevMiniP + (targetMiniP - prevMiniP) * morphBlend).coerceIn(0f, 1f)

        val (miniW, miniH) = AgentOverlayDockGeometry.sideMiniSize(metrics, vdActive)
        val baseW = lerp(topRect.width, miniW, miniP)
        val baseH = lerp(topRect.height, miniH, miniP)
        val rawLeft = rawX - grabRatioX * baseW
        val rawTop = rawY - grabRatioY * baseH

        val screenW = vp.widthPx.toFloat().coerceAtLeast(1f)
        val screenH = vp.heightPx.toFloat().coerceAtLeast(1f)
        spatialState.activeEdge = if (rawX < screenW * 0.5f) OverlayDockEdge.LEFT else OverlayDockEdge.RIGHT

        val overshootPx = max(-rawLeft, rawLeft + baseW - screenW).coerceAtLeast(0f)
        val targetPeekP = if (miniP > 0.6f) {
            (overshootPx / (baseW * 0.65f).coerceAtLeast(1f)).coerceIn(0f, 0.85f)
        } else {
            0f
        }
        val peekP = (prevPeekP + (targetPeekP - prevPeekP) * morphBlend).coerceIn(0f, 0.85f)

        val curW = lerp(baseW, metrics.edgePeekWidthPx, peekP * 0.5f)
        val curH = lerp(baseH, metrics.edgePeekHeightPx, peekP * 0.5f)
        val clampedLeft = rawLeft.coerceIn(-curW * 0.65f, screenW - curW * 0.35f)
        val clampedTop = rawTop.coerceIn(0f, (screenH - curH * 0.5f).coerceAtLeast(0f))

        spatialState.miniProgress = miniP
        spatialState.peekProgress = peekP
        spatialState.collapsedRect = OverlayRect(
            left = clampedLeft,
            top = clampedTop,
            width = curW,
            height = curH,
        )
        return miniP to peekP
    }

    private companion object {
        const val MORPH_DAMPING_TAU_MS = 38f
    }
}
