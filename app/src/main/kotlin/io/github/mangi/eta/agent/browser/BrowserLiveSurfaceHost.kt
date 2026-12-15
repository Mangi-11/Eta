package io.github.mangi.eta.agent.browser

import android.app.Presentation
import android.content.Context
import android.graphics.Color
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Bundle
import android.os.Looper
import android.view.Display
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebView
import android.widget.FrameLayout
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import java.util.concurrent.atomic.AtomicInteger

/**
 * 为共享离屏 WebView 提供零权限私有 VirtualDisplay + Presentation 活体渲染宿主。
 *
 * - 当 Compose 前台展示 `AndroidEmbeddedExternalSurface` 时，将 WebView 真实附着到私有虚拟屏，
 *   获得完整硬件加速、VSync、requestAnimationFrame 与 60/120fps 零 CPU 拷贝输出；
 * - Presentation 窗口显式标记不抢焦点，绝不干扰聊天输入框与软键盘焦点；
 * - 任何 Surface 销毁、用户全屏接管、后台运行或设备不兼容场景下安全摘离 WebView（不销毁网页），
 *   由上层无感回退至内存帧流。
 */
internal class BrowserLiveSurfaceHost {
    private var virtualDisplay: VirtualDisplay? = null
    private var presentation: BrowserStagePresentation? = null
    private var boundSurface: Surface? = null
    private var logicalWidth: Int = 0
    private var logicalHeight: Int = 0

    val isActive: Boolean
        get() = virtualDisplay != null && presentation?.isShowing == true

    fun attachSurfaceOnMain(
        hostContext: Context,
        surface: Surface,
        widthPx: Int,
        heightPx: Int,
        densityDpi: Int,
        webView: WebView,
    ): Boolean {
        check(Looper.myLooper() == Looper.getMainLooper())
        if (!surface.isValid || widthPx < 64 || heightPx < 64) return false

        if (isActive && boundSurface === surface && logicalWidth == widthPx && logicalHeight == heightPx) {
            presentation?.attachWebView(webView)
            return true
        }

        detachOnMain(webView)

        val displayManager = hostContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            ?: return false

        return try {
            val safeDpi = densityDpi.coerceIn(160, 640)
            val vd = displayManager.createVirtualDisplay(
                "eta-browser-stage-${DISPLAY_SEQ.incrementAndGet()}",
                widthPx,
                heightPx,
                safeDpi,
                surface,
                0,
            ) ?: return false

            val stage = BrowserStagePresentation(hostContext, vd.display)
            stage.show()
            stage.attachWebView(webView)

            virtualDisplay = vd
            presentation = stage
            boundSurface = surface
            logicalWidth = widthPx
            logicalHeight = heightPx
            true
        } catch (failure: Throwable) {
            AndroidAgentLogger.debug {
                "BrowserLiveSurfaceHost fallback to offscreen bitmap: ${failure.safeLogType()}"
            }
            detachOnMain(webView)
            false
        }
    }

    fun resizeOnMain(
        widthPx: Int,
        heightPx: Int,
        densityDpi: Int,
    ) {
        check(Looper.myLooper() == Looper.getMainLooper())
        val vd = virtualDisplay ?: return
        if (widthPx < 64 || heightPx < 64) return
        if (logicalWidth == widthPx && logicalHeight == heightPx) return
        runCatching {
            vd.resize(widthPx, heightPx, densityDpi.coerceIn(160, 640))
            logicalWidth = widthPx
            logicalHeight = heightPx
        }
    }

    fun detachOnMain(webView: WebView?) {
        check(Looper.myLooper() == Looper.getMainLooper())
        val stage = presentation
        presentation = null
        val vd = virtualDisplay
        virtualDisplay = null
        boundSurface = null
        logicalWidth = 0
        logicalHeight = 0

        if (stage != null) {
            runCatching { stage.detachWebView(webView) }
            runCatching { if (stage.isShowing) stage.dismiss() }
        }
        if (vd != null) {
            runCatching { vd.release() }
        }
    }

    /** 将外部预览纹理上的手势坐标按比例直接映射到活体 WebView（供平板伴随分屏原位接管使用）。 */
    fun forwardNormalizedMotionOnMain(
        webView: WebView,
        action: Int,
        normalizedX: Float,
        normalizedY: Float,
        downTime: Long,
        eventTime: Long,
    ): Boolean {
        check(Looper.myLooper() == Looper.getMainLooper())
        val w = webView.width.takeIf { it > 0 } ?: logicalWidth
        val h = webView.height.takeIf { it > 0 } ?: logicalHeight
        if (w <= 0 || h <= 0) return false
        val px = (normalizedX.coerceIn(0f, 1f) * w)
        val py = (normalizedY.coerceIn(0f, 1f) * h)
        val motion = MotionEvent.obtain(downTime, eventTime, action, px, py, 0)
        return try {
            webView.dispatchTouchEvent(motion)
        } finally {
            motion.recycle()
        }
    }

    private class BrowserStagePresentation(
        outerContext: Context,
        display: Display,
    ) : Presentation(outerContext, display) {
        private var rootContainer: FrameLayout? = null

        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            window?.apply {
                addFlags(
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                        WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                )
                setDimAmount(0f)
            }
            setCancelable(false)
            setCanceledOnTouchOutside(false)
            val container = FrameLayout(context).apply {
                setBackgroundColor(Color.WHITE)
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
            }
            rootContainer = container
            setContentView(container)
        }

        fun attachWebView(webView: WebView) {
            val container = rootContainer ?: return
            webView.setLayerType(View.LAYER_TYPE_NONE, null)
            (webView.parent as? ViewGroup)?.takeIf { it !== container }?.removeView(webView)
            if (webView.parent == null) {
                container.removeAllViews()
                container.addView(
                    webView,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    ),
                )
            }
        }

        fun detachWebView(webView: WebView?) {
            val container = rootContainer ?: return
            if (webView != null && webView.parent === container) {
                container.removeView(webView)
            } else {
                container.removeAllViews()
            }
        }
    }

    private companion object {
        private val DISPLAY_SEQ = AtomicInteger(0)
    }
}
