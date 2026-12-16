package io.github.mangi.eta.agent.browser

import android.annotation.SuppressLint
import android.content.Context
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.SystemClock
import android.util.Base64
import android.util.DisplayMetrics
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.createBitmap
import io.github.mangi.eta.agent.media.AgentImageCodec
import io.github.mangi.eta.agent.tool.requiredText
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

internal data class BrowserImage(
    val dataUrl: String,
    val mimeType: String,
    val bytes: Int,
    val width: Int,
    val height: Int,
)

internal data class BrowserToolResult(
    val content: String,
    val images: List<BrowserImage> = emptyList(),
)

/**
 * 同一会话内由 Agent 与用户共享的浏览器页面控制器。
 *
 * 负责动作串行化、取消与代际守卫、活体渲染宿主协调、跨帧语义快照、双引擎可信输入、
 * 网页弹窗闭环、120fps 归一化轨迹事件发布以及用户无缝接管。
 */
// 共享 WebView 必须跨工具调用存活；宿主容器只在界面可见时附着，并在销毁或解绑时安全摘离。
@SuppressLint("StaticFieldLeak")
internal class AgentBrowserSession(
    private val onIdle: () -> Unit = {},
    private val isDataClearing: () -> Boolean = { false },
    private val isolatedProfileName: String? = null,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val operationLock = ReentrantLock()
    private val interrupted = AtomicBoolean(false)
    private val operationEpoch = AtomicLong(0L)
    private val navigationGeneration = AtomicLong(0L)
    private val snapshotSequence = AtomicLong(0L)
    private val effectSequence = AtomicLong(0L)
    private val frameSequence = AtomicLong(0L)
    private val dialogSequence = AtomicLong(0L)
    private val receiptSequence = AtomicLong(0L)

    private val frameBridge = BrowserFrameBridge()
    private val liveSurfaceHost = BrowserLiveSurfaceHost()

    private val mutableSnapshots = MutableStateFlow(BrowserSessionSnapshot())
    val snapshots: StateFlow<BrowserSessionSnapshot> = mutableSnapshots.asStateFlow()

    private val mutableLiveFrames = MutableStateFlow<BrowserLiveFrame?>(null)
    val liveFrames: StateFlow<BrowserLiveFrame?> = mutableLiveFrames.asStateFlow()

    private val mutableReceipts = MutableStateFlow<List<BrowserActionReceipt>>(emptyList())
    val receipts: StateFlow<List<BrowserActionReceipt>> = mutableReceipts.asStateFlow()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var contextWrapper: MutableContextWrapper? = null

    @Volatile
    private var webView: WebView? = null

    @Volatile
    private var attachedContainer: ViewGroup? = null

    @Volatile
    private var currentLoadWaiter: LoadWaiter? = null

    @Volatile
    private var currentUrl: String = ""

    @Volatile
    private var currentHost: String = ""

    @Volatile
    private var currentTitle: String = ""

    @Volatile
    private var currentError: String? = null

    @Volatile
    private var currentHttpStatus: Int? = null

    @Volatile
    private var currentProgress: Int = 0

    @Volatile
    private var currentLoading: Boolean = false

    @Volatile
    private var currentPageVisible: Boolean = false

    @Volatile
    private var committedMainFrameUrl: String = ""

    @Volatile
    private var userControlActive: Boolean = false

    @Volatile
    private var activeActionIsUserInitiated: Boolean = false

    @Volatile
    private var activeOperationEpoch: Long = 0L

    @Volatile
    private var lastAgentToolCallId: String? = null

    @Volatile
    private var lastAgentRunId: String? = null

    @Volatile
    private var activeAgentRunId: String? = null

    @Volatile
    private var activeActionName: String? = null

    @Volatile
    private var activeActionLabel: String? = null

    @Volatile
    private var viewportMode: BrowserViewportMode = BrowserViewportMode.DESKTOP

    @Volatile
    private var logicalViewportWidth: Int = 1_280

    @Volatile
    private var logicalViewportHeight: Int = 800

    @Volatile
    private var audioMuted: Boolean = true

    @Volatile
    private var lastVisualEffect: BrowserLiveVisualEffect? = null

    @Volatile
    private var lastSnapshotId: String? = null

    @Volatile
    private var lastSnapshotElements: List<BrowserSnapshotElement> = emptyList()

    @Volatile
    private var blockedExternalSchemeNotice: String? = null

    @Volatile
    private var pendingDialogHandle: PendingJsDialogHandle? = null

    @Volatile
    private var pendingMainNavigationAtMs: Long = 0L

    @Volatile
    private var livePreviewCanvasWidthPx: Int = 0

    @Volatile
    private var livePreviewCanvasHeightPx: Int = 0

    @Volatile
    private var livePreviewClipToViewport: Boolean = true

    @Volatile
    private var idlePaused: Boolean = false

    @Volatile
    private var closed = false

    fun initialize(context: Context) {
        if (appContext == null) {
            synchronized(this) {
                if (appContext == null) appContext = context.applicationContext
            }
        }
    }

    fun execute(
        context: Context,
        args: JSONObject,
        runId: String,
        toolCallId: String,
        checkCancellation: () -> Unit = {},
    ): BrowserToolResult {
        val result = executeInternal(
            context = context,
            args = args,
            userInitiated = false,
            agentRunId = runId,
            checkCancellation = checkCancellation,
        )
        val succeeded = runCatching { JSONObject(result.content).optBoolean("ok", false) }
            .getOrDefault(false)
        if (succeeded && toolCallId.isNotBlank()) {
            runCatching {
                callOnMain {
                    lastAgentRunId = runId.takeIf(String::isNotBlank)
                    lastAgentToolCallId = toolCallId
                    publishSnapshotOnMain()
                }
            }
        }
        return result
    }

    fun navigateFromUser(context: Context, url: String): BrowserToolResult {
        val target = url.trim().let { value ->
            if (value.isNotBlank() && "://" !in value) "https://$value" else value
        }
        return executeInternal(
            context = context,
            args = JSONObject().put("action", "navigate").put("url", target),
            userInitiated = true,
        )
    }

    fun goBackFromUser(): BrowserToolResult =
        executeFromExistingContext("go_back", userInitiated = true)

    fun goForwardFromUser(): BrowserToolResult =
        executeFromExistingContext("go_forward", userInitiated = true)

    fun reloadFromUser(): BrowserToolResult =
        executeFromExistingContext("reload", userInitiated = true)

    fun setViewportModeFromUser(context: Context, mode: BrowserViewportMode): BrowserToolResult =
        executeInternal(
            context = context,
            args = JSONObject().put("action", "set_viewport_mode").put("mode", mode.wireName),
            userInitiated = true,
        )

    fun resolvePendingDialogFromUser(accept: Boolean, promptText: String? = null): Boolean {
        val handle = pendingDialogHandle ?: return false
        return callOnMain {
            if (pendingDialogHandle !== handle) return@callOnMain false
            pendingDialogHandle = null
            handle.settle(accept = accept, promptText = promptText)
            publishSnapshotOnMain()
            true
        }
    }

    /** 切换原地接管态（供平板伴随分屏或手机画中画舞台就地暂停 AI / 交还控制权）。 */
    fun setInlineUserControl(controlling: Boolean) {
        if (closed) return
        val changed = userControlActive != controlling
        userControlActive = controlling
        if (controlling && changed) {
            interruptCurrentAction(force = true)
        }
        runOnMain {
            audioMuted = !controlling
            webView?.let { BrowserWebViewController.applyAudioMuted(it, audioMuted) }
            publishSnapshotOnMain()
            if (!controlling) onIdle()
        }
    }

    /** 停止必须能越过串行操作锁，才能立刻唤醒正在等待导航的工具调用。 */
    fun stopFromUser(): BrowserToolResult {
        interruptCurrentAction(force = true)
        return toolResult(baseEnvelope("stop", ok = true, status = "ok"))
    }

    fun resetFromUser(): BrowserToolResult {
        val context = appContext
            ?: return errorResult("reset", "BROWSER_NOT_INITIALIZED", "浏览器尚未初始化")
        return try {
            operationLock.withLock {
                if (closed) return@withLock errorResult("reset", "BROWSER_SESSION_CLOSED", "浏览器会话已关闭")
                interrupted.set(true)
                currentLoadWaiter?.complete(LoadOutcome(false, "CANCELLED", "操作已取消"))
                callOnMain {
                    destroyWebViewOnMain()
                    clearSessionStateOnMain()
                }
                initialize(context)
                toolResult(baseEnvelope("reset", ok = true, status = "ok"))
            }
        } finally {
            onIdle()
        }
    }

    fun interruptAgentAction(runId: String? = null) {
        if (userControlActive) return
        if (!runId.isNullOrBlank() && activeAgentRunId != runId) return
        interruptCurrentAction(force = false)
    }

    private fun interruptCurrentAction(force: Boolean) {
        if (!force && activeActionIsUserInitiated) return
        interrupted.set(true)
        operationEpoch.incrementAndGet()
        activeOperationEpoch = 0L
        navigationGeneration.incrementAndGet()
        currentLoadWaiter?.complete(LoadOutcome(false, "CANCELLED", "操作已取消"))
        mainHandler.post {
            runCatching { webView?.stopLoading() }
            pendingMainNavigationAtMs = 0L
            currentLoading = false
            currentPageVisible = committedMainFrameUrl.isNotBlank()
            activeActionName = null
            activeActionLabel = null
            publishSnapshotOnMain()
        }
    }

    /**
     * 将活体渲染输出绑定到前台 Compose `AndroidEmbeddedExternalSurface` 提供的 GPU Surface。
     *
     * 仅在未挂载全屏容器时启用，避免与全屏 `AgentBrowserActivity` 抢占同一 WebView 父容器。
     */
    fun attachLivePreviewSurface(
        hostContext: Context,
        surface: Surface,
        widthPx: Int,
        heightPx: Int,
        densityDpi: Int,
        canvasWidthPx: Int = widthPx,
        canvasHeightPx: Int = heightPx,
        clipToViewport: Boolean = true,
    ): Boolean {
        if (closed || attachedContainer != null) return false
        initialize(hostContext)
        return callOnMain {
            if (closed || attachedContainer != null) return@callOnMain false
            val view = webView ?: return@callOnMain false
            resumeWebViewIfPausedOnMain(view)
            val targetW = widthPx.coerceAtLeast(360)
            val targetH = heightPx.coerceAtLeast(360)
            livePreviewCanvasWidthPx = canvasWidthPx.coerceAtLeast(360)
            livePreviewCanvasHeightPx = canvasHeightPx.coerceAtLeast(200)
            livePreviewClipToViewport = clipToViewport
            logicalViewportWidth = targetW
            logicalViewportHeight = targetH
            val ok = liveSurfaceHost.attachSurfaceOnMain(
                hostContext = hostContext,
                surface = surface,
                widthPx = targetW,
                heightPx = targetH,
                densityDpi = densityDpi,
                webView = view,
            )
            if (ok) {
                liveSurfaceHost.presentationContext?.let { displayCtx ->
                    contextWrapper?.baseContext = displayCtx
                }
            }
            publishSnapshotOnMain()
            ok
        }
    }

    fun resizeLivePreviewSurface(
        widthPx: Int,
        heightPx: Int,
        densityDpi: Int,
        canvasWidthPx: Int = livePreviewCanvasWidthPx,
        canvasHeightPx: Int = livePreviewCanvasHeightPx,
        clipToViewport: Boolean = livePreviewClipToViewport,
    ) {
        if (closed || attachedContainer != null) return
        runOnMain {
            if (closed || attachedContainer != null || !liveSurfaceHost.isActive) return@runOnMain
            val targetW = widthPx.coerceAtLeast(360)
            val targetH = heightPx.coerceAtLeast(360)
            if (canvasWidthPx > 0) livePreviewCanvasWidthPx = canvasWidthPx.coerceAtLeast(360)
            if (canvasHeightPx > 0) livePreviewCanvasHeightPx = canvasHeightPx.coerceAtLeast(200)
            livePreviewClipToViewport = clipToViewport
            logicalViewportWidth = targetW
            logicalViewportHeight = targetH
            liveSurfaceHost.resizeOnMain(targetW, targetH, densityDpi)
            publishSnapshotOnMain()
        }
    }

    fun detachLivePreviewSurface() {
        runOnMain {
            liveSurfaceHost.detachOnMain(webView)
            if (attachedContainer == null) {
                appContext?.let { contextWrapper?.baseContext = it }
            }
            webView?.let { view ->
                if (attachedContainer == null) {
                    layoutOffscreenOnMain(view)
                }
            }
            publishSnapshotOnMain()
        }
    }

    /** 舞台隐藏后暂停后台 WebView 动画与定时器，保留页面状态供多轮连续追问。 */
    fun setIdlePaused(paused: Boolean) {
        if (closed) return
        runOnMain {
            val view = webView ?: return@runOnMain
            if (paused && (userControlActive || activeAgentRunId != null || pendingDialogHandle != null)) {
                return@runOnMain
            }
            if (idlePaused == paused) return@runOnMain
            idlePaused = paused
            runCatching {
                if (paused) view.onPause() else view.onResume()
            }.getOrNull()
        }
    }

    private fun resumeWebViewIfPausedOnMain(view: WebView) {
        if (!idlePaused) return
        idlePaused = false
        runCatching { view.onResume() }.getOrNull()
    }

    /** 对话结束后在主线程安全回收空闲页面，不打断进行中的任务、待处理弹窗或用户接管。 */
    fun releaseIdlePageAsync() {
        runOnMain {
            if (!closed && !userControlActive && activeAgentRunId == null && pendingDialogHandle == null) {
                releaseIdlePage(dispose = false)
            }
        }
    }

    /** 平板伴随分屏下将用户手指触控直接转发到活体 WebView，实现零切页原位接管。 */
    fun forwardInlineTouch(
        action: Int,
        normalizedX: Float,
        normalizedY: Float,
        downTime: Long,
        eventTime: Long,
    ): Boolean {
        val view = webView ?: return false
        return callOnMain {
            if (webView !== view) return@callOnMain false
            liveSurfaceHost.forwardNormalizedMotionOnMain(
                webView = view,
                action = action,
                normalizedX = normalizedX,
                normalizedY = normalizedY,
                downTime = downTime,
                eventTime = eventTime,
            )
        }
    }

    fun attachTo(container: ViewGroup, hostContext: Context) {
        if (closed) return
        initialize(hostContext)
        val wasAlreadyControlling = userControlActive
        userControlActive = true
        if (!wasAlreadyControlling) interruptCurrentAction(force = true)
        runOnMain {
            liveSurfaceHost.detachOnMain(webView)
            attachedContainer?.takeIf { it !== container }?.removeAllViews()
            attachedContainer = container
            contextWrapper?.baseContext = hostContext
            audioMuted = false
            webView?.let { view ->
                resumeWebViewIfPausedOnMain(view)
                BrowserWebViewController.applyAudioMuted(view, false)
                attachWebViewOnMain(view, container)
            }
            publishSnapshotOnMain()
        }
    }

    fun detachFrom(container: ViewGroup) {
        runOnMain {
            if (attachedContainer === container) {
                val wasControlling = userControlActive
                userControlActive = false
                if (wasControlling) interruptCurrentAction(force = true)
                webView?.takeIf { it.parent === container }?.let(container::removeView)
                attachedContainer = null
                appContext?.let { contextWrapper?.baseContext = it }
                audioMuted = true
                webView?.let { view ->
                    BrowserWebViewController.applyAudioMuted(view, true)
                    layoutOffscreenOnMain(view)
                }
                publishSnapshotOnMain()
                onIdle()
            }
        }
    }

    /** 主线程只尝试回收空闲页面，不等待正在执行的导航或脚本。 */
    internal fun releaseIdlePage(dispose: Boolean = false): Boolean {
        check(Looper.myLooper() == Looper.getMainLooper())
        if (userControlActive || !operationLock.tryLock()) return false
        return try {
            if (dispose) closed = true
            destroyWebViewOnMain()
            clearSessionStateOnMain()
            true
        } finally {
            operationLock.unlock()
        }
    }

    /** 兼容旧调用方的预览截图方法，并同步刷新内存实时帧流。 */
    fun capturePreview(): BrowserImage? {
        if (Looper.myLooper() == Looper.getMainLooper()) return null
        val view = webView ?: return null
        if (currentUrl.isBlank()) return null
        return runCatching {
            captureViewport(view, preview = true)
        }.getOrNull()
    }

    /** 零 JPEG/Base64 编解码的轻量内存帧刷新，用于无 VirtualDisplay 时的预览舞台。 */
    fun refreshLiveFrame(): BrowserLiveFrame? {
        if (Looper.myLooper() == Looper.getMainLooper()) return null
        val view = webView ?: return null
        if (currentUrl.isBlank()) return null
        return runCatching {
            val bitmap = captureViewportBitmap(view, preview = true)
            val seq = frameSequence.incrementAndGet()
            val frame = BrowserLiveFrame(
                sequence = seq,
                bitmap = bitmap.asImageBitmap(),
                width = bitmap.width,
                height = bitmap.height,
            )
            mutableLiveFrames.value = frame
            mainHandler.post { publishSnapshotOnMain() }
            frame
        }.getOrNull()
    }

    private fun executeFromExistingContext(action: String, userInitiated: Boolean): BrowserToolResult {
        val context = appContext
            ?: return errorResult(action, "BROWSER_NOT_INITIALIZED", "浏览器尚未初始化")
        return executeInternal(
            context = context,
            args = JSONObject().put("action", action),
            userInitiated = userInitiated,
        )
    }

    private fun executeInternal(
        context: Context,
        args: JSONObject,
        userInitiated: Boolean,
        agentRunId: String? = null,
        checkCancellation: () -> Unit = {},
    ): BrowserToolResult {
        initialize(context)
        val action = args.optString("action").trim().lowercase(Locale.ROOT)
        if (action !in SUPPORTED_ACTIONS) {
            return errorResult(action.ifBlank { "unknown" }, "INVALID_ACTION", "浏览器 action 无效或缺失")
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return errorResult(action, "MAIN_THREAD_CALL", "浏览器操作不能阻塞主线程")
        }
        checkCancellation()
        if (isDataClearing()) return errorResult(action, "BROWSER_DATA_CLEARING", "正在清除浏览器数据，请稍后再试", "blocked")
        while (!operationLock.tryLock(100L, TimeUnit.MILLISECONDS)) checkCancellation()
        return try {
            checkCancellation()
            if (closed) return errorResult(action, "BROWSER_SESSION_CLOSED", "浏览器会话已关闭")
            if (isDataClearing()) return errorResult(action, "BROWSER_DATA_CLEARING", "正在清除浏览器数据，请稍后再试", "blocked")
            if (!userInitiated && userControlActive) {
                return errorResult(
                    action = action,
                    code = "USER_CONTROL_ACTIVE",
                    message = "用户正在接管浏览器，请等待用户交还控制权后再继续",
                    status = "blocked",
                )
            }
            // 未处理的 JS 弹窗会阻塞渲染线程，除 handle_dialog 与导航重置外先提醒模型处理弹窗。
            val pending = pendingDialogHandle
            if (!userInitiated && pending != null && action !in setOf("handle_dialog", "navigate", "reload", "get_page_info")) {
                return errorResult(
                    action = action,
                    code = "DIALOG_PENDING",
                    message = "网页正在显示 ${pending.state.kind} 弹窗（${pending.state.message}），请先调用 handle_dialog 处理",
                    status = "blocked",
                )
            }
            interrupted.set(false)
            val epoch = operationEpoch.incrementAndGet()
            activeOperationEpoch = epoch
            activeActionIsUserInitiated = userInitiated
            activeAgentRunId = agentRunId.takeUnless { userInitiated }
            activeActionName = action
            activeActionLabel = defaultActionLabel(action, args)
            try {
                checkCancellation()
                callOnMain {
                    webView?.let(::resumeWebViewIfPausedOnMain)
                    currentError = null
                    publishSnapshotOnMain()
                }
                val result = runCatching {
                    when (action) {
                        "navigate" -> navigate(args)
                        "snapshot" -> captureSemanticSnapshot(args)
                        "get_readable" -> readPage(args, readable = true)
                        "get_text" -> readPage(args, readable = false)
                        "find_elements" -> findElements(args)
                        "click" -> click(args)
                        "fill" -> fillOrTypeAction(args, action = "fill", defaultReplace = true)
                        "type" -> type(args)
                        "select_option" -> selectOption(args)
                        "set_checked" -> setChecked(args)
                        "press_key" -> pressKey(args)
                        "scroll" -> scroll(args)
                        "swipe" -> swipe(args)
                        "screenshot" -> screenshot(args)
                        "get_page_info" -> pageInfo()
                        "go_back" -> historyNavigation(action, backwards = true)
                        "go_forward" -> historyNavigation(action, backwards = false)
                        "reload" -> reload()
                        "wait_for" -> waitForCondition(args)
                        "wait_for_selector" -> waitForSelector(args)
                        "handle_dialog" -> handleDialog(args)
                        "set_viewport_mode" -> setViewportMode(args)
                        else -> throw BrowserFailure("INVALID_ACTION", "浏览器 action 无效")
                    }
                }.getOrElse { throwable -> failureResult(action, throwable) }

                // 非活体 GPU 直通时，在关键动作后异步刷新一次内存预览帧，保持手机/平板预览最新。
                if (!liveSurfaceHost.isActive && action in FRAME_REFRESH_ACTIONS) {
                    runCatching { refreshLiveFrame() }
                }
                result
            } finally {
                if (activeOperationEpoch == epoch) activeOperationEpoch = 0L
                activeActionIsUserInitiated = false
                if (activeAgentRunId == agentRunId) activeAgentRunId = null
                activeActionName = null
                activeActionLabel = null
                runOnMain { publishSnapshotOnMain() }
            }
        } finally {
            operationLock.unlock()
            onIdle()
        }
    }

    private fun navigate(args: JSONObject): BrowserToolResult {
        val rawUrl = args.optString("url").trim()
        if (rawUrl.isBlank()) throw BrowserFailure("INVALID_ARGUMENT", "navigate 缺少 url")
        if (BrowserWebViewController.isExternalAppScheme(rawUrl)) {
            val scheme = BrowserWebViewController.externalSchemeLabel(rawUrl)
            throw BrowserFailure(
                "EXTERNAL_SCHEME_BLOCKED",
                "检测到外部应用协议 $scheme://；内置浏览器仅加载网页，如需拉起外部应用请显式调用 open_uri",
            )
        }
        val view = ensureWebView()
        val epoch = activeOperationEpoch
        val waiter = LoadWaiter()
        currentLoadWaiter = waiter
        val timeout = args.optLong("timeout_ms", NAVIGATION_TIMEOUT_MS)
            .coerceIn(500L, NAVIGATION_TIMEOUT_MS)
        val generation = navigationGeneration.incrementAndGet()
        callOnMain {
            requireActiveOperation(epoch)
            if (navigationGeneration.get() != generation) {
                throw BrowserFailure("NAVIGATION_SUPERSEDED", "页面导航已被新的操作替代", "cancelled")
            }
            dismissPendingDialogOnMain()
            frameBridge.onMainNavigationStarted()
            lastSnapshotId = null
            lastSnapshotElements = emptyList()
            blockedExternalSchemeNotice = null
            currentError = null
            currentHttpStatus = null
            currentUrl = rawUrl
            currentHost = hostOf(rawUrl)
            currentLoading = true
            currentPageVisible = false
            currentProgress = 0
            publishSnapshotOnMain()
            view.loadUrl(rawUrl)
        }

        val outcome = try {
            waiter.await(timeout) ?: run {
                navigationGeneration.incrementAndGet()
                callOnMain {
                    view.stopLoading()
                    currentLoading = false
                    currentPageVisible = committedMainFrameUrl.isNotBlank()
                    currentError = "页面加载超时"
                    publishSnapshotOnMain()
                }
                throw BrowserFailure("NAVIGATION_TIMEOUT", "页面加载超时", status = "timeout")
            }
        } finally {
            if (currentLoadWaiter === waiter) currentLoadWaiter = null
        }
        if (!outcome.ok) throw BrowserFailure(outcome.code, outcome.message)
        throwIfInterrupted()

        currentHttpStatus?.takeIf { it >= 400 }?.let { code ->
            throw BrowserFailure("HTTP_$code", "网页返回 HTTP $code")
        }
        recordReceipt(action = "navigate", label = "打开 ${currentHost.ifBlank { rawUrl.take(40) }}", point = null, rect = null, sensitive = false)
        val envelope = baseEnvelope("navigate", ok = true, status = "ok")
            .put("redirected", rawUrl != currentUrl)
        appendPendingNotices(envelope)
        return toolResult(envelope)
    }

    private fun captureSemanticSnapshot(args: JSONObject): BrowserToolResult {
        val view = requirePage()
        val scope = args.optString("scope", "viewport").trim().lowercase(Locale.ROOT)
            .takeIf { it == "viewport" || it == "document" }
            ?: throw BrowserFailure("INVALID_ARGUMENT", "scope 仅支持 viewport 或 document")
        val filterRole = args.optString("filter_role").trim().takeIf(String::isNotBlank)
        val filterText = args.optString("filter_text").trim().takeIf(String::isNotBlank)
        val offset = args.optInt("offset", 0).coerceIn(0, 2_000)
        val limit = args.optInt("limit", 90).coerceIn(1, 150)
        val snapshotId = "snap-${snapshotSequence.incrementAndGet()}"

        emitVisualEffect(BrowserLiveVisualEffect.ScanBeam(effectSequence.incrementAndGet(), label = "扫描页面元素"))
        val raw = evaluateRawObject(
            view,
            BrowserSnapshotScript.captureSnapshot(
                snapshotId = snapshotId,
                scope = scope,
                filterRole = filterRole,
                filterText = filterText,
                offset = offset,
                limit = limit,
            ),
        )
        val vw = raw.optInt("viewport_width", logicalViewportWidth).coerceAtLeast(1)
        val vh = raw.optInt("viewport_height", logicalViewportHeight).coerceAtLeast(1)
        val scrollY = raw.optInt("scroll_y", 0)
        val scrollHeight = raw.optInt("scroll_height", vh)

        val mainElements = BrowserSnapshotScript.parseSnapshotElements(
            array = raw.optJSONArray("elements"),
            viewportWidth = vw.toFloat(),
            viewportHeight = vh.toFloat(),
        )
        val iframeLayouts = BrowserFrameBridge.parseIframeLayouts(raw.optJSONArray("iframes"))
        val subElements = if (offset == 0 && frameBridge.hasSubFrames()) {
            frameBridge.collectSubFrameElements(
                snapshotId = snapshotId,
                iframeLayouts = iframeLayouts,
                viewportWidth = vw.toFloat(),
                viewportHeight = vh.toFloat(),
                filterRole = filterRole,
                filterText = filterText,
            )
        } else {
            emptyList()
        }
        val allElements = mainElements + subElements
        lastSnapshotId = snapshotId
        lastSnapshotElements = allElements

        val compactTree = BrowserSnapshotScript.formatCompactTree(
            url = currentUrl,
            title = currentTitle,
            mode = viewportMode,
            viewportWidth = vw,
            viewportHeight = vh,
            scrollY = scrollY,
            scrollHeight = scrollHeight,
            elements = allElements,
        )
        val envelope = baseEnvelope("snapshot", ok = true, status = "ok")
            .put("snapshot_id", snapshotId)
            .put("scope", scope)
            .put("element_count", allElements.size)
            .put("total", raw.optInt("total", mainElements.size) + subElements.size)
            .put("offset", offset)
            .put("next_offset", if (raw.isNull("next_offset")) JSONObject.NULL else raw.optInt("next_offset"))
            .put("truncated", raw.optBoolean("truncated", false))
            .put("cross_origin_frames", subElements.mapNotNull { it.frameId }.distinct().size)
            .put("text", compactTree)
        appendPendingNotices(envelope)
        return toolResult(envelope)
    }

    private fun readPage(args: JSONObject, readable: Boolean): BrowserToolResult {
        val view = requirePage()
        val offset = args.optInt("offset", 0).coerceIn(0, 200_000)
        val maxChars = args.optInt("max_chars", DEFAULT_TEXT_CHARS)
            .coerceIn(256, MAX_TEXT_CHARS)
        val selector = if (readable) null else validatedSelector(args, required = false)
        emitVisualEffect(
            BrowserLiveVisualEffect.ScanBeam(
                sequence = effectSequence.incrementAndGet(),
                label = if (readable) "提取正文" else "读取文本",
            ),
        )
        val value = evaluateObject(
            view,
            if (readable) {
                BrowserDomScripts.readable(offset, maxChars)
            } else {
                BrowserDomScripts.text(selector, offset, maxChars)
            },
        )
        val action = if (readable) "get_readable" else "get_text"
        val envelope = mergeValue(baseEnvelope(action, true, "ok"), value)
            .put("content_format", if (readable) "markdown" else "text")
        appendPendingNotices(envelope)
        return toolResult(envelope)
    }

    private fun findElements(args: JSONObject): BrowserToolResult {
        val view = requirePage()
        val selector = validatedSelector(args, required = false)
        emitVisualEffect(BrowserLiveVisualEffect.ScanBeam(effectSequence.incrementAndGet(), label = "查找元素"))
        val value = evaluateObject(view, BrowserDomScripts.findElements(selector))
        return toolResult(mergeValue(baseEnvelope("find_elements", true, "ok"), value))
    }

    private fun click(args: JSONObject): BrowserToolResult {
        val target = targetFrom(args)
        val clickType = args.optString("click_type", "single").trim().lowercase(Locale.ROOT)
            .takeIf { it in setOf("single", "double", "long") }
            ?: throw BrowserFailure("INVALID_ARGUMENT", "click_type 仅支持 single、double 或 long")
        val safeVisual = args.optBoolean("safe_visual", false)
        val view = requirePage()
        val beforeUrl = currentUrl
        val beforeTitle = currentTitle

        // 1. 跨源子帧 ref（如 f1:e2）
        val subFrameTarget = parseSubFrameRef(target.ref)
        if (subFrameTarget != null) {
            return clickInSubFrame(view, subFrameTarget.first, subFrameTarget.second, clickType, beforeUrl, beforeTitle)
        }

        // 2. 坐标安全探测模式：防视觉坐标偏移几像素误点空白
        if (safeVisual && target.ref == null && target.selector == null && target.x != null && target.y != null) {
            val probe = evaluateRawObject(view, BrowserSnapshotScript.probeVisualPoint(target.x, target.y))
            if (!probe.optBoolean("interactive", true)) {
                return toolResult(
                    baseEnvelope("click", ok = false, status = "no_target")
                        .put("code", "NO_INTERACTIVE_TARGET")
                        .put("message", "指定坐标处没有可交互控件，未发送点击；请改用附近候选坐标或先调用 snapshot 获取 ref")
                        .put("nearby", probe.optJSONArray("nearby") ?: JSONArray()),
                )
            }
        }

        // 3. 9 点遮挡检测与坐标归一化准备
        val prepared = evaluateRawObject(
            view,
            BrowserSnapshotScript.prepareTarget(
                ref = target.ref,
                snapshotId = target.snapshotId,
                selector = target.selector,
                x = target.x,
                y = target.y,
                requireEditable = false,
            ),
        )
        val vw = prepared.optDouble("viewport_width", logicalViewportWidth.toDouble()).toFloat().coerceAtLeast(1f)
        val vh = prepared.optDouble("viewport_height", logicalViewportHeight.toDouble()).toFloat().coerceAtLeast(1f)
        val cssX = prepared.optDouble("css_x", (target.x ?: 0).toDouble()).toFloat()
        val cssY = prepared.optDouble("css_y", (target.y ?: 0).toDouble()).toFloat()
        val point = BrowserNormalizedPoint((cssX / vw).coerceIn(0f, 1f), (cssY / vh).coerceIn(0f, 1f))
        val rect = parseNormalizedRect(prepared.optJSONObject("rect"), vw, vh)
        val label = prepared.optString("label", "").take(48)
        val sensitive = prepared.optBoolean("sensitive", false)
        val mayNavigate = prepared.optBoolean("may_navigate", false)
        val actionLabel = if (label.isNotBlank() && !sensitive) "点击「$label」" else "点击网页"
        updateActiveLabel(actionLabel)

        // 先行游走光标 + 高亮目标框，留出 ~140ms 视觉预告，让眼睛跟上 AI 意图
        emitVisualEffect(BrowserLiveVisualEffect.CursorMove(effectSequence.incrementAndGet(), point, actionLabel, rect))
        Thread.sleep(CURSOR_LEAD_IN_MS)
        throwIfInterrupted()

        emitVisualEffect(
            BrowserLiveVisualEffect.TapRipple(
                sequence = effectSequence.incrementAndGet(),
                point = point,
                longPress = clickType == "long",
                doubleTap = clickType == "double",
                label = actionLabel,
                rect = rect,
            ),
        )

        val actionStartMs = SystemClock.uptimeMillis()
        val usedNative = BrowserNativeInputDriver.tap(
            mainHandler = mainHandler,
            view = view,
            point = point,
            longPress = clickType == "long",
            doubleTap = clickType == "double",
            checkInterrupted = ::throwIfInterrupted,
        )
        if (!usedNative) {
            evaluateRawObject(
                view,
                BrowserSnapshotScript.clickFallback(
                    ref = target.ref,
                    snapshotId = target.snapshotId,
                    selector = target.selector,
                    x = target.x,
                    y = target.y,
                    doubleClick = clickType == "double",
                ),
            )
        }

        waitForPostAction(beforeUrl = beforeUrl, actionStartMs = actionStartMs, expectNavigation = mayNavigate)
        recordReceipt("click", actionLabel, point, rect, sensitive)
        val envelope = baseEnvelope("click", ok = true, status = "ok")
            .put("side_effect", "possible")
            .put("input_mode", if (usedNative) "native_touch" else "dom_synthetic")
            .put("click_type", clickType)
            .put("target_label", if (sensitive) "" else label)
        appendPostActionDelta(view, envelope, beforeUrl, beforeTitle)
        appendPendingNotices(envelope)
        return toolResult(envelope)
    }

    private fun clickInSubFrame(
        view: WebView,
        frameId: String,
        localRef: String,
        clickType: String,
        beforeUrl: String,
        beforeTitle: String,
    ): BrowserToolResult {
        val cached = lastSnapshotElements.firstOrNull { it.ref == "$frameId:$localRef" }
        val point = cached?.normalizedRect?.let { r ->
            BrowserNormalizedPoint((r.x + r.width / 2f).coerceIn(0f, 1f), (r.y + r.height / 2f).coerceIn(0f, 1f))
        }
        val label = cached?.name.orEmpty().take(48)
        val sensitive = cached?.sensitive == true
        val actionLabel = if (label.isNotBlank() && !sensitive) "点击「$label」" else "点击内嵌区域"
        updateActiveLabel(actionLabel)

        if (point != null) {
            emitVisualEffect(BrowserLiveVisualEffect.CursorMove(effectSequence.incrementAndGet(), point, actionLabel, cached.normalizedRect))
            Thread.sleep(CURSOR_LEAD_IN_MS)
            throwIfInterrupted()
            emitVisualEffect(
                BrowserLiveVisualEffect.TapRipple(
                    sequence = effectSequence.incrementAndGet(),
                    point = point,
                    longPress = clickType == "long",
                    doubleTap = clickType == "double",
                    label = actionLabel,
                    rect = cached.normalizedRect,
                ),
            )
        }

        val usedNative = if (point != null) {
            BrowserNativeInputDriver.tap(
                mainHandler = mainHandler,
                view = view,
                point = point,
                longPress = clickType == "long",
                doubleTap = clickType == "double",
                checkInterrupted = ::throwIfInterrupted,
            )
        } else false

        if (!usedNative) {
            val response = frameBridge.invokeSubFrameCommand(
                frameId,
                JSONObject().put("cmd", "click").put("ref", localRef),
            )
            if (response == null || !response.optBoolean("ok", false)) {
                throw BrowserFailure(
                    response?.optString("code").orEmpty().ifBlank { "SUBFRAME_FAILED" },
                    response?.optString("message").orEmpty().ifBlank { "跨源子框架元素点击失败，请重新 snapshot" },
                )
            }
        }
        waitForPostAction()
        recordReceipt("click", actionLabel, point, cached?.normalizedRect, sensitive)
        val envelope = baseEnvelope("click", ok = true, status = "ok")
            .put("side_effect", "possible")
            .put("frame_id", frameId)
            .put("input_mode", if (usedNative) "native_touch" else "subframe_bridge")
        appendPostActionDelta(view, envelope, beforeUrl, beforeTitle)
        appendPendingNotices(envelope)
        return toolResult(envelope)
    }

    private fun type(args: JSONObject): BrowserToolResult =
        fillOrTypeAction(args, action = "type", defaultReplace = !args.optBoolean("append", false))

    private fun fillOrTypeAction(
        args: JSONObject,
        action: String,
        defaultReplace: Boolean,
    ): BrowserToolResult {
        val inputText = args.requiredText("text")
        val submit = args.optBoolean("submit", false)
        val replace = args.optBoolean("replace", defaultReplace)
        val target = targetFrom(args)
        val view = requirePage()
        val beforeUrl = currentUrl
        val beforeTitle = currentTitle

        val subFrameTarget = parseSubFrameRef(target.ref)
        if (subFrameTarget != null) {
            val cached = lastSnapshotElements.firstOrNull { it.ref == target.ref }
            val sensitive = cached?.sensitive == true
            val label = if (sensitive) "输入敏感内容" else "输入内嵌表单"
            updateActiveLabel(label)
            emitVisualEffect(
                BrowserLiveVisualEffect.InputPulse(
                    sequence = effectSequence.incrementAndGet(),
                    rect = cached?.normalizedRect,
                    sensitive = sensitive,
                    label = label,
                ),
            )
            val response = frameBridge.invokeSubFrameCommand(
                subFrameTarget.first,
                JSONObject()
                    .put("cmd", if (replace) "fill" else "type")
                    .put("ref", subFrameTarget.second)
                    .put("text", inputText)
                    .put("submit", submit),
            )
            if (response == null || !response.optBoolean("ok", false)) {
                throw BrowserFailure(
                    response?.optString("code").orEmpty().ifBlank { "SUBFRAME_FAILED" },
                    response?.optString("message").orEmpty().ifBlank { "跨源子框架输入失败，请重新 snapshot" },
                )
            }
            waitForPostAction()
            recordReceipt(action, label, null, cached?.normalizedRect, sensitive)
            val envelope = baseEnvelope(action, ok = true, status = "ok")
                .put("typed_chars", inputText.length)
                .put("submitted", submit)
                .put("frame_id", subFrameTarget.first)
                .put("side_effect", if (submit) "possible" else "local_input")
            appendPostActionDelta(view, envelope, beforeUrl, beforeTitle)
            appendPendingNotices(envelope)
            return toolResult(envelope)
        }

        val prepared = evaluateRawObject(
            view,
            BrowserSnapshotScript.prepareTarget(
                ref = target.ref,
                snapshotId = target.snapshotId,
                selector = target.selector,
                x = target.x,
                y = target.y,
                requireEditable = true,
            ),
        )
        val vw = prepared.optDouble("viewport_width", logicalViewportWidth.toDouble()).toFloat().coerceAtLeast(1f)
        val vh = prepared.optDouble("viewport_height", logicalViewportHeight.toDouble()).toFloat().coerceAtLeast(1f)
        val cssX = prepared.optDouble("css_x", (target.x ?: 0).toDouble()).toFloat()
        val cssY = prepared.optDouble("css_y", (target.y ?: 0).toDouble()).toFloat()
        val point = BrowserNormalizedPoint((cssX / vw).coerceIn(0f, 1f), (cssY / vh).coerceIn(0f, 1f))
        val rect = parseNormalizedRect(prepared.optJSONObject("rect"), vw, vh)
        val sensitive = prepared.optBoolean("sensitive", false)
        val fieldLabel = prepared.optString("label", "").take(36)
        val visualLabel = when {
            sensitive -> "输入隐私字段"
            fieldLabel.isNotBlank() -> "输入「$fieldLabel」"
            else -> "输入内容"
        }
        updateActiveLabel(visualLabel)

        emitVisualEffect(BrowserLiveVisualEffect.CursorMove(effectSequence.incrementAndGet(), point, visualLabel, rect))
        Thread.sleep(100L)
        throwIfInterrupted()
        emitVisualEffect(
            BrowserLiveVisualEffect.InputPulse(
                sequence = effectSequence.incrementAndGet(),
                rect = rect,
                point = point,
                sensitive = sensitive,
                label = visualLabel,
            ),
        )

        val actionStartMs = SystemClock.uptimeMillis()
        val value = evaluateRawObject(
            view,
            BrowserSnapshotScript.fillOrType(
                ref = target.ref,
                snapshotId = target.snapshotId,
                selector = target.selector,
                x = target.x,
                y = target.y,
                text = inputText,
                replace = replace,
                submit = submit,
            ),
        )
        waitForPostAction(beforeUrl = beforeUrl, actionStartMs = actionStartMs, expectNavigation = submit)
        recordReceipt(action, visualLabel, point, rect, sensitive)
        val envelope = mergeValue(baseEnvelope(action, ok = true, status = "ok"), value)
            .put("side_effect", if (submit) "possible" else "local_input")
        appendPostActionDelta(view, envelope, beforeUrl, beforeTitle)
        appendPendingNotices(envelope)
        return toolResult(envelope)
    }

    private fun selectOption(args: JSONObject): BrowserToolResult {
        val target = targetFrom(args, allowCoordinates = false)
        val valueArg = args.optString("value").takeIf { args.has("value") && !args.isNull("value") }
        val labelArg = args.optString("label").takeIf { args.has("label") && !args.isNull("label") }
        val indexArg = if (args.has("index") && !args.isNull("index")) {
            coordinateFrom(args, "index")
        } else null
        if (valueArg == null && labelArg == null && indexArg == null) {
            throw BrowserFailure("INVALID_ARGUMENT", "select_option 需要 value、label 或 index 之一")
        }
        val view = requirePage()
        val beforeUrl = currentUrl
        val beforeTitle = currentTitle

        val subFrameTarget = parseSubFrameRef(target.ref)
        val result = if (subFrameTarget != null) {
            val cmd = JSONObject().put("cmd", "select_option").put("ref", subFrameTarget.second)
            valueArg?.let { cmd.put("value", it) }
            labelArg?.let { cmd.put("label", it) }
            indexArg?.let { cmd.put("index", it) }
            val resp = frameBridge.invokeSubFrameCommand(subFrameTarget.first, cmd)
            if (resp == null || !resp.optBoolean("ok", false)) {
                throw BrowserFailure(
                    resp?.optString("code").orEmpty().ifBlank { "SELECT_FAILED" },
                    resp?.optString("message").orEmpty().ifBlank { "子框架下拉框选择失败" },
                )
            }
            resp
        } else {
            evaluateRawObject(
                view,
                BrowserSnapshotScript.selectOption(
                    ref = target.ref,
                    snapshotId = target.snapshotId,
                    selector = target.selector,
                    value = valueArg,
                    label = labelArg,
                    index = indexArg,
                ),
            )
        }
        waitForPostAction()
        val envelope = mergeValue(baseEnvelope("select_option", ok = true, status = "ok"), result)
            .put("side_effect", "possible")
        appendPostActionDelta(view, envelope, beforeUrl, beforeTitle)
        appendPendingNotices(envelope)
        return toolResult(envelope)
    }

    private fun setChecked(args: JSONObject): BrowserToolResult {
        val target = targetFrom(args, allowCoordinates = false)
        if (!args.has("checked") || args.isNull("checked") || args.opt("checked") !is Boolean) {
            throw BrowserFailure("INVALID_ARGUMENT", "set_checked 缺少布尔参数 checked")
        }
        val checked = args.getBoolean("checked")
        val view = requirePage()
        val beforeUrl = currentUrl
        val beforeTitle = currentTitle

        val subFrameTarget = parseSubFrameRef(target.ref)
        val result = if (subFrameTarget != null) {
            val resp = frameBridge.invokeSubFrameCommand(
                subFrameTarget.first,
                JSONObject().put("cmd", "set_checked").put("ref", subFrameTarget.second).put("checked", checked),
            )
            if (resp == null || !resp.optBoolean("ok", false)) {
                throw BrowserFailure(
                    resp?.optString("code").orEmpty().ifBlank { "CHECK_FAILED" },
                    resp?.optString("message").orEmpty().ifBlank { "子框架勾选控件操作失败" },
                )
            }
            resp
        } else {
            evaluateRawObject(
                view,
                BrowserSnapshotScript.setChecked(
                    ref = target.ref,
                    snapshotId = target.snapshotId,
                    selector = target.selector,
                    checked = checked,
                ),
            )
        }
        waitForPostAction()
        val envelope = mergeValue(baseEnvelope("set_checked", ok = true, status = "ok"), result)
            .put("side_effect", "possible")
        appendPostActionDelta(view, envelope, beforeUrl, beforeTitle)
        appendPendingNotices(envelope)
        return toolResult(envelope)
    }

    private fun pressKey(args: JSONObject): BrowserToolResult {
        val key = args.optString("key").trim()
        if (key.isBlank()) throw BrowserFailure("INVALID_ARGUMENT", "press_key 缺少 key")
        val view = requirePage()
        val beforeUrl = currentUrl
        val beforeTitle = currentTitle
        updateActiveLabel("按键 $key")
        val actionStartMs = SystemClock.uptimeMillis()
        val usedNative = BrowserNativeInputDriver.pressKey(mainHandler, view, key)
        if (!usedNative) {
            evaluateRawObject(view, BrowserSnapshotScript.pressKeyFallback(key))
        }
        waitForPostAction(
            beforeUrl = beforeUrl,
            actionStartMs = actionStartMs,
            expectNavigation = key.equals("Enter", ignoreCase = true),
        )
        val envelope = baseEnvelope("press_key", ok = true, status = "ok")
            .put("key", key)
            .put("input_mode", if (usedNative) "native_key" else "dom_synthetic")
            .put("side_effect", "possible")
        appendPostActionDelta(view, envelope, beforeUrl, beforeTitle)
        appendPendingNotices(envelope)
        return toolResult(envelope)
    }

    private fun scroll(args: JSONObject): BrowserToolResult {
        val view = requirePage()
        val direction = args.optString("direction", "down").lowercase(Locale.ROOT)
            .takeIf { it == "up" || it == "down" }
            ?: throw BrowserFailure("INVALID_ARGUMENT", "direction 仅支持 up 或 down")
        val amount = args.optInt("amount", 600).coerceIn(1, 5_000)
        val selector = validatedSelector(args, required = false)
        val start = if (direction == "down") BrowserNormalizedPoint(0.5f, 0.72f) else BrowserNormalizedPoint(0.5f, 0.28f)
        val end = if (direction == "down") BrowserNormalizedPoint(0.5f, 0.28f) else BrowserNormalizedPoint(0.5f, 0.72f)
        emitVisualEffect(
            BrowserLiveVisualEffect.SwipeTrail(
                sequence = effectSequence.incrementAndGet(),
                start = start,
                end = end,
                durationMs = 300,
                label = if (direction == "down") "向下滚动" else "向上滚动",
            ),
        )
        val value = evaluateObject(view, BrowserDomScripts.scroll(selector, direction, amount))
        val moved = value.optBoolean("moved", false)
        val atEdge = (direction == "down" && value.optBoolean("at_bottom", false)) ||
            (direction == "up" && value.optBoolean("at_top", false))
        var scrollMode = "dom_instant"
        // 若页面尚未到顶/到底但 DOM scrollBy 未产生位移（例如视觉视口或自定义手势滚动），自动回退原生手势滑动。
        if (!moved && !atEdge && selector == null) {
            val swiped = BrowserNativeInputDriver.swipe(
                mainHandler = mainHandler,
                view = view,
                start = start,
                end = end,
                durationMs = 300,
                checkInterrupted = ::throwIfInterrupted,
            )
            if (swiped) {
                Thread.sleep(220L)
                val refreshed = runCatching { evaluateObject(view, BrowserDomScripts.pageInfo()) }.getOrNull()
                if (refreshed != null) {
                    val before = value.optInt("before", 0)
                    val after = refreshed.optDouble("scroll_y", before.toDouble()).roundToInt()
                    val maxScroll = (refreshed.optInt("content_height", 0) - refreshed.optInt("viewport_height", 0))
                        .coerceAtLeast(0)
                    value.put("after", after)
                    value.put("moved", kotlin.math.abs(after - before) >= 1)
                    value.put("max_scroll", maxScroll)
                    value.put("at_top", after <= 1)
                    value.put("at_bottom", after >= (maxScroll - 1).coerceAtLeast(0))
                }
                scrollMode = "native_swipe_fallback"
            }
        } else {
            Thread.sleep(100L)
        }
        return toolResult(
            mergeValue(baseEnvelope("scroll", true, "ok"), value)
                .put("scroll_mode", scrollMode),
        )
    }

    private fun swipe(args: JSONObject): BrowserToolResult {
        val view = requirePage()
        val direction = args.optString("direction", "").trim().lowercase(Locale.ROOT)
        val (start, end) = when (direction) {
            "up" -> BrowserNormalizedPoint(0.5f, 0.76f) to BrowserNormalizedPoint(0.5f, 0.24f)
            "down" -> BrowserNormalizedPoint(0.5f, 0.24f) to BrowserNormalizedPoint(0.5f, 0.76f)
            "left" -> BrowserNormalizedPoint(0.82f, 0.5f) to BrowserNormalizedPoint(0.18f, 0.5f)
            "right" -> BrowserNormalizedPoint(0.18f, 0.5f) to BrowserNormalizedPoint(0.82f, 0.5f)
            "" -> {
                val sx = args.optDouble("start_x", Double.NaN).toFloat()
                val sy = args.optDouble("start_y", Double.NaN).toFloat()
                val ex = args.optDouble("end_x", Double.NaN).toFloat()
                val ey = args.optDouble("end_y", Double.NaN).toFloat()
                if (listOf(sx, sy, ex, ey).any { it.isNaN() }) {
                    throw BrowserFailure("INVALID_ARGUMENT", "swipe 需要 direction 或 start_x/start_y/end_x/end_y")
                }
                val normalize: (Float, Int) -> Float = { v, dim -> if (v in 0f..1f) v else (v / dim.coerceAtLeast(1)).coerceIn(0f, 1f) }
                BrowserNormalizedPoint(normalize(sx, logicalViewportWidth), normalize(sy, logicalViewportHeight)) to
                    BrowserNormalizedPoint(normalize(ex, logicalViewportWidth), normalize(ey, logicalViewportHeight))
            }
            else -> throw BrowserFailure("INVALID_ARGUMENT", "swipe direction 仅支持 up/down/left/right")
        }
        val durationMs = args.optInt("duration_ms", 340).coerceIn(140, 1_400)
        emitVisualEffect(
            BrowserLiveVisualEffect.SwipeTrail(
                sequence = effectSequence.incrementAndGet(),
                start = start,
                end = end,
                durationMs = durationMs,
                label = "滑动页面",
            ),
        )
        val usedNative = BrowserNativeInputDriver.swipe(
            mainHandler = mainHandler,
            view = view,
            start = start,
            end = end,
            durationMs = durationMs,
            checkInterrupted = ::throwIfInterrupted,
        )
        if (!usedNative) {
            val deltaY = ((start.y - end.y) * logicalViewportHeight).roundToInt()
            val fallbackDir = if (deltaY >= 0) "down" else "up"
            val fallbackAmount = kotlin.math.abs(deltaY).coerceIn(100, 3_000)
            evaluateObject(view, BrowserDomScripts.scroll(null, fallbackDir, fallbackAmount))
        }
        Thread.sleep(200L)
        return toolResult(
            baseEnvelope("swipe", ok = true, status = "ok")
                .put("input_mode", if (usedNative) "native_swipe" else "dom_scroll_fallback"),
        )
    }

    // captureViewportBitmap 经 callOnMain 在主线程绘制 WebView，后续标注、裁剪与位图编码在浏览器执行线程完成；
    // Lint ThreadConstraint 无法识别跨线程同步桥接。
    @SuppressLint("ThreadConstraint")
    private fun screenshot(args: JSONObject): BrowserToolResult {
        val view = requirePage()
        val annotate = args.optBoolean("annotate", false)
        val includeImage = args.optBoolean("read_image", true)
        val hasCrop = args.has("crop_x") || args.has("crop_y") || args.has("crop_width") || args.has("crop_height")

        var rawBitmap: Bitmap? = captureViewportBitmap(view, preview = false)
        var marksCount = 0
        var drawnMarks: List<BrowserSnapshotElement> = emptyList()
        try {
            if (annotate) {
                val marks = if (lastSnapshotElements.isNotEmpty()) {
                    lastSnapshotElements
                } else {
                    val snapId = "snap-${snapshotSequence.incrementAndGet()}"
                    val raw = runCatching {
                        evaluateRawObject(view, BrowserSnapshotScript.captureSnapshot(snapId, scope = "viewport", limit = 60))
                    }.getOrNull()
                    if (raw != null) {
                        val vw = raw.optInt("viewport_width", logicalViewportWidth).coerceAtLeast(1).toFloat()
                        val vh = raw.optInt("viewport_height", logicalViewportHeight).coerceAtLeast(1).toFloat()
                        BrowserSnapshotScript.parseSnapshotElements(raw.optJSONArray("elements"), vw, vh).also {
                            lastSnapshotId = snapId
                            lastSnapshotElements = it
                        }
                    } else emptyList()
                }
                if (marks.isNotEmpty()) {
                    val current = checkNotNull(rawBitmap)
                    val annotated = BrowserScreenshotRenderer.annotateSetOfMarks(current, marks)
                    current.recycle()
                    rawBitmap = annotated
                    drawnMarks = marks
                    marksCount = marks.count { it.inViewport && it.normalizedRect != null }.coerceAtMost(60)
                }
            }
            if (hasCrop) {
                val cx = args.optDouble("crop_x", 0.0).toFloat()
                val cy = args.optDouble("crop_y", 0.0).toFloat()
                val cw = args.optDouble("crop_width", 0.0).toFloat()
                val ch = args.optDouble("crop_height", 0.0).toFloat()
                if (cw <= 0f || ch <= 0f) {
                    throw BrowserFailure("INVALID_ARGUMENT", "crop_width 与 crop_height 必须大于 0")
                }
                val normalized = cx in 0f..1f && cy in 0f..1f && cw in 0f..1f && ch in 0f..1f
                val current = checkNotNull(rawBitmap)
                if (annotate && drawnMarks.isNotEmpty()) {
                    marksCount = BrowserScreenshotRenderer.countMarksInRegion(
                        elements = drawnMarks,
                        sourceWidth = current.width,
                        sourceHeight = current.height,
                        x = cx,
                        y = cy,
                        width = cw,
                        height = ch,
                        normalized = normalized,
                    )
                }
                val cropped = BrowserScreenshotRenderer.cropRegion(current, cx, cy, cw, ch, normalized)
                current.recycle()
                rawBitmap = cropped
            }
            val captured = encodeViewportBitmap(checkNotNull(rawBitmap), preview = false)
            rawBitmap = null // encodeViewportBitmap 已回收
            val envelope = baseEnvelope("screenshot", true, "ok")
                .put("image_width", captured.width)
                .put("image_height", captured.height)
                .put("image_bytes", captured.bytes)
                .put("annotated", annotate && marksCount > 0)
                .put("marks_count", marksCount)
                .put("cropped", hasCrop)
            lastSnapshotId?.let { envelope.put("snapshot_id", it) }
            val image = captured.takeIf { includeImage }
            return toolResult(envelope, listOfNotNull(image))
        } finally {
            rawBitmap?.recycle()
        }
    }

    private fun pageInfo(): BrowserToolResult {
        val view = requirePage()
        val value = evaluateObject(view, BrowserDomScripts.pageInfo())
        val envelope = mergeValue(baseEnvelope("get_page_info", true, "ok"), value)
            .put("viewport_mode", viewportMode.wireName)
        lastSnapshotId?.let { envelope.put("snapshot_id", it) }
        appendPendingNotices(envelope)
        return toolResult(envelope)
    }

    private fun historyNavigation(action: String, backwards: Boolean): BrowserToolResult {
        val view = requirePage()
        val hasTarget = callOnMain {
            val history = view.copyBackForwardList()
            val targetIndex = history.currentIndex + if (backwards) -1 else 1
            targetIndex in 0 until history.size
        }
        if (!hasTarget) throw BrowserFailure("HISTORY_UNAVAILABLE", "当前没有可用的浏览记录")
        val epoch = activeOperationEpoch
        val generation = navigationGeneration.incrementAndGet()
        callOnMain {
            requireActiveOperation(epoch)
            if (navigationGeneration.get() != generation) return@callOnMain
            dismissPendingDialogOnMain()
            frameBridge.onMainNavigationStarted()
            currentLoading = true
            currentPageVisible = false
            currentProgress = 0
            publishSnapshotOnMain()
            if (backwards) view.goBack() else view.goForward()
        }
        waitForPostAction()
        return toolResult(baseEnvelope(action, true, "ok"))
    }

    private fun reload(): BrowserToolResult {
        val view = requirePage()
        val epoch = activeOperationEpoch
        val generation = navigationGeneration.incrementAndGet()
        callOnMain {
            requireActiveOperation(epoch)
            if (navigationGeneration.get() != generation) return@callOnMain
            dismissPendingDialogOnMain()
            frameBridge.onMainNavigationStarted()
            currentLoading = true
            currentPageVisible = false
            currentProgress = 0
            publishSnapshotOnMain()
            view.reload()
        }
        waitForPostAction()
        return toolResult(baseEnvelope("reload", true, "ok"))
    }

    private fun waitForCondition(args: JSONObject): BrowserToolResult {
        val view = requirePage()
        val selector = validatedSelector(args, required = false)
        val text = args.optString("text").trim().takeIf(String::isNotBlank)
        val role = args.optString("role").trim().takeIf(String::isNotBlank)
        val name = args.optString("name").trim().takeIf(String::isNotBlank)
        val urlContains = args.optString("url_contains").trim().takeIf(String::isNotBlank)
        if (selector == null && text == null && role == null && name == null && urlContains == null) {
            throw BrowserFailure("INVALID_ARGUMENT", "wait_for 需要 selector、text、role/name 或 url_contains 之一")
        }
        val state = args.optString("state", "visible").trim().lowercase(Locale.ROOT)
            .takeIf { it in setOf("visible", "hidden", "enabled", "present", "absent") }
            ?: throw BrowserFailure("INVALID_ARGUMENT", "state 仅支持 visible、hidden、enabled、present 或 absent")
        val timeout = args.optLong("timeout_ms", 6_000L).coerceIn(500L, 30_000L)
        val stableMs = args.optLong("stable_ms", 0L).coerceIn(0L, 3_000L)
        val deadline = System.currentTimeMillis() + timeout
        var matchedSince: Long? = null
        var lastDetail = JSONObject()

        while (System.currentTimeMillis() < deadline) {
            throwIfInterrupted()
            val matched = if (urlContains != null) {
                val hasUrl = currentUrl.contains(urlContains, ignoreCase = true)
                val expectAbsent = state == "absent" || state == "hidden"
                if (expectAbsent) !hasUrl else hasUrl
            } else {
                lastDetail = evaluateRawObject(
                    view,
                    BrowserSnapshotScript.inspectWaitCondition(selector, text, role, name, state),
                )
                lastDetail.optBoolean("matched", false)
            }
            if (matched) {
                val now = System.currentTimeMillis()
                if (matchedSince == null) matchedSince = now
                if (now - matchedSince >= stableMs) {
                    val envelope = mergeValue(baseEnvelope("wait_for", true, "ok"), lastDetail)
                        .put("matched", true)
                    return toolResult(envelope)
                }
            } else {
                matchedSince = null
            }
            Thread.sleep(200L)
        }
        return toolResult(
            mergeValue(baseEnvelope("wait_for", false, "timeout"), lastDetail)
                .put("matched", false)
                .put("code", "WAIT_TIMEOUT")
                .put("message", "等待的网页条件未在时限内达成"),
        )
    }

    private fun waitForSelector(args: JSONObject): BrowserToolResult {
        val view = requirePage()
        val selector = validatedSelector(args, required = true)!!
        val timeout = args.optLong("timeout_ms", 5_000L).coerceIn(500L, 30_000L)
        val deadline = System.currentTimeMillis() + timeout
        var state = JSONObject().put("found", false).put("visible", false)
        while (System.currentTimeMillis() < deadline) {
            throwIfInterrupted()
            state = evaluateObject(view, BrowserDomScripts.selectorState(selector))
            if (state.optBoolean("found")) {
                return toolResult(
                    mergeValue(baseEnvelope("wait_for_selector", true, "ok"), state)
                        .put("selector", selector.take(240)),
                )
            }
            Thread.sleep(250L)
        }
        return toolResult(
            mergeValue(baseEnvelope("wait_for_selector", false, "not_found"), state)
                .put("code", "ELEMENT_NOT_FOUND")
                .put("message", "等待的网页元素未出现"),
        )
    }

    private fun handleDialog(args: JSONObject): BrowserToolResult {
        val handle = pendingDialogHandle
            ?: throw BrowserFailure("NO_PENDING_DIALOG", "当前没有待处理的网页弹窗")
        val accept = args.optBoolean("accept", true)
        val promptText = if (args.has("text") && !args.isNull("text")) args.optString("text") else null
        val kind = handle.state.kind
        callOnMain {
            if (pendingDialogHandle === handle) {
                pendingDialogHandle = null
                handle.settle(accept = accept, promptText = promptText)
                publishSnapshotOnMain()
            }
        }
        waitForPostAction()
        return toolResult(
            baseEnvelope("handle_dialog", ok = true, status = "ok")
                .put("dialog_kind", kind)
                .put("accepted", accept),
        )
    }

    private fun setViewportMode(args: JSONObject): BrowserToolResult {
        val rawMode = args.optString("mode").trim()
        val nextMode = BrowserViewportMode.fromWire(rawMode)
            ?: throw BrowserFailure("INVALID_ARGUMENT", "mode 仅支持 mobile 或 desktop")
        val view = ensureWebView()
        val changed = viewportMode != nextMode
        val hadPage = currentUrl.isNotBlank()
        val beforeUrl = currentUrl
        val actionStartMs = SystemClock.uptimeMillis()
        viewportMode = nextMode
        callOnMain {
            BrowserWebViewController.applyViewportAndUserAgent(view, nextMode)
            val metrics = (appContext ?: view.context).resources.displayMetrics
            if (liveSurfaceHost.isActive) {
                val canvasW = livePreviewCanvasWidthPx.takeIf { it > 0 } ?: metrics.widthPixels
                val canvasH = livePreviewCanvasHeightPx.takeIf { it > 0 } ?: (canvasW / 2)
                val spec = BrowserWebViewController.liveViewportSpec(
                    mode = nextMode,
                    canvasWidthPx = canvasW,
                    canvasHeightPx = canvasH,
                    fallbackDensityDpi = metrics.densityDpi,
                    clipToViewport = livePreviewClipToViewport,
                )
                logicalViewportWidth = spec.widthPx
                logicalViewportHeight = spec.heightPx
                liveSurfaceHost.resizeOnMain(spec.widthPx, spec.heightPx, spec.densityDpi)
            } else {
                val (w, h) = BrowserWebViewController.logicalViewportPx(nextMode, metrics)
                logicalViewportWidth = w
                logicalViewportHeight = h
                if (attachedContainer == null) {
                    forceLayoutOffscreenOnMain(view, w, h)
                }
            }
            if (changed && hadPage) {
                dismissPendingDialogOnMain()
                frameBridge.onMainNavigationStarted()
                lastSnapshotId = null
                lastSnapshotElements = emptyList()
                pendingMainNavigationAtMs = actionStartMs
                currentLoading = true
                currentPageVisible = false
                currentProgress = 0
                publishSnapshotOnMain()
                view.reload()
            } else {
                if (nextMode == BrowserViewportMode.DESKTOP && hadPage) {
                    view.evaluateJavascript(BrowserWebViewController.DESKTOP_VIEWPORT_META_SCRIPT, null)
                }
                publishSnapshotOnMain()
            }
        }
        if (changed && hadPage) {
            waitForPostAction(beforeUrl = beforeUrl, actionStartMs = actionStartMs, expectNavigation = true)
            if (nextMode == BrowserViewportMode.DESKTOP) {
                callOnMain {
                    view.evaluateJavascript(BrowserWebViewController.DESKTOP_VIEWPORT_META_SCRIPT, null)
                }
                Thread.sleep(80L)
            }
        }
        val envelope = baseEnvelope("set_viewport_mode", ok = true, status = "ok")
            .put("viewport_mode", nextMode.wireName)
            .put("has_page", currentUrl.isNotBlank())
            .put("reloaded", changed && hadPage)
        if (!hadPage) {
            envelope.put("note", "已切换为 ${nextMode.wireName} 视口模式；当前无已打开页面，请调用 navigate 打开网页")
        }
        return toolResult(envelope)
    }

    private fun targetFrom(args: JSONObject, allowCoordinates: Boolean = true): BrowserTarget {
        val ref = args.optString("ref").trim().takeIf(String::isNotBlank)
        val snapshotId = args.optString("snapshot_id").trim().takeIf(String::isNotBlank)
        val selector = validatedSelector(args, required = false)
        val hasX = args.has("coordinate_x") && !args.isNull("coordinate_x")
        val hasY = args.has("coordinate_y") && !args.isNull("coordinate_y")
        if (hasX != hasY) {
            throw BrowserFailure("INVALID_ARGUMENT", "coordinate_x 与 coordinate_y 必须同时提供")
        }
        if (ref == null && selector == null && (!allowCoordinates || !hasX)) {
            throw BrowserFailure(
                "INVALID_ARGUMENT",
                if (allowCoordinates) "需要 ref、selector 或 coordinate_x/coordinate_y" else "需要 ref 或 selector",
            )
        }
        val x = if (hasX) coordinateFrom(args, "coordinate_x") else null
        val y = if (hasY) coordinateFrom(args, "coordinate_y") else null
        return BrowserTarget(
            ref = ref,
            snapshotId = snapshotId,
            selector = selector,
            x = x,
            y = y,
        )
    }

    private fun coordinateFrom(args: JSONObject, name: String): Int {
        val value = (args.opt(name) as? Number)?.toDouble()
        if (value == null || value != value.toInt().toDouble()) {
            throw JSONException("$name 必须是整数坐标")
        }
        return value.toInt()
    }

    private fun validatedSelector(args: JSONObject, required: Boolean): String? {
        val selector = args.optString("selector").trim()
        if (selector.isBlank()) {
            if (required) throw BrowserFailure("INVALID_ARGUMENT", "缺少 CSS selector")
            return null
        }
        return selector
    }

    private fun parseSubFrameRef(ref: String?): Pair<String, String>? {
        if (ref == null || ':' !in ref) return null
        val frameId = ref.substringBefore(':').trim()
        val localRef = ref.substringAfter(':').trim()
        return if (frameId.isNotBlank() && localRef.isNotBlank()) frameId to localRef else null
    }

    private fun requirePage(): WebView {
        val view = ensureWebView()
        if (!snapshots.value.available || currentUrl.isBlank()) {
            throw BrowserFailure("NO_PAGE", "当前没有网页，请先调用 navigate")
        }
        throwIfInterrupted()
        return view
    }

    private fun waitForPostAction(
        beforeUrl: String = currentUrl,
        actionStartMs: Long = SystemClock.uptimeMillis(),
        expectNavigation: Boolean = false,
    ) {
        Thread.sleep(240L)
        // 点击链接或提交表单触发外站跳转时，WebView 的 onPageStarted 需等 DNS/TLS/响应头返回后才到达；
        // 在检测到预期导航或 shouldOverrideUrlLoading 已触发主帧跳转时，短暂等待跳转启动后再等加载收尾。
        if (expectNavigation &&
            !snapshots.value.isLoading &&
            pendingMainNavigationAtMs < actionStartMs &&
            currentUrl == beforeUrl &&
            pendingDialogHandle == null
        ) {
            val navStartDeadline = System.currentTimeMillis() + 700L
            while (System.currentTimeMillis() < navStartDeadline) {
                throwIfInterrupted()
                if (snapshots.value.isLoading ||
                    pendingMainNavigationAtMs >= actionStartMs ||
                    currentUrl != beforeUrl ||
                    pendingDialogHandle != null
                ) {
                    break
                }
                Thread.sleep(50L)
            }
        }
        if (pendingMainNavigationAtMs >= actionStartMs &&
            !snapshots.value.isLoading &&
            pendingDialogHandle == null
        ) {
            val commitDeadline = System.currentTimeMillis() + 2_000L
            while (pendingMainNavigationAtMs >= actionStartMs &&
                !snapshots.value.isLoading &&
                System.currentTimeMillis() < commitDeadline
            ) {
                throwIfInterrupted()
                if (pendingDialogHandle != null || currentUrl != beforeUrl) break
                Thread.sleep(50L)
            }
        }
        val deadline = System.currentTimeMillis() + POST_ACTION_TIMEOUT_MS
        while (snapshots.value.isLoading && System.currentTimeMillis() < deadline) {
            throwIfInterrupted()
            if (pendingDialogHandle != null) return
            Thread.sleep(80L)
        }
        if (snapshots.value.isLoading) {
            navigationGeneration.incrementAndGet()
            pendingMainNavigationAtMs = 0L
            mainHandler.post { runCatching { webView?.stopLoading() } }
            throw BrowserFailure("ACTION_TIMEOUT", "网页操作后的页面加载超时", "timeout")
        }
        if (currentUrl != beforeUrl && currentTitle.isBlank() && pendingDialogHandle == null) {
            Thread.sleep(80L)
        }
    }

    private fun appendPostActionDelta(
        view: WebView,
        envelope: JSONObject,
        beforeUrl: String,
        beforeTitle: String,
    ) {
        if (pendingDialogHandle != null) {
            envelope.put("page_changed", true)
            return
        }
        val delta = runCatching {
            evaluateRawObject(view, BrowserSnapshotScript.observePostActionDelta())
        }.getOrNull()
        val liveUrl = delta?.optString("url").orEmpty().takeIf(String::isNotBlank)
        val liveTitle = delta?.optString("title").orEmpty().takeIf(String::isNotBlank)
        val afterUrl = liveUrl ?: currentUrl
        val afterTitle = liveTitle ?: currentTitle
        if (liveUrl != null && liveUrl != currentUrl) {
            envelope.put("url", liveUrl)
            envelope.put("display_url", liveUrl)
            envelope.put("host", hostOf(liveUrl))
        }
        if (liveTitle != null && liveTitle != currentTitle) {
            envelope.put("title", safeTitle(liveTitle))
        }
        envelope.put("page_changed", afterUrl != beforeUrl || afterTitle != beforeTitle)
        if (delta != null) {
            delta.optJSONArray("notices")?.takeIf { it.length() > 0 }?.let { notices ->
                envelope.put("page_notices", notices)
            }
            delta.optString("active_tag").takeIf(String::isNotBlank)?.let { tag ->
                envelope.put("active_element", tag)
            }
        }
    }

    private fun appendPendingNotices(envelope: JSONObject) {
        pendingDialogHandle?.state?.let { dialog ->
            envelope.put(
                "pending_dialog",
                JSONObject()
                    .put("id", dialog.id)
                    .put("kind", dialog.kind)
                    .put("message", dialog.message)
                    .apply { dialog.defaultValue?.let { put("default_value", it) } },
            )
        }
        blockedExternalSchemeNotice?.let { notice ->
            envelope.put("blocked_external_scheme", notice)
            blockedExternalSchemeNotice = null
        }
    }

    private fun emitVisualEffect(effect: BrowserLiveVisualEffect) {
        lastVisualEffect = effect
        runOnMain { publishSnapshotOnMain() }
    }

    private fun updateActiveLabel(label: String) {
        activeActionLabel = label
        runOnMain { publishSnapshotOnMain() }
    }

    private fun recordReceipt(
        action: String,
        label: String,
        point: BrowserNormalizedPoint?,
        rect: BrowserNormalizedRect?,
        sensitive: Boolean,
    ) {
        val view = webView ?: return
        val thumb = if (sensitive) {
            null
        } else {
            runCatching {
                val bmp = captureViewportBitmap(view, preview = true)
                try {
                    BrowserScreenshotRenderer.buildReceiptThumbnail(bmp, point)
                } finally {
                    bmp.recycle()
                }
            }.getOrNull()
        }
        val item = BrowserActionReceipt(
            id = "rcpt-${receiptSequence.incrementAndGet()}",
            action = action,
            label = label.take(48),
            host = currentHost,
            timestampMs = System.currentTimeMillis(),
            thumbnail = thumb,
            focusPoint = point,
            focusRect = rect,
            sensitiveSkipped = sensitive,
        )
        val current = mutableReceipts.value
        mutableReceipts.value = (current + item).takeLast(MAX_RECEIPTS)
    }

    private fun parseNormalizedRect(rect: JSONObject?, vw: Float, vh: Float): BrowserNormalizedRect? {
        if (rect == null) return null
        val w = rect.optDouble("width", 0.0).toFloat()
        val h = rect.optDouble("height", 0.0).toFloat()
        if (w <= 0f || h <= 0f) return null
        return BrowserNormalizedRect(
            x = (rect.optDouble("x", 0.0).toFloat() / vw).coerceIn(0f, 1f),
            y = (rect.optDouble("y", 0.0).toFloat() / vh).coerceIn(0f, 1f),
            width = (w / vw).coerceIn(0f, 1f),
            height = (h / vh).coerceIn(0f, 1f),
        )
    }

    private fun defaultActionLabel(action: String, args: JSONObject): String = when (action) {
        "navigate" -> {
            val host = hostOf(args.optString("url"))
            if (host.isNotBlank()) "打开 $host" else "打开网页"
        }
        "snapshot" -> "扫描页面元素"
        "get_readable" -> "提取正文"
        "get_text" -> "读取文本"
        "find_elements" -> "查找元素"
        "click" -> "点击网页"
        "fill", "type" -> "输入内容"
        "select_option" -> "选择下拉项"
        "set_checked" -> "切换勾选项"
        "press_key" -> "按键 ${args.optString("key")}".trim()
        "scroll" -> if (args.optString("direction", "down") == "up") "向上滚动" else "向下滚动"
        "swipe" -> "滑动页面"
        "screenshot" -> if (args.optBoolean("annotate", false)) "标注截图" else "截取画面"
        "wait_for", "wait_for_selector" -> "等待页面就绪"
        "handle_dialog" -> "处理网页弹窗"
        "set_viewport_mode" -> if (args.optString("mode") == "desktop") "切换桌面视图" else "切换移动视图"
        "go_back" -> "后退"
        "go_forward" -> "前进"
        "reload" -> "刷新页面"
        else -> "浏览网页"
    }

    private fun throwIfInterrupted() {
        if (isDataClearing() || interrupted.get() || activeOperationEpoch == 0L) {
            throw BrowserFailure("CANCELLED", "操作已取消", "cancelled")
        }
    }

    private fun requireActiveOperation(epoch: Long) {
        if (isDataClearing() || epoch == 0L || activeOperationEpoch != epoch || interrupted.get()) {
            throw BrowserFailure("CANCELLED", "操作已取消", "cancelled")
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun ensureWebView(): WebView {
        webView?.let { return it }
        return callOnMain {
            webView ?: run {
                val base = appContext ?: error("browser context unavailable")
                val wrapper = MutableContextWrapper(attachedContainer?.context ?: base)
                val view = WebView(wrapper).apply {
                    BrowserWebViewController.configureBaseSettings(
                        view = this,
                        viewportMode = viewportMode,
                        audioMuted = audioMuted,
                        isolatedProfileName = isolatedProfileName,
                    )
                    webViewClient = BrowserClient()
                    webChromeClient = BrowserChrome()
                }
                frameBridge.attachOnMain(view)
                contextWrapper = wrapper
                webView = view
                layoutOffscreenOnMain(view)
                attachedContainer?.let { attachWebViewOnMain(view, it) }
                publishSnapshotOnMain()
                view
            }
        }
    }

    private fun attachWebViewOnMain(view: WebView, container: ViewGroup) {
        // 前台跟随窗口的硬件加速，不能继承离屏绘制遗留的软件图层。
        view.setLayerType(View.LAYER_TYPE_NONE, null)
        (view.parent as? ViewGroup)?.takeIf { it !== container }?.removeView(view)
        if (view.parent == null) {
            container.removeAllViews()
            container.addView(
                view,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
        }
    }

    private fun layoutOffscreenOnMain(view: WebView) {
        if (view.width > 0 && view.height > 0) return
        val metrics = (appContext ?: return).resources.displayMetrics
        val (width, height) = BrowserWebViewController.logicalViewportPx(viewportMode, metrics)
        forceLayoutOffscreenOnMain(view, width, height)
    }

    private fun forceLayoutOffscreenOnMain(view: WebView, width: Int, height: Int) {
        logicalViewportWidth = width
        logicalViewportHeight = height
        view.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, width, height)
    }

    private fun dismissPendingDialogOnMain() {
        val handle = pendingDialogHandle ?: return
        pendingDialogHandle = null
        handle.settle(accept = false, promptText = null)
    }

    private fun destroyWebViewOnMain() {
        dismissPendingDialogOnMain()
        val view = webView ?: return
        liveSurfaceHost.detachOnMain(view)
        frameBridge.detach()
        (view.parent as? ViewGroup)?.removeView(view)
        runCatching { view.stopLoading() }
        runCatching { view.clearHistory() }
        runCatching { view.clearFormData() }
        runCatching { view.destroy() }
        webView = null
        contextWrapper = null
    }

    private fun clearSessionStateOnMain() {
        currentUrl = ""
        currentHost = ""
        currentTitle = ""
        currentError = null
        currentHttpStatus = null
        currentProgress = 0
        currentLoading = false
        currentPageVisible = false
        committedMainFrameUrl = ""
        lastAgentRunId = null
        lastAgentToolCallId = null
        activeActionName = null
        activeActionLabel = null
        lastSnapshotId = null
        lastSnapshotElements = emptyList()
        lastVisualEffect = null
        blockedExternalSchemeNotice = null
        pendingMainNavigationAtMs = 0L
        idlePaused = false
        mutableLiveFrames.value = null
        mutableReceipts.value = emptyList()
        navigationGeneration.incrementAndGet()
        publishSnapshotOnMain()
    }

    private fun evaluateObject(view: WebView, body: String): JSONObject =
        evaluateRawObject(view, BrowserDomScripts.wrap(body))

    private fun evaluateRawObject(view: WebView, fullScript: String): JSONObject {
        throwIfInterrupted()
        val epoch = activeOperationEpoch
        val future = CompletableFuture<String>()
        mainHandler.post {
            if (isDataClearing() || webView !== view || interrupted.get() || activeOperationEpoch != epoch || epoch == 0L) {
                future.completeExceptionally(BrowserFailure("CANCELLED", "操作已取消", "cancelled"))
            } else {
                runCatching {
                    view.evaluateJavascript(fullScript) { raw ->
                        if (!isDataClearing() && !interrupted.get() && activeOperationEpoch == epoch) {
                            future.complete(raw ?: "null")
                        } else {
                            future.completeExceptionally(BrowserFailure("CANCELLED", "操作已取消", "cancelled"))
                        }
                    }
                }.onFailure(future::completeExceptionally)
            }
        }
        val raw = try {
            future.get(JAVASCRIPT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            future.cancel(true)
            if (activeOperationEpoch == epoch) {
                interrupted.set(true)
                operationEpoch.incrementAndGet()
                activeOperationEpoch = 0L
            }
            mainHandler.post { runCatching { view.stopLoading() } }
            throw BrowserFailure("SCRIPT_TIMEOUT", "网页响应超时", "timeout")
        } catch (error: ExecutionException) {
            throw error.cause ?: error
        }
        throwIfInterrupted()
        return decodeEvaluation(raw)
    }

    private fun decodeEvaluation(raw: String): JSONObject {
        val outer = runCatching { JSONTokener(raw).nextValue() }.getOrNull()
        val decoded = when (outer) {
            is String -> outer
            null, JSONObject.NULL -> throw BrowserFailure("SCRIPT_FAILED", "网页没有返回可读结果")
            else -> outer.toString()
        }
        val envelope = runCatching { JSONObject(decoded) }
            .getOrElse { throw BrowserFailure("SCRIPT_FAILED", "网页结果格式无效") }
        if (!envelope.optBoolean("ok", false)) {
            val code = envelope.optString("code").ifBlank { envelope.optString("error") }
            val explicitMessage = envelope.optString("message").takeIf(String::isNotBlank)
            val message = explicitMessage ?: when {
                code.contains("TARGET_NOT_FOUND") ||
                    code.contains("TARGET_NOT_VISIBLE") ||
                    code.contains("TARGET_OCCLUDED") -> "目标网页元素不可见或被其他内容遮挡"
                code.contains("TARGET_DISABLED") -> "目标网页元素当前不可操作"
                code.contains("TARGET_NOT_EDITABLE") -> "目标网页元素不可输入"
                code.contains("STALE_SNAPSHOT") || code.contains("STALE_ELEMENT") -> "网页元素快照已过期，请先重新 snapshot"
                code.contains("not a valid selector", ignoreCase = true) -> "CSS selector 无效"
                else -> "网页元素操作失败"
            }
            val failureCode = when {
                code in setOf(
                    "STALE_SNAPSHOT", "STALE_ELEMENT", "TARGET_OCCLUDED",
                    "TARGET_NOT_FOUND", "TARGET_DISABLED", "TARGET_NOT_EDITABLE",
                    "UNSUPPORTED_ELEMENT", "SELECTION_REVERTED", "STATE_UNCHANGED",
                ) -> code
                else -> "SCRIPT_FAILED"
            }
            throw BrowserFailure(failureCode, message)
        }
        val value = envelope.opt("value")
        if (value == null || value === JSONObject.NULL) return JSONObject()
        if (value is JSONObject) return value
        if (value is JSONArray) return JSONObject().put("items", value)
        return JSONObject().put("value", value)
    }

    // callOnMain 将 WebView 绘制切到主线程，随后的位图编码留在浏览器执行线程；Lint ThreadConstraint 无法识别跨线程同步桥接。
    @SuppressLint("ThreadConstraint")
    private fun captureViewport(view: WebView, preview: Boolean = false): BrowserImage {
        val bitmap = captureViewportBitmap(view, preview)
        return encodeViewportBitmap(bitmap, preview)
    }

    private fun captureViewportBitmap(view: WebView, preview: Boolean): Bitmap = callOnMain {
        layoutOffscreenOnMain(view)
        val sourceWidth = view.width.coerceAtLeast(1)
        val sourceHeight = view.height.coerceAtLeast(1)
        val scale = if (preview) minOf(
            1f,
            PREVIEW_MAX_WIDTH.toFloat() / sourceWidth,
            PREVIEW_MAX_HEIGHT.toFloat() / sourceHeight,
        ) else 1f
        val width = (sourceWidth * scale).roundToInt().coerceAtLeast(1)
        val height = (sourceHeight * scale).roundToInt().coerceAtLeast(1)
        // Bitmap Canvas 已决定截图采用软件绘制，不能修改共享 WebView 的持久图层类型。
        val captured = createBitmap(width, height)
        try {
            Canvas(captured).also { canvas ->
                if (preview) {
                    canvas.drawColor(Color.WHITE)
                    canvas.scale(scale, scale)
                }
                view.draw(canvas)
            }
            captured
        } catch (failure: Throwable) {
            captured.recycle()
            throw failure
        }
    }

    private fun encodeViewportBitmap(bitmap: Bitmap, preview: Boolean): BrowserImage = try {
        if (preview) {
            val bytes = ByteArrayOutputStream().use { stream ->
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, PREVIEW_QUALITY, stream))
                stream.toByteArray()
            }
            BrowserImage(
                dataUrl = "data:image/jpeg;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP),
                mimeType = "image/jpeg", bytes = bytes.size,
                width = bitmap.width, height = bitmap.height,
            )
        } else {
            val image = AgentImageCodec.fromScreenBitmap(bitmap, source = "agent_browser")
            BrowserImage(
                dataUrl = image.reference, mimeType = image.mimeType, bytes = image.bytes,
                width = bitmap.width, height = bitmap.height,
            )
        }
    } finally { bitmap.recycle() }

    private fun baseEnvelope(action: String, ok: Boolean, status: String): JSONObject {
        val snapshot = snapshots.value
        return JSONObject()
            .put("ok", ok)
            .put("tool", TOOL_NAME)
            .put("action", action)
            .put("status", status)
            .put("url", currentUrl)
            .put("display_url", currentUrl)
            .put("host", snapshot.host)
            .put("title", snapshot.title)
            .put("is_loading", snapshot.isLoading)
            .put("can_go_back", snapshot.canGoBack)
            .put("can_go_forward", snapshot.canGoForward)
            .also { json ->
                currentHttpStatus?.let { json.put("http_status", it) }
            }
    }

    private fun mergeValue(target: JSONObject, value: JSONObject): JSONObject = target.apply {
        value.keys().forEach { key -> put(key, value.opt(key)) }
    }

    private fun toolResult(
        envelope: JSONObject,
        images: List<BrowserImage> = emptyList(),
    ): BrowserToolResult = BrowserToolResult(
        content = BrowserPayloadLimiter.serialize(envelope),
        images = images,
    )

    private fun failureResult(action: String, throwable: Throwable): BrowserToolResult {
        val failure = throwable as? BrowserFailure
        val message = failure?.message ?: if (throwable is JSONException) throwable.message.orEmpty() else "浏览器操作失败"
        if (failure?.code !in setOf("CANCELLED", "USER_CONTROL_ACTIVE")) {
            runCatching {
                callOnMain {
                    currentLoading = false
                    currentPageVisible = committedMainFrameUrl.isNotBlank()
                    currentError = message
                    publishSnapshotOnMain()
                }
            }
        }
        return errorResult(
            action = action,
            code = failure?.code ?: if (throwable is JSONException) "INVALID_ARGUMENT" else "BROWSER_ERROR",
            message = message,
            status = failure?.status ?: "error",
        )
    }

    private fun errorResult(
        action: String,
        code: String,
        message: String,
        status: String = "error",
    ): BrowserToolResult = toolResult(
        baseEnvelope(action, ok = false, status = status)
            .put("code", code)
            .put("message", message),
    )

    private fun publishSnapshotOnMain() {
        val view = webView
        val pageAvailable = view != null && currentUrl.isNotBlank()
        val dialog = pendingDialogHandle?.state
        val agentRunning = activeAgentRunId != null && !userControlActive
        mutableSnapshots.value = BrowserSessionSnapshot(
            available = pageAvailable,
            url = if (pageAvailable) currentUrl else "",
            displayUrl = if (pageAvailable) currentUrl else "",
            host = if (pageAvailable) currentHost else "",
            title = safeTitle(currentTitle),
            isLoading = currentLoading,
            isPageVisible = currentPageVisible,
            hasCommittedPage = committedMainFrameUrl.isNotBlank(),
            progress = currentProgress.coerceIn(0, 100),
            canGoBack = runCatching { view?.canGoBack() == true }.getOrDefault(false),
            canGoForward = runCatching { view?.canGoForward() == true }.getOrDefault(false),
            error = currentError,
            isUserControlling = userControlActive,
            lastAgentRunId = lastAgentRunId,
            lastAgentToolCallId = lastAgentToolCallId,
            isAgentActive = agentRunning,
            activeAction = activeActionName,
            activeActionLabel = activeActionLabel,
            viewportMode = viewportMode,
            viewportWidth = logicalViewportWidth,
            viewportHeight = logicalViewportHeight,
            pendingDialog = dialog,
            needsUserAttention = dialog != null,
            attentionMessage = dialog?.message?.take(120),
            audioMuted = audioMuted,
            lastVisualEffect = lastVisualEffect,
            frameSequence = frameSequence.get(),
        )
    }

    private fun safeTitle(value: String): String =
        value.filterNot(Char::isISOControl)
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(160)

    private fun hostOf(url: String): String =
        runCatching { Uri.parse(url).host.orEmpty() }.getOrDefault("")

    private fun setNavigationErrorOnMain(code: String, message: String) {
        navigationGeneration.incrementAndGet()
        pendingMainNavigationAtMs = 0L
        currentLoading = false
        currentPageVisible = committedMainFrameUrl.isNotBlank()
        currentError = message
        currentLoadWaiter?.complete(LoadOutcome(false, code, message))
        publishSnapshotOnMain()
    }

    private fun <T> callOnMain(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        val future = CompletableFuture<T>()
        mainHandler.post {
            runCatching(block)
                .onSuccess(future::complete)
                .onFailure(future::completeExceptionally)
        }
        return try {
            future.get(JAVASCRIPT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            future.cancel(true)
            throw BrowserFailure("MAIN_THREAD_TIMEOUT", "浏览器主线程响应超时", "timeout")
        } catch (error: ExecutionException) {
            throw error.cause ?: error
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    private inner class BrowserClient : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            if (webView !== view) return false
            val targetUrl = request.url?.toString().orEmpty()
            if (BrowserWebViewController.isExternalAppScheme(targetUrl)) {
                val scheme = BrowserWebViewController.externalSchemeLabel(targetUrl)
                blockedExternalSchemeNotice = "已阻止网页自动跳转到外部应用（$scheme://）"
                return true
            }
            if (request.isForMainFrame && targetUrl.isNotBlank()) {
                pendingMainNavigationAtMs = SystemClock.uptimeMillis()
            }
            return false
        }

        override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
            if (webView !== view) return
            frameBridge.onMainNavigationStarted()
            lastSnapshotId = null
            lastSnapshotElements = emptyList()
            currentUrl = url.orEmpty()
            currentHost = hostOf(currentUrl)
            currentTitle = view.title.orEmpty()
            currentError = null
            currentHttpStatus = null
            currentLoading = true
            currentPageVisible = false
            currentProgress = 0
            publishSnapshotOnMain()
        }

        override fun onPageFinished(view: WebView, url: String?) {
            if (webView !== view) return
            pendingMainNavigationAtMs = 0L
            if (viewportMode == BrowserViewportMode.DESKTOP) {
                runCatching { view.evaluateJavascript(BrowserWebViewController.DESKTOP_VIEWPORT_META_SCRIPT, null) }.getOrNull()
            }
            currentUrl = url.orEmpty()
            currentHost = hostOf(currentUrl)
            committedMainFrameUrl = currentUrl
            currentPageVisible = true
            currentTitle = view.title.orEmpty()
            currentLoading = false
            currentProgress = 100
            publishSnapshotOnMain()
            currentLoadWaiter?.complete(LoadOutcome(true, "OK", ""))
        }

        override fun onPageCommitVisible(view: WebView, url: String?) {
            if (webView !== view) return
            if (viewportMode == BrowserViewportMode.DESKTOP) {
                runCatching { view.evaluateJavascript(BrowserWebViewController.DESKTOP_VIEWPORT_META_SCRIPT, null) }.getOrNull()
            }
            committedMainFrameUrl = url.orEmpty()
            currentPageVisible = true
            publishSnapshotOnMain()
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
            if (webView !== view) return
            currentUrl = url.orEmpty()
            currentHost = hostOf(currentUrl)
            currentTitle = view.title.orEmpty()
            publishSnapshotOnMain()
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (webView !== view || !request.isForMainFrame) return
            setNavigationErrorOnMain("NETWORK_ERROR", "页面加载失败，请检查网络连接")
        }

        override fun onReceivedHttpError(
            view: WebView,
            request: WebResourceRequest,
            errorResponse: WebResourceResponse,
        ) {
            if (webView !== view || !request.isForMainFrame) return
            currentHttpStatus = errorResponse.statusCode
            if (errorResponse.statusCode >= 400) {
                currentError = "网页返回 HTTP ${errorResponse.statusCode}"
            }
            publishSnapshotOnMain()
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            if (webView !== view) return true
            mainHandler.post {
                if (webView === view) {
                    destroyWebViewOnMain()
                    currentError = "网页渲染进程已退出，请重新打开页面"
                    currentLoading = false
                    currentPageVisible = false
                    committedMainFrameUrl = ""
                    publishSnapshotOnMain()
                }
            }
            currentLoadWaiter?.complete(LoadOutcome(false, "RENDERER_GONE", "网页渲染进程已退出"))
            return true
        }
    }

    private inner class BrowserChrome : WebChromeClient() {
        override fun onReceivedTitle(view: WebView, title: String?) {
            if (webView !== view) return
            currentTitle = title.orEmpty()
            publishSnapshotOnMain()
        }

        override fun onProgressChanged(view: WebView, newProgress: Int) {
            if (webView !== view) return
            currentProgress = newProgress.coerceIn(0, 100)
            // 进度回调可能在主页面结束后继续到达，不能反复切换导航的加载状态。
            publishSnapshotOnMain()
        }

        override fun onJsAlert(view: WebView, url: String?, message: String?, result: JsResult): Boolean {
            if (webView !== view) {
                result.cancel()
                return true
            }
            enqueuePendingDialog("alert", url, message, null, result, null)
            return true
        }

        override fun onJsConfirm(view: WebView, url: String?, message: String?, result: JsResult): Boolean {
            if (webView !== view) {
                result.cancel()
                return true
            }
            enqueuePendingDialog("confirm", url, message, null, result, null)
            return true
        }

        override fun onJsPrompt(
            view: WebView,
            url: String?,
            message: String?,
            defaultValue: String?,
            result: JsPromptResult,
        ): Boolean {
            if (webView !== view) {
                result.cancel()
                return true
            }
            enqueuePendingDialog("prompt", url, message, defaultValue, null, result)
            return true
        }

        /**
         * 承接网页 target="_blank" 或 window.open() 弹窗链接，避免点击新开页链接后毫无反应。
         */
        override fun onCreateWindow(
            view: WebView,
            isDialog: Boolean,
            isUserGesture: Boolean,
            resultMsg: Message?,
        ): Boolean {
            if (webView !== view || resultMsg == null) return false
            val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
            val relay = WebView(view.context)
            relay.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(popup: WebView, request: WebResourceRequest): Boolean {
                    val url = request.url?.toString().orEmpty()
                    if (url.isNotBlank() && !BrowserWebViewController.isExternalAppScheme(url)) {
                        view.loadUrl(url)
                    }
                    popup.destroy()
                    return true
                }
            }
            transport.webView = relay
            resultMsg.sendToTarget()
            return true
        }

        private fun enqueuePendingDialog(
            kind: String,
            url: String?,
            message: String?,
            defaultValue: String?,
            jsResult: JsResult?,
            promptResult: JsPromptResult?,
        ) {
            dismissPendingDialogOnMain()
            val state = BrowserPendingDialogState(
                id = "dlg-${dialogSequence.incrementAndGet()}",
                kind = kind,
                message = message.orEmpty().trim().take(240),
                defaultValue = defaultValue?.take(120),
                origin = hostOf(url.orEmpty()),
            )
            pendingDialogHandle = PendingJsDialogHandle(state, jsResult, promptResult)
            publishSnapshotOnMain()
        }
    }

    private class PendingJsDialogHandle(
        val state: BrowserPendingDialogState,
        private val jsResult: JsResult?,
        private val promptResult: JsPromptResult?,
    ) {
        private val settled = AtomicBoolean(false)

        fun settle(accept: Boolean, promptText: String?) {
            if (!settled.compareAndSet(false, true)) return
            runCatching {
                if (promptResult != null) {
                    if (accept) promptResult.confirm(promptText ?: state.defaultValue.orEmpty())
                    else promptResult.cancel()
                } else if (jsResult != null) {
                    if (accept) jsResult.confirm() else jsResult.cancel()
                }
            }
        }
    }

    private data class BrowserTarget(
        val ref: String?,
        val snapshotId: String?,
        val selector: String?,
        val x: Int?,
        val y: Int?,
    )

    private data class LoadOutcome(
        val ok: Boolean,
        val code: String,
        val message: String,
    )

    private class LoadWaiter {
        private val latch = CountDownLatch(1)

        @Volatile
        private var outcome: LoadOutcome? = null

        fun complete(value: LoadOutcome) {
            if (outcome != null) return
            synchronized(this) {
                if (outcome == null) {
                    outcome = value
                    latch.countDown()
                }
            }
        }

        fun await(timeoutMs: Long): LoadOutcome? =
            if (latch.await(timeoutMs, TimeUnit.MILLISECONDS)) outcome else null
    }

    private class BrowserFailure(
        val code: String,
        override val message: String,
        val status: String = "error",
    ) : RuntimeException(message)

    private companion object {
        private const val TOOL_NAME = "browser_use"
        private const val DEFAULT_TEXT_CHARS = 8_000
        private const val MAX_TEXT_CHARS = 12_000
        private const val NAVIGATION_TIMEOUT_MS = 25_000L
        private const val JAVASCRIPT_TIMEOUT_MS = 8_000L
        private const val POST_ACTION_TIMEOUT_MS = 10_000L
        private const val CURSOR_LEAD_IN_MS = 135L
        private const val PREVIEW_MAX_WIDTH = 720
        private const val PREVIEW_MAX_HEIGHT = 1_280
        private const val PREVIEW_QUALITY = 68
        private const val MAX_RECEIPTS = 16

        private val FRAME_REFRESH_ACTIONS = setOf(
            "navigate", "click", "fill", "type", "select_option", "set_checked",
            "press_key", "scroll", "swipe", "go_back", "go_forward", "reload",
            "handle_dialog", "set_viewport_mode",
        )

        private val SUPPORTED_ACTIONS = setOf(
            "navigate",
            "snapshot",
            "get_readable",
            "get_text",
            "find_elements",
            "click",
            "fill",
            "type",
            "select_option",
            "set_checked",
            "press_key",
            "scroll",
            "swipe",
            "screenshot",
            "get_page_info",
            "go_back",
            "go_forward",
            "reload",
            "wait_for",
            "wait_for_selector",
            "handle_dialog",
            "set_viewport_mode",
        )
    }
}
