package io.github.mangi.eta.agent.accessibility

import android.accessibilityservice.AccessibilityService
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Rect
import android.os.Looper
import android.util.SparseArray
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.util.concurrent.Executors
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowAccessibilityService
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [WindowQueryShadow::class])
class AccessibilityWindowObservationTest {
    @Test
    fun mainDisplayQueryIgnoresActiveRootFromSecondaryDisplay() = withService { service ->
        val mainWindow = window(1, 0, "main.app")
        val secondaryWindow = window(11, 11, "secondary.app")
        shadowOf(service).setWindowsOnDisplay(0, listOf(mainWindow))
        shadowOf(service).setWindowsOnDisplay(11, listOf(secondaryWindow))
        shadowOf(service).setRootInActiveWindow(secondaryWindow.root)

        val observation = query { service.observeNodeSnapshot(1, displayId = 0, includeNodes = false) }

        assertEquals(AgentAccessibilityService.NodeSnapshotStatus.AVAILABLE, observation.status)
        assertEquals("main.app", observation.window?.packageName)
        assertEquals(0, observation.window?.displayId)
        assertNull(observation.snapshot)
        assertFalse(WindowQueryShadow.queriedOnMain)
    }

    @Test
    fun inaccessibleTopWindowDoesNotFallBackToWindowBehindIt() = withService { service ->
        val behind = window(1, 0, "behind.app", layer = 1)
        val top = window(2, 0, null, layer = 2)
        shadowOf(service).setWindowsOnDisplay(0, listOf(behind, top))

        val observation = query { service.observeNodeSnapshot(1, includeNodes = false) }

        assertEquals(AgentAccessibilityService.NodeSnapshotStatus.ROOT_UNAVAILABLE, observation.status)
        assertEquals(2, observation.window?.windowId)
        assertNull(observation.window?.packageName)
    }

    @Test
    fun missingTargetDisplayNeverUsesGlobalActiveRoot() = withService { service ->
        shadowOf(service).setRootInActiveWindow(window(1, 0, "main.app").root)
        val observation = query { service.observeNodeSnapshot(1, displayId = 11, includeNodes = false) }
        assertEquals(AgentAccessibilityService.NodeSnapshotStatus.NO_WINDOW, observation.status)
        assertNull(observation.window)
    }

    @Test
    fun windowEventsNeverEnumerateWindows() = withService { service ->
        service.onAccessibilityEvent(AccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED).apply {
            shadowOf(this).setWindowId(11)
        })
        service.onAccessibilityEvent(AccessibilityEvent(AccessibilityEvent.TYPE_WINDOWS_CHANGED).apply {
            shadowOf(this).setWindowId(1)
        })
        assertEquals(0, WindowQueryShadow.queries)
    }

    @Test
    fun nodeCollectorFiltersOffscreenNodesWhileKeepingOnscreenChildren() {
        val root = testNode(id = 1L, bounds = Rect(0, 0, 1_440, 3_200))
        val offscreenCard = testNode(id = 2L, bounds = Rect(1_500, 100, 2_600, 220)).apply {
            text = "动画屏外输入框"
            isEditable = true
        }
        val onscreenButton = testNode(id = 3L, bounds = Rect(1_200, 100, 1_380, 220)).apply {
            text = "搜索"
            isClickable = true
        }
        val offscreenContainerWithVisibleChild = testNode(id = 4L, bounds = Rect(-200, 0, -10, 100)).apply {
            text = "异常父容器"
        }
        val childInsideScreen = testNode(id = 5L, bounds = Rect(40, 400, 400, 520)).apply {
            text = "屏内子节点"
            isClickable = true
        }
        shadowOf(offscreenContainerWithVisibleChild).addChild(childInsideScreen)
        shadowOf(root).addChild(offscreenCard)
        shadowOf(root).addChild(onscreenButton)
        shadowOf(root).addChild(offscreenContainerWithVisibleChild)

        val collected = mutableListOf<AgentAccessibilityService.IndexedNode>()
        AccessibilityNodeTreeCollector.collectNodes(
            node = root,
            out = collected,
            maxNodes = 60,
            depth = 0,
            traversal = NodeTraversalState(maxVisitedNodes = 256),
            ensureActive = {},
            screenBounds = Rect(0, 0, 1_440, 3_200),
        )

        assertEquals(listOf("搜索", "屏内子节点"), collected.map { it.text })
    }

    @Test
    fun mainDisplayPrefersFocusedAppWindowOverUnfocusedHigherLayerPopup() = withService { service ->
        val mainWindow = window(1, 0, "com.twitter.android", layer = 1).also {
            shadowOf(it).setFocused(true)
            shadowOf(it).setActive(true)
        }
        val unfocusedOverlay = window(2, 0, "com.twitter.android", layer = 5)
        shadowOf(service).setWindowsOnDisplay(0, listOf(mainWindow, unfocusedOverlay))

        val observation = query { service.observeNodeSnapshot(1, displayId = 0, includeNodes = false) }

        assertEquals(AgentAccessibilityService.NodeSnapshotStatus.AVAILABLE, observation.status)
        assertEquals(1, observation.window?.windowId)
        assertEquals(true, observation.window?.focused)
    }

    @Test
    fun bfsNodeCollectorPreservesShallowNavigationBeforeDeepFeedItemsAndKeepsLongPostText() {
        val root = testNode(id = 100L, bounds = Rect(0, 0, 1_440, 3_200))
        val feedContainer = testNode(id = 101L, bounds = Rect(0, 300, 1_440, 2_800))
        for (i in 1..6) {
            val card = testNode(id = 200L + i * 10, bounds = Rect(0, 300 + i * 200, 1_440, 480 + i * 200))
            val leaf = testNode(id = 201L + i * 10, bounds = Rect(40, 320 + i * 200, 1_300, 460 + i * 200)).apply {
                text = if (i == 1) "长推文正文".repeat(60) else "深层列表项$i"
            }
            shadowOf(card).addChild(leaf)
            shadowOf(feedContainer).addChild(card)
        }
        val topTab = testNode(id = 102L, bounds = Rect(300, 120, 600, 240)).apply {
            text = "最新"
            isClickable = true
        }
        val bottomNav = testNode(id = 103L, bounds = Rect(400, 2_900, 600, 3_100)).apply {
            text = "探索"
            isClickable = true
        }
        shadowOf(root).addChild(feedContainer)
        shadowOf(root).addChild(topTab)
        shadowOf(root).addChild(bottomNav)

        val collected = mutableListOf<AgentAccessibilityService.IndexedNode>()
        AccessibilityNodeTreeCollector.collectNodes(
            node = root,
            out = collected,
            maxNodes = 4,
            depth = 0,
            traversal = NodeTraversalState(maxVisitedNodes = 256),
            ensureActive = {},
            screenBounds = Rect(0, 0, 1_440, 3_200),
        )

        assertTrue("浅层导航栏应先于深层列表被收集: ${collected.map { it.text }}", "最新" in collected.map { it.text })
        assertTrue("浅层底栏应先于深层列表被收集: ${collected.map { it.text }}", "探索" in collected.map { it.text })
        val fullCollected = mutableListOf<AgentAccessibilityService.IndexedNode>()
        AccessibilityNodeTreeCollector.collectNodes(
            node = root,
            out = fullCollected,
            maxNodes = 60,
            depth = 0,
            traversal = NodeTraversalState(maxVisitedNodes = 256),
            ensureActive = {},
            screenBounds = Rect(0, 0, 1_440, 3_200),
        )
        val longPost = fullCollected.first { it.text.startsWith("长推文正文") }
        assertEquals(300, longPost.text.length)
    }

    @Test
    fun atomicClickableContainersAggregateChildTextAndDetectRecycledCardChange() {
        val root = testNode(id = 300L, bounds = Rect(0, 0, 1_440, 3_200))
        val emptyPageWrapper = testNode(id = 301L, bounds = Rect(0, 0, 1_440, 3_200)).apply {
            isClickable = true
            isEnabled = true
        }
        val sortChip = testNode(id = 302L, bounds = Rect(380, 360, 560, 460)).apply {
            isClickable = true
            isEnabled = true
        }
        val sortLabel = testNode(id = 303L, bounds = Rect(400, 380, 540, 440)).apply {
            text = "排序"
        }
        shadowOf(sortChip).addChild(sortLabel)

        val shopCard = testNode(id = 304L, bounds = Rect(40, 600, 1_400, 960)).apply {
            isClickable = true
            isEnabled = true
        }
        val shopName = testNode(id = 305L, bounds = Rect(360, 620, 1_100, 690)).apply {
            text = "Cuiqu DRIP COFFEE"
        }
        val shopRating = testNode(id = 306L, bounds = Rect(360, 740, 500, 800)).apply {
            text = "4.4 很好"
        }
        val shopDistance = testNode(id = 307L, bounds = Rect(1_200, 620, 1_360, 690)).apply {
            text = "152米"
        }
        shadowOf(shopCard).addChild(shopName)
        shadowOf(shopCard).addChild(shopRating)
        shadowOf(shopCard).addChild(shopDistance)

        val iconOnlyFilter = testNode(id = 308L, bounds = Rect(40, 360, 160, 460)).apply {
            isClickable = true
            isEnabled = true
            viewIdResourceName = "app:id/filter_icon"
        }
        val iconImage = testNode(id = 309L, bounds = Rect(60, 380, 140, 440))
        shadowOf(iconOnlyFilter).addChild(iconImage)

        shadowOf(emptyPageWrapper).addChild(iconOnlyFilter)
        shadowOf(emptyPageWrapper).addChild(sortChip)
        shadowOf(emptyPageWrapper).addChild(shopCard)
        shadowOf(root).addChild(emptyPageWrapper)

        val collected = mutableListOf<AgentAccessibilityService.IndexedNode>()
        AccessibilityNodeTreeCollector.collectNodes(
            node = root,
            out = collected,
            maxNodes = 60,
            depth = 0,
            traversal = NodeTraversalState(maxVisitedNodes = 256),
            ensureActive = {},
            screenBounds = Rect(0, 0, 1_440, 3_200),
        )

        assertEquals(3, collected.size)
        assertEquals("app:id/filter_icon", collected[0].viewId)
        assertEquals("排序", collected[1].text)
        assertTrue(collected[1].aggregatedText)
        assertEquals("Cuiqu DRIP COFFEE · 4.4 很好 · 152米", collected[2].text)
        assertTrue(collected[2].identityMatches(shopCard))

        // 模拟 RecyclerView 回收复用后卡片内容被替换，应立即识别身份变化。
        shopName.text = "星巴克咖啡"
        assertFalse(collected[2].identityMatches(shopCard))
    }

    @Test
    fun setTextNodeAcceptsCustomSearchFieldWithDescriptionOrStaleHintFlag() = withService { service ->
        val caller = Executors.newSingleThreadExecutor()
        try {
            val input = testNode(id = 401L, bounds = Rect(40, 100, 1_000, 220)).apply {
                packageName = "com.xingin.xhs"
                isEditable = true
                isFocused = true
                isEnabled = true
                isShowingHintText = true
                hintText = "大家都在搜"
                text = "大家都在搜"
            }
            shadowOf(input).setOnPerformActionListener { action, args ->
                if (action == AccessibilityNodeInfo.ACTION_SET_TEXT) {
                    val value = args?.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE)?.toString().orEmpty()
                    // 模拟小红书搜索框：text 仍保留旧 hint 且 isShowingHintText 未清零，但 contentDescription 已更新。
                    input.contentDescription = "搜索, $value"
                    true
                } else {
                    action == AccessibilityNodeInfo.ACTION_SET_SELECTION
                }
            }
            val window = window(1, 0, "com.xingin.xhs")
            shadowOf(window).setRoot(input)
            shadowOf(service).setWindowsOnDisplay(0, listOf(window))

            val future = caller.submit<AgentAccessibilityService.NodeActionResult> {
                service.setTextNode(snapshot = null, index = null, text = "机械键盘", displayId = 0)
            }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            while (!future.isDone && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5L)
            }
            val result = future.get(1, TimeUnit.SECONDS)
            assertTrue("定制搜索框已写入不应误报 ACTION_OUTCOME_UNKNOWN: ${result.code}", result.ok)
        } finally {
            caller.shutdownNow()
        }
    }

    @Test
    fun setTextNodeVerifiesAsynchronouslyUpdatedEditableField() = withService { service ->
        val delayedExecutor = Executors.newSingleThreadScheduledExecutor()
        val caller = Executors.newSingleThreadExecutor()
        try {
            val input = testNode(id = 10L, bounds = Rect(40, 100, 1_000, 220)).apply {
                packageName = "search.app"
                isEditable = true
                isFocused = true
                isEnabled = true
                text = ""
            }
            shadowOf(input).setOnPerformActionListener { action, args ->
                if (action == AccessibilityNodeInfo.ACTION_SET_TEXT) {
                    val pending = args?.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE)
                    delayedExecutor.schedule({ input.text = pending }, 25L, TimeUnit.MILLISECONDS)
                    true
                } else {
                    action == AccessibilityNodeInfo.ACTION_SET_SELECTION
                }
            }
            val window = window(1, 0, "search.app")
            shadowOf(window).setRoot(input)
            shadowOf(service).setWindowsOnDisplay(0, listOf(window))

            val future = caller.submit<AgentAccessibilityService.NodeActionResult> {
                service.setTextNode(snapshot = null, index = null, text = "Kimi K3", displayId = 0)
            }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            while (!future.isDone && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5L)
            }
            val result = future.get(1, TimeUnit.SECONDS)
            assertTrue("异步刷新文本不应误报 ACTION_OUTCOME_UNKNOWN: ${result.code}", result.ok)
            assertEquals(true, result.verified)
        } finally {
            caller.shutdownNow()
            delayedExecutor.shutdownNow()
        }
    }

    private fun testNode(id: Long, bounds: Rect): AccessibilityNodeInfo =
        AccessibilityNodeInfo.obtain().apply {
            isVisibleToUser = true
            setBoundsInScreen(bounds)
            ReflectionHelpers.setField(this, "mSourceNodeId", id)
        }

    @Test
    fun rebindingSameServiceInvalidatesPreviousConnectionToken() = withService { service ->
        val previous = ReflectionHelpers.getField<Long>(service, "serviceToken")
        service.onUnbind(null)
        ReflectionHelpers.callInstanceMethod<Unit>(service, "onServiceConnected")
        assertNotEquals(previous, ReflectionHelpers.getField<Long>(service, "serviceToken"))
    }

    @Test
    fun pasteTimeoutDoesNotRestoreClipboardBeforeStartedActionReturns() = withService { service ->
        val clipboard = service.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("original", "原内容"))
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val root = AccessibilityNodeInfo().apply {
            packageName = "editor.app"
            isEditable = true
            isFocused = true
            isEnabled = true
            isVisibleToUser = true
            text = ""
            setTextSelection(0, 0)
        }
        shadowOf(root).setOnPerformActionListener { action, _ ->
            if (action == AccessibilityNodeInfo.ACTION_PASTE) {
                started.countDown()
                release.await(6, TimeUnit.SECONDS)
                true
            } else false
        }
        val window = window(1, 0, "editor.app")
        shadowOf(window).setRoot(root)
        shadowOf(service).setWindowsOnDisplay(0, listOf(window))
        val caller = Executors.newSingleThreadExecutor()
        val verifier = Executors.newSingleThreadExecutor()
        try {
            val result = caller.submit<AgentAccessibilityService.NodeActionResult> { service.pasteText("新内容") }
            val checked = verifier.submit {
                try {
                    assertTrue(started.await(3, TimeUnit.SECONDS))
                    assertEquals("ACTION_OUTCOME_UNKNOWN", result.get(5, TimeUnit.SECONDS).code)
                    assertEquals("新内容", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
                } finally {
                    release.countDown()
                }
            }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(7)
            while (started.count > 0 && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(1L)
            }
            checked.get(2, TimeUnit.SECONDS)
            assertEquals("原内容", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
        } finally {
            release.countDown()
            caller.shutdownNow()
            verifier.shutdownNow()
        }
    }

    private fun window(id: Int, displayId: Int, packageName: String?, layer: Int = 1): AccessibilityWindowInfo =
        AccessibilityWindowInfo.obtain().also { window ->
            shadowOf(window).apply {
                setId(id)
                setDisplayId(displayId)
                setType(AccessibilityWindowInfo.TYPE_APPLICATION)
                setLayer(layer)
                if (packageName != null) setRoot(AccessibilityNodeInfo().apply { this.packageName = packageName })
            }
        }

    private fun <T> query(block: () -> T): T {
        val executor = Executors.newSingleThreadExecutor()
        return try {
            executor.submit<T> { block() }.get(3, TimeUnit.SECONDS)
        } finally {
            executor.shutdownNow()
        }
    }

    private fun withService(block: (AgentAccessibilityService) -> Unit) {
        WindowQueryShadow.queries = 0
        WindowQueryShadow.queriedOnMain = false
        val controller = Robolectric.buildService(AgentAccessibilityService::class.java).create()
        try {
            ReflectionHelpers.callInstanceMethod<Unit>(controller.get(), "onServiceConnected")
            block(controller.get())
        } finally {
            controller.destroy()
        }
    }
}

@Implements(AccessibilityService::class)
class WindowQueryShadow : ShadowAccessibilityService() {
    @Implementation
    override fun getWindowsOnAllDisplays(): SparseArray<List<AccessibilityWindowInfo>> {
        queries++
        queriedOnMain = queriedOnMain || Looper.myLooper() == Looper.getMainLooper()
        return super.getWindowsOnAllDisplays()
    }

    companion object {
        var queries = 0
        var queriedOnMain = false
    }
}
