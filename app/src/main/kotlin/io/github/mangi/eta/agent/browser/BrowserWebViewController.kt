package io.github.mangi.eta.agent.browser

import android.annotation.SuppressLint
import android.graphics.Color
import android.net.Uri
import android.util.DisplayMetrics
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.webkit.ProfileStore
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.util.Locale

/**
 * 统一管理 Android WebView 与 Jetpack androidx.webkit 1.18 能力探测与安全配置。
 *
 * 所有 androidx.webkit 特性在调用前均通过 [WebViewFeature.isFeatureSupported] 校验，
 * 并保护测试或特殊 ROM 环境下的降级语义，绝不开启全局远程调试端口。
 */
internal object BrowserWebViewController {
    private const val DESKTOP_USER_AGENT =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Safari/537.36"

    private const val MOBILE_CHROME_HINT_SUFFIX =
        " Chrome/136.0.0.0 Mobile Safari/537.36"

    private const val OFFSCREEN_MOBILE_MIN_WIDTH = 720
    private const val OFFSCREEN_MOBILE_MAX_WIDTH = 1_080
    private const val OFFSCREEN_MOBILE_MIN_HEIGHT = 1_280
    private const val OFFSCREEN_MOBILE_MAX_HEIGHT = 2_160
    private const val DESKTOP_LOGICAL_WIDTH = 1_280
    private const val DESKTOP_LOGICAL_HEIGHT = 800

    private val INTERNAL_ALLOWED_SCHEMES = setOf("http", "https", "about", "data", "blob", "javascript")

    @SuppressLint("SetJavaScriptEnabled")
    fun configureBaseSettings(
        view: WebView,
        viewportMode: BrowserViewportMode,
        audioMuted: Boolean,
        isolatedProfileName: String? = null,
    ) {
        if (!isolatedProfileName.isNullOrBlank()) {
            applyIsolatedProfile(view, isolatedProfileName)
        }
        view.setBackgroundColor(Color.WHITE)
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(true)
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            safeBrowsingEnabled = false
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
        }
        applyOffscreenPreRaster(view)
        applyViewportAndUserAgent(view, viewportMode)
        applyAudioMuted(view, audioMuted)
        runCatching {
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(view, true)
        }
    }

    fun applyViewportAndUserAgent(view: WebView, mode: BrowserViewportMode) {
        val settings = view.settings
        when (mode) {
            BrowserViewportMode.MOBILE -> {
                val baseUa = runCatching { WebSettings.getDefaultUserAgent(view.context) }.getOrDefault("")
                val normalizedMobileUa = normalizeMobileUserAgent(baseUa)
                if (normalizedMobileUa.isNotBlank()) {
                    settings.userAgentString = normalizedMobileUa
                }
                settings.useWideViewPort = true
                settings.loadWithOverviewMode = true
            }
            BrowserViewportMode.DESKTOP -> {
                settings.userAgentString = DESKTOP_USER_AGENT
                settings.useWideViewPort = true
                settings.loadWithOverviewMode = true
            }
        }
        applyUserAgentMetadata(settings, mode)
    }

    fun applyAudioMuted(view: WebView, muted: Boolean) {
        runCatching {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.MUTE_AUDIO)) {
                WebViewCompat.setAudioMuted(view, muted)
            }
        }
    }

    fun logicalViewportPx(mode: BrowserViewportMode, metrics: DisplayMetrics): Pair<Int, Int> = when (mode) {
        BrowserViewportMode.MOBILE -> {
            val w = metrics.widthPixels.coerceIn(OFFSCREEN_MOBILE_MIN_WIDTH, OFFSCREEN_MOBILE_MAX_WIDTH)
            val h = metrics.heightPixels.coerceIn(OFFSCREEN_MOBILE_MIN_HEIGHT, OFFSCREEN_MOBILE_MAX_HEIGHT)
            w to h
        }
        BrowserViewportMode.DESKTOP -> DESKTOP_LOGICAL_WIDTH to DESKTOP_LOGICAL_HEIGHT
    }

    /**
     * 判断是否为外部 App 深链或自定义 Scheme（如 intent://、taobao://、zhihu://）。
     * 拦截此类自动跳转可防止移动端网页把用户从 Eta 强行拉走。
     */
    fun isExternalAppScheme(url: String?): Boolean {
        val raw = url?.trim().orEmpty()
        if (raw.isBlank()) return false
        val scheme = runCatching { Uri.parse(raw).scheme }.getOrNull()
            ?.lowercase(Locale.ROOT)
            ?: return false
        return scheme !in INTERNAL_ALLOWED_SCHEMES
    }

    fun externalSchemeLabel(url: String?): String {
        val raw = url?.trim().orEmpty()
        val scheme = runCatching { Uri.parse(raw).scheme }.getOrNull()
            ?.lowercase(Locale.ROOT)
            ?.take(32)
            .orEmpty()
        return scheme.ifBlank { "external" }
    }

    private fun applyIsolatedProfile(view: WebView, profileName: String) {
        runCatching {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                ProfileStore.getInstance().getOrCreateProfile(profileName)
                WebViewCompat.setProfile(view, profileName)
            }
        }
    }

    private fun applyOffscreenPreRaster(view: WebView) {
        runCatching {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.OFF_SCREEN_PRERASTER)) {
                WebSettingsCompat.setOffscreenPreRaster(view.settings, true)
            }
        }
    }

    private fun applyUserAgentMetadata(settings: WebSettings, mode: BrowserViewportMode) {
        runCatching {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) return
            val existing = WebSettingsCompat.getUserAgentMetadata(settings)
            val builder = UserAgentMetadata.Builder(existing)
                .setMobile(mode == BrowserViewportMode.MOBILE)
            if (mode == BrowserViewportMode.DESKTOP) {
                builder.setPlatform("Linux")
                builder.setModel("")
            }
            WebSettingsCompat.setUserAgentMetadata(settings, builder.build())
        }
    }

    /** 去掉 "; wv)" 标记以降低现代移动站点把内置浏览器误判为残缺环境的概率。 */
    internal fun normalizeMobileUserAgent(rawUa: String): String {
        if (rawUa.isBlank()) return ""
        val cleaned = rawUa
            .replace("; wv)", ")")
            .replace("Version/4.0 ", "")
            .trim()
        return if (cleaned.contains("Chrome/")) cleaned else cleaned + MOBILE_CHROME_HINT_SUFFIX
    }
}
