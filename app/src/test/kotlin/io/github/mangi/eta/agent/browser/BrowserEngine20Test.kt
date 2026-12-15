package io.github.mangi.eta.agent.browser

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Looper
import android.view.KeyEvent
import android.webkit.JsResult
import android.webkit.WebChromeClient
import android.webkit.WebView
import java.lang.reflect.InvocationTargetException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BrowserEngine20Test {

    @Test
    fun compactTreeFormatsMainAndCrossOriginFramesAndRedactsSensitiveFields() {
        val elements = listOf(
            BrowserSnapshotElement(
                ref = "e1",
                role = "searchbox",
                name = "搜索商品",
                value = "手机",
                inViewport = true,
                normalizedRect = BrowserNormalizedRect(0.1f, 0.05f, 0.7f, 0.06f),
            ),
            BrowserSnapshotElement(
                ref = "e2",
                role = "textbox",
                name = "登录密码",
                value = "SuperSecret123",
                sensitive = true,
                inViewport = true,
                normalizedRect = BrowserNormalizedRect(0.1f, 0.2f, 0.7f, 0.06f),
            ),
            BrowserSnapshotElement(
                ref = "f1:e1",
                role = "button",
                name = "获取验证码",
                inViewport = true,
                normalizedRect = BrowserNormalizedRect(0.2f, 0.4f, 0.3f, 0.06f),
                frameId = "f1",
                frameOrigin = "https://auth.example.com",
            ),
        )

        val tree = BrowserSnapshotScript.formatCompactTree(
            url = "https://shop.example.com",
            title = "示例商城",
            mode = BrowserViewportMode.MOBILE,
            viewportWidth = 390,
            viewportHeight = 844,
            scrollY = 0,
            scrollHeight = 2400,
            elements = elements,
        )

        assertTrue(tree.contains("[page] url=\"https://shop.example.com\""))
        assertTrue(tree.contains("[e1] searchbox \"搜索商品\" val=\"手机\""))
        assertTrue(tree.contains("[e2] textbox \"登录密码\" [sensitive]"))
        assertFalse("敏感输入框明文绝不能进入紧凑快照", tree.contains("SuperSecret123"))
        assertTrue(tree.contains("[frame f1 origin=\"https://auth.example.com\"]"))
        assertTrue(tree.contains("  [f1:e1] button \"获取验证码\""))
    }

    @Test
    fun externalAppSchemeDetectionBlocksThirdPartyAppRedirectsOnly() {
        assertTrue(BrowserWebViewController.isExternalAppScheme("intent://item#Intent;end"))
        assertTrue(BrowserWebViewController.isExternalAppScheme("taobao://item.taobao.com/item.htm?id=1"))
        assertTrue(BrowserWebViewController.isExternalAppScheme("zhihu://question/123"))
        assertTrue(BrowserWebViewController.isExternalAppScheme("weixin://dl/chat"))

        assertFalse(BrowserWebViewController.isExternalAppScheme("https://example.com/path"))
        assertFalse(BrowserWebViewController.isExternalAppScheme("http://localhost:8080"))
        assertFalse(BrowserWebViewController.isExternalAppScheme("about:blank"))
        assertFalse(BrowserWebViewController.isExternalAppScheme("data:text/html,hi"))
    }

    @Test
    fun mobileUserAgentNormalizerStripsWebViewToken() {
        val raw = "Mozilla/5.0 (Linux; Android 16; Pixel 9; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/135.0.0.0 Mobile Safari/537.36"
        val normalized = BrowserWebViewController.normalizeMobileUserAgent(raw)
        assertFalse(normalized.contains("; wv)"))
        assertFalse(normalized.contains("Version/4.0 "))
        assertTrue(normalized.contains("Chrome/135.0.0.0"))

        val desktopUa = BrowserWebViewController.buildDesktopUserAgent(raw)
        assertTrue(desktopUa.contains("Macintosh; Intel Mac OS X 10_15_7"))
        assertTrue(desktopUa.contains("Chrome/135.0.0.0"))
        assertFalse(desktopUa.contains("Mobile"))
        assertFalse(desktopUa.contains("Android"))
    }

    @Test
    fun defaultSessionSnapshotStartsInDesktop1280x800Mode() {
        val session = AgentBrowserSession()
        val snap = session.snapshots.value
        assertEquals(BrowserViewportMode.DESKTOP, snap.viewportMode)
        assertEquals(1_280, snap.viewportWidth)
        assertEquals(800, snap.viewportHeight)
    }

    @Test
    fun liveViewportSpecMatchesCanvasWidthAndKeepsStandardCssViewport() {
        val phoneDock = BrowserWebViewController.liveViewportSpec(
            mode = BrowserViewportMode.MOBILE,
            canvasWidthPx = 1_180,
            canvasHeightPx = 540,
            fallbackDensityDpi = 480,
            clipToViewport = true,
        )
        assertEquals(1_180, phoneDock.widthPx)
        assertTrue("手机画廊内画布应保持竖屏完整高度以支持运镜", phoneDock.heightPx > 2_000)
        val cssWidthDp = phoneDock.widthPx.toFloat() / (phoneDock.densityDpi.toFloat() / 160f)
        assertTrue("高分屏手机 CSS 视口应接近 390dp，避免网页横向留白: $cssWidthDp", cssWidthDp in 375f..410f)

        val desktopDock = BrowserWebViewController.liveViewportSpec(
            mode = BrowserViewportMode.DESKTOP,
            canvasWidthPx = 1_180,
            canvasHeightPx = 540,
            fallbackDensityDpi = 480,
            clipToViewport = true,
        )
        assertEquals(1_280, desktopDock.widthPx)
        assertEquals(160, desktopDock.densityDpi)
        assertTrue(desktopDock.heightPx >= 800)

        val tabletPane = BrowserWebViewController.liveViewportSpec(
            mode = BrowserViewportMode.MOBILE,
            canvasWidthPx = 1_000,
            canvasHeightPx = 1_600,
            fallbackDensityDpi = 320,
            clipToViewport = false,
        )
        assertEquals(1_000, tabletPane.widthPx)
        assertEquals(1_600, tabletPane.heightPx)
        assertTrue(BrowserWebViewController.DESKTOP_VIEWPORT_META_SCRIPT.contains("width=1280"))
        assertFalse(BrowserWebViewController.DESKTOP_VIEWPORT_META_SCRIPT.contains("initial-scale=1"))
        val snapshotScript = BrowserSnapshotScript.captureSnapshot("snap-1")
        assertTrue(snapshotScript.contains("var vw = window.innerWidth"))
    }

    @Test
    fun setViewportModeWithoutOpenPageReportsHasPageFalseClearly() {
        val session = AgentBrowserSession()
        val res = runActionInWorker(
            session,
            JSONObject().put("action", "set_viewport_mode").put("mode", "desktop"),
        )
        assertTrue(res.getBoolean("ok"))
        assertEquals("desktop", res.getString("viewport_mode"))
        assertFalse(res.getBoolean("has_page"))
        assertFalse(res.getBoolean("reloaded"))
        assertTrue(res.optString("note").contains("navigate"))
    }

    @Test
    fun setOfMarksAndCropOperateOnCopiesWithoutMutatingSourceBitmap() {
        val source = Bitmap.createBitmap(390, 844, Bitmap.Config.ARGB_8888)
        source.eraseColor(Color.WHITE)
        val elements = listOf(
            BrowserSnapshotElement(
                ref = "e1",
                role = "button",
                name = "提交",
                inViewport = true,
                normalizedRect = BrowserNormalizedRect(0.2f, 0.3f, 0.4f, 0.08f),
            ),
            BrowserSnapshotElement(
                ref = "e2",
                role = "button",
                name = "底部按钮",
                inViewport = true,
                normalizedRect = BrowserNormalizedRect(0.2f, 0.85f, 0.4f, 0.08f),
            ),
        )

        val annotated = BrowserScreenshotRenderer.annotateSetOfMarks(source, elements)
        val cropped = BrowserScreenshotRenderer.cropRegion(source, 0.1f, 0.2f, 0.5f, 0.25f, normalized = true)
        val marksInCrop = BrowserScreenshotRenderer.countMarksInRegion(
            elements = elements,
            sourceWidth = source.width,
            sourceHeight = source.height,
            x = 0.1f,
            y = 0.2f,
            width = 0.5f,
            height = 0.25f,
            normalized = true,
        )
        val thumb = BrowserScreenshotRenderer.buildReceiptThumbnail(source, BrowserNormalizedPoint(0.5f, 0.5f))
        try {
            assertEquals(Color.WHITE, source.getPixel(100, 260))
            assertEquals(390, annotated.width)
            assertEquals(844, annotated.height)
            assertFalse("Set-of-Marks 应在副本上绘制标注意味着像素发生变化", source.sameAs(annotated))
            assertEquals(195, cropped.width)
            assertEquals(211, cropped.height)
            assertEquals(1, marksInCrop)
            assertNotNull(thumb)
            assertTrue(thumb!!.width <= 320)
            assertTrue(thumb.height <= 200)
        } finally {
            source.recycle()
            annotated.recycle()
            cropped.recycle()
        }
    }

    @Test
    fun nativeKeyCodeMappingCoversCommonNavigationKeys() {
        assertEquals(KeyEvent.KEYCODE_ENTER, BrowserNativeInputDriver.mapAndroidKeyCode("Enter"))
        assertEquals(KeyEvent.KEYCODE_TAB, BrowserNativeInputDriver.mapAndroidKeyCode("Tab"))
        assertEquals(KeyEvent.KEYCODE_ESCAPE, BrowserNativeInputDriver.mapAndroidKeyCode("Escape"))
        assertEquals(KeyEvent.KEYCODE_DEL, BrowserNativeInputDriver.mapAndroidKeyCode("Backspace"))
        assertNull(BrowserNativeInputDriver.mapAndroidKeyCode("UnknownKeyX"))
    }

    @Test
    fun newBrowserActionsValidateArgumentsBeforeTouchingWebView() {
        val session = AgentBrowserSession()
        val navResult = runActionInWorker(session, JSONObject().put("action", "navigate").put("url", "taobao://open"))
        assertFalse(navResult.getBoolean("ok"))
        assertEquals("EXTERNAL_SCHEME_BLOCKED", navResult.getString("code"))

        val modeResult = runActionInWorker(session, JSONObject().put("action", "set_viewport_mode").put("mode", "tv"))
        assertFalse(modeResult.getBoolean("ok"))
        assertEquals("INVALID_ARGUMENT", modeResult.getString("code"))

        val keyResult = runActionInWorker(session, JSONObject().put("action", "press_key").put("key", " "))
        assertFalse(keyResult.getBoolean("ok"))
        assertEquals("INVALID_ARGUMENT", keyResult.getString("code"))

        val dialogResult = runActionInWorker(session, JSONObject().put("action", "handle_dialog").put("accept", true))
        assertFalse(dialogResult.getBoolean("ok"))
        assertEquals("NO_PENDING_DIALOG", dialogResult.getString("code"))
    }

    @Test
    fun jsConfirmDialogSuspendsAndCanBeResolvedFromUser() {
        val context = RuntimeEnvironment.getApplication()
        val session = AgentBrowserSession()
        session.initialize(context)
        val view = WebView(context)
        AgentBrowserSession::class.java.getDeclaredField("webView").apply { isAccessible = true }.set(session, view)
        AgentBrowserSession::class.java.getDeclaredField("currentUrl").apply { isAccessible = true }.set(session, "https://example.test")

        val chromeType = AgentBrowserSession::class.java.declaredClasses.single { it.simpleName == "BrowserChrome" }
        val chrome = chromeType.getDeclaredConstructor(AgentBrowserSession::class.java).apply {
            isAccessible = true
        }.newInstance(session) as WebChromeClient

        val ctor = JsResult::class.java.declaredConstructors.first().apply { isAccessible = true }
        val fakeResult = runCatching {
            val receiverType = ctor.parameterTypes.first()
            val proxy = java.lang.reflect.Proxy.newProxyInstance(
                receiverType.classLoader,
                arrayOf(receiverType),
            ) { _, _, _ -> null }
            ctor.newInstance(proxy) as JsResult
        }.getOrNull()

        if (fakeResult != null) {
            chrome.onJsConfirm(view, "https://example.test", "确认提交？", fakeResult)
            shadowOf(Looper.getMainLooper()).idle()
            val pending = session.snapshots.value.pendingDialog
            assertNotNull(pending)
            assertEquals("confirm", pending!!.kind)
            assertEquals("确认提交？", pending.message)
            assertTrue(session.snapshots.value.needsUserAttention)

            assertTrue(session.resolvePendingDialogFromUser(accept = true))
            assertNull(session.snapshots.value.pendingDialog)
            assertFalse(session.snapshots.value.needsUserAttention)
        }
        view.destroy()
    }

    private fun runActionInWorker(session: AgentBrowserSession, args: JSONObject): JSONObject {
        val context = RuntimeEnvironment.getApplication()
        var output: BrowserToolResult? = null
        val thread = Thread {
            output = session.execute(context, args, runId = "r1", toolCallId = "t1")
        }
        thread.start()
        val deadline = System.currentTimeMillis() + 3_000L
        while (thread.isAlive && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5L)
        }
        thread.join(500L)
        return JSONObject(checkNotNull(output).content)
    }
}
