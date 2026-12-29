package io.github.mangi.eta.ui.components.chat

import android.app.Application
import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.ui.model.ConversationHistoryLoadState
import io.github.mangi.eta.ui.model.UserMessageUi
import java.util.concurrent.TimeUnit
import kotlin.math.sign
import kotlinx.coroutines.channels.Channel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w320dp-h640dp-mdpi")
class ChatHistoryPagingTest {
    @Test
    fun actualUpwardScrollLoadsOnePageAndPreservesTheVisibleMessageOffset() = withHistoryActivity { activity ->
        activity.render()
        assertEquals(0, activity.loadRequests)
        activity.scrollState.requestScrollToItem(2, 12)
        activity.render()
        assertEquals(0, activity.loadRequests)
        val before = activity.readingPosition()

        activity.paging.scrollConnection.onPreScroll(Offset(0f, 10f), NestedScrollSource.UserInput)
        activity.render()
        assertEquals(1, activity.loadRequests)
        activity.completePage()
        repeat(3) { activity.render() }

        assertEquals(before, activity.readingPosition())
        assertEquals(1, activity.loadRequests)
    }

    @Test
    fun earliestPagePrependWhileFingerHeldDownKeepsMessageUnderFingerAndContinuesDrag() = withHistoryActivity { activity ->
        // 场景 1：共 96 条消息（2 页 x 48 条），当前已加载最后 48 条（message-48..95）
        activity.configure(totalMessages = 96, pageSize = 48, initialStart = 48, itemHeight = 48.dp)
        activity.scrollState.requestScrollToItem(1, 10)
        activity.render()

        // 手指按下并向下拖动（不调 up()），使首条已加载消息 message-48 滚至 firstVisibleItemIndex == 0
        val gesture = activity.beginTouchDrag(startX = 160f, startY = 160f)
        gesture.moveBy(dy = 60f, steps = 4)

        assertTrue("拖动未抬手时应处于滚动中", activity.scrollState.isScrollInProgress)
        assertEquals(0, activity.scrollState.firstVisibleItemIndex)
        assertEquals("message-48", activity.readingPosition().first)
        assertEquals(1, activity.loadRequests)
        val posBeforePrepend = requireNotNull(activity.positionInRoot("message-48")).y
        val msg49TopBefore = requireNotNull(activity.boundsInRoot("message-49")).top

        // 手指保持按住不松手，向前补入最早一页 48 条消息（0..47，hasEarlier 变为 false）
        activity.completePage()
        activity.renderSinglePass()

        assertTrue("分页补齐后未抬手，滚动手势仍应保持活跃", activity.scrollState.isScrollInProgress)
        assertNotNull("message-48 应保持在视口原位", activity.boundsInRoot("message-48"))
        assertEquals(posBeforePrepend, requireNotNull(activity.positionInRoot("message-48")).y, 0.5f)
        assertEquals(msg49TopBefore, requireNotNull(activity.boundsInRoot("message-49")).top, 0.5f)

        // 同一根未抬起的手指继续向下拖动 120px，列表应从原消息位置平滑继续向更早消息滚动
        gesture.moveBy(dy = 120f, steps = 6)
        assertTrue(activity.scrollState.isScrollInProgress)
        assertEquals(posBeforePrepend + 120f, requireNotNull(activity.positionInRoot("message-48")).y, 1.0f)
        assertEquals(msg49TopBefore + 120f, requireNotNull(activity.boundsInRoot("message-49")).top, 1.0f)
    }

    @Test
    fun middlePagePrependWhileFingerHeldDownAtLatestDoesNotJumpOrCascadeAndContinuesMultiPageDrag() =
        withHistoryActivity { activity ->
            // 场景 2：共 144 条消息（3 页 x 48 条），初始加载最后 48 条（message-96..143）并停在最新消息处；
            // 单页高度略超视口（模拟折叠工作过程后轻拖 175px 即触达列表顶部）。
            activity.configure(totalMessages = 144, pageSize = 48, initialStart = 96, itemHeight = 15.dp)
            activity.render()
            assertEquals(0, activity.loadRequests)

            // 从最新消息处按下手指向下轻拖 175px 至列表顶部（firstVisibleItemIndex == 0）并保持按住不松手
            val gesture = activity.beginTouchDrag(startX = 160f, startY = 160f)
            gesture.moveBy(dy = 175f, steps = 7)

            assertTrue("拖动未抬手时应处于滚动中", activity.scrollState.isScrollInProgress)
            assertEquals(0, activity.scrollState.firstVisibleItemIndex)
            assertEquals("message-96", activity.readingPosition().first)
            assertEquals(1, activity.loadRequests)
            val topBeforeMiddlePrepend = requireNotNull(activity.boundsInRoot("message-96")).top

            // 手指仍保持按住，补入中间页（message-48..95，hasEarlier 仍为 true）
            activity.completePage()
            repeat(3) { activity.render() }

            assertEquals("中间页补入后不得自动级联发起第 2 次请求", 1, activity.loadRequests)
            assertEquals(topBeforeMiddlePrepend, requireNotNull(activity.boundsInRoot("message-96")).top, 0.5f)
            assertTrue("未抬手手势仍应保持活跃", activity.scrollState.isScrollInProgress)

            // 同一根未抬起的手指继续向下拖动 120px，从 message-96 原位置平滑滑入 message-88..95
            gesture.moveBy(dy = 120f, steps = 6)
            assertTrue(activity.scrollState.isScrollInProgress)
            assertEquals(topBeforeMiddlePrepend + 120f, requireNotNull(activity.boundsInRoot("message-96")).top, 1.0f)

            // 同一根手指仍不抬起，继续上翻滚过整个中间页抵达顶部预取区时，应正常按需触发最早一页（第 2 次请求）
            gesture.moveBy(dy = 580f, steps = 10)
            assertTrue(activity.scrollState.isScrollInProgress)
            assertEquals("滚过中间页接近顶部后应正常触发下一页加载", 2, activity.loadRequests)
            val anchorKeyBeforeEarliest = activity.readingPosition().first as String
            val anchorTopBeforeEarliest = requireNotNull(activity.positionInRoot(anchorKeyBeforeEarliest)).y

            // 最早一页（0..47）补入后锚点依然 0px 跳变，同一根未抬起手指仍可继续平滑拖动
            activity.completePage()
            activity.renderSinglePass()
            assertEquals(anchorTopBeforeEarliest, requireNotNull(activity.positionInRoot(anchorKeyBeforeEarliest)).y, 0.5f)
            assertTrue(activity.scrollState.isScrollInProgress)

            gesture.moveBy(dy = 60f, steps = 3)
            assertEquals(anchorTopBeforeEarliest + 60f, requireNotNull(activity.positionInRoot(anchorKeyBeforeEarliest)).y, 1.0f)
        }

    @Test
    fun full128PagePrependAtIndex3UnveilsProgressivelyWithZeroJumpAndContinuousDrag() = withHistoryActivity { activity ->
        // 真实分页页长 128 条（共 384 条）：在 firstVisibleItemIndex == 3（message-259）按住拖动时前插 128 条，
        // 全量目标下标 131 超出 Compose 默认 0..129 NearestRangeKeyIndexMap 窗口，验证渐进前插首帧与揭开帧均 0px 跳变。
        activity.configure(totalMessages = 384, pageSize = 128, initialStart = 256, itemHeight = 48.dp)
        activity.scrollState.requestScrollToItem(4, 10)
        activity.render()

        val gesture = activity.beginTouchDrag(startX = 160f, startY = 160f)
        gesture.moveBy(dy = 56f, steps = 4)

        assertTrue(activity.scrollState.isScrollInProgress)
        assertEquals(3, activity.scrollState.firstVisibleItemIndex)
        assertEquals("message-259", activity.readingPosition().first)
        assertEquals(1, activity.loadRequests)
        val msg259PosBefore = requireNotNull(activity.positionInRoot("message-259")).y
        val msg260BoundsTopBefore = requireNotNull(activity.boundsInRoot("message-260")).top

        // 首帧测量：渐进窗口先生效（hasPendingPrefix == true），0px 跳变
        activity.completePage()
        activity.renderSinglePass()

        assertTrue("超过单步 95 上限时首帧应启用渐进前缀保护", activity.paging.hasPendingPrefix)
        assertEquals(msg259PosBefore, requireNotNull(activity.positionInRoot("message-259")).y, 0.5f)
        assertEquals(msg260BoundsTopBefore, requireNotNull(activity.boundsInRoot("message-260")).top, 0.5f)
        assertEquals(1, activity.loadRequests)
        assertTrue(activity.scrollState.isScrollInProgress)

        // 后续帧自动揭开剩余 33 条前缀：全量 256 条到位，依然 0px 跳变且零级联
        activity.render()
        assertFalse("剩余前缀应在首帧测量推进窗口后自动揭开", activity.paging.hasPendingPrefix)
        assertEquals(256, activity.paging.visibleEntries.size)
        assertEquals(msg259PosBefore, requireNotNull(activity.positionInRoot("message-259")).y, 0.5f)
        assertEquals(msg260BoundsTopBefore, requireNotNull(activity.boundsInRoot("message-260")).top, 0.5f)
        assertEquals(1, activity.loadRequests)

        // 同一根未抬起的手指继续拖动 120px，依然连续响应
        gesture.moveBy(dy = 120f, steps = 6)
        assertTrue(activity.scrollState.isScrollInProgress)
        assertEquals(msg259PosBefore + 120f, requireNotNull(activity.positionInRoot("message-259")).y, 1.0f)
        assertEquals(msg260BoundsTopBefore + 120f, requireNotNull(activity.boundsInRoot("message-260")).top, 1.0f)
    }

    @Test
    fun upwardInertiaFlingAtIndex3Across128MiddlePageDoesNotStopOrJump() = withHistoryActivity { activity ->
        // 384 条总消息，页长 128，补完中间页后 hasEarlier 仍为 true；惯性滑行刚进入 firstVisibleItemIndex == 3 即完成补页
        val flingController = SteppableFlingBehavior()
        activity.configure(
            totalMessages = 384,
            pageSize = 128,
            initialStart = 256,
            itemHeight = 48.dp,
            flingBehavior = flingController,
        )
        activity.scrollState.requestScrollToItem(8, 0)
        activity.render()

        val gesture = activity.beginTouchDrag(startX = 160f, startY = 100f)
        gesture.moveBy(dy = 120f, steps = 3, frameStepMs = 8L, settleFrames = 0)
        gesture.up(frameStepMs = 4L)
        activity.render()

        assertEquals(0, activity.loadRequests)
        assertTrue(flingController.isActive)

        // 推进惯性滑行恰好进入 firstVisibleItemIndex == 3（真实预取首触发点）
        flingController.stepInFlingDirection(activity, 96f)
        assertEquals(3, activity.scrollState.firstVisibleItemIndex)
        assertEquals(1, activity.loadRequests)
        assertTrue(activity.scrollState.isScrollInProgress)
        assertTrue(flingController.isActive)
        val positionAtPrepend = activity.readingPosition()

        // 在 firstVisibleItemIndex == 3 处前插 128 条（hasEarlier 仍为 true）：首帧与完整揭开帧均不跳变、不急停 Fling
        activity.completePage()
        activity.renderSinglePass()
        assertTrue(activity.hasEarlier)
        assertEquals(positionAtPrepend, activity.readingPosition())
        assertTrue("首帧渐进前插不得急停惯性滑行", flingController.isActive)
        assertTrue(activity.scrollState.isScrollInProgress)

        activity.render()
        assertFalse(activity.paging.hasPendingPrefix)
        assertEquals(256, activity.paging.visibleEntries.size)
        assertEquals(positionAtPrepend, activity.readingPosition())
        assertTrue("前缀完全揭开后惯性滑行仍应存活", flingController.isActive)
        assertTrue(activity.scrollState.isScrollInProgress)

        // 同一段惯性滑行继续推进 96px，平滑滑入新补入的中间页消息
        val messageIndexAtPrepend = (positionAtPrepend.first as String).removePrefix("message-").toInt()
        flingController.stepInFlingDirection(activity, 96f)
        val messageIndexAfterCoast = (activity.readingPosition().first as String).removePrefix("message-").toInt()
        assertTrue(
            "惯性滑行应继续滑入新补入的更早消息 (补页瞬间=message-$messageIndexAtPrepend, 继续滑行后=message-$messageIndexAfterCoast)",
            messageIndexAfterCoast < messageIndexAtPrepend,
        )

        flingController.finish(activity)
    }

    @Test
    fun upwardInertiaFlingAtIndex0WithPositiveScrollOffsetDoesNotStopOrJump() = withHistoryActivity { activity ->
        // 惯性滑行在 IO 完成前已滑入 firstVisibleItemIndex == 0 且 scrollOffset > 0：补入 128 条不急停、0 跳变
        val flingController = SteppableFlingBehavior()
        activity.configure(
            totalMessages = 384,
            pageSize = 128,
            initialStart = 256,
            itemHeight = 48.dp,
            flingBehavior = flingController,
        )
        activity.scrollState.requestScrollToItem(7, 0)
        activity.render()

        val gesture = activity.beginTouchDrag(startX = 160f, startY = 100f)
        gesture.moveBy(dy = 120f, steps = 3, frameStepMs = 8L, settleFrames = 0)
        gesture.up(frameStepMs = 4L)
        activity.render()

        assertEquals(0, activity.loadRequests)
        assertTrue(flingController.isActive)

        // 推进惯性滑行进入 firstVisibleItemIndex == 0 且 firstVisibleItemScrollOffset > 0（234 - 210 = 24px）
        flingController.stepInFlingDirection(activity, 210f)
        assertEquals(0, activity.scrollState.firstVisibleItemIndex)
        assertTrue("首项应有正向 scrollOffset", activity.scrollState.firstVisibleItemScrollOffset > 0)
        assertEquals(1, activity.loadRequests)
        assertTrue(flingController.isActive)
        val positionAtPrepend = activity.readingPosition()

        activity.completePage()
        activity.renderSinglePass()
        assertEquals(positionAtPrepend, activity.readingPosition())
        assertTrue("在 index 0 (scrollOffset > 0) 处补页不得急停惯性滑行", flingController.isActive)
        assertTrue(activity.scrollState.isScrollInProgress)

        activity.render()
        assertFalse(activity.paging.hasPendingPrefix)
        assertEquals(positionAtPrepend, activity.readingPosition())
        assertTrue(flingController.isActive)

        // 同一段惯性滑行继续推进 96px，平滑滑入新补入的 message-254..255
        flingController.stepInFlingDirection(activity, 96f)
        val messageIndexAfterCoast = (activity.readingPosition().first as String).removePrefix("message-").toInt()
        assertTrue("惯性滑行应继续越过 message-256 滑入更早消息", messageIndexAfterCoast < 256)

        flingController.finish(activity)
    }

    @Test
    fun shortCollapsedPageSmallerThanViewportLoadsOnPullAndContinuesDragWithoutJumpingToStart() =
        withHistoryActivity { activity ->
            // 初始折叠短页：仅 3 个条目（3 x 48 = 144px < 640px 视口高），!canScrollBackward && !canScrollForward
            activity.configure(totalMessages = 51, pageSize = 48, initialStart = 48, itemHeight = 48.dp)
            activity.render()
            assertFalse(activity.scrollState.canScrollBackward)
            assertFalse(activity.scrollState.canScrollForward)
            assertEquals(0, activity.loadRequests)

            // 按住手指向下轻拉（不调 up()），触发加载更早页
            val gesture = activity.beginTouchDrag(startX = 160f, startY = 160f)
            gesture.moveBy(dy = 60f, steps = 4)

            assertTrue("按住下拉未松手时应处于滚动会话中", activity.scrollState.isScrollInProgress)
            assertEquals(1, activity.loadRequests)

            // 补入前 48 条消息（0..47）：不得跳到会话开头 message-0，原先可见的 message-48..50 仍保持在当前视口内
            activity.completePage()
            activity.renderSinglePass()

            assertTrue(activity.scrollState.isScrollInProgress)
            val firstKeyAfterPrepend = activity.readingPosition().first as String
            assertTrue(
                "短页补齐后不得跳到会话开头 message-0 (实际首条可见为 $firstKeyAfterPrepend)",
                firstKeyAfterPrepend != "message-0",
            )
            val msg48TopAfterFill = requireNotNull(
                activity.boundsInRoot("message-48"),
            ).top

            // 同一根未抬起的手指继续向下拖动 60px，平滑向更早消息滚动
            gesture.moveBy(dy = 60f, steps = 3)
            assertTrue(activity.scrollState.isScrollInProgress)
            assertEquals(msg48TopAfterFill + 60f, requireNotNull(activity.boundsInRoot("message-48")).top, 1.0f)
        }

    class SteppableFlingBehavior : FlingBehavior {
        private val steps = Channel<Float?>(Channel.UNLIMITED)
        var isActive = false
            private set

        override suspend fun ScrollScope.performFling(initialVelocity: Float): Float {
            isActive = true
            val direction = sign(initialVelocity).let { if (it == 0f) -1f else it }
            try {
                while (true) {
                    val magnitude = steps.receive() ?: break
                    scrollBy(direction * magnitude)
                }
                return 0f
            } finally {
                isActive = false
            }
        }

        fun stepInFlingDirection(activity: HistoryActivity, magnitudePx: Float) {
            steps.trySend(magnitudePx)
            activity.render()
        }

        fun finish(activity: HistoryActivity) {
            steps.trySend(null)
            activity.render()
        }
    }

    private fun withHistoryActivity(block: (HistoryActivity) -> Unit) {
        val controller = Robolectric.buildActivity(HistoryActivity::class.java).setup().visible()
        val activity = controller.get()
        try {
            block(activity)
        } finally {
            activity.cancelActiveTouches()
            controller.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    class TouchDragSession(
        private val activity: HistoryActivity,
        private val downTime: Long,
        private var currentX: Float,
        private var currentY: Float,
    ) {
        private var active = true

        fun moveBy(dx: Float = 0f, dy: Float, steps: Int = 5, frameStepMs: Long = 16L, settleFrames: Int = 2) {
            repeat(steps) {
                currentX += dx / steps
                currentY += dy / steps
                activity.dispatchTouch(MotionEvent.ACTION_MOVE, downTime, currentX, currentY, frameStepMs, settleFrames)
            }
        }

        fun up(frameStepMs: Long = 8L) {
            if (!active) return
            active = false
            activity.dispatchTouch(MotionEvent.ACTION_UP, downTime, currentX, currentY, frameStepMs, settleFrames = 1)
        }

        fun cancelIfActive() {
            if (!active) return
            active = false
            activity.dispatchTouch(MotionEvent.ACTION_CANCEL, downTime, currentX, currentY)
        }
    }

    class HistoryActivity : ComponentActivity() {
        lateinit var scrollState: LazyListState
        internal lateinit var paging: ChatHistoryPaging
        var loadRequests = 0
        private var totalMessages by mutableStateOf(150)
        private var pageSize by mutableStateOf(50)
        private var itemHeight by mutableStateOf(48.dp)
        private var customFlingBehavior by mutableStateOf<FlingBehavior?>(null)
        private var sessionKey by mutableStateOf(0)
        private var startIndex by mutableStateOf(100)
        private var entries by mutableStateOf(entriesFrom(100, 150))
        private var loadState by mutableStateOf(ConversationHistoryLoadState.Idle)
        private var keepBottomAnchored by mutableStateOf(true)
        private lateinit var view: ComposeView

        val hasEarlier: Boolean
            get() = startIndex > 0

        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            view = ComposeView(this)
            setContentView(view)
            view.setContent {
                androidx.compose.runtime.key(sessionKey) {
                    scrollState = rememberLazyListState(
                        initialFirstVisibleItemIndex = entries.size,
                    )
                    val currentPaging = rememberChatHistoryPaging(
                        scrollState, entries, startIndex, entries.size, hasEarlier, loadState,
                        enabled = true, canReleasePages = true, keepBottomAnchored = keepBottomAnchored,
                        onBottomAnchorChanged = { keepBottomAnchored = it },
                        onLoadEarlier = {
                            loadRequests += 1
                            loadState = ConversationHistoryLoadState.Loading
                        },
                        onViewportChanged = {},
                    )
                    paging = currentPaging
                    LazyColumn(
                        state = scrollState,
                        flingBehavior = customFlingBehavior ?: ScrollableDefaults.flingBehavior(),
                        modifier = Modifier.fillMaxSize().nestedScroll(currentPaging.scrollConnection),
                    ) {
                        items(currentPaging.visibleEntries, key = { it.key }) { entry ->
                            Spacer(Modifier.fillMaxWidth().height(itemHeight).testTag(entry.key))
                        }
                        item(key = ChatBottomSentinelKey) { Spacer(Modifier.height(1.dp)) }
                    }
                }
            }
        }

        fun configure(
            totalMessages: Int,
            pageSize: Int,
            initialStart: Int,
            itemHeight: Dp,
            flingBehavior: FlingBehavior? = null,
        ) {
            this.totalMessages = totalMessages
            this.pageSize = pageSize
            this.itemHeight = itemHeight
            this.customFlingBehavior = flingBehavior
            this.startIndex = initialStart
            this.entries = entriesFrom(initialStart, totalMessages)
            this.loadState = ConversationHistoryLoadState.Idle
            this.keepBottomAnchored = true
            this.loadRequests = 0
            this.sessionKey += 1
            render()
        }

        fun completePage() {
            startIndex = (startIndex - pageSize).coerceAtLeast(0)
            entries = entriesFrom(startIndex, totalMessages)
            loadState = ConversationHistoryLoadState.Idle
        }

        private val activeTouches = mutableListOf<TouchDragSession>()

        fun beginTouchDrag(startX: Float, startY: Float): TouchDragSession {
            val downTime = SystemClock.uptimeMillis()
            dispatchTouch(MotionEvent.ACTION_DOWN, downTime, startX, startY)
            return TouchDragSession(this, downTime, startX, startY).also { activeTouches += it }
        }

        fun cancelActiveTouches() {
            activeTouches.toList().forEach { it.cancelIfActive() }
            activeTouches.clear()
        }

        fun dispatchTouch(
            action: Int,
            downTime: Long,
            x: Float,
            y: Float,
            stepMs: Long = 16L,
            settleFrames: Int = 2,
        ) {
            ShadowLooper.idleMainLooper(stepMs, TimeUnit.MILLISECONDS)
            val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0)
            try {
                view.dispatchTouchEvent(event)
            } finally {
                event.recycle()
            }
            repeat(settleFrames) { advanceFrame(16L) }
        }

        fun boundsInRoot(tag: String): Rect? = findSemanticsNode(tag)?.boundsInRoot

        fun positionInRoot(tag: String): Offset? = findSemanticsNode(tag)?.positionInRoot

        private fun findSemanticsNode(tag: String): SemanticsNode? {
            val root = findRoot(window.decorView) ?: return null
            fun find(node: SemanticsNode): SemanticsNode? {
                if (node.config.getOrNull(SemanticsProperties.TestTag) == tag) return node
                return node.children.firstNotNullOfOrNull(::find)
            }
            return find(root.semanticsOwner.unmergedRootSemanticsNode)
        }

        fun readingPosition(): Pair<Any, Int> = scrollState.layoutInfo.visibleItemsInfo.first {
            it.key != ChatBottomSentinelKey
        }.let { it.key to it.offset }

        fun renderSinglePass() {
            advanceFrame(16L)
        }

        fun advanceFrame(ms: Long) {
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
            ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)
            view.measure(
                View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
            )
            view.layout(0, 0, 320, 640)
            findRoot(window.decorView)?.measureAndLayoutForTest()
        }

        fun render() {
            advanceFrame(32L)
            advanceFrame(32L)
        }

        private fun findRoot(candidate: View): ViewRootForTest? {
            if (candidate is ViewRootForTest) return candidate
            if (candidate is ViewGroup) {
                for (index in 0 until candidate.childCount) {
                    findRoot(candidate.getChildAt(index))?.let { return it }
                }
            }
            return null
        }

        private fun entriesFrom(start: Int, endExclusive: Int): List<AgentTimelineEntry> =
            (start until endExclusive).map { AgentTimelineEntry.Message(UserMessageUi("message-$it", "$it")) }
    }
}
