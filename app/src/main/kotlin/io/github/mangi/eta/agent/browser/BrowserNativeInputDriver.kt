package io.github.mangi.eta.agent.browser

import android.os.Handler
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.webkit.WebView
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.math.pow

/**
 * Android WebView 原生可信输入驱动。
 *
 * 当 WebView 附着在活体窗口（私有 VirtualDisplay Presentation 或用户可见容器）时，
 * 直接通过 View 系统向 Chromium 触摸/按键管线派发 MotionEvent 与 KeyEvent，
 * DOM 侧收到的事件天然满足 `isTrusted === true`，无需 Root 或 DevTools 调试端口。
 * 纯离屏未附着时返回 false，由调用方优雅回退增强 JS 事件链。
 */
internal object BrowserNativeInputDriver {

    fun canDispatchNativeInput(view: WebView): Boolean =
        view.isAttachedToWindow && view.width > 0 && view.height > 0

    fun tap(
        mainHandler: Handler,
        view: WebView,
        point: BrowserNormalizedPoint,
        longPress: Boolean = false,
        doubleTap: Boolean = false,
        checkInterrupted: () -> Unit = {},
    ): Boolean {
        val ready = runOnMainSync(mainHandler) { canDispatchNativeInput(view) } ?: false
        if (!ready) return false

        val repeatCount = if (doubleTap && !longPress) 2 else 1
        for (attempt in 0 until repeatCount) {
            checkInterrupted()
            val downTime = SystemClock.uptimeMillis()
            val downOk = runOnMainSync(mainHandler) {
                if (!canDispatchNativeInput(view)) return@runOnMainSync false
                val px = point.x.coerceIn(0.005f, 0.995f) * view.width
                val py = point.y.coerceIn(0.005f, 0.995f) * view.height
                dispatchTouch(view, downTime, downTime, MotionEvent.ACTION_DOWN, px, py)
            } ?: false
            if (!downOk) return false

            Thread.sleep(if (longPress) 540L else 48L)
            checkInterrupted()

            val upTime = SystemClock.uptimeMillis()
            runOnMainSync(mainHandler) {
                if (!canDispatchNativeInput(view)) return@runOnMainSync false
                val px = point.x.coerceIn(0.005f, 0.995f) * view.width
                val py = point.y.coerceIn(0.005f, 0.995f) * view.height
                dispatchTouch(view, downTime, upTime, MotionEvent.ACTION_UP, px, py)
            }
            if (attempt + 1 < repeatCount) {
                Thread.sleep(72L)
            }
        }
        return true
    }

    fun swipe(
        mainHandler: Handler,
        view: WebView,
        start: BrowserNormalizedPoint,
        end: BrowserNormalizedPoint,
        durationMs: Int = 340,
        checkInterrupted: () -> Unit = {},
    ): Boolean {
        val ready = runOnMainSync(mainHandler) { canDispatchNativeInput(view) } ?: false
        if (!ready) return false

        val safeDuration = durationMs.coerceIn(140, 1_400)
        val steps = (safeDuration / 22).coerceIn(8, 28)
        val stepDelay = (safeDuration / steps).toLong().coerceAtLeast(10L)
        val downTime = SystemClock.uptimeMillis()

        val started = runOnMainSync(mainHandler) {
            if (!canDispatchNativeInput(view)) return@runOnMainSync false
            val sx = start.x.coerceIn(0.02f, 0.98f) * view.width
            val sy = start.y.coerceIn(0.02f, 0.98f) * view.height
            dispatchTouch(view, downTime, downTime, MotionEvent.ACTION_DOWN, sx, sy)
        } ?: false
        if (!started) return false

        var lastX = start.x
        var lastY = start.y
        try {
            for (step in 1..steps) {
                checkInterrupted()
                val rawT = step.toFloat() / steps.toFloat()
                // 三次缓出曲线，贴近真实手指滑动减速，触发平滑惯性滚动
                val eased = 1f - (1f - rawT).pow(3)
                lastX = start.x + (end.x - start.x) * eased
                lastY = start.y + (end.y - start.y) * eased
                val eventTime = SystemClock.uptimeMillis()
                runOnMainSync(mainHandler) {
                    if (!canDispatchNativeInput(view)) return@runOnMainSync false
                    val px = lastX.coerceIn(0.01f, 0.99f) * view.width
                    val py = lastY.coerceIn(0.01f, 0.99f) * view.height
                    dispatchTouch(view, downTime, eventTime, MotionEvent.ACTION_MOVE, px, py)
                }
                if (step < steps) Thread.sleep(stepDelay)
            }
        } finally {
            val upTime = SystemClock.uptimeMillis()
            runOnMainSync(mainHandler) {
                if (!canDispatchNativeInput(view)) return@runOnMainSync false
                val px = lastX.coerceIn(0.01f, 0.99f) * view.width
                val py = lastY.coerceIn(0.01f, 0.99f) * view.height
                dispatchTouch(view, downTime, upTime, MotionEvent.ACTION_UP, px, py)
            }
        }
        return true
    }

    fun pressKey(
        mainHandler: Handler,
        view: WebView,
        key: String,
    ): Boolean {
        val keyCode = mapAndroidKeyCode(key) ?: return false
        return runOnMainSync(mainHandler) {
            if (!canDispatchNativeInput(view)) return@runOnMainSync false
            val now = SystemClock.uptimeMillis()
            val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0)
            val up = KeyEvent(now, now + 24L, KeyEvent.ACTION_UP, keyCode, 0)
            view.dispatchKeyEvent(down)
            view.dispatchKeyEvent(up)
            true
        } ?: false
    }

    internal fun mapAndroidKeyCode(key: String): Int? = when (key.trim()) {
        "Enter", "Return" -> KeyEvent.KEYCODE_ENTER
        "Tab" -> KeyEvent.KEYCODE_TAB
        "Escape", "Esc" -> KeyEvent.KEYCODE_ESCAPE
        "Backspace" -> KeyEvent.KEYCODE_DEL
        "Delete" -> KeyEvent.KEYCODE_FORWARD_DEL
        "ArrowUp", "Up" -> KeyEvent.KEYCODE_DPAD_UP
        "ArrowDown", "Down" -> KeyEvent.KEYCODE_DPAD_DOWN
        "ArrowLeft", "Left" -> KeyEvent.KEYCODE_DPAD_LEFT
        "ArrowRight", "Right" -> KeyEvent.KEYCODE_DPAD_RIGHT
        "Space", " " -> KeyEvent.KEYCODE_SPACE
        "Home" -> KeyEvent.KEYCODE_MOVE_HOME
        "End" -> KeyEvent.KEYCODE_MOVE_END
        "PageUp" -> KeyEvent.KEYCODE_PAGE_UP
        "PageDown" -> KeyEvent.KEYCODE_PAGE_DOWN
        else -> null
    }

    private fun dispatchTouch(
        view: WebView,
        downTime: Long,
        eventTime: Long,
        action: Int,
        x: Float,
        y: Float,
    ): Boolean {
        val event = MotionEvent.obtain(downTime, eventTime, action, x, y, 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        return try {
            view.dispatchTouchEvent(event)
            true
        } finally {
            event.recycle()
        }
    }

    private fun <T> runOnMainSync(mainHandler: Handler, block: () -> T): T? {
        val future = CompletableFuture<T>()
        mainHandler.post {
            runCatching(block)
                .onSuccess(future::complete)
                .onFailure(future::completeExceptionally)
        }
        return runCatching { future.get(1_500L, TimeUnit.MILLISECONDS) }.getOrNull()
    }
}
