package io.github.mangi.eta.ui.app

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.view.View
import android.view.ViewTreeObserver
import android.view.animation.PathInterpolator
import android.window.SplashScreenView
import androidx.activity.ComponentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import java.time.Duration
import java.time.Instant

internal const val SPLASH_MAX_REMAINING_WAIT_MS = 600L
private const val SPLASH_EXIT_FADE_DURATION_MS = 160L
private const val SPLASH_EXIT_ICON_END_SCALE = 1.05f

internal fun ComponentActivity.installStartupSplash(
    isContentReady: () -> Boolean,
) {
    StartupSplash(this, isContentReady).install()
}

internal fun computeRemainingIconAnimationMs(
    animationStart: Instant?,
    animationDuration: Duration?,
    now: Instant = Instant.now(),
    maxWaitMs: Long = SPLASH_MAX_REMAINING_WAIT_MS,
): Long {
    if (animationStart == null || animationDuration == null) return 0L
    val totalMs = animationDuration.toMillis().coerceIn(0L, maxWaitMs)
    if (totalMs <= 0L) return 0L
    val elapsedMs = Duration.between(animationStart, now).toMillis().coerceAtLeast(0L)
    return (totalMs - elapsedMs).coerceIn(0L, maxWaitMs)
}

private class StartupSplash(
    private val activity: ComponentActivity,
    private val isContentReady: () -> Boolean,
) : DefaultLifecycleObserver, ViewTreeObserver.OnPreDrawListener {
    private val content = activity.findViewById<View>(android.R.id.content)
    private var activeSplashView: SplashScreenView? = null
    private var exitAnimator: Animator? = null

    fun install() {
        activity.lifecycle.addObserver(this)
        // 外观配置异步读取完成后才允许首帧，避免系统启动画面先退到空白窗口。
        content.viewTreeObserver.addOnPreDrawListener(this)
        activity.splashScreen.setOnExitAnimationListener(::onSplashScreenExit)
    }

    override fun onPreDraw(): Boolean {
        if (!isContentReady()) return false
        content.viewTreeObserver.removeOnPreDrawListener(this)
        return true
    }

    private fun onSplashScreenExit(splashScreenView: SplashScreenView) {
        if (!ValueAnimator.areAnimatorsEnabled()) {
            splashScreenView.remove()
            return
        }
        activeSplashView = splashScreenView
        val remainingMs = computeRemainingIconAnimationMs(
            animationStart = splashScreenView.iconAnimationStart,
            animationDuration = splashScreenView.iconAnimationDuration,
        )
        val interpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
        val fadeOut = ObjectAnimator.ofFloat(splashScreenView, View.ALPHA, 1f, 0f).apply {
            duration = SPLASH_EXIT_FADE_DURATION_MS
            this.interpolator = interpolator
        }
        val iconView = splashScreenView.iconView
        val animator: Animator = if (iconView != null) {
            AnimatorSet().apply {
                playTogether(
                    fadeOut,
                    ObjectAnimator.ofFloat(iconView, View.SCALE_X, 1f, SPLASH_EXIT_ICON_END_SCALE).apply {
                        duration = SPLASH_EXIT_FADE_DURATION_MS
                        this.interpolator = interpolator
                    },
                    ObjectAnimator.ofFloat(iconView, View.SCALE_Y, 1f, SPLASH_EXIT_ICON_END_SCALE).apply {
                        duration = SPLASH_EXIT_FADE_DURATION_MS
                        this.interpolator = interpolator
                    },
                )
            }
        } else {
            fadeOut
        }
        // 等眨眼 AVD 剩余部分自然播完再淡出，既不阻塞首帧绘制也不腰斩眼部动效。
        animator.startDelay = remainingMs
        animator.addListener(
            object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    removeActiveSplashView()
                }
            },
        )
        exitAnimator = animator
        animator.start()
    }

    private fun removeActiveSplashView() {
        exitAnimator = null
        val splashView = activeSplashView ?: return
        activeSplashView = null
        splashView.remove()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        if (content.viewTreeObserver.isAlive) {
            content.viewTreeObserver.removeOnPreDrawListener(this)
        }
        activity.splashScreen.clearOnExitAnimationListener()
        exitAnimator?.cancel()
        removeActiveSplashView()
        activity.lifecycle.removeObserver(this)
    }
}
