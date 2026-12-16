package io.github.mangi.eta.agent.runtime

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Handler
import android.provider.Settings
import android.view.Display
import android.view.Gravity
import android.view.RoundedCorner
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import io.github.mangi.eta.agent.accessibility.AgentAccessibilityService
import io.github.mangi.eta.agent.overlay.AgentOverlayClearance
import io.github.mangi.eta.agent.overlay.AgentOverlayDockGeometry
import io.github.mangi.eta.agent.overlay.AgentOverlayDockStore
import io.github.mangi.eta.agent.overlay.AgentOverlayPhase
import io.github.mangi.eta.agent.overlay.AgentOverlayState
import io.github.mangi.eta.agent.overlay.OverlayAnchor
import io.github.mangi.eta.agent.overlay.OverlayCardMetrics
import io.github.mangi.eta.agent.overlay.OverlayDockEdge
import io.github.mangi.eta.agent.overlay.OverlayViewport
import io.github.mangi.eta.agent.overlay.ui.AgentGestureOverlayLayer
import io.github.mangi.eta.agent.overlay.ui.AgentOverlayCapsule
import io.github.mangi.eta.agent.overlay.ui.AgentOverlayGestureEngine
import io.github.mangi.eta.agent.overlay.ui.AgentOverlayGlow
import io.github.mangi.eta.agent.overlay.ui.AgentOverlaySpatialState
import io.github.mangi.eta.agent.overlay.ui.AgentResultCard
import io.github.mangi.eta.agent.overlay.ui.ScreenCornerRadii
import io.github.mangi.eta.agent.virtualdisplay.VirtualDisplayController
import io.github.mangi.eta.agent.virtualdisplay.VirtualDisplaySnapshot
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import io.github.mangi.eta.data.model.AppearanceSettings
import io.github.mangi.eta.data.repository.AppearanceSettingsRepository
import io.github.mangi.eta.ui.app.AgentAppTheme
import kotlin.concurrent.thread
import kotlin.math.hypot
import kotlin.math.max
import top.yukonga.miuix.kmp.squircle.LocalSquircleEnabled

/**
 * 托管 Agent Runtime 运行期的系统浮窗：
 *
 * 采用「常驻全屏视觉舞台 (`capsuleView`) + 零绘制隐形触控热区代理 (`touchProxyView`)」双层解耦架构：
 * - 视觉渲染（边缘流光、顶中胶囊、侧边微缩画中画、贴边光刃耳标及展开画廊舞台）全程在尺寸恒定不变的全屏画布中完成，
 *   拖拽、磁吸、展开与收起期间 **0 次窗口尺寸重排、0 次 Surface 缓冲区重建**，从根源消除跨进程 `relayoutWindow` 的闪跳与系统升降动画干扰；
 * - 收起态的局部点按与拖拽由完全透明不绘制（`willNotDraw = true`）的小尺寸 `touchProxyView` 接收，窗口外 100% 触摸直通下层应用。
 */
internal class AgentRuntimeOverlayHost(
    private val serviceContext: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val savedStateRegistryOwner: SavedStateRegistryOwner,
    private val mainHandler: Handler,
    private val currentDisplayedRun: () -> RuntimeRunRegistry.Run?,
    private val isKeepScreenOn: () -> Boolean,
    private val onPause: (String?) -> Unit,
    private val onResume: () -> Unit,
    private val onStop: (String?) -> Unit,
    private val onSupplement: (String?, String) -> Unit,
    private val onDismissResult: (RuntimeRunRegistry.Run?) -> Unit,
    private val onOpenEtaFromResult: (RuntimeRunRegistry.Run?) -> Unit,
) {

    private var windowManager: WindowManager? = null
    /** 常驻全屏视觉与展开态舞台窗口（尺寸恒定，收起态触摸穿透，展开态接收舞台交互）。 */
    internal var capsuleView: ComposeView? = null
    /** 收起态专用的零绘制隐形触控热区代理窗口（仅覆盖胶囊/挂件局部区域）。 */
    private var touchProxyView: View? = null
    internal var resultCardView: ComposeView? = null
    private var stageParams: WindowManager.LayoutParams? = null
    private var touchProxyParams: WindowManager.LayoutParams? = null
    private var resultCardParams: WindowManager.LayoutParams? = null
    private var capsuleBack: Pair<OnBackInvokedDispatcher, OnBackInvokedCallback>? = null
    private var resultCardBack: Pair<OnBackInvokedDispatcher, OnBackInvokedCallback>? = null

    private val dockStore = AgentOverlayDockStore(serviceContext)
    private var hasUserCustomizedDock = false
    private var isCollapsingStage = false
    private var latestImeBottomPx = 0

    /** 窗口只投影当前手机控制者；各运行的状态保留在自己的记录中。 */
    private val state = mutableStateOf(AgentOverlayState.Initial)
    private val virtualDisplayState = mutableStateOf(VirtualDisplaySnapshot.Inactive)
    private val capsuleExpanded = mutableStateOf(false)
    private val capsuleSupplementFocusable = mutableStateOf(false)
    /** Agent 手势穿过浮窗时为 true：临时放行触摸并淡出让路。 */
    private val capsuleYielded = mutableStateOf(false)
    private val restoreCapsule = Runnable { setCapsuleYielded(false) }
    private val autoSideParkRunnable = Runnable { maybeAutoParkForVirtualDisplay() }

    private val spatialState by lazy {
        val loaded = dockStore.load()
        hasUserCustomizedDock = loaded.userCustomized
        AgentOverlaySpatialState(
            initialViewport = queryOverlayViewport(),
            initialAnchor = loaded.anchor,
        )
    }

    private val gestureEngine by lazy {
        AgentOverlayGestureEngine(
            context = serviceContext,
            spatialState = spatialState,
            isVirtualDisplayActive = { virtualDisplayState.value.active },
            shouldInterceptCollapsedTouch = {
                !capsuleExpanded.value && !isCollapsingStage && !capsuleYielded.value
            },
            onInteractionStarted = ::cancelAutoSidePark,
            onTouchProxySyncRequired = ::syncOverlayWindowFlagsAndProxy,
            onExpandRequested = ::expandCapsule,
            onUserAnchorCommitted = { anchor ->
                hasUserCustomizedDock = true
                dockStore.saveUserAnchor(anchor)
            },
        )
    }

    private val clearanceHost = object : AgentOverlayClearance.Host {
        override fun capsuleTouchBounds(): Rect? {
            if (capsuleView?.isAttachedToWindow != true) return null
            if (capsuleYielded.value) return null
            val slop = dpToPx(CAPSULE_CLEARANCE_SLOP_DP)
            if (capsuleExpanded.value) {
                val vp = spatialState.viewport
                return Rect(0, 0, vp.widthPx, vp.heightPx)
            }
            // 松手飞行或收起回落途中，全屏舞台与触控代理均处于 FLAG_NOT_TOUCHABLE，无需阻塞等待。
            if (isCollapsingStage || gestureEngine.isAnimatingFlight) {
                return null
            }
            val compact = spatialState.compactBounds
            return Rect(
                compact.x - slop,
                compact.y - slop,
                compact.x + compact.width + slop,
                compact.y + compact.height + slop,
            )
        }

        override fun yieldCapsule() = setCapsuleYielded(true)

        override fun scheduleCapsuleRestore(delayMs: Long) {
            mainHandler.removeCallbacks(restoreCapsule)
            mainHandler.postDelayed(restoreCapsule, delayMs)
        }

        override fun cancelRestore() = mainHandler.removeCallbacks(restoreCapsule)
    }

    var overlayState: AgentOverlayState
        get() = state.value
        set(value) {
            val previousPhase = state.value.phase
            state.value = value
            // 任务进入暂停（如等待用户人工介入）时，若浮窗正贴边半隐，自动轻轻探出微缩挂件提醒用户。
            if (value.phase == AgentOverlayPhase.PAUSED && previousPhase != AgentOverlayPhase.PAUSED) {
                val currentAnchor = spatialState.anchor
                if (currentAnchor is OverlayAnchor.EdgePeek && capsuleView != null && !gestureEngine.isDragging) {
                    gestureEngine.animateFlightToAnchor(
                        targetAnchor = OverlayAnchor.SideMini(
                            edge = currentAnchor.edge,
                            verticalFraction = currentAnchor.verticalFraction,
                        ),
                        isWindowAttached = true,
                    )
                }
            }
        }

    val virtualDisplayActive: Boolean
        get() = virtualDisplayState.value.active

    val isCapsuleVisible: Boolean
        get() = capsuleView != null

    val isResultCardVisible: Boolean
        get() = resultCardView != null

    fun attach() {
        AgentOverlayClearance.attach(clearanceHost)
    }

    fun detachAndDestroy() {
        AgentOverlayClearance.detach(clearanceHost)
        removeAllWindows()
        gestureEngine.destroy()
    }

    fun onConfigurationChanged() {
        if (capsuleView == null && resultCardView == null) return
        val wm = windowManager ?: return
        refreshViewportAndRelayout(animateShift = false)
        capsuleView?.let { stage ->
            val lp = stageParams ?: return@let
            val vp = spatialState.viewport
            if (lp.width != vp.widthPx || lp.height != vp.heightPx) {
                lp.width = vp.widthPx
                lp.height = vp.heightPx
                updateViewLayoutSafely(wm, stage, lp, "runtime_stage_config_update_failed")
            }
        }
        resultCardView?.let { view ->
            val lp = resultCardLayoutParams()
            resultCardParams = lp
            updateViewLayoutSafely(wm, view, lp, "runtime_result_config_update_failed")
        }
    }

    fun updateVirtualDisplay(snapshot: VirtualDisplaySnapshot): Boolean {
        val wasActive = virtualDisplayState.value.active
        virtualDisplayState.value = snapshot
        if (wasActive != snapshot.active) {
            if (!snapshot.active) {
                VirtualDisplayController.setStageExpanded(false)
                cancelAutoSidePark()
            }
            if (capsuleView != null && !gestureEngine.isDragging) {
                if (capsuleExpanded.value || isCollapsingStage) {
                    val updatedRect = AgentOverlayDockGeometry.resolveAnchorRect(
                        anchor = spatialState.anchor,
                        viewport = spatialState.viewport,
                        metrics = spatialState.metrics,
                        virtualDisplayActive = snapshot.active,
                    )
                    spatialState.collapsedRect = updatedRect
                    spatialState.compactBounds = AgentOverlayDockGeometry.resolveCompactWindowBounds(
                        cardRect = updatedRect,
                        anchor = spatialState.anchor,
                        viewport = spatialState.viewport,
                        metrics = spatialState.metrics,
                    )
                    syncOverlayWindowFlagsAndProxy()
                } else {
                    gestureEngine.animateFlightToAnchor(
                        targetAnchor = spatialState.anchor,
                        isWindowAttached = true,
                    )
                }
                if (snapshot.active) scheduleAutoSideParkIfEligible()
            } else {
                spatialState.snapToAnchor(spatialState.anchor, snapshot.active)
            }
            return true
        }
        return false
    }

    fun resetExpansion() {
        isCollapsingStage = false
        capsuleExpanded.value = false
        setCapsuleInputMode(focusable = false)
    }

    fun setKeepScreenOn(enabled: Boolean) {
        capsuleView?.keepScreenOn = enabled
    }

    fun showAmbient() {
        if (capsuleView != null) return
        // TYPE_ACCESSIBILITY_OVERLAY 免 SYSTEM_ALERT_WINDOW 权限；仅回退态（无障碍未启用）才需检查
        if (AgentAccessibilityService.current() == null && !Settings.canDrawOverlays(serviceContext)) return
        val wm = overlayContext().getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        windowManager = wm

        val loaded = dockStore.load()
        hasUserCustomizedDock = loaded.userCustomized
        val initialVp = queryOverlayViewport()
        spatialState.viewport = initialVp
        spatialState.metrics = OverlayCardMetrics.fromDensity(initialVp.density)
        val startAnchor = when (val current = if (hasUserCustomizedDock) loaded.anchor else spatialState.anchor) {
            is OverlayAnchor.EdgePeek -> OverlayAnchor.SideMini(current.edge, current.verticalFraction)
            else -> current
        }
        spatialState.snapToAnchor(startAnchor, virtualDisplayState.value.active)

        // ── 1. 常驻全屏视觉舞台：统一渲染边缘流光与多态浮窗，尺寸永不改变，彻底告别扩缩窗跳帧 ──
        val stage = createOverlayComposeView {
            val controlRunId = currentDisplayedRun()?.runId
            Box(modifier = Modifier.fillMaxSize()) {
                AgentOverlayGlow(
                    state = state.value,
                    corners = screenCornerRadii(),
                    virtualDisplay = virtualDisplayState.value,
                )
                AgentGestureOverlayLayer()
                AgentOverlayCapsule(
                    state = state.value,
                    spatialState = spatialState,
                    expanded = capsuleExpanded.value,
                    yielded = capsuleYielded.value,
                    onToggleExpanded = ::toggleCapsule,
                    onCollapse = ::collapseCapsule,
                    onTuckToEdge = ::tuckExpandedStageToEdge,
                    onRestoreTopCapsule = ::restoreExpandedStageToTopCapsule,
                    onCollapsedSettled = ::onCapsuleCollapsedSettled,
                    onPause = {
                        VirtualDisplayController.setUserControlling(false)
                        onPause(controlRunId)
                    },
                    onResume = {
                        VirtualDisplayController.setUserControlling(false)
                        onResume()
                    },
                    onStop = { onStop(controlRunId) },
                    onSupplementModeChange = ::setCapsuleInputMode,
                    onSupplement = { onSupplement(controlRunId, it) },
                    virtualDisplay = virtualDisplayState.value,
                    onTakeOverVirtualDisplay = {
                        VirtualDisplayController.setUserControlling(true)
                        onPause(controlRunId)
                    },
                    onResumeVirtualDisplay = {
                        VirtualDisplayController.setUserControlling(false)
                        onResume()
                    },
                    onFullscreenVirtualDisplay = ::requestFullscreenVirtualDisplay,
                    onTapVirtualCanvas = { nx, ny, longPress ->
                        VirtualDisplayController.dispatchUserTapOnCanvas(nx, ny, longPress)
                    },
                    onSwipeVirtualCanvas = { sx, sy, ex, ey, durationMs ->
                        VirtualDisplayController.dispatchUserSwipeOnCanvas(sx, sy, ex, ey, durationMs)
                    },
                )
            }
        }
        installGlobalInsetsMonitor(stage)
        val stageLp = buildFullscreenStageLayoutParams()
        stage.keepScreenOn = isKeepScreenOn()
        runCatching { wm.addView(stage, stageLp) }.onFailure { throwable ->
            AndroidAgentLogger.warnThrottled("runtime_capsule_add_view_failed") {
                "Agent runtime fullscreen stage addView failed: type=${throwable.safeLogType()}"
            }
            return
        }
        capsuleView = stage
        stageParams = stageLp

        // ── 2. 零绘制隐形触控热区代理：仅覆盖收起态卡片局部范围，透明无画面，移位与缩放对肉眼完全不可见 ──
        val proxy = createInvisibleTouchProxyView()
        gestureEngine.installOn(proxy)
        val proxyLp = buildTouchProxyLayoutParams()
        runCatching { wm.addView(proxy, proxyLp) }.onFailure { throwable ->
            AndroidAgentLogger.warnThrottled("runtime_touch_proxy_add_view_failed") {
                "Agent runtime touch proxy addView failed: type=${throwable.safeLogType()}"
            }
        }
        touchProxyView = proxy
        touchProxyParams = proxyLp
        updateTouchProxyGestureExclusion(proxy)

        if (virtualDisplayState.value.active) {
            scheduleAutoSideParkIfEligible()
        }
    }

    fun showResultCard(): Boolean {
        if (windowManager == null && (AgentAccessibilityService.current() != null || Settings.canDrawOverlays(serviceContext))) {
            windowManager = overlayContext().getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        }
        val wm = windowManager ?: return false
        if (resultCardView != null) return true
        val card = createOverlayComposeView {
            val resultRun = currentDisplayedRun()
            AgentResultCard(
                state = state.value,
                onClose = { onDismissResult(resultRun) },
                onOpenEta = { onOpenEtaFromResult(resultRun) },
                hasVirtualDisplayApp = virtualDisplayState.value.active &&
                    virtualDisplayState.value.packageName.isNotBlank(),
                onOpenVirtualApp = {
                    thread(name = "eta-vd-result-handoff", isDaemon = true) {
                        VirtualDisplayController.handoffToMainDisplay(serviceContext)
                        mainHandler.post { onDismissResult(resultRun) }
                    }
                },
            )
        }
        val lp = resultCardLayoutParams()
        runCatching { wm.addView(card, lp) }.onFailure { throwable ->
            AndroidAgentLogger.warnThrottled("runtime_result_card_add_view_failed") {
                "Agent runtime result card addView failed: type=${throwable.safeLogType()}"
            }
            return true
        }
        resultCardView = card
        resultCardParams = lp
        registerResultCardBack(card)
        card.requestFocus()
        return true
    }

    fun setCapsuleInputMode(focusable: Boolean) {
        capsuleSupplementFocusable.value = focusable
        val stage = capsuleView
        if (focusable && stage != null) {
            registerCapsuleBack(stage)
        } else {
            unregisterCapsuleBack()
        }
        syncOverlayWindowFlagsAndProxy()
        if (focusable) {
            stage?.requestFocus()
        }
    }

    fun removeAmbientWindows() {
        cancelAutoSidePark()
        gestureEngine.cancelActiveMotion()
        isCollapsingStage = false
        mainHandler.removeCallbacks(restoreCapsule)
        capsuleYielded.value = false
        unregisterCapsuleBack()
        capsuleView?.keepScreenOn = false
        removeViewSafely(touchProxyView)
        removeViewSafely(capsuleView)
        touchProxyView = null
        capsuleView = null
        touchProxyParams = null
        stageParams = null
    }

    fun removeAllWindows() {
        unregisterResultCardBack()
        removeViewSafely(resultCardView)
        resultCardView = null
        resultCardParams = null
        removeAmbientWindows()
        windowManager = null
    }

    private fun setCapsuleYielded(yielded: Boolean) {
        if (!yielded) mainHandler.removeCallbacks(restoreCapsule)
        capsuleYielded.value = yielded
        syncOverlayWindowFlagsAndProxy()
    }

    private fun toggleCapsule() {
        if (capsuleExpanded.value) collapseCapsule() else expandCapsule()
    }

    private fun expandCapsule() {
        if (capsuleExpanded.value) return
        cancelAutoSidePark()
        gestureEngine.cancelActiveMotion()
        isCollapsingStage = false
        val current = spatialState.anchor
        if (current is OverlayAnchor.EdgePeek) {
            val restored = OverlayAnchor.SideMini(current.edge, current.verticalFraction)
            spatialState.stageOriginAnchor = restored
            spatialState.snapToAnchor(restored, virtualDisplayState.value.active)
        } else {
            spatialState.stageOriginAnchor = current
            spatialState.snapToAnchor(current, virtualDisplayState.value.active)
        }
        VirtualDisplayController.setStageExpanded(virtualDisplayState.value.active)
        capsuleExpanded.value = true
        syncOverlayWindowFlagsAndProxy()
    }

    private fun collapseCapsule() {
        if (!capsuleExpanded.value) return
        isCollapsingStage = true
        if (capsuleSupplementFocusable.value) {
            setCapsuleInputMode(focusable = false)
        }
        capsuleExpanded.value = false
        syncOverlayWindowFlagsAndProxy()
    }

    /** 展开态点击"贴边收起"：舞台沿弹簧轨迹直接缩小飞入屏幕边缘化为光刃耳标。 */
    private fun tuckExpandedStageToEdge() {
        cancelAutoSidePark()
        val targetPeek = when (val current = spatialState.anchor) {
            OverlayAnchor.TopCenter -> OverlayAnchor.EdgePeek(
                edge = OverlayDockEdge.RIGHT,
                verticalFraction = AgentOverlayDockGeometry.DEFAULT_SIDE_VERTICAL_FRACTION,
            )
            is OverlayAnchor.SideMini -> OverlayAnchor.EdgePeek(
                edge = current.edge,
                verticalFraction = current.verticalFraction,
            )
            is OverlayAnchor.EdgePeek -> current
        }
        hasUserCustomizedDock = true
        dockStore.saveUserAnchor(targetPeek)
        spatialState.snapToAnchor(targetPeek, virtualDisplayState.value.active)
        if (capsuleExpanded.value) {
            collapseCapsule()
        } else {
            syncOverlayWindowFlagsAndProxy()
        }
    }

    /** 侧边缩小态展开面板点击"恢复顶部胶囊"：舞台沿弹簧轨迹飞回顶部中央舒展为原文字胶囊。 */
    private fun restoreExpandedStageToTopCapsule() {
        cancelAutoSidePark()
        hasUserCustomizedDock = true
        dockStore.saveUserAnchor(OverlayAnchor.TopCenter)
        spatialState.snapToAnchor(OverlayAnchor.TopCenter, virtualDisplayState.value.active)
        if (capsuleExpanded.value) {
            collapseCapsule()
        } else {
            syncOverlayWindowFlagsAndProxy()
        }
    }

    private fun onCapsuleCollapsedSettled() {
        if (!capsuleExpanded.value) {
            isCollapsingStage = false
            VirtualDisplayController.setStageExpanded(false)
            syncOverlayWindowFlagsAndProxy()
        }
    }

    private fun scheduleAutoSideParkIfEligible() {
        cancelAutoSidePark()
        if (hasUserCustomizedDock) return
        if (spatialState.anchor !is OverlayAnchor.TopCenter) return
        mainHandler.postDelayed(autoSideParkRunnable, AUTO_SIDE_PARK_DELAY_MS)
    }

    private fun cancelAutoSidePark() {
        mainHandler.removeCallbacks(autoSideParkRunnable)
    }

    private fun maybeAutoParkForVirtualDisplay() {
        if (capsuleView == null || !virtualDisplayState.value.active) return
        if (hasUserCustomizedDock || capsuleExpanded.value || gestureEngine.isDragging || isCollapsingStage) return
        if (spatialState.anchor !is OverlayAnchor.TopCenter) return
        gestureEngine.animateFlightToAnchor(
            targetAnchor = AgentOverlayDockGeometry.defaultSideAnchor(),
            isWindowAttached = true,
        )
    }

    private fun installGlobalInsetsMonitor(fullScreenView: View) {
        fullScreenView.setOnApplyWindowInsetsListener { _, windowInsets ->
            val imePx = windowInsets.getInsets(WindowInsets.Type.ime()).bottom.coerceAtLeast(0)
            if (imePx != latestImeBottomPx) {
                latestImeBottomPx = imePx
                refreshViewportAndRelayout(animateShift = true)
            } else {
                val nextVp = buildViewportFromWindowInsets(windowInsets)
                if (nextVp != spatialState.viewport) {
                    refreshViewportAndRelayout(animateShift = false)
                }
            }
            windowInsets
        }
    }

    private fun refreshViewportAndRelayout(animateShift: Boolean) {
        val nextVp = queryOverlayViewport()
        val prevVp = spatialState.viewport
        if (nextVp == prevVp) return
        spatialState.viewport = nextVp
        spatialState.metrics = OverlayCardMetrics.fromDensity(nextVp.density)
        if (gestureEngine.isDragging) return
        if (capsuleExpanded.value || isCollapsingStage) {
            val updatedCollapsed = AgentOverlayDockGeometry.resolveAnchorRect(
                anchor = spatialState.anchor,
                viewport = nextVp,
                metrics = spatialState.metrics,
                virtualDisplayActive = virtualDisplayState.value.active,
            )
            spatialState.collapsedRect = updatedCollapsed
            spatialState.compactBounds = AgentOverlayDockGeometry.resolveCompactWindowBounds(
                cardRect = updatedCollapsed,
                anchor = spatialState.anchor,
                viewport = nextVp,
                metrics = spatialState.metrics,
            )
            syncOverlayWindowFlagsAndProxy()
            return
        }
        val targetRect = AgentOverlayDockGeometry.resolveAnchorRect(
            anchor = spatialState.anchor,
            viewport = nextVp,
            metrics = spatialState.metrics,
            virtualDisplayActive = virtualDisplayState.value.active,
        )
        if (animateShift && capsuleView != null &&
            hypot(targetRect.left - spatialState.collapsedRect.left, targetRect.top - spatialState.collapsedRect.top) > 2f
        ) {
            gestureEngine.animateFlightToAnchor(
                targetAnchor = spatialState.anchor,
                isWindowAttached = true,
            )
        } else {
            gestureEngine.cancelActiveMotion()
            spatialState.snapToAnchor(spatialState.anchor, virtualDisplayState.value.active)
            syncOverlayWindowFlagsAndProxy()
        }
    }

    /**
     * 同步常驻全屏舞台的触摸标志位与隐形触控代理的位置：
     * - `capsuleView` 的 `(x, y, width, height)` 永远不动，仅在展开/收起时翻转 `FLAG_NOT_TOUCHABLE` 位；
     * - 手指拖拽期间不触碰任何窗口布局（零 IPC）；稳态落定后仅移动零绘制隐形 `touchProxyView`。
     */
    private fun syncOverlayWindowFlagsAndProxy() {
        val wm = windowManager ?: return

        // 1. 仅翻转全屏舞台的触摸/焦点标志位，绝不修改宽高或坐标，避免触发任何 Surface 重建。
        val stage = capsuleView
        val stageLp = stageParams
        if (stage != null && stageLp != null) {
            val stageTouchable = capsuleExpanded.value && !capsuleYielded.value
            val stageFocusable = stageTouchable && capsuleSupplementFocusable.value
            var nextStageFlags = BASE_FULLSCREEN_STAGE_FLAGS
            if (!stageFocusable) {
                nextStageFlags = nextStageFlags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            }
            if (!stageTouchable) {
                nextStageFlags = nextStageFlags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            }
            if (stageLp.flags != nextStageFlags) {
                stageLp.flags = nextStageFlags
                updateViewLayoutSafely(wm, stage, stageLp, "runtime_stage_flags_update_failed")
            }
        }

        // 2. 手指正在拖动隐形代理时不更新其窗口框，保持手势输入通道连续无抖动。
        if (gestureEngine.isDragging) return

        val proxy = touchProxyView
        val proxyLp = touchProxyParams
        if (proxy != null && proxyLp != null) {
            val compact = AgentOverlayDockGeometry.resolveCompactWindowBounds(
                cardRect = spatialState.collapsedRect,
                anchor = spatialState.anchor,
                viewport = spatialState.viewport,
                metrics = spatialState.metrics,
            )
            spatialState.compactBounds = compact
            val proxyTouchable = !capsuleExpanded.value &&
                !isCollapsingStage &&
                !gestureEngine.isAnimatingFlight &&
                !capsuleYielded.value
            var nextProxyFlags = BASE_TOUCH_PROXY_FLAGS
            if (!proxyTouchable) {
                nextProxyFlags = nextProxyFlags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            }
            if (proxyLp.x != compact.x || proxyLp.y != compact.y ||
                proxyLp.width != compact.width || proxyLp.height != compact.height ||
                proxyLp.flags != nextProxyFlags
            ) {
                proxyLp.x = compact.x
                proxyLp.y = compact.y
                proxyLp.width = compact.width
                proxyLp.height = compact.height
                proxyLp.flags = nextProxyFlags
                updateViewLayoutSafely(wm, proxy, proxyLp, "runtime_touch_proxy_update_failed")
                updateTouchProxyGestureExclusion(proxy)
            }
        }
    }

    private fun createInvisibleTouchProxyView(): View =
        object : View(overlayContext()) {
            init {
                setWillNotDraw(true)
            }

            override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
                super.onLayout(changed, left, top, right, bottom)
                updateTouchProxyGestureExclusion(this)
            }
        }

    /** 贴边态下为紧凑小热区排除系统边缘返回手势，确保向内拉出和轻点不被全面屏返回吞掉。 */
    private fun updateTouchProxyGestureExclusion(proxy: View) {
        if (!proxy.isAttachedToWindow) return
        val w = proxy.width
        val h = proxy.height
        if (w > 0 && h > 0 && spatialState.anchor is OverlayAnchor.EdgePeek) {
            proxy.systemGestureExclusionRects = listOf(Rect(0, 0, w, h))
        } else if (proxy.systemGestureExclusionRects.isNotEmpty()) {
            proxy.systemGestureExclusionRects = emptyList()
        }
    }

    private fun updateViewLayoutSafely(
        wm: WindowManager,
        view: View,
        lp: WindowManager.LayoutParams,
        logKey: String,
    ) {
        runCatching { wm.updateViewLayout(view, lp) }.onFailure { throwable ->
            AndroidAgentLogger.warnThrottled(logKey) {
                "Agent runtime overlay layout update failed: type=${throwable.safeLogType()}"
            }
        }
    }

    private fun removeViewSafely(view: View?) {
        if (view == null) return
        val wm = windowManager ?: return
        try {
            wm.removeView(view)
        } catch (failure: RuntimeException) {
            AndroidAgentLogger.debug { "Agent runtime overlay view already detached: type=${failure.safeLogType()}" }
        }
    }

    private fun requestFullscreenVirtualDisplay() {
        isCollapsingStage = false
        capsuleExpanded.value = false
        setCapsuleInputMode(focusable = false)
        VirtualDisplayController.setStageExpanded(false)
        thread(name = "eta-vd-fullscreen-handoff", isDaemon = true) {
            VirtualDisplayController.handoffToMainDisplay(serviceContext)
        }
    }

    private fun registerCapsuleBack(view: View) {
        unregisterCapsuleBack()
        val dispatcher = view.findOnBackInvokedDispatcher() ?: return
        val callback = OnBackInvokedCallback { collapseCapsule() }
        dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, callback)
        capsuleBack = dispatcher to callback
    }

    private fun unregisterCapsuleBack() {
        val (dispatcher, callback) = capsuleBack ?: return
        capsuleBack = null
        try {
            dispatcher.unregisterOnBackInvokedCallback(callback)
        } catch (_: RuntimeException) {
            // 窗口脱离期间系统可能已先行清理回调。
        }
    }

    private fun registerResultCardBack(view: View) {
        unregisterResultCardBack()
        val dispatcher = view.findOnBackInvokedDispatcher() ?: run {
            AndroidAgentLogger.warn("Agent runtime result card back dispatcher unavailable")
            return
        }
        val resultRun = currentDisplayedRun()
        val callback = OnBackInvokedCallback { onDismissResult(resultRun) }
        dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, callback)
        resultCardBack = dispatcher to callback
    }

    private fun unregisterResultCardBack() {
        val (dispatcher, callback) = resultCardBack ?: return
        resultCardBack = null
        try {
            dispatcher.unregisterOnBackInvokedCallback(callback)
        } catch (_: RuntimeException) {
            // 窗口脱离期间系统可能已先行清理回调。
        }
    }

    private fun createOverlayComposeView(content: @Composable () -> Unit): ComposeView =
        ComposeView(overlayContext()).apply {
            setViewTreeLifecycleOwner(lifecycleOwner)
            setViewTreeSavedStateRegistryOwner(savedStateRegistryOwner)
            setContent {
                val appearance by AppearanceSettingsRepository.settingsFlow()
                    .collectAsStateWithLifecycle(initialValue = AppearanceSettings())
                AgentAppTheme(
                    appearance = appearance,
                    applyDensityScale = false,
                ) {
                    // 部分 ROM 会给 TYPE_ACCESSIBILITY_OVERLAY 分配软件 Canvas；Miuix 的
                    // RuntimeShader 只检查系统版本，因此系统浮层统一使用无 RuntimeShader 的圆角回退。
                    CompositionLocalProvider(
                        LocalSquircleEnabled provides false,
                    ) {
                        content()
                    }
                }
            }
        }

    private fun buildFullscreenStageLayoutParams(): WindowManager.LayoutParams {
        val vp = spatialState.viewport
        return WindowManager.LayoutParams(
            vp.widthPx,
            vp.heightPx,
            overlayType(),
            BASE_FULLSCREEN_STAGE_FLAGS or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            windowAnimations = 0
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            setFitInsetsTypes(0)
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
    }

    private fun buildTouchProxyLayoutParams(): WindowManager.LayoutParams {
        val compact = spatialState.compactBounds
        return WindowManager.LayoutParams(
            compact.width,
            compact.height,
            overlayType(),
            BASE_TOUCH_PROXY_FLAGS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = compact.x
            y = compact.y
            windowAnimations = 0
            setFitInsetsTypes(0)
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
    }

    private fun queryOverlayViewport(): OverlayViewport {
        val density = serviceContext.resources.displayMetrics.density.coerceAtLeast(1f)
        val wm = (overlayContext().getSystemService(Context.WINDOW_SERVICE) as? WindowManager)
            ?: windowManager
        val metrics = wm?.currentWindowMetrics
        if (metrics == null) {
            val dm = serviceContext.resources.displayMetrics
            return OverlayViewport(
                widthPx = dm.widthPixels.coerceAtLeast(1),
                heightPx = dm.heightPixels.coerceAtLeast(1),
                safeTopPx = dpToPx(28),
                safeBottomPx = dpToPx(24),
                imeBottomPx = latestImeBottomPx,
                density = density,
            )
        }
        return buildViewportFromWindowInsets(
            windowInsets = metrics.windowInsets,
            bounds = metrics.bounds,
            density = density,
        )
    }

    private fun buildViewportFromWindowInsets(
        windowInsets: WindowInsets,
        bounds: Rect? = (overlayContext().getSystemService(Context.WINDOW_SERVICE) as? WindowManager)
            ?.currentWindowMetrics?.bounds,
        density: Float = serviceContext.resources.displayMetrics.density.coerceAtLeast(1f),
    ): OverlayViewport {
        val dm = serviceContext.resources.displayMetrics
        val width = bounds?.width()?.takeIf { it > 0 } ?: dm.widthPixels.coerceAtLeast(1)
        val height = bounds?.height()?.takeIf { it > 0 } ?: dm.heightPixels.coerceAtLeast(1)
        val sysBars = windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout(),
        )
        val navBars = windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars())
        val ime = windowInsets.getInsets(WindowInsets.Type.ime()).bottom
        val effectiveIme = max(latestImeBottomPx, ime).coerceAtLeast(0)
        return OverlayViewport(
            widthPx = width,
            heightPx = height,
            safeTopPx = sysBars.top.takeIf { it > 0 } ?: dpToPx(28),
            safeBottomPx = max(navBars.bottom, sysBars.bottom).coerceAtLeast(dpToPx(16)),
            safeLeftPx = max(navBars.left, sysBars.left).coerceAtLeast(0),
            safeRightPx = max(navBars.right, sysBars.right).coerceAtLeast(0),
            imeBottomPx = effectiveIme,
            density = density,
        )
    }

    private fun resultCardLayoutParams(): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            resultCardWindowHeightPx(),
            overlayType(),
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            x = 0
            y = 0
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
        }

    private fun overlayType(): Int =
        if (AgentAccessibilityService.current() != null) {
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        }

    private fun overlayContext(): Context =
        AgentAccessibilityService.current() ?: serviceContext

    private fun screenCornerRadii(): ScreenCornerRadii {
        val display = (overlayContext().getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)
            ?.getDisplay(Display.DEFAULT_DISPLAY)
        val fallback = dpToPx(FALLBACK_SCREEN_CORNER_DP).toFloat()
        fun radius(position: Int): Float =
            display?.getRoundedCorner(position)?.radius?.takeIf { it > 0 }?.toFloat() ?: fallback
        return ScreenCornerRadii(
            topLeft = radius(RoundedCorner.POSITION_TOP_LEFT),
            topRight = radius(RoundedCorner.POSITION_TOP_RIGHT),
            bottomRight = radius(RoundedCorner.POSITION_BOTTOM_RIGHT),
            bottomLeft = radius(RoundedCorner.POSITION_BOTTOM_LEFT),
        )
    }

    private fun resultCardWindowHeightPx(): Int =
        (queryOverlayViewport().heightPx * RESULT_CARD_HEIGHT_RATIO).toInt()

    private fun dpToPx(dp: Int): Int =
        (dp * serviceContext.resources.displayMetrics.density).toInt()

    private companion object {
        const val BASE_FULLSCREEN_STAGE_FLAGS =
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

        const val BASE_TOUCH_PROXY_FLAGS =
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

        const val RESULT_CARD_HEIGHT_RATIO = 0.5f
        const val AUTO_SIDE_PARK_DELAY_MS = 1_600L
        /** 注入点击只是一个点，目标控件常贴着浮窗边缘，判定范围向外多留一点。 */
        const val CAPSULE_CLEARANCE_SLOP_DP = 8
        const val FALLBACK_SCREEN_CORNER_DP = 28
    }
}
