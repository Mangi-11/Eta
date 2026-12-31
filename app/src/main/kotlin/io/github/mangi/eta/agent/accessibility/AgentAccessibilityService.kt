package io.github.mangi.eta.agent.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Point
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.PersistableBundle
import android.os.SystemClock
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import io.github.mangi.eta.agent.device.ScrollAxis
import io.github.mangi.eta.agent.device.ScrollAmount
import io.github.mangi.eta.agent.device.ScrollDirection
import io.github.mangi.eta.agent.device.ScrollEvidence
import io.github.mangi.eta.agent.device.ScrollEvidenceContract
import io.github.mangi.eta.agent.device.ScrollMovementSource
import io.github.mangi.eta.agent.accessibility.AccessibilityScrollHeuristics.exposesOnlyOppositeAxis
import io.github.mangi.eta.core.AndroidAgentLogger
import java.util.ArrayDeque
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import org.json.JSONObject

class AgentAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val screenshotCapturer = AccessibilityScreenshotCapturer(this, SCREENSHOT_EXECUTOR)
    private val windowChangeLock = ReentrantLock()
    private val windowChanged = windowChangeLock.newCondition()
    private val scrollEventLock = ReentrantLock()
    private val scrollEventArrived = scrollEventLock.newCondition()
    private val scrollActionLock = ReentrantLock()
    private var scrollEventSequence = 0L
    private val recentScrollSignals = ArrayDeque<ScrollSignal>()
    private val scrollEventObservationGate = ScrollEventObservationGate(
        uptimeMillis = SystemClock::uptimeMillis,
    )
    // 远端节点查询可能占住线程数秒；只保留一个最新候选，禁止滚动事件形成积压。
    private val scrollEventExecutor = ThreadPoolExecutor(
        1,
        1,
        0L,
        TimeUnit.MILLISECONDS,
        ArrayBlockingQueue(SCROLL_EVENT_QUEUE_CAPACITY),
        { runnable ->
            Thread(runnable, "agent-scroll-event").apply { isDaemon = true }
        },
        ThreadPoolExecutor.DiscardOldestPolicy(),
    )
    private val windowContentGenerations = WindowContentGenerations()
    private val uiSettleGate = UiSettleGate()
    private val queryExecutor = AccessibilityQueryExecutor()
    @Volatile
    private var lastEmptyWindowKey: Pair<String, Int>? = null
    @Volatile
    private var serviceToken = SERVICE_TOKENS.incrementAndGet()

    override fun onServiceConnected() {
        serviceToken = SERVICE_TOKENS.incrementAndGet()
        instance = this
    }

    override fun onUnbind(intent: Intent?): Boolean {
        clearCurrentInstance()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        clearCurrentInstance()
        scrollEventExecutor.shutdownNow()
        queryExecutor.close()
        super.onDestroy()
    }

    private fun clearCurrentInstance() {
        if (instance === this) instance = null
        serviceToken = SERVICE_TOKENS.incrementAndGet()
        scrollEventObservationGate.clear()
        windowContentGenerations.clear()
        signalWindowChanged()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        when (event?.eventType) {
            AccessibilityEvent.TYPE_WINDOWS_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                if (
                    event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED &&
                    event.windowChanges and AccessibilityEvent.WINDOWS_CHANGE_REMOVED != 0
                ) {
                    windowContentGenerations.remove(event.windowId)
                } else {
                    bumpWindowContentGeneration(event.windowId)
                }
                uiSettleGate.recordActivity()
                signalWindowChanged()
            }
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> {
                bumpWindowContentGeneration(event.windowId)
                uiSettleGate.recordActivity()
                observeScrollEvent(event)
            }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED,
            AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED -> {
                bumpWindowContentGeneration(event.windowId)
                uiSettleGate.recordActivity()
            }
        }
    }

    override fun onInterrupt() = Unit

    /**
     * 一次观察只查询目标显示屏，窗口、包名与节点来自同一次选窗。
     * 节点动作必须传回同一快照实例，避免其他运行或 wait_for_text 改写 index 含义。
     */
    fun observeNodeSnapshot(
        maxNodes: Int,
        displayId: Int = android.view.Display.DEFAULT_DISPLAY,
        includeNodes: Boolean = true,
        timeoutMillis: Long = 3_000L,
    ): NodeSnapshotObservation {
        if (instance !== this) return NodeSnapshotObservation(NodeSnapshotStatus.SERVICE_UNAVAILABLE)
        // 同步 API 仅供 Runtime 工作线程使用，不能把等待后台 Binder 重新带回主线程。
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return NodeSnapshotObservation(NodeSnapshotStatus.BUSY)
        }
        val connectionToken = serviceToken
        val startedAt = SystemClock.elapsedRealtime()
        val deadline = startedAt + timeoutMillis.coerceIn(1L, 3_000L)
        val retryDeadline = minOf(deadline, startedAt + 850L)
        while (true) {
            val result = queryExecutor.query(
                (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1L),
                isActive = { instance === this && connectionToken == serviceToken },
            ) {
                captureNodeObservationOnce(maxNodes, displayId, includeNodes, connectionToken)
            }
            val observation = when (result) {
                is AccessibilityQueryExecutor.Result.Completed -> result.value
                is AccessibilityQueryExecutor.Result.Failed -> {
                    AndroidAgentLogger.warnThrottled("accessibility_query") {
                        "Agent accessibility action=observe_tree outcome=query_failed " +
                            "error=${result.error.javaClass.simpleName}"
                    }
                    NodeSnapshotObservation(NodeSnapshotStatus.QUERY_FAILED)
                }
                AccessibilityQueryExecutor.Result.Busy -> NodeSnapshotObservation(NodeSnapshotStatus.BUSY)
                AccessibilityQueryExecutor.Result.TimedOut -> NodeSnapshotObservation(NodeSnapshotStatus.TIMEOUT)
                AccessibilityQueryExecutor.Result.Closed -> NodeSnapshotObservation(NodeSnapshotStatus.SERVICE_UNAVAILABLE)
            }
            if (Thread.currentThread().isInterrupted) return NodeSnapshotObservation(NodeSnapshotStatus.TIMEOUT)
            if (instance !== this || connectionToken != serviceToken) {
                return NodeSnapshotObservation(NodeSnapshotStatus.SERVICE_UNAVAILABLE)
            }
            val observedKey = observation.window?.let { w ->
                w.packageName?.takeIf(String::isNotBlank)?.let { pkg -> pkg to w.windowId }
            }
            val repeatEmptySameWindow = observation.status == NodeSnapshotStatus.EMPTY &&
                observedKey != null &&
                observedKey == lastEmptyWindowKey
            if (observation.status == NodeSnapshotStatus.EMPTY) {
                lastEmptyWindowKey = observedKey
            } else if (observation.status == NodeSnapshotStatus.AVAILABLE) {
                lastEmptyWindowKey = null
            }
            val retryable = observation.status == NodeSnapshotStatus.NO_WINDOW ||
                observation.status == NodeSnapshotStatus.ROOT_UNAVAILABLE ||
                (observation.status == NodeSnapshotStatus.EMPTY && !repeatEmptySameWindow)
            val remaining = retryDeadline - SystemClock.elapsedRealtime()
            if (!includeNodes || displayId == android.view.Display.DEFAULT_DISPLAY || !retryable || remaining <= 0L) {
                return observation
            }
            try {
                Thread.sleep(minOf(120L, remaining))
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return NodeSnapshotObservation(NodeSnapshotStatus.TIMEOUT)
            }
        }
    }

    fun captureNodeSnapshot(
        maxNodes: Int,
        displayId: Int = android.view.Display.DEFAULT_DISPLAY,
    ): NodeSnapshot? = observeNodeSnapshot(maxNodes, displayId).snapshot

    private fun captureNodeObservationOnce(
        maxNodes: Int,
        displayId: Int,
        includeNodes: Boolean,
        connectionToken: Long,
    ): NodeSnapshotObservation {
        val startedAt = SystemClock.elapsedRealtime()
        val window = selectedWindowOnDisplay(displayId)
            ?: return NodeSnapshotObservation(NodeSnapshotStatus.NO_WINDOW)
        queryExecutor.ensureActive()
        val root = window.root
        queryExecutor.ensureActive()
        val observedWindow = ObservedWindow(
            packageName = root?.packageName?.toString()?.takeIf(String::isNotBlank),
            windowId = window.id,
            displayId = displayId,
            focused = window.isFocused,
            active = window.isActive,
        )
        if (root == null) return NodeSnapshotObservation(NodeSnapshotStatus.ROOT_UNAVAILABLE, window = observedWindow)
        if (!includeNodes) return NodeSnapshotObservation(NodeSnapshotStatus.AVAILABLE, window = observedWindow)
        val contentGeneration = windowContentGeneration(root.windowId)
        val nodeLimit = maxNodes.coerceIn(1, 120)
        val indexedNodes = mutableListOf<IndexedNode>()
        val traversal = NodeTraversalState(
            maxVisitedNodes = (nodeLimit * UI_TREE_VISIT_MULTIPLIER)
                .coerceIn(MIN_UI_TREE_VISITED_NODES, MAX_UI_TREE_VISITED_NODES),
        )
        val screenBounds = displaySize(displayId)?.let { (w, h) -> Rect(0, 0, w, h) }
        AccessibilityNodeTreeCollector.collectNodes(
            node = root,
            out = indexedNodes,
            maxNodes = nodeLimit,
            depth = 0,
            traversal = traversal,
            ensureActive = queryExecutor::ensureActive,
            screenBounds = screenBounds,
        )
        val snapshot = NodeSnapshot(
            id = "o${SNAPSHOT_IDS.incrementAndGet()}",
            serviceToken = connectionToken,
            packageName = root.packageName?.toString().orEmpty(),
            windowId = root.windowId,
            contentGeneration = contentGeneration,
            capturedAtElapsedMs = startedAt,
            truncated = traversal.truncated,
            indexedNodes = indexedNodes.toList(),
            displayId = displayId,
        )
        AndroidAgentLogger.debug {
            "Agent accessibility action=observe_tree observation=${snapshot.id} " +
                "display=$displayId nodes=${snapshot.nodes.size} visited=${traversal.visitedNodes} " +
                "truncated=${traversal.truncated} elapsed_ms=${SystemClock.elapsedRealtime() - startedAt}"
        }
        return NodeSnapshotObservation(
            status = if (snapshot.nodes.isEmpty()) NodeSnapshotStatus.EMPTY else NodeSnapshotStatus.AVAILABLE,
            snapshot = snapshot,
            window = observedWindow,
        )
    }

    /** 临时查询不发布任何全局节点状态，适用于 wait_for_text。 */
    fun queryNodes(
        maxNodes: Int,
        displayId: Int = android.view.Display.DEFAULT_DISPLAY,
    ): List<UiNode> = captureNodeSnapshot(maxNodes, displayId)?.nodes.orEmpty()

    fun currentPackageName(displayId: Int = android.view.Display.DEFAULT_DISPLAY): String? =
        observeNodeSnapshot(maxNodes = 1, displayId = displayId, includeNodes = false).window?.packageName

    fun displaySize(displayId: Int = android.view.Display.DEFAULT_DISPLAY): Pair<Int, Int>? = runCatching {
        if (displayId != android.view.Display.DEFAULT_DISPLAY) {
            val dm = getSystemService(android.hardware.display.DisplayManager::class.java)
            val targetDisplay = dm?.getDisplay(displayId)
            if (targetDisplay != null) {
                val point = Point()
                @Suppress("DEPRECATION")
                targetDisplay.getRealSize(point)
                if (point.x > 0 && point.y > 0) return@runCatching point.x to point.y
            }
        }
        val windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val point = Point()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealSize(point)
        if (point.x > 0 && point.y > 0) point.x to point.y else null
    }.getOrNull()

    private fun candidateWindowsOnDisplay(displayId: Int): List<AccessibilityWindowInfo> {
        val comparator = if (displayId == android.view.Display.DEFAULT_DISPLAY) {
            // 物理主屏优先选择真正持有焦点或活跃的窗口，防止应用弹出的非获焦高 layer 空壳浮层遮蔽主窗口。
            compareByDescending<AccessibilityWindowInfo> { it.isFocused || it.isActive }
                .thenByDescending { it.layer }
        } else {
            // 后台虚拟屏不会抢全局焦点，以窗口层级为先。
            compareByDescending<AccessibilityWindowInfo> { it.layer }
                .thenByDescending { it.isFocused || it.isActive }
        }
        return windowsOnAllDisplays.get(displayId).orEmpty()
            .asSequence()
            .filter { window ->
                window.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY &&
                    window.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD &&
                    (window.type == AccessibilityWindowInfo.TYPE_APPLICATION || window.isFocused || window.isActive)
            }
            .sortedWith(comparator)
            .toList()
    }

    private fun selectedWindowOnDisplay(displayId: Int): AccessibilityWindowInfo? =
        candidateWindowsOnDisplay(displayId).firstOrNull()

    private fun activeRootOnDisplay(displayId: Int): AccessibilityNodeInfo? {
        val window = selectedWindowOnDisplay(displayId) ?: return null
        queryExecutor.ensureActive()
        return window.root
    }

    internal fun packageWindowVisibility(packageName: String): PackageWindowVisibility =
        runAccessibilityQuery {
            var inspectedRoot = false
            var hasUnknownRelevantWindow = false
            val displayWindows = windowsOnAllDisplays.get(android.view.Display.DEFAULT_DISPLAY).orEmpty()
            for (window in displayWindows) {
                queryExecutor.ensureActive()
                val root = window.root
                if (root == null) {
                    if (window.type == AccessibilityWindowInfo.TYPE_APPLICATION || window.isActive || window.isFocused) {
                        hasUnknownRelevantWindow = true
                    }
                    continue
                }
                inspectedRoot = true
                if (root.packageName?.toString() == packageName) {
                    return@runAccessibilityQuery PackageWindowVisibility.VISIBLE
                }
            }
            if (inspectedRoot && !hasUnknownRelevantWindow) PackageWindowVisibility.GONE else PackageWindowVisibility.UNKNOWN
        } ?: PackageWindowVisibility.UNKNOWN

    /**
     * BACK 只表示系统接收了退出动作；浮窗通常还会执行退出动画。
     * 等待目标包窗口真正消失并稳定两个采样周期，避免下一步截图抢在 removeView 之前执行。
     */
    fun awaitPackageWindowGone(
        packageName: String,
        timeoutMillis: Long = 1_000L,
        minimumWaitMillis: Long = 160L,
        stableMillis: Long = 80L,
    ): Boolean {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return false
        }
        val startedAt = SystemClock.elapsedRealtime()
        val deadline = startedAt + timeoutMillis.coerceIn(200L, 2_000L)
        var absentSince = 0L
        do {
            val now = SystemClock.elapsedRealtime()
            when (packageWindowVisibility(packageName)) {
                PackageWindowVisibility.VISIBLE,
                PackageWindowVisibility.UNKNOWN -> absentSince = 0L
                PackageWindowVisibility.GONE -> {
                    if (absentSince == 0L) absentSince = now
                    if (
                        now - startedAt >= minimumWaitMillis &&
                        now - absentSince >= stableMillis
                    ) {
                        return true
                    }
                }
            }
            val remainingMillis = deadline - SystemClock.elapsedRealtime()
            if (remainingMillis > 0L) {
                awaitWindowChanged(remainingMillis.coerceAtMost(WINDOW_POLL_FALLBACK_MS))
            }
        } while (SystemClock.elapsedRealtime() < deadline)
        return false
    }

    internal fun currentUiActivitySequence(): Long = uiSettleGate.currentSequence()

    internal fun awaitUiSettle(sinceSequence: Long, tool: String): Long {
        if (Looper.myLooper() == Looper.getMainLooper()) return 0L
        return uiSettleGate.awaitSettled(sinceSequence, UiSettleProfile.forTool(tool))
    }

    private fun signalWindowChanged() {
        windowChangeLock.lock()
        try {
            windowChanged.signalAll()
        } finally {
            windowChangeLock.unlock()
        }
    }

    private fun awaitWindowChanged(timeoutMillis: Long) {
        windowChangeLock.lock()
        try {
            windowChanged.await(timeoutMillis, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            windowChangeLock.unlock()
        }
    }

    private fun observeScrollEvent(event: AccessibilityEvent) {
        scrollEventObservationGate.withMatchingObservation(
            packageName = event.packageName?.toString().orEmpty(),
            windowId = event.windowId,
            eventTimeMillis = event.eventTime,
        ) { observation ->
            // 系统可能在滚动后清掉节点缓存，source 必须复制事件后在后台解析。
            val eventCopy = try {
                AccessibilityEvent(event)
            } catch (error: RuntimeException) {
                AndroidAgentLogger.warnThrottled("scroll_event_copy") {
                    "Agent accessibility action=observe_scroll_event " +
                        "outcome=copy_failed error=${error.javaClass.simpleName}"
                }
                return@withMatchingObservation
            }
            scrollEventExecutor.execute {
                if (!scrollEventObservationGate.isActive(observation)) return@execute
                val signal = resolveScrollSignal(eventCopy) ?: return@execute
                if (scrollEventObservationGate.isActive(observation)) {
                    recordScrollSignal(signal)
                }
            }
        }
    }

    private fun resolveScrollSignal(event: AccessibilityEvent): ScrollSignal? {
        val source = try {
            event.getSource(0)
        } catch (error: RuntimeException) {
            AndroidAgentLogger.warnThrottled("scroll_event_source") {
                "Agent accessibility action=resolve_scroll_event " +
                    "outcome=source_failed error=${error.javaClass.simpleName}"
            }
            null
        } ?: return null
        return ScrollSignal(
            sequence = 0L,
            packageName = event.packageName?.toString().orEmpty(),
            windowId = event.windowId,
            deltaX = event.scrollDeltaX,
            deltaY = event.scrollDeltaY,
            scrollX = event.scrollX,
            scrollY = event.scrollY,
            maxScrollX = event.maxScrollX,
            maxScrollY = event.maxScrollY,
            fromIndex = event.fromIndex,
            toIndex = event.toIndex,
            sourceUniqueId = source.uniqueId.orEmpty(),
            sourceViewId = source.viewIdResourceName.orEmpty(),
            sourceClassName = source.className?.toString().orEmpty(),
            sourceBounds = source.boundsInScreenRect(),
        )
    }

    private fun recordScrollSignal(signal: ScrollSignal) {
        scrollEventLock.lock()
        try {
            scrollEventSequence++
            recentScrollSignals.addLast(signal.copy(sequence = scrollEventSequence))
            while (recentScrollSignals.size > MAX_SCROLL_SIGNALS) {
                recentScrollSignals.removeFirst()
            }
            scrollEventArrived.signalAll()
        } finally {
            scrollEventLock.unlock()
        }
    }

    private fun bumpWindowContentGeneration(windowId: Int) {
        if (windowId >= 0) windowContentGenerations.advance(windowId)
    }

    private fun windowContentGeneration(windowId: Int): Long = windowContentGenerations.current(windowId)

    private fun <T> runAccessibilityQuery(block: () -> T): T? {
        if (instance !== this || Looper.myLooper() == Looper.getMainLooper()) return null
        val connectionToken = serviceToken
        return when (val result = queryExecutor.query(
            MAIN_SYNC_TIMEOUT_SECONDS * 1_000L,
            isActive = { instance === this && connectionToken == serviceToken },
            block = block,
        )) {
            is AccessibilityQueryExecutor.Result.Completed ->
                result.value.takeIf { instance === this && connectionToken == serviceToken && !Thread.currentThread().isInterrupted }
            is AccessibilityQueryExecutor.Result.Failed -> {
                AndroidAgentLogger.warnThrottled("accessibility_query") {
                    "Agent accessibility action=query outcome=failed error=${result.error.javaClass.simpleName}"
                }
                null
            }
            else -> null
        }
    }

    private fun currentScrollEventSequence(): Long {
        scrollEventLock.lock()
        return try {
            scrollEventSequence
        } finally {
            scrollEventLock.unlock()
        }
    }

    private fun awaitScrollSignal(
        afterSequence: Long,
        packageName: String,
        windowId: Int,
        targetIdentity: ScrollTargetIdentity,
        timeoutMillis: Long,
        allowDescendantMatch: Boolean = false,
        axis: ScrollAxis? = null,
    ): ScrollSignal? {
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        scrollEventLock.lock()
        try {
            while (true) {
                val signal = recentScrollSignals.firstOrNull { candidate ->
                    candidate.sequence > afterSequence &&
                        candidate.windowId == windowId &&
                        candidate.packageName == packageName &&
                        candidate.matchesTarget(
                            target = targetIdentity,
                            allowDescendantMatch = allowDescendantMatch,
                            axis = axis,
                        )
                }
                if (
                    signal != null
                ) {
                    return signal
                }
                val remaining = deadline - SystemClock.elapsedRealtime()
                if (remaining <= 0L) return null
                try {
                    scrollEventArrived.await(remaining, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return null
                }
            }
        } finally {
            scrollEventLock.unlock()
        }
    }

    fun clickNode(
        snapshot: NodeSnapshot,
        index: Int,
        onDispatch: ((Rect) -> Unit)? = null,
    ): NodeActionResult =
        withValidatedIndexedNode(snapshot, index) { indexed ->
            val node = indexed.node
            val actionable = indexed.clickTarget?.resolveFor(node)
            if (indexed.clickTarget != null && actionable == null) {
                NodeActionResult.failure(
                    "STALE_ACTION_TARGET",
                    "节点的可点击目标已经变化，请重新观察屏幕",
                )
            } else if (actionable != null) {
                val targetBounds = clippedNodeBounds(node, snapshot.displayId).takeUnless(Rect::isEmpty)
                    ?: clippedNodeBounds(actionable, snapshot.displayId)
                if (!targetBounds.isEmpty) onDispatch?.invoke(targetBounds)
                when (performNodeAction(actionable, AccessibilityNodeInfo.ACTION_CLICK, connectionToken = snapshot.serviceToken)) {
                    ActionDispatch.ACCEPTED -> NodeActionResult.success(method = "ACTION_CLICK")
                    ActionDispatch.REJECTED ->
                        NodeActionResult.failure("ACTION_FAILED", "目标节点拒绝点击动作")
                    ActionDispatch.NOT_DISPATCHED -> NodeActionResult.failure("SERVICE_TIMEOUT", "无障碍动作未派发，请重新观察屏幕")
                    ActionDispatch.OUTCOME_UNKNOWN -> NodeActionResult.outcomeUnknown()
                }
            } else {
                val bounds = clippedNodeBounds(node, snapshot.displayId)
                if (bounds.isEmpty) {
                    NodeActionResult.failure("INVALID_NODE_BOUNDS", "目标节点没有可点击区域")
                } else {
                    onDispatch?.invoke(bounds)
                    gestureTapOnConnection(
                        bounds.centerX().toFloat(), bounds.centerY().toFloat(), 50L, snapshot.displayId, snapshot.serviceToken,
                    )
                }
            }
        }

    fun longClickNode(
        snapshot: NodeSnapshot,
        index: Int,
        durationMs: Long,
        onDispatch: ((bounds: Rect, visualHoldMs: Int) -> Unit)? = null,
    ): NodeActionResult = withValidatedIndexedNode(snapshot, index) { indexed ->
        val node = indexed.node
        val actionable = indexed.longClickTarget?.resolveFor(node)
        if (indexed.longClickTarget != null && actionable == null) {
            NodeActionResult.failure(
                "STALE_ACTION_TARGET",
                "节点的可长按目标已经变化，请重新观察屏幕",
            )
        } else if (actionable != null) {
            val targetBounds = clippedNodeBounds(node, snapshot.displayId).takeUnless(Rect::isEmpty)
                ?: clippedNodeBounds(actionable, snapshot.displayId)
            if (!targetBounds.isEmpty) onDispatch?.invoke(targetBounds, NODE_LONG_PRESS_VISUAL_MS)
            when (performNodeAction(actionable, AccessibilityNodeInfo.ACTION_LONG_CLICK, connectionToken = snapshot.serviceToken)) {
                ActionDispatch.ACCEPTED -> NodeActionResult.success(method = "ACTION_LONG_CLICK")
                ActionDispatch.REJECTED ->
                    NodeActionResult.failure("ACTION_FAILED", "目标节点拒绝长按动作")
                ActionDispatch.NOT_DISPATCHED -> NodeActionResult.failure("SERVICE_TIMEOUT", "无障碍动作未派发，请重新观察屏幕")
                ActionDispatch.OUTCOME_UNKNOWN -> NodeActionResult.outcomeUnknown()
            }
        } else {
            val bounds = clippedNodeBounds(node, snapshot.displayId)
            if (bounds.isEmpty) {
                NodeActionResult.failure("INVALID_NODE_BOUNDS", "目标节点没有可长按区域")
            } else {
                val clampedMs = durationMs.coerceIn(300L, 3_000L)
                onDispatch?.invoke(bounds, clampedMs.toInt())
                gestureTapOnConnection(
                    bounds.centerX().toFloat(),
                    bounds.centerY().toFloat(),
                    durationMs = clampedMs,
                    displayId = snapshot.displayId,
                    connectionToken = snapshot.serviceToken,
                ).let { result ->
                    if (result.ok) result.copy(method = "GESTURE_LONG_PRESS") else result
                }
            }
        }
    }

    internal data class ScrollVisualHint(
        val startX: Int,
        val startY: Int,
        val endX: Int,
        val endY: Int,
        val durationMs: Int,
        val isNodeAction: Boolean,
    )

    internal fun scrollNode(
        snapshot: NodeSnapshot,
        index: Int,
        direction: ScrollDirection,
        amount: ScrollAmount = ScrollAmount.PAGE,
        onScrollDispatch: ((ScrollVisualHint) -> Unit)? = null,
    ): ScrollActionResult {
        val validation = runAccessibilityQuery {
            validateNode(snapshot, index, scope = NodeValidationScope.SCROLL_CONTAINER)
        }
            ?: return ScrollActionResult.failure(
                direction = direction,
                code = "SERVICE_TIMEOUT",
                message = "无障碍节点查询未完成",
                targetIndex = index,
            )
        val validationNode = when (validation) {
            is NodeValidation.Invalid -> return ScrollActionResult.failure(
                direction = direction,
                code = validation.result.code,
                message = validation.result.message,
                targetIndex = index,
            )
            is NodeValidation.Valid -> validation.indexedNode
        }
        val scrollable = validationNode.scrollTarget?.resolveFor(validationNode.node)
        if (validationNode.scrollTarget != null && scrollable == null) {
            return ScrollActionResult.failure(
                direction = direction,
                code = "STALE_ACTION_TARGET",
                message = "节点的滚动容器已经变化，请重新观察屏幕",
                targetIndex = index,
            )
        }
        scrollable ?: return ScrollActionResult.failure(
            direction = direction,
            code = "NOT_SCROLLABLE",
            message = "指定节点及其父节点不可滚动",
            targetIndex = index,
        )
        return executeScroll(
            scrollable,
            direction,
            targetIndex = index,
            amount = amount,
            displayId = snapshot.displayId,
            connectionToken = snapshot.serviceToken,
            onScrollDispatch = onScrollDispatch,
        )
    }

    internal fun scrollCurrent(
        direction: ScrollDirection,
        amount: ScrollAmount = ScrollAmount.PAGE,
        displayId: Int = android.view.Display.DEFAULT_DISPLAY,
        onScrollDispatch: ((ScrollVisualHint) -> Unit)? = null,
    ): ScrollActionResult {
        val connectionToken = serviceToken
        val target = runAccessibilityQuery {
            activeRootOnDisplay(displayId)?.let { root ->
                AccessibilityScrollHeuristics.findBestScrollableNode(
                    root = root,
                    direction = direction,
                    ensureActive = queryExecutor::ensureActive,
                    clippedBounds = { node -> clippedNodeBounds(node, displayId) },
                )
            }
        } ?: return ScrollActionResult.failure(
            direction = direction,
            code = "NO_ACTIVE_WINDOW",
            message = "当前活动窗口不可访问",
        )
        return executeScroll(
            target,
            direction,
            targetIndex = null,
            amount = amount,
            displayId = displayId,
            connectionToken = connectionToken,
            onScrollDispatch = onScrollDispatch,
        )
    }

    private fun executeScroll(
        target: AccessibilityNodeInfo,
        direction: ScrollDirection,
        targetIndex: Int?,
        amount: ScrollAmount,
        displayId: Int,
        connectionToken: Long,
        onScrollDispatch: ((ScrollVisualHint) -> Unit)? = null,
    ): ScrollActionResult = scrollActionLock.withLock {
        if (instance !== this || connectionToken != serviceToken) {
            return ScrollActionResult.failure(direction, "SERVICE_RECONNECTED", "无障碍连接已变化，请重新观察屏幕")
        }
        val startedAt = SystemClock.elapsedRealtime()
        val refreshed = runAccessibilityQuery { target.refresh() } == true
        if (!refreshed || !target.isVisibleToUser || !target.isEnabled) {
            return ScrollActionResult.failure(
                direction = direction,
                code = "STALE_NODE",
                message = "滚动目标已经失效，请重新观察屏幕",
                targetIndex = targetIndex,
            )
        }
        if (target.exposesOnlyOppositeAxis(direction)) {
            return ScrollActionResult.failure(
                direction = direction,
                code = "AXIS_MISMATCH",
                message = "目标只支持另一滚动轴；为避免误触侧滑，本次未执行任何动作",
                targetIndex = targetIndex,
                elapsedMs = SystemClock.elapsedRealtime() - startedAt,
            )
        }
        val packageName = target.packageName?.toString().orEmpty()
        val windowId = target.windowId
        val beforeAnchors = AccessibilityScrollHeuristics.scrollContentAnchors(target, queryExecutor::ensureActive)
        val targetIdentity = ScrollTargetIdentity.from(target)
        val beforeSequence = currentScrollEventSequence()
        // 节点滚动动作固定翻约一屏；小幅滚动只能用手势控制位移。
        val method = if (amount == ScrollAmount.PAGE) AccessibilityScrollHeuristics.chooseScrollMethod(target, direction) else null
        var methodName = method?.name.orEmpty()
        return withScrollEventObservation(packageName, windowId) {
            val nodeDispatch = method?.let { selected ->
                performNodeAction(target, selected.actionId, selected.args, connectionToken)
            }
            if (nodeDispatch == ActionDispatch.NOT_DISPATCHED) {
                return ScrollActionResult.failure(direction, "SERVICE_TIMEOUT", "滚动动作未派发，请重新观察屏幕")
            }
            if (nodeDispatch == ActionDispatch.OUTCOME_UNKNOWN) {
                return ScrollActionResult.failure(
                    direction = direction,
                    code = "ACTION_OUTCOME_UNKNOWN",
                    message = "滚动动作可能已提交，但系统未在时限内返回结果；请先重新观察，避免重复滚动",
                    method = methodName,
                    targetIndex = targetIndex,
                    elapsedMs = SystemClock.elapsedRealtime() - startedAt,
                )
            }
            var accepted = nodeDispatch == ActionDispatch.ACCEPTED
            if (accepted && onScrollDispatch != null) {
                val bounds = clippedNodeBounds(target, displayId)
                direction.gestureWithin(bounds, ScrollAmount.PAGE)?.let { visualGesture ->
                    // 节点动作翻页采用容器居中略收拢的轨迹，既直观又不贴到屏幕上下边缘。
                    val startX = (visualGesture.start.x * 0.85f + visualGesture.end.x * 0.15f).toInt()
                    val startY = (visualGesture.start.y * 0.85f + visualGesture.end.y * 0.15f).toInt()
                    val endX = (visualGesture.start.x * 0.15f + visualGesture.end.x * 0.85f).toInt()
                    val endY = (visualGesture.start.y * 0.15f + visualGesture.end.y * 0.85f).toInt()
                    onScrollDispatch(
                        ScrollVisualHint(
                            startX = startX,
                            startY = startY,
                            endX = endX,
                            endY = endY,
                            durationMs = NODE_SCROLL_VISUAL_MS,
                            isNodeAction = true,
                        ),
                    )
                }
            }

            if (!accepted) {
                val boundaryBeforeGesture = runAccessibilityQuery {
                    target.refresh() && AccessibilityScrollHeuristics.isAtScrollBoundary(target, direction)
                } == true
                if (boundaryBeforeGesture) {
                    return ScrollActionResult.boundary(
                        direction = direction,
                        method = methodName,
                        targetIndex = targetIndex,
                        elapsedMs = SystemClock.elapsedRealtime() - startedAt,
                    )
                }
                val bounds = scrollSafeBounds(target, displayId)
                val gesture = direction.gestureWithin(bounds, amount)
                    ?: return ScrollActionResult.failure(
                        direction = direction,
                        code = "INVALID_NODE_BOUNDS",
                        message = "滚动目标没有足够的可用区域",
                        targetIndex = targetIndex,
                    )
                methodName = "GESTURE_SWIPE"
                onScrollDispatch?.invoke(
                    ScrollVisualHint(
                        startX = gesture.start.x,
                        startY = gesture.start.y,
                        endX = gesture.end.x,
                        endY = gesture.end.y,
                        durationMs = SCROLL_GESTURE_DURATION_MS.toInt(),
                        isNodeAction = false,
                    ),
                )
                val gestureResult = gestureSwipeOnConnection(
                    gesture.start.x.toFloat(),
                    gesture.start.y.toFloat(),
                    gesture.end.x.toFloat(),
                    gesture.end.y.toFloat(),
                    SCROLL_GESTURE_DURATION_MS,
                    displayId = displayId,
                    connectionToken = connectionToken,
                )
                if (!gestureResult.ok) {
                    return ScrollActionResult.failure(
                        direction = direction,
                        code = gestureResult.code,
                        message = gestureResult.message,
                        method = methodName,
                        targetIndex = targetIndex,
                        elapsedMs = SystemClock.elapsedRealtime() - startedAt,
                    )
                }
                accepted = true
            }
            if (!accepted) {
                val boundary = runAccessibilityQuery {
                    target.refresh() && AccessibilityScrollHeuristics.isAtScrollBoundary(target, direction)
                } == true
                if (boundary) {
                    return ScrollActionResult.boundary(
                        direction = direction,
                        method = methodName,
                        targetIndex = targetIndex,
                        elapsedMs = SystemClock.elapsedRealtime() - startedAt,
                    )
                }
                return ScrollActionResult.failure(
                    direction = direction,
                    code = "ACTION_FAILED",
                    message = "系统拒绝滚动动作",
                    method = methodName,
                    targetIndex = targetIndex,
                    elapsedMs = SystemClock.elapsedRealtime() - startedAt,
                )
            }

            val signal = awaitScrollSignal(
                afterSequence = beforeSequence,
                packageName = packageName,
                windowId = windowId,
                targetIdentity = targetIdentity,
                timeoutMillis = SCROLL_VERIFY_TIMEOUT_MS,
                allowDescendantMatch = methodName == "GESTURE_SWIPE",
                axis = direction.axis,
            )
            val afterAnchors = runAccessibilityQuery {
                if (target.refresh()) AccessibilityScrollHeuristics.scrollContentAnchors(target, queryExecutor::ensureActive) else emptyList()
            }.orEmpty()
            val eventDelta = signal?.axisDelta(direction.axis)?.takeIf { delta -> delta != 0 }
            val anchorDelta = AccessibilityScrollHeuristics.inferScrollAnchorDelta(beforeAnchors, afterAnchors, direction)
            val (delta, movementSource) = ScrollEvidenceContract.resolveMovement(
                direction = direction,
                eventDelta = eventDelta,
                anchorDelta = anchorDelta,
            )
            val contentChanged = if (delta == null) {
                AccessibilityScrollHeuristics.hasSubstantialContentTurnover(beforeAnchors, afterAnchors)
            } else {
                false
            }
            val boundary = runAccessibilityQuery {
                target.refresh() && AccessibilityScrollHeuristics.isAtScrollBoundary(target, direction, signal)
            } == true
            val evidence = ScrollEvidenceContract.classify(
                direction = direction,
                delta = delta,
                movementSource = movementSource,
                atBoundary = boundary,
                contentChanged = contentChanged,
            )
            if (evidence == ScrollEvidence.DIRECTION_MISMATCH) {
                return ScrollActionResult.failure(
                    direction = direction,
                    code = "DIRECTION_MISMATCH",
                    message = "界面向请求方向的反方向移动",
                    method = methodName,
                    targetIndex = targetIndex,
                    deltaX = delta.takeIf { direction.axis == ScrollAxis.HORIZONTAL },
                    deltaY = delta.takeIf { direction.axis == ScrollAxis.VERTICAL },
                    elapsedMs = SystemClock.elapsedRealtime() - startedAt,
                )
            }
            val elapsedMs = SystemClock.elapsedRealtime() - startedAt
            if (
                evidence == ScrollEvidence.MOVED_BY_EVENT ||
                evidence == ScrollEvidence.MOVED_BY_ANCHOR_MOTION ||
                evidence == ScrollEvidence.MOVED_BY_CONTENT_CHANGE
            ) {
                return ScrollActionResult(
                    ok = true,
                    direction = direction,
                    moved = true,
                    atBoundary = boundary,
                    method = methodName,
                    deltaX = delta.takeIf { direction.axis == ScrollAxis.HORIZONTAL },
                    deltaY = delta.takeIf { direction.axis == ScrollAxis.VERTICAL },
                    verifiedBy = when (evidence) {
                        ScrollEvidence.MOVED_BY_EVENT -> "scroll_event"
                        ScrollEvidence.MOVED_BY_ANCHOR_MOTION -> "anchor_motion"
                        else -> "content_change"
                    },
                    elapsedMs = elapsedMs,
                    targetIndex = targetIndex,
                )
            }
            if (evidence == ScrollEvidence.AT_BOUNDARY) {
                return ScrollActionResult.boundary(
                    direction = direction,
                    method = methodName,
                    targetIndex = targetIndex,
                    elapsedMs = elapsedMs,
                )
            }
            return ScrollActionResult.failure(
                direction = direction,
                code = "ACTION_OUTCOME_UNKNOWN",
                message = "滚动动作已经发出，但无法确认内容位移；请先重新观察，禁止直接重试",
                method = methodName,
                targetIndex = targetIndex,
                deltaX = delta.takeIf { direction.axis == ScrollAxis.HORIZONTAL },
                deltaY = delta.takeIf { direction.axis == ScrollAxis.VERTICAL },
                elapsedMs = elapsedMs,
            )
        }
    }

    private inline fun <T> withScrollEventObservation(
        packageName: String,
        windowId: Int,
        block: () -> T,
    ): T {
        val observation = scrollEventObservationGate.begin(
            packageName = packageName,
            windowId = windowId,
            validForMillis = SCROLL_EVENT_OBSERVATION_TIMEOUT_MS,
        )
        return try {
            block()
        } finally {
            scrollEventObservationGate.end(observation)
        }
    }

    private sealed interface TextInsertionPreparation {
        data class Ready(
            val node: AccessibilityNodeInfo,
            val text: String,
            val cursor: Int,
            val connectionToken: Long,
        ) : TextInsertionPreparation
        data class Rejected(val result: NodeActionResult) : TextInsertionPreparation
    }

    private fun prepareTextInsertion(text: String, displayId: Int): TextInsertionPreparation {
        val connectionToken = serviceToken
        return runAccessibilityQuery {
            val node = findFocusedEditableNode(displayId)
                ?: return@runAccessibilityQuery TextInsertionPreparation.Rejected(
                    NodeActionResult.failure("NO_FOCUSED_EDITABLE", "没有获得输入焦点的可编辑节点"),
                )
            node.incrementalTextValidationError()?.let { error ->
                return@runAccessibilityQuery TextInsertionPreparation.Rejected(error)
            }
            val plan = TextEditPlanner.insertAtSelection(
                currentText = node.realText(),
                insertedText = text,
                selectionStart = node.textSelectionStart,
                selectionEnd = node.textSelectionEnd,
            ) ?: return@runAccessibilityQuery TextInsertionPreparation.Rejected(
                NodeActionResult.failure("TEXT_SELECTION_UNAVAILABLE", "当前输入框未提供可靠光标或选区；请用 replace_text 提供完整值"),
            )
            TextInsertionPreparation.Ready(node, plan.text, plan.cursor, connectionToken)
        } ?: TextInsertionPreparation.Rejected(
            NodeActionResult.failure("SERVICE_TIMEOUT", "无障碍查询未完成，本次未修改文本"),
        )
    }

    fun inputTextFocused(
        text: String,
        displayId: Int = android.view.Display.DEFAULT_DISPLAY,
    ): NodeActionResult = when (val preparation = prepareTextInsertion(text, displayId)) {
        is TextInsertionPreparation.Rejected -> preparation.result
        is TextInsertionPreparation.Ready ->
            setNodeText(preparation.node, preparation.text, preparation.cursor, preparation.connectionToken, displayId)
    }

    fun setTextNode(
        snapshot: NodeSnapshot?,
        index: Int?,
        text: String,
        displayId: Int = android.view.Display.DEFAULT_DISPLAY,
    ): NodeActionResult {
        if (index != null) {
            val requiredSnapshot = snapshot
                ?: return NodeActionResult.failure("NO_OBSERVATION", "指定 index 需要有效观察快照")
            return withValidatedNode(requiredSnapshot, index, scope = NodeValidationScope.EDITABLE_TARGET) { node ->
                if (!node.isEditable) {
                    NodeActionResult.failure("NOT_EDITABLE", "指定节点不可编辑")
                } else {
                    setNodeText(node, text, text.length, requiredSnapshot.serviceToken, requiredSnapshot.displayId)
                }
            }
        }
        val connectionToken = serviceToken
        val targetDisplayId = snapshot?.displayId ?: displayId
        val node = runAccessibilityQuery { findFocusedEditableNode(targetDisplayId) }
            ?: return NodeActionResult.failure("NO_FOCUSED_EDITABLE", "没有获得输入焦点的可编辑节点")
        return setNodeText(node, text, text.length, connectionToken, targetDisplayId)
    }

    /** 优先直接按选区写入，只有目标拒绝 SET_TEXT 时才回退系统粘贴。 */
    fun pasteText(
        text: String,
        displayId: Int = android.view.Display.DEFAULT_DISPLAY,
    ): NodeActionResult {
        val preparation = prepareTextInsertion(text, displayId)
        if (preparation is TextInsertionPreparation.Rejected) return preparation.result
        preparation as TextInsertionPreparation.Ready
        val node = preparation.node
        val directResult = setNodeText(node, preparation.text, preparation.cursor, preparation.connectionToken, displayId)
        if (directResult.ok) return directResult.copy(method = "ACTION_SET_TEXT_PASTE")
        if (directResult.code != "ACTION_FAILED") return directResult
        val dispatched = when (val result = callOnMainSync(preparation.connectionToken) {
            pasteWithTemporaryClipboard(node, text)
        }) {
            is MainThreadCallResult.Completed -> result.value ?: NodeActionResult.outcomeUnknown()
            MainThreadCallResult.NOT_STARTED ->
                NodeActionResult.failure("SERVICE_TIMEOUT", "无障碍动作未派发，请重新观察屏幕")
            MainThreadCallResult.OUTCOME_UNKNOWN -> NodeActionResult.outcomeUnknown().copy(clipboardWritten = true)
        }
        if (!dispatched.ok) return dispatched
        val verified = runAccessibilityQuery { node.refresh() && node.realText() == preparation.text } == true
        return if (verified) dispatched.copy(verified = true)
        else NodeActionResult.outcomeUnknown().copy(clipboardWritten = dispatched.clipboardWritten)
    }

    private fun pasteWithTemporaryClipboard(node: AccessibilityNodeInfo, text: String): NodeActionResult {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val originalClip = runCatching { clipboard.primaryClip }.getOrNull()
        val temporaryLabel = "$CLIP_LABEL:${CLIP_IDS.incrementAndGet()}"
        val temporaryClip = ClipData.newPlainText(temporaryLabel, text).apply {
            description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        val copied = runCatching { clipboard.setPrimaryClip(temporaryClip) }.isSuccess
        if (!copied) return NodeActionResult.failure("CLIPBOARD_WRITE_FAILED", "写入剪贴板失败")
        var restored = false
        val result = try {
            if (node.performAction(AccessibilityNodeInfo.ACTION_PASTE)) {
                NodeActionResult.success(method = "ACTION_PASTE")
            } else {
                NodeActionResult.failure("ACTION_FAILED", "输入节点拒绝粘贴动作")
            }
        } catch (_: Throwable) {
            NodeActionResult.outcomeUnknown()
        } finally {
            // 调用方超时不代表 ACTION_PASTE 已返回；还原必须留在已启动动作内，避免目标读到旧剪贴板。
            restored = restoreClipboardIfStillOwned(clipboard, temporaryLabel, originalClip)
        }
        return (if (restored) result else NodeActionResult.outcomeUnknown()).copy(clipboardWritten = true)
    }

    private fun restoreClipboardIfStillOwned(
        clipboard: ClipboardManager,
        temporaryLabel: String,
        originalClip: ClipData?,
    ): Boolean {
        val currentClip = runCatching { clipboard.primaryClip }.getOrNull()
            ?: return false
        if (currentClip.description.label?.toString() != temporaryLabel) {
            // 用户或其他应用已经写入新内容，不能用旧快照覆盖它。
            return true
        }
        return runCatching {
            if (originalClip != null) {
                clipboard.setPrimaryClip(originalClip)
            } else {
                clipboard.clearPrimaryClip()
            }
        }.isSuccess
    }

    fun imeEnter(
        displayId: Int = android.view.Display.DEFAULT_DISPLAY,
    ): NodeActionResult {
        val connectionToken = serviceToken
        val node = runAccessibilityQuery { findFocusedEditableNode(displayId) }
            ?: return NodeActionResult.failure("NO_FOCUSED_EDITABLE", "没有获得输入焦点的可编辑节点")
        return when (performNodeAction(node, AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id, connectionToken = connectionToken)) {
            ActionDispatch.ACCEPTED -> NodeActionResult.success(method = "ACTION_IME_ENTER")
            ActionDispatch.REJECTED -> NodeActionResult.failure("ACTION_FAILED", "输入节点拒绝回车动作")
            ActionDispatch.NOT_DISPATCHED -> NodeActionResult.failure("SERVICE_TIMEOUT", "无障碍动作未派发，请重新观察屏幕")
            ActionDispatch.OUTCOME_UNKNOWN -> NodeActionResult.outcomeUnknown()
        }
    }

    fun gestureTap(
        x: Float,
        y: Float,
        durationMs: Long = 50,
        displayId: Int = android.view.Display.DEFAULT_DISPLAY,
    ): NodeActionResult = gestureTapOnConnection(x, y, durationMs, displayId, serviceToken)

    private fun gestureTapOnConnection(
        x: Float,
        y: Float,
        durationMs: Long,
        displayId: Int,
        connectionToken: Long,
    ): NodeActionResult =
        dispatchGestureResult(
            Path().apply {
                moveTo(x, y)
                lineTo(x, y)
            },
            durationMs.coerceIn(1, 3_000),
            successMethod = "GESTURE_TAP",
            displayId = displayId,
            connectionToken = connectionToken,
        )

    fun gestureSwipe(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        durationMs: Long,
        displayId: Int = android.view.Display.DEFAULT_DISPLAY,
    ): NodeActionResult = gestureSwipeOnConnection(x1, y1, x2, y2, durationMs, displayId, serviceToken)

    private fun gestureSwipeOnConnection(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        durationMs: Long,
        displayId: Int,
        connectionToken: Long,
    ): NodeActionResult =
        dispatchGestureResult(
            Path().apply {
                moveTo(x1, y1)
                lineTo(x2, y2)
            },
            durationMs.coerceIn(100, 3_000),
            successMethod = "GESTURE_SWIPE",
            displayId = displayId,
            connectionToken = connectionToken,
        )

    fun globalActionResult(name: String): NodeActionResult {
        val action = when (name.uppercase()) {
            "BACK" -> GLOBAL_ACTION_BACK
            "HOME" -> GLOBAL_ACTION_HOME
            "RECENTS" -> GLOBAL_ACTION_RECENTS
            "NOTIFICATIONS" -> GLOBAL_ACTION_NOTIFICATIONS
            "QUICK_SETTINGS" -> GLOBAL_ACTION_QUICK_SETTINGS
            else -> return NodeActionResult.failure("INVALID_ARGUMENT", "不支持的系统动作")
        }
        return runNodeActionOnMainSync {
            if (performGlobalAction(action)) {
                NodeActionResult.success(method = "GLOBAL_ACTION_${name.uppercase()}")
            } else {
                NodeActionResult.failure("ACTION_FAILED", "系统拒绝全局动作")
            }
        }
    }

    fun globalAction(name: String): Boolean = globalActionResult(name).ok

    fun copyToClipboard(text: String): NodeActionResult =
        runNodeActionOnMainSync {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText(CLIP_LABEL, text))
            NodeActionResult.success(method = "CLIPBOARD_SET")
        }

    fun readClipboard(): ClipboardReadResult = runOnMainSync {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = runCatching { clipboard.primaryClip }.getOrNull()
            ?: return@runOnMainSync ClipboardReadResult.failure()
        if (clip.itemCount <= 0) return@runOnMainSync ClipboardReadResult.failure()
        ClipboardReadResult(
            ok = true,
            text = clip.getItemAt(0).coerceToText(this)?.toString().orEmpty(),
        )
    } ?: ClipboardReadResult.failure(code = "SERVICE_TIMEOUT")

    fun statusJson(): JSONObject =
        JSONObject()
            .put("available", true)
            .put("package", currentPackageName().orEmpty())

    /**
     * 截取指定 displayId 的完整画面（用于虚拟屏的无障碍截图回退）。
     * 虚拟屏本身不挂载 Eta 系统浮层，无需逐窗口排除。
     */
    fun captureDisplayScreenshot(displayId: Int): ScreenshotCaptureResult =
        screenshotCapturer.captureDisplayScreenshot(displayId)

    /**
     * 截取当前屏幕，排除 TYPE_ACCESSIBILITY_OVERLAY 浮层（glow/orb/bubble/resultCard/GestureIndicator）。
     */
    fun captureScreenshotExcludingOverlays(
        excludedPackages: Set<String> = emptySet(),
        onWindowsSubmitted: (() -> Unit)? = null,
    ): ScreenshotCaptureResult =
        screenshotCapturer.captureScreenshotExcludingOverlays(excludedPackages, onWindowsSubmitted)

    private fun setNodeText(
        node: AccessibilityNodeInfo,
        text: String,
        cursor: Int,
        connectionToken: Long,
        displayId: Int = android.view.Display.DEFAULT_DISPLAY,
    ): NodeActionResult {
        val setTextArgs = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        when (performNodeAction(node, AccessibilityNodeInfo.ACTION_SET_TEXT, setTextArgs, connectionToken)) {
            ActionDispatch.REJECTED -> return NodeActionResult.failure("ACTION_FAILED", "输入节点拒绝文本修改动作")
            ActionDispatch.NOT_DISPATCHED -> return NodeActionResult.failure("SERVICE_TIMEOUT", "无障碍动作未派发，请重新观察屏幕")
            ActionDispatch.OUTCOME_UNKNOWN -> {
                AndroidAgentLogger.debug {
                    "Agent accessibility action=set_text outcome=unknown stage=dispatch expected_len=${text.length}"
                }
                return NodeActionResult.outcomeUnknown()
            }
            ActionDispatch.ACCEPTED -> Unit
        }
        val safeCursor = cursor.coerceIn(0, text.length)
        val selectionArgs = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, safeCursor)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, safeCursor)
        }
        val verifiedNode = if (node.isPassword) {
            node.takeIf { runAccessibilityQuery { it.refresh() } == true }
        } else {
            verifyTextApplied(node, text, displayId) ?: run {
                val refreshed = runAccessibilityQuery { node.refresh() } == true
                AndroidAgentLogger.debug {
                    "Agent accessibility action=set_text outcome=unknown stage=verify " +
                        "refreshed=$refreshed showing_hint=${node.isShowingHintText} " +
                        "raw_len=${node.text?.length ?: 0} desc_len=${node.contentDescription?.length ?: 0} " +
                        "expected_len=${text.length}"
                }
                return NodeActionResult.outcomeUnknown()
            }
        }
        val selectionRestored = verifiedNode != null && performNodeAction(
            verifiedNode,
            AccessibilityNodeInfo.ACTION_SET_SELECTION,
            selectionArgs,
            connectionToken,
        ) == ActionDispatch.ACCEPTED
        return NodeActionResult.success(
            method = if (selectionRestored) {
                "ACTION_SET_TEXT_AND_SELECTION"
            } else {
                "ACTION_SET_TEXT"
            },
            verified = !node.isPassword,
        )
    }

    /**
     * 部分自定义搜索框收到 ACTION_SET_TEXT 后异步刷新无障碍缓存或重建输入节点；
     * 立即读回未命中时做短间隔退避重试，并允许回查当前聚焦的可编辑节点，避免误报 ACTION_OUTCOME_UNKNOWN。
     */
    private fun verifyTextApplied(
        originalNode: AccessibilityNodeInfo,
        expectedText: String,
        displayId: Int,
    ): AccessibilityNodeInfo? {
        fun probe(): AccessibilityNodeInfo? = runAccessibilityQuery {
            if (originalNode.refresh() && originalNode.matchesAppliedText(expectedText)) {
                return@runAccessibilityQuery originalNode
            }
            val focused = findFocusedEditableNode(displayId)
            if (focused != null && focused.matchesAppliedText(expectedText)) {
                return@runAccessibilityQuery focused
            }
            if (expectedText.isNotEmpty()) {
                findVisibleEditableMatchingText(displayId, expectedText)?.let {
                    return@runAccessibilityQuery it
                }
            }
            null
        }

        probe()?.let { return it }
        for (delayMs in TEXT_VERIFY_RETRY_DELAYS_MS) {
            if (Thread.currentThread().isInterrupted) return null
            try {
                Thread.sleep(delayMs)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return null
            }
            probe()?.let { return it }
        }
        return null
    }

    private fun findVisibleEditableMatchingText(
        displayId: Int,
        expectedText: String,
    ): AccessibilityNodeInfo? {
        val windows = candidateWindowsOnDisplay(displayId)
        for (window in windows) {
            queryExecutor.ensureActive()
            val root = window.root ?: continue
            val matched = AccessibilityNodeTreeCollector.findNode(root, queryExecutor::ensureActive) { node ->
                node.isUsableInputTarget() && node.matchesAppliedText(expectedText)
            }
            if (matched != null) return matched
        }
        return null
    }

    private fun findFocusedEditableNode(
        displayId: Int = android.view.Display.DEFAULT_DISPLAY,
    ): AccessibilityNodeInfo? {
        val windows = candidateWindowsOnDisplay(displayId)
        for (window in windows) {
            queryExecutor.ensureActive()
            val root = window.root ?: continue
            val inputFocus = runCatching {
                root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            }.getOrNull()
            if (inputFocus?.isUsableInputTarget() == true) return inputFocus
            val focusedChild = AccessibilityNodeTreeCollector.findNode(root, queryExecutor::ensureActive) { node ->
                node.isFocused && node.isUsableInputTarget()
            }
            if (focusedChild != null) return focusedChild
        }
        return null
    }

    private fun clippedNodeBounds(
        node: AccessibilityNodeInfo,
        displayId: Int = android.view.Display.DEFAULT_DISPLAY,
    ): Rect {
        val bounds = node.boundsInScreenRect()
        val size = displaySize(displayId)
        if (size != null) {
            if (!bounds.intersect(0, 0, size.first, size.second)) bounds.setEmpty()
        }
        return bounds
    }

    /**
     * 滚动手势避开屏幕左右系统侧滑返回热区与上下导航/状态栏热区，避免触发意外返回或回桌面。
     */
    private fun scrollSafeBounds(
        node: AccessibilityNodeInfo,
        displayId: Int = android.view.Display.DEFAULT_DISPLAY,
    ): Rect {
        val bounds = clippedNodeBounds(node, displayId)
        if (bounds.isEmpty) return bounds
        val size = displaySize(displayId) ?: return bounds
        val safeMarginX = minOf(72, (size.first * 0.06f).toInt())
        val safeMarginY = minOf(96, (size.second * 0.05f).toInt())
        val inset = Rect(
            maxOf(bounds.left, safeMarginX),
            maxOf(bounds.top, safeMarginY),
            minOf(bounds.right, size.first - safeMarginX),
            minOf(bounds.bottom, size.second - safeMarginY),
        )
        return if (inset.width() >= 40 && inset.height() >= 40) inset else bounds
    }

    private fun withValidatedNode(
        snapshot: NodeSnapshot,
        index: Int,
        scope: NodeValidationScope = NodeValidationScope.DEFAULT,
        block: (AccessibilityNodeInfo) -> NodeActionResult,
    ): NodeActionResult = withValidatedIndexedNode(snapshot, index, scope) { indexed ->
        block(indexed.node)
    }

    private fun withValidatedIndexedNode(
        snapshot: NodeSnapshot,
        index: Int,
        scope: NodeValidationScope = NodeValidationScope.DEFAULT,
        block: (IndexedNode) -> NodeActionResult,
    ): NodeActionResult {
        val validation = runAccessibilityQuery { validateNode(snapshot, index, scope) }
            ?: return NodeActionResult.failure("SERVICE_TIMEOUT", "无障碍节点查询未完成")
        return when (validation) {
            is NodeValidation.Invalid -> validation.result
            is NodeValidation.Valid -> block(validation.indexedNode)
        }
    }

    private fun validateNode(
        snapshot: NodeSnapshot,
        index: Int,
        scope: NodeValidationScope = NodeValidationScope.DEFAULT,
    ): NodeValidation {
        if (snapshot.serviceToken != serviceToken) {
            return NodeValidation.Invalid(
                NodeActionResult.failure("SERVICE_RECONNECTED", "无障碍服务已重连，请重新观察屏幕"),
            )
        }
        val indexed = snapshot.indexedNodes.firstOrNull { it.index == index }
            ?: return NodeValidation.Invalid(
                NodeActionResult.failure("INVALID_NODE_INDEX", "观察快照中不存在节点 index=$index"),
            )
        val activeRoot = activeRootOnDisplay(snapshot.displayId)
            ?: return NodeValidation.Invalid(
                NodeActionResult.failure("STALE_WINDOW", "当前活动窗口不可访问，请重新观察屏幕"),
            )
        val activePackage = activeRoot.packageName?.toString().orEmpty()
        if (activeRoot.windowId != snapshot.windowId || activePackage != snapshot.packageName) {
            return NodeValidation.Invalid(
                NodeActionResult.failure("STALE_WINDOW", "活动窗口已经变化，请重新观察屏幕"),
            )
        }
        val node = indexed.node
        queryExecutor.ensureActive()
        if (!runCatching { node.refresh() }.getOrDefault(false)) {
            return NodeValidation.Invalid(
                NodeActionResult.failure("STALE_NODE", "目标节点已经失效，请重新观察屏幕"),
            )
        }
        if (!indexed.identityMatches(node, queryExecutor::ensureActive)) {
            return NodeValidation.Invalid(
                NodeActionResult.failure("IDENTITY_CHANGED", "目标节点内容或身份已经变化，请重新观察屏幕"),
            )
        }
        if (!node.isVisibleToUser || !node.isEnabled) {
            return NodeValidation.Invalid(
                NodeActionResult.failure("NODE_NOT_ACTIONABLE", "目标节点当前不可见或不可用"),
            )
        }
        // 动态页面（热搜/推荐流/点赞刷新/光标闪烁）会持续推进同窗口的 contentGeneration；
        // 当节点本身已通过 refresh、身份完全匹配且可见可用时，滚动容器、可编辑输入框、唯一强身份，
        // 或有语义且屏幕位置未发生漂移的静态控件可直接放行，避免截断快照下误报 STALE_CONTENT。
        val bypassContentGeneration = when (scope) {
            NodeValidationScope.DEFAULT -> indexed.isAnchoredInPlace(node)
            NodeValidationScope.SCROLL_CONTAINER -> indexed.scrollTarget != null
            NodeValidationScope.EDITABLE_TARGET -> indexed.editable
        }
        if (
            !bypassContentGeneration &&
            windowContentGeneration(snapshot.windowId) != snapshot.contentGeneration &&
            !snapshot.hasUnambiguousIdentity(indexed)
        ) {
            return NodeValidation.Invalid(
                NodeActionResult.failure("STALE_CONTENT", "窗口内容已经变化，请重新观察屏幕"),
            )
        }
        return NodeValidation.Valid(indexed)
    }

    private fun performNodeAction(
        node: AccessibilityNodeInfo,
        action: Int,
        args: Bundle? = null,
        connectionToken: Long = serviceToken,
    ): ActionDispatch =
        when (val result = callOnMainSync(connectionToken) {
            if (args == null) node.performAction(action) else node.performAction(action, args)
        }) {
            is MainThreadCallResult.Completed -> {
                if (result.value == true) ActionDispatch.ACCEPTED else ActionDispatch.REJECTED
            }
            MainThreadCallResult.NOT_STARTED -> ActionDispatch.NOT_DISPATCHED
            MainThreadCallResult.OUTCOME_UNKNOWN -> ActionDispatch.OUTCOME_UNKNOWN
        }

    private fun dispatchGestureResult(
        path: Path,
        durationMs: Long,
        successMethod: String,
        displayId: Int = android.view.Display.DEFAULT_DISPLAY,
        connectionToken: Long = serviceToken,
    ): NodeActionResult {
        if (instance !== this || connectionToken != serviceToken || Thread.currentThread().isInterrupted) {
            return NodeActionResult.failure("SERVICE_RECONNECTED", "无障碍连接已失效，手势未执行")
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return NodeActionResult.failure(
                "GESTURE_NOT_DISPATCHED",
                "不能在无障碍主线程同步等待手势",
            )
        }
        val latch = CountDownLatch(1)
        val gate = MainThreadCallGate()
        val outcome = java.util.concurrent.atomic.AtomicReference<GestureDispatch>()
        val posted = mainHandler.post {
            if (!gate.tryStart()) {
                latch.countDown()
                return@post
            }
            if (instance !== this || connectionToken != serviceToken) {
                outcome.set(GestureDispatch.NOT_DISPATCHED)
                gate.finish()
                latch.countDown()
                return@post
            }
            val gesture = runCatching {
                GestureDescription.Builder().apply {
                    if (displayId != android.view.Display.DEFAULT_DISPLAY) {
                        setDisplayId(displayId)
                    }
                    addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
                }.build()
            }.getOrElse {
                outcome.set(GestureDispatch.NOT_DISPATCHED)
                gate.finish()
                latch.countDown()
                return@post
            }
            val dispatched = try {
                dispatchGesture(
                    gesture,
                    object : GestureResultCallback() {
                        override fun onCompleted(gestureDescription: GestureDescription?) {
                            outcome.set(GestureDispatch.COMPLETED)
                            gate.finish()
                            latch.countDown()
                        }

                        override fun onCancelled(gestureDescription: GestureDescription?) {
                            outcome.set(GestureDispatch.CANCELLED)
                            gate.finish()
                            latch.countDown()
                        }
                    },
                    GESTURE_CALLBACK_HANDLER,
                )
            } catch (_: Throwable) {
                // Binder 事务可能已经送达；异常不能证明手势未执行，禁止 Root 重放。
                outcome.set(GestureDispatch.OUTCOME_UNKNOWN)
                gate.finish()
                latch.countDown()
                return@post
            }
            if (!dispatched) {
                outcome.set(GestureDispatch.NOT_DISPATCHED)
                gate.finish()
                latch.countDown()
            }
        }
        if (!posted) {
            return NodeActionResult.failure("GESTURE_NOT_DISPATCHED", "无障碍主线程拒绝手势任务")
        }
        val finishedInTime = try {
            latch.await(durationMs + GESTURE_CALLBACK_GRACE_MS, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        if (!finishedInTime) {
            if (gate.cancelIfPending()) {
                return NodeActionResult.failure(
                    "GESTURE_NOT_DISPATCHED",
                    "无障碍主线程繁忙，手势已在执行前取消",
                )
            }
            return NodeActionResult.outcomeUnknown()
        }
        return when (outcome.get()) {
            GestureDispatch.COMPLETED -> NodeActionResult.success(successMethod)
            GestureDispatch.CANCELLED -> NodeActionResult.outcomeUnknown()
            GestureDispatch.OUTCOME_UNKNOWN -> NodeActionResult.outcomeUnknown()
            GestureDispatch.NOT_DISPATCHED,
            null -> NodeActionResult.failure("GESTURE_NOT_DISPATCHED", "系统拒绝手势任务")
        }
    }

    private fun runNodeActionOnMainSync(block: () -> NodeActionResult): NodeActionResult =
        when (val result = callOnMainSync(block = block)) {
            is MainThreadCallResult.Completed -> result.value
                ?: NodeActionResult.failure("ACTION_FAILED", "无障碍动作执行异常")
            MainThreadCallResult.NOT_STARTED ->
                NodeActionResult.failure("SERVICE_TIMEOUT", "无障碍服务主线程无响应，动作未执行")
            MainThreadCallResult.OUTCOME_UNKNOWN -> NodeActionResult.outcomeUnknown()
        }

    private fun <T> runOnMainSync(block: () -> T): T? =
        when (val result = callOnMainSync(block = block)) {
            is MainThreadCallResult.Completed -> result.value
            MainThreadCallResult.NOT_STARTED,
            MainThreadCallResult.OUTCOME_UNKNOWN -> null
        }

    private fun <T> callOnMainSync(
        connectionToken: Long = serviceToken,
        block: () -> T,
    ): MainThreadCallResult<T> {
        if (instance !== this || connectionToken != serviceToken || Thread.currentThread().isInterrupted) {
            return MainThreadCallResult.NOT_STARTED
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return try {
                MainThreadCallResult.Completed(block())
            } catch (_: Throwable) {
                // 框架调用抛错时无法证明副作用没有发生，禁止调用方回退重放。
                MainThreadCallResult.OUTCOME_UNKNOWN
            }
        }
        val latch = CountDownLatch(1)
        val gate = MainThreadCallGate()
        var value: T? = null
        var failed = false
        var invalidated = false
        val posted = mainHandler.post {
            if (gate.tryStart()) {
                try {
                    if (instance === this && connectionToken == serviceToken) value = block()
                    else invalidated = true
                } catch (_: Throwable) {
                    failed = true
                } finally {
                    gate.finish()
                }
            }
            latch.countDown()
        }
        if (!posted) return MainThreadCallResult.NOT_STARTED
        val completed = try {
            latch.await(MAIN_SYNC_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        if (!completed) {
            if (gate.cancelIfPending()) return MainThreadCallResult.NOT_STARTED
            // 已开始的副作用不得由调用方回退重做；返回未知结果，让模型先重新观察。
            return MainThreadCallResult.OUTCOME_UNKNOWN
        }
        if (invalidated) return MainThreadCallResult.NOT_STARTED
        if (failed) return MainThreadCallResult.OUTCOME_UNKNOWN
        return MainThreadCallResult.Completed(value)
    }

    data class NodeActionResult(
        val ok: Boolean,
        val code: String = "",
        val message: String = "",
        val method: String = "",
        val clipboardWritten: Boolean = false,
        val verified: Boolean? = null,
    ) {
        companion object {
            fun success(method: String, verified: Boolean? = null): NodeActionResult =
                NodeActionResult(ok = true, method = method, verified = verified)

            fun failure(code: String, message: String): NodeActionResult =
                NodeActionResult(ok = false, code = code, message = message)

            fun outcomeUnknown(): NodeActionResult = failure(
                code = "ACTION_OUTCOME_UNKNOWN",
                message = "动作可能已执行，但系统未在时限内返回结果；请先重新观察，避免重复操作",
            )
        }
    }

    private enum class ActionDispatch {
        NOT_DISPATCHED,
        ACCEPTED,
        REJECTED,
        OUTCOME_UNKNOWN,
    }

    private enum class GestureDispatch {
        COMPLETED,
        CANCELLED,
        NOT_DISPATCHED,
        OUTCOME_UNKNOWN,
    }

    private sealed interface MainThreadCallResult<out T> {
        data class Completed<T>(val value: T?) : MainThreadCallResult<T>
        data object NOT_STARTED : MainThreadCallResult<Nothing>
        data object OUTCOME_UNKNOWN : MainThreadCallResult<Nothing>
    }

    data class ScreenshotCaptureResult(
        val bitmap: Bitmap?,
        val complete: Boolean,
        val expectedWindows: Int,
        val capturedWindows: Int,
        val missingWindowIds: List<Int>,
        val failureCodes: Map<Int, Int>,
        val timedOut: Boolean,
        val criticalWindowMissing: Boolean,
    ) {
        val partial: Boolean get() = bitmap != null && !complete

        companion object {
            fun unavailable(): ScreenshotCaptureResult = ScreenshotCaptureResult(
                bitmap = null,
                complete = false,
                expectedWindows = 0,
                capturedWindows = 0,
                missingWindowIds = emptyList(),
                failureCodes = emptyMap(),
                timedOut = false,
                criticalWindowMissing = false,
            )

            fun blockedByUnknownWindow(
                expectedWindows: Int,
                windowIds: List<Int>,
            ): ScreenshotCaptureResult = ScreenshotCaptureResult(
                bitmap = null,
                complete = false,
                expectedWindows = expectedWindows,
                capturedWindows = 0,
                missingWindowIds = windowIds,
                failureCodes = emptyMap(),
                timedOut = false,
                criticalWindowMissing = true,
            )
        }
    }

    data class ClipboardReadResult(
        val ok: Boolean,
        val text: String = "",
        val code: String = "",
    ) {
        companion object {
            fun failure(code: String = "CLIPBOARD_UNAVAILABLE_OR_EMPTY"): ClipboardReadResult =
                ClipboardReadResult(ok = false, code = code)
        }
    }

    internal data class ScrollActionResult(
        val ok: Boolean,
        val direction: ScrollDirection,
        val moved: Boolean,
        val atBoundary: Boolean?,
        val code: String = "",
        val message: String = "",
        val method: String = "",
        val deltaX: Int? = null,
        val deltaY: Int? = null,
        val verifiedBy: String = "",
        val elapsedMs: Long = 0L,
        val targetIndex: Int? = null,
    ) {
        companion object {
            fun boundary(
                direction: ScrollDirection,
                method: String,
                targetIndex: Int?,
                elapsedMs: Long,
            ): ScrollActionResult = ScrollActionResult(
                ok = true,
                direction = direction,
                moved = false,
                atBoundary = true,
                method = method,
                verifiedBy = "action_list",
                elapsedMs = elapsedMs,
                targetIndex = targetIndex,
            )

            fun failure(
                direction: ScrollDirection,
                code: String,
                message: String,
                method: String = "",
                targetIndex: Int? = null,
                deltaX: Int? = null,
                deltaY: Int? = null,
                elapsedMs: Long = 0L,
            ): ScrollActionResult = ScrollActionResult(
                ok = false,
                direction = direction,
                moved = false,
                atBoundary = null,
                code = code,
                message = message,
                method = method,
                targetIndex = targetIndex,
                deltaX = deltaX,
                deltaY = deltaY,
                elapsedMs = elapsedMs,
            )
        }
    }

    enum class NodeSnapshotStatus {
        AVAILABLE, EMPTY, NO_WINDOW, ROOT_UNAVAILABLE, TIMEOUT, BUSY, SERVICE_UNAVAILABLE, QUERY_FAILED,
    }

    data class ObservedWindow(
        val packageName: String?,
        val windowId: Int,
        val displayId: Int,
        val focused: Boolean,
        val active: Boolean,
    )

    data class NodeSnapshotObservation(
        val status: NodeSnapshotStatus,
        val snapshot: NodeSnapshot? = null,
        val window: ObservedWindow? = null,
    )

    class NodeSnapshot internal constructor(
        val id: String,
        internal val serviceToken: Long,
        val packageName: String,
        val windowId: Int,
        internal val contentGeneration: Long,
        val capturedAtElapsedMs: Long,
        val truncated: Boolean,
        internal val indexedNodes: List<IndexedNode>,
        val displayId: Int = android.view.Display.DEFAULT_DISPLAY,
    ) {
        val nodes: List<UiNode> = indexedNodes.map(IndexedNode::toUiNode)

        internal fun hasUnambiguousIdentity(target: IndexedNode): Boolean {
            if (!target.hasStrongIdentity()) return false
            val hasUniqueId = target.uniqueId.isNotBlank()
            val matches = if (hasUniqueId) {
                indexedNodes.count { candidate -> candidate.uniqueId == target.uniqueId }
            } else {
                indexedNodes.count(target::sameSemanticIdentity)
            }
            return AccessibilityIdentityFreshnessPolicy.canBypassContentChange(
                hasUniqueId = hasUniqueId,
                snapshotTruncated = truncated,
                identityMatchCount = matches,
            )
        }
    }

    data class UiNode(
        val index: Int,
        val text: String,
        val desc: String,
        val className: String,
        val packageName: String,
        val viewId: String,
        val bounds: Rect,
        val clickable: Boolean,
        val longClickable: Boolean,
        val scrollable: Boolean,
        val focused: Boolean,
        val editable: Boolean,
        val password: Boolean,
        val enabled: Boolean,
        /** 开关、勾选框等的状态；null 表示节点不可勾选。 */
        val checked: Boolean? = null,
        val selected: Boolean = false,
        /** 输入框提示语，只在内容为空时有意义，用于识别"这是哪个输入框"。 */
        val hint: String = "",
    )

    internal data class IndexedNode(
        val index: Int,
        val node: AccessibilityNodeInfo,
        val uniqueId: String,
        val windowId: Int,
        val text: String,
        val desc: String,
        val className: String,
        val packageName: String,
        val viewId: String,
        val bounds: Rect,
        val clickable: Boolean,
        val longClickable: Boolean,
        val scrollable: Boolean,
        val focused: Boolean,
        val editable: Boolean,
        val password: Boolean,
        val enabled: Boolean,
        val checked: Boolean?,
        val selected: Boolean,
        val hint: String,
        val clickTarget: NodeActionTarget?,
        val longClickTarget: NodeActionTarget?,
        val scrollTarget: NodeActionTarget?,
        val aggregatedText: Boolean = false,
    ) {
        fun hasStrongIdentity(): Boolean = identity().strong

        fun sameSemanticIdentity(other: IndexedNode): Boolean =
            windowId == other.windowId &&
                packageName == other.packageName &&
                className == other.className &&
                viewId == other.viewId &&
                text == other.text &&
                desc == other.desc

        fun identityMatches(refreshed: AccessibilityNodeInfo, ensureActive: () -> Unit = {}): Boolean {
            val refreshedIdentity = if (aggregatedText) {
                val atom = AccessibilityNodeTreeCollector.inspectAtomContainer(refreshed, ensureActive)
                val currentAggregated = (atom as? AccessibilityNodeTreeCollector.AtomInspection.Atomic)?.aggregatedText
                    ?: return false
                AccessibilityNodeIdentity(
                    uniqueId = refreshed.uniqueId.orEmpty(),
                    windowId = refreshed.windowId,
                    packageName = refreshed.packageName?.toString().orEmpty(),
                    className = refreshed.className?.toString().orEmpty(),
                    viewId = refreshed.viewIdResourceName.orEmpty(),
                    text = currentAggregated,
                    description = "",
                    password = refreshed.isPassword,
                )
            } else {
                refreshed.toIdentity()
            }
            return identity().matches(refreshedIdentity)
        }

        private fun identity(): AccessibilityNodeIdentity = AccessibilityNodeIdentity(
            uniqueId = uniqueId,
            windowId = windowId,
            packageName = packageName,
            className = className,
            viewId = viewId,
            text = text,
            description = desc,
            password = password,
        )

        fun isAnchoredInPlace(refreshed: AccessibilityNodeInfo): Boolean {
            val hasAnchorIdentity = hasStrongIdentity() || viewId.isNotBlank() || clickable
            if (!hasAnchorIdentity) return false
            val currentBounds = refreshed.boundsInScreenRect()
            if (currentBounds.isEmpty || bounds.isEmpty) return false
            val centerClose =
                kotlin.math.abs(currentBounds.centerX() - bounds.centerX()) <= MAX_STATIC_NODE_DRIFT_PX &&
                    kotlin.math.abs(currentBounds.centerY() - bounds.centerY()) <= MAX_STATIC_NODE_DRIFT_PX
            if (!centerClose) return false
            if (hasStrongIdentity()) return true
            return kotlin.math.abs(currentBounds.width() - bounds.width()) <= MAX_STATIC_ICON_SIZE_DRIFT_PX &&
                kotlin.math.abs(currentBounds.height() - bounds.height()) <= MAX_STATIC_ICON_SIZE_DRIFT_PX
        }

        private fun AccessibilityNodeInfo.toIdentity(): AccessibilityNodeIdentity =
            AccessibilityNodeIdentity(
                uniqueId = uniqueId.orEmpty(),
                windowId = windowId,
                packageName = packageName?.toString().orEmpty(),
                className = className?.toString().orEmpty(),
                viewId = viewIdResourceName.orEmpty(),
                text = (if (isShowingHintText) "" else text?.toString().orEmpty())
                    .take(AccessibilityNodeTreeCollector.MAX_NODE_TEXT_CHARS),
                description = contentDescription?.toString().orEmpty()
                    .take(AccessibilityNodeTreeCollector.MAX_NODE_DESC_CHARS),
                password = isPassword,
            )

        fun toUiNode(): UiNode =
            UiNode(
                index = index,
                text = text,
                desc = desc,
                className = className,
                packageName = packageName,
                viewId = viewId,
                bounds = bounds,
                clickable = clickable,
                longClickable = longClickable,
                scrollable = scrollable,
                focused = focused,
                editable = editable,
                password = password,
                enabled = enabled,
                checked = checked,
                selected = selected,
                hint = hint,
            )
    }

    internal data class NodeActionTarget(
        val node: AccessibilityNodeInfo,
        val identity: AccessibilityNodeIdentity,
    ) {
        fun resolveFor(descendant: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (!runCatching { node.refresh() }.getOrDefault(false)) return null
            if (!node.isVisibleToUser || !node.isEnabled) return null
            val refreshedIdentity = AccessibilityNodeIdentity(
                uniqueId = node.uniqueId.orEmpty(),
                windowId = node.windowId,
                packageName = node.packageName?.toString().orEmpty(),
                className = node.className?.toString().orEmpty(),
                viewId = node.viewIdResourceName.orEmpty(),
                text = node.text?.toString().orEmpty().take(120),
                description = node.contentDescription?.toString().orEmpty().take(120),
                password = node.isPassword,
            )
            if (!identity.matches(refreshedIdentity)) return null
            var current: AccessibilityNodeInfo? = descendant
            var depth = 0
            while (current != null && depth <= MAX_UI_TREE_DEPTH) {
                if (current == node) return node
                current = current.parent
                depth++
            }
            return null
        }

        companion object {
            fun capture(node: AccessibilityNodeInfo): NodeActionTarget = NodeActionTarget(
                node = node,
                identity = AccessibilityNodeIdentity(
                    uniqueId = node.uniqueId.orEmpty(),
                    windowId = node.windowId,
                    packageName = node.packageName?.toString().orEmpty(),
                    className = node.className?.toString().orEmpty(),
                    viewId = node.viewIdResourceName.orEmpty(),
                    text = node.text?.toString().orEmpty().take(120),
                    description = node.contentDescription?.toString().orEmpty().take(120),
                    password = node.isPassword,
                ),
            )
        }
    }

    companion object {
        private const val CLIP_LABEL = "eta_agent"
        private const val WINDOW_POLL_FALLBACK_MS = 80L
        private const val MAX_UI_TREE_DEPTH = 24
        private const val UI_TREE_VISIT_MULTIPLIER = 8
        private const val MIN_UI_TREE_VISITED_NODES = 128
        private const val MAX_UI_TREE_VISITED_NODES = 960
        private const val SCROLL_GESTURE_DURATION_MS = 300L
        private const val NODE_LONG_PRESS_VISUAL_MS = 240
        private const val NODE_SCROLL_VISUAL_MS = 340
        private const val SCROLL_VERIFY_TIMEOUT_MS = 520L
        private const val GESTURE_CALLBACK_GRACE_MS = 1_500L
        private const val MAIN_SYNC_TIMEOUT_SECONDS = 3L
        private const val SCROLL_EVENT_OBSERVATION_TIMEOUT_MS =
            MAIN_SYNC_TIMEOUT_SECONDS * 1_000L +
                SCROLL_GESTURE_DURATION_MS +
                GESTURE_CALLBACK_GRACE_MS +
                SCROLL_VERIFY_TIMEOUT_MS
        private const val SCROLL_EVENT_QUEUE_CAPACITY = 1
        private const val MAX_SCROLL_SIGNALS = 64
        private const val MAX_STATIC_NODE_DRIFT_PX = 48
        private const val MAX_STATIC_ICON_SIZE_DRIFT_PX = 24
        private val TEXT_VERIFY_RETRY_DELAYS_MS = longArrayOf(30L, 60L, 100L, 150L)

        private val GESTURE_CALLBACK_THREAD = HandlerThread("agent-gesture-callback").apply {
            isDaemon = true
            start()
        }
        private val GESTURE_CALLBACK_HANDLER = Handler(GESTURE_CALLBACK_THREAD.looper)

        /**
         * 进程级 executor 不在 service 重连时 shutdownNow；否则已经由框架创建、
         * 尚在队列中的 ScreenshotResult 无法进入回调释放 HardwareBuffer。
         */
        private val SCREENSHOT_EXECUTOR: ExecutorService =
            Executors.newFixedThreadPool(2) { runnable ->
                Thread(runnable, "agent-screenshot-callback").apply { isDaemon = true }
            }

        private val SERVICE_TOKENS = AtomicLong(0)
        private val SNAPSHOT_IDS = AtomicLong(0)
        private val CLIP_IDS = AtomicLong(0)

        @Volatile
        private var instance: AgentAccessibilityService? = null

        fun current(): AgentAccessibilityService? = instance

        fun isAvailable(): Boolean = instance != null
    }

    private enum class NodeValidationScope {
        DEFAULT,
        SCROLL_CONTAINER,
        EDITABLE_TARGET,
    }

    private sealed interface NodeValidation {
        data class Valid(val indexedNode: IndexedNode) : NodeValidation
        data class Invalid(val result: NodeActionResult) : NodeValidation
    }
}
