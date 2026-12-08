package io.github.mangi.eta.ui.app

import android.app.Application
import android.view.View
import androidx.activity.ComponentActivity
import java.time.Duration
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class StartupSplashTest {
    @Test
    fun `仅在首帧必要配置未就绪时阻止绘制`() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).create()
        try {
            val activity = controller.get()
            var ready = false
            var checks = 0
            activity.installStartupSplash {
                checks++
                ready
            }
            val observer = activity.findViewById<View>(android.R.id.content).viewTreeObserver

            assertTrue(observer.dispatchOnPreDraw())
            ready = true
            assertFalse(observer.dispatchOnPreDraw())

            ready = false
            assertFalse(observer.dispatchOnPreDraw())
            assertEquals(2, checks)
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun `准备期间销毁页面会移除绘制拦截`() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).create()
        val activity = controller.get()
        var checks = 0
        activity.installStartupSplash {
            checks++
            false
        }
        val observer = activity.findViewById<View>(android.R.id.content).viewTreeObserver
        assertTrue(observer.dispatchOnPreDraw())

        controller.destroy()

        assertFalse(observer.dispatchOnPreDraw())
        assertEquals(1, checks)
    }

    @Test
    fun `计算图标动画剩余时长时正确处理已播进度与异常边界`() {
        val start = Instant.ofEpochMilli(10_000L)
        val duration = Duration.ofMillis(600L)

        assertEquals(
            250L,
            computeRemainingIconAnimationMs(
                animationStart = start,
                animationDuration = duration,
                now = start.plusMillis(350L),
            ),
        )
        assertEquals(
            0L,
            computeRemainingIconAnimationMs(
                animationStart = start,
                animationDuration = duration,
                now = start.plusMillis(750L),
            ),
        )
        assertEquals(
            0L,
            computeRemainingIconAnimationMs(
                animationStart = null,
                animationDuration = duration,
                now = start,
            ),
        )
        assertEquals(
            SPLASH_MAX_REMAINING_WAIT_MS,
            computeRemainingIconAnimationMs(
                animationStart = start,
                animationDuration = Duration.ofMillis(2_000L),
                now = start.minusMillis(500L),
            ),
        )
    }
}
