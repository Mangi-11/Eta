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

internal data class BrowserViewportSpec(
    val widthPx: Int,
    val heightPx: Int,
    val densityDpi: Int,
)

/**
 * 统一管理 Android WebView 与 Jetpack androidx.webkit 1.18 能力探测与安全配置。
 *
 * 所有 androidx.webkit 特性在调用前均通过 [WebViewFeature.isFeatureSupported] 校验，
 * 并保护测试或特殊 ROM 环境下的降级语义，绝不开启全局远程调试端口。
 */
internal object BrowserWebViewController {
    private const val DEFAULT_CHROME_TOKEN = "Chrome/136.0.0.0"

    private const val MOBILE_CHROME_HINT_SUFFIX =
        " $DEFAULT_CHROME_TOKEN Mobile Safari/537.36"

    private val CHROME_TOKEN_REGEX = Regex("""Chrome/\d+(?:\.\d+){0,3}""")

    private const val MOBILE_CSS_WIDTH_DP = 390f
    private const val TABLET_MOBILE_CSS_WIDTH_DP = 412f
    private const val MOBILE_STAGE_ASPECT_HEIGHT = 1.80f
    private const val OFFSCREEN_MOBILE_MIN_WIDTH = 720
    private const val OFFSCREEN_MOBILE_MAX_WIDTH = 1_440
    private const val OFFSCREEN_MOBILE_MIN_HEIGHT = 1_280
    private const val OFFSCREEN_MOBILE_MAX_HEIGHT = 2_592
    private const val DESKTOP_LOGICAL_WIDTH = 1_280
    private const val DESKTOP_LOGICAL_HEIGHT = 800

    /**
     * 桌面模式视口归一化脚本：覆盖页面自带的 `width=device-width` 移动视口声明，
     * 保证响应式站点在桌面模式下稳定按 1280px 桌面宽度排版，而不会在高分屏上塌缩到 366px。
     */
    val DESKTOP_VIEWPORT_META_SCRIPT: String =
        """
        (function() {
          try {
            var content = 'width=$DESKTOP_LOGICAL_WIDTH';
            var head = document.head || document.documentElement;
            if (!head) return;
            var meta = document.querySelector('meta[name="viewport"]');
            if (!meta) {
              meta = document.createElement('meta');
              meta.setAttribute('name', 'viewport');
              head.appendChild(meta);
            }
            if (meta.getAttribute('content') !== content) {
              meta.setAttribute('content', content);
            }
          } catch (_) {}
        })();
        """.trimIndent()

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
        val baseUa = runCatching { WebSettings.getDefaultUserAgent(view.context) }.getOrDefault("")
        when (mode) {
            BrowserViewportMode.MOBILE -> {
                val normalizedMobileUa = normalizeMobileUserAgent(baseUa)
                if (normalizedMobileUa.isNotBlank()) {
                    settings.userAgentString = normalizedMobileUa
                }
                settings.useWideViewPort = true
                // 移动视口不主动缩略概览，避免横向滚动子元素把整页拉窄、在右侧露出空白条。
                settings.loadWithOverviewMode = false
            }
            BrowserViewportMode.DESKTOP -> {
                settings.userAgentString = buildDesktopUserAgent(baseUa)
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
            val density = metrics.density.coerceAtLeast(1f)
            val deviceWidth = metrics.widthPixels.coerceAtLeast(OFFSCREEN_MOBILE_MIN_WIDTH)
            val preferredWidth = (MOBILE_CSS_WIDTH_DP * density).toInt()
            val w = preferredWidth
                .coerceAtMost(deviceWidth)
                .coerceIn(OFFSCREEN_MOBILE_MIN_WIDTH, OFFSCREEN_MOBILE_MAX_WIDTH)
            val h = (w * MOBILE_STAGE_ASPECT_HEIGHT).toInt()
                .coerceAtMost(metrics.heightPixels.coerceAtLeast(OFFSCREEN_MOBILE_MIN_HEIGHT))
                .coerceIn(OFFSCREEN_MOBILE_MIN_HEIGHT, OFFSCREEN_MOBILE_MAX_HEIGHT)
            w to h
        }
        BrowserViewportMode.DESKTOP -> DESKTOP_LOGICAL_WIDTH to DESKTOP_LOGICAL_HEIGHT
    }

    /**
     * 按前台画布真实像素与视口模式计算私有 VirtualDisplay 规格，保证网页铺满画布宽度、
     * 纵横比 1:1 无拉伸，并在高分屏手机上稳定输出标准 390dp CSS 移动视口。
     */
    fun liveViewportSpec(
        mode: BrowserViewportMode,
        canvasWidthPx: Int,
        canvasHeightPx: Int,
        fallbackDensityDpi: Int,
        clipToViewport: Boolean,
    ): BrowserViewportSpec {
        val safeCanvasW = canvasWidthPx.coerceIn(360, OFFSCREEN_MOBILE_MAX_WIDTH)
        val safeCanvasH = canvasHeightPx.coerceIn(200, OFFSCREEN_MOBILE_MAX_HEIGHT)
        return when (mode) {
            BrowserViewportMode.MOBILE -> {
                val widthPx = evenPx(safeCanvasW)
                val heightPx = if (clipToViewport) {
                    evenPx(
                        maxOf(
                            safeCanvasH,
                            (widthPx * MOBILE_STAGE_ASPECT_HEIGHT).toInt(),
                        ).coerceIn(640, OFFSCREEN_MOBILE_MAX_HEIGHT),
                    )
                } else {
                    evenPx(safeCanvasH.coerceIn(480, OFFSCREEN_MOBILE_MAX_HEIGHT))
                }
                val targetCssDp = if (clipToViewport) MOBILE_CSS_WIDTH_DP else TABLET_MOBILE_CSS_WIDTH_DP
                val computedDpi = ((widthPx / targetCssDp) * DisplayMetrics.DENSITY_DEFAULT).toInt()
                    .coerceIn(200, 560)
                BrowserViewportSpec(
                    widthPx = widthPx,
                    heightPx = heightPx,
                    densityDpi = if (computedDpi > 0) computedDpi else fallbackDensityDpi.coerceIn(160, 560),
                )
            }
            BrowserViewportMode.DESKTOP -> {
                if (clipToViewport) {
                    val minHeightForCanvas = (DESKTOP_LOGICAL_WIDTH.toFloat() * safeCanvasH / safeCanvasW).toInt()
                    val heightPx = evenPx(maxOf(DESKTOP_LOGICAL_HEIGHT, minHeightForCanvas).coerceIn(720, 1_600))
                    BrowserViewportSpec(
                        widthPx = DESKTOP_LOGICAL_WIDTH,
                        heightPx = heightPx,
                        densityDpi = DisplayMetrics.DENSITY_MEDIUM,
                    )
                } else {
                    val ratio = (safeCanvasH.toFloat() / safeCanvasW.toFloat()).coerceIn(0.55f, 1.5f)
                    val heightPx = evenPx((DESKTOP_LOGICAL_WIDTH * ratio).toInt().coerceIn(720, 1_600))
                    BrowserViewportSpec(
                        widthPx = DESKTOP_LOGICAL_WIDTH,
                        heightPx = heightPx,
                        densityDpi = DisplayMetrics.DENSITY_MEDIUM,
                    )
                }
            }
        }
    }

    private fun evenPx(value: Int): Int = if (value % 2 == 0) value else value + 1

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

    fun clearIsolatedProfileData(profileName: String, onDone: (() -> Unit)? = null) {
        if (profileName.isBlank()) {
            onDone?.invoke()
            return
        }
        runCatching {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                onDone?.invoke()
                return
            }
            val profile = ProfileStore.getInstance().getProfile(profileName)
            if (profile == null) {
                onDone?.invoke()
                return
            }
            runCatching { profile.webStorage.deleteAllData() }
            val cm = profile.cookieManager
            cm.removeAllCookies {
                runCatching { cm.flush() }
                onDone?.invoke()
            }
        }.onFailure {
            onDone?.invoke()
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
                builder.setPlatform("macOS")
                builder.setPlatformVersion("27.3.0")
                builder.setArchitecture("arm")
                builder.setBitness(64)
                builder.setModel("")
                runCatching { builder.setFormFactors(listOf(UserAgentMetadata.FORM_FACTOR_DESKTOP)) }.getOrNull()
            } else {
                builder.setPlatform("Android")
                runCatching { builder.setFormFactors(listOf(UserAgentMetadata.FORM_FACTOR_MOBILE)) }.getOrNull()
            }
            WebSettingsCompat.setUserAgentMetadata(settings, builder.build())
        }
    }

    /**
     * 按 Chromium UA Reduction 规范结合本机真实内核版本构造 macOS 桌面 UA；
     * 经典字符串固定为 `Intel Mac OS X 10_15_7`，真实 macOS 27.3 与 ARM64 架构由 UserAgentMetadata 上报。
     */
    internal fun buildDesktopUserAgent(rawDefaultUa: String): String {
        val chromeToken = CHROME_TOKEN_REGEX.find(rawDefaultUa)?.value ?: DEFAULT_CHROME_TOKEN
        return "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) $chromeToken Safari/537.36"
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
