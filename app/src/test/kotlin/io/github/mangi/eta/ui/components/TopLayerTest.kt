package io.github.mangi.eta.ui.components

import android.app.Application
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.data.model.AppearanceSettings
import io.github.mangi.eta.ui.app.AgentAppTheme
import io.github.mangi.eta.ui.app.LocalTopLayer
import io.github.mangi.eta.ui.components.chat.AgentContextUsageButton
import io.github.mangi.eta.ui.components.chat.ContextUsageStatsPopoverPopup
import io.github.mangi.eta.ui.components.chat.rememberInputBarPopupLayout
import io.github.mangi.eta.ui.model.AgentContextUsageUi
import io.github.mangi.eta.ui.model.SessionStatsSummaryUi
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowLooper
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.glassPopupAnchor
import top.yukonga.miuix.kmp.glass.rememberGlassPopupAnchor

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
@LooperMode(LooperMode.Mode.PAUSED)
class TopLayerTest {

    @Test
    fun topLayer_insideSubcomposeScaffold_propagatesPlainParamUpdateAfterLayoutRecomposition() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        val frameClock = BroadcastFrameClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + frameClock)
        val recomposer = Recomposer(scope.coroutineContext)

        var mounted by mutableStateOf(true)
        var show by mutableStateOf(false)
        val observedStates = mutableListOf<Pair<Boolean, Float>>()

        try {
            mount(activity, scope, recomposer) {
                val topLayer = remember { TopLayerState() }
                CompositionLocalProvider(LocalTopLayer provides topLayer) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        if (mounted) {
                            Scaffold(
                                modifier = Modifier.fillMaxSize(),
                                bottomBar = {
                                    SubcomposedPopupCaller(
                                        show = show,
                                        onObserved = { s, y -> observedStates += s to y },
                                    )
                                },
                            ) {
                                Box(Modifier.fillMaxSize())
                            }
                        }
                        TopLayerHost(state = topLayer)
                    }
                }
            }
            pumpFrames(activity, frameClock, count = 6)

            // 模拟切会话：销毁并重建 Scaffold 及其内部 TopLayer 调用点
            mounted = false
            pumpFrames(activity, frameClock, count = 4)

            observedStates.clear()
            mounted = true
            pumpFrames(activity, frameClock, count = 6)

            // 重建后打开弹层（仅改变 plain Boolean 参数 show）
            show = true
            pumpFrames(activity, frameClock, count = 6)

            assertTrue(
                "Expected TopLayerHost to observe updated layout bottomPx > 0, observed=$observedStates",
                observedStates.any { it.second > 0f },
            )
            assertEquals(true, observedStates.lastOrNull()?.first)
            assertTrue(
                "Expected popup text after show=true, visible=${collectAllTexts(activity)}",
                "popup-open" in collectAllTexts(activity),
            )
        } finally {
            teardown(controller, recomposer, scope)
        }
    }

    @Test
    fun contextUsageStatsPopover_opensRepeatedlyAcrossConversationSwitches() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        val frameClock = BroadcastFrameClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + frameClock)
        val recomposer = Recomposer(scope.coroutineContext)

        var conversationLoaded by mutableStateOf(true)
        val usage = sampleContextUsage()

        try {
            mount(activity, scope, recomposer) {
                AgentAppTheme(
                    appearance = AppearanceSettings(),
                    provideGlassHost = true,
                ) {
                    if (conversationLoaded) {
                        Scaffold(
                            modifier = Modifier.fillMaxSize(),
                            bottomBar = {
                                var containerTopPx by remember { mutableFloatStateOf(0f) }
                                Box(
                                    modifier = Modifier.onGloballyPositioned {
                                        containerTopPx = it.boundsInWindow().top
                                    },
                                ) {
                                    AgentContextUsageButton(
                                        usage = usage,
                                        inputContainerTopPx = containerTopPx,
                                        canCompact = true,
                                    )
                                }
                            },
                        ) {
                            Box(Modifier.fillMaxSize())
                        }
                    } else {
                        Box(Modifier.fillMaxSize())
                    }
                }
            }
            pumpFrames(activity, frameClock, count = 6)

            val tokenTitle = activity.getString(R.string.stats_token_usage)
            val compactAction = activity.getString(R.string.context_compact_action)

            // 连续切会话 3 次（含首次直接打开），每次重建输入区后点击圆环均应正常弹出并可再次关闭
            repeat(3) { cycle ->
                if (cycle > 0) {
                    conversationLoaded = false
                    pumpFrames(activity, frameClock, count = 4)
                    conversationLoaded = true
                    pumpFrames(activity, frameClock, count = 6)
                }

                val ringButton = findContextUsageRingButton(activity)
                assertEquals(true, ringButton.config[SemanticsActions.OnClick].action?.invoke())
                pumpFrames(activity, frameClock, count = 8)

                val visibleTexts = collectAllTexts(activity)
                assertTrue(
                    "Cycle $cycle: expected stats popover title '$tokenTitle', visible=$visibleTexts",
                    tokenTitle in visibleTexts,
                )
                assertTrue(
                    "Cycle $cycle: expected compact action '$compactAction', visible=$visibleTexts",
                    compactAction in visibleTexts,
                )

                // 点击圆环关闭后，弹层应可顺利收起，避免状态卡死在打开态
                assertEquals(true, ringButton.config[SemanticsActions.OnClick].action?.invoke())
                pumpFrames(activity, frameClock, count = 40)
                assertFalse(
                    "Cycle $cycle: expected stats popover dismissed after second click",
                    tokenTitle in collectAllTexts(activity),
                )
            }
        } finally {
            teardown(controller, recomposer, scope)
        }
    }

    @Test
    fun topLayer_preservesRememberedStateAcrossParamUpdates() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        val frameClock = BroadcastFrameClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + frameClock)
        val recomposer = Recomposer(scope.coroutineContext)

        var show by mutableStateOf(false)
        val rememberedInstances = mutableListOf<Any>()

        try {
            mount(activity, scope, recomposer) {
                val topLayer = remember { TopLayerState() }
                CompositionLocalProvider(LocalTopLayer provides topLayer) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        Scaffold(
                            modifier = Modifier.fillMaxSize(),
                            bottomBar = {
                                PlainStateRetentionCaller(
                                    show = show,
                                    onRemembered = { rememberedInstances += it },
                                )
                            },
                        ) {
                            Box(Modifier.fillMaxSize())
                        }
                        TopLayerHost(state = topLayer)
                    }
                }
            }
            pumpFrames(activity, frameClock, count = 6)
            show = true
            pumpFrames(activity, frameClock, count = 6)
            show = false
            pumpFrames(activity, frameClock, count = 6)
            show = true
            pumpFrames(activity, frameClock, count = 6)

            assertTrue("Expected multiple renders across show toggles", rememberedInstances.size >= 3)
            val first = rememberedInstances.first()
            rememberedInstances.forEach { instance ->
                assertSame("TopLayer entry must keep composition identity across updates", first, instance)
            }
        } finally {
            teardown(controller, recomposer, scope)
        }
    }

    @Test
    fun topLayer_isolatesSiblingEntriesAndAvoidsRedundantSameCompositionRecompose() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        val frameClock = BroadcastFrameClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + frameClock)
        val recomposer = Recomposer(scope.coroutineContext)

        var countA by mutableIntStateOf(0)
        var renderA = 0
        var renderB = 0
        var lastObservedA = -1
        val onRenderA: (Int) -> Unit = {
            renderA++
            lastObservedA = it
        }
        val onRenderB: (Int) -> Unit = { renderB++ }

        try {
            mount(activity, scope, recomposer) {
                val topLayer = remember { TopLayerState() }
                CompositionLocalProvider(LocalTopLayer provides topLayer) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        IsolatedEntryCaller(
                            value = countA,
                            onRender = onRenderA,
                        )
                        IsolatedEntryCaller(
                            value = 99,
                            onRender = onRenderB,
                        )
                        TopLayerHost(state = topLayer)
                    }
                }
            }
            pumpFrames(activity, frameClock, count = 6)
            val baselineA = renderA
            val baselineB = renderB

            countA = 1
            pumpFrames(activity, frameClock, count = 6)

            assertEquals(1, lastObservedA)
            assertEquals("Same-composition update should recompose entry A once", baselineA + 1, renderA)
            assertEquals("Updating entry A must not recompose sibling entry B", baselineB, renderB)
        } finally {
            teardown(controller, recomposer, scope)
        }
    }

    @Test
    fun topLayer_crossCompositionTokenUpdateDoesNotRecomposeSiblingEntry() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        val frameClock = BroadcastFrameClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + frameClock)
        val recomposer = Recomposer(scope.coroutineContext)

        var showA by mutableStateOf(false)
        var renderB = 0
        var lastShowA = false
        val onRenderB: (Int) -> Unit = { renderB++ }

        try {
            mount(activity, scope, recomposer) {
                val topLayer = remember { TopLayerState() }
                CompositionLocalProvider(LocalTopLayer provides topLayer) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        IsolatedEntryCaller(value = 99, onRender = onRenderB)
                        Scaffold(
                            modifier = Modifier.fillMaxSize(),
                            bottomBar = {
                                SubcomposedPopupCaller(
                                    show = showA,
                                    onObserved = { s, _ -> lastShowA = s },
                                )
                            },
                        ) {
                            Box(Modifier.fillMaxSize())
                        }
                        TopLayerHost(state = topLayer)
                    }
                }
            }
            pumpFrames(activity, frameClock, count = 6)
            val baselineB = renderB

            showA = true
            pumpFrames(activity, frameClock, count = 6)

            assertTrue("Expected cross-composition entry A to observe showA=true", lastShowA)
            assertEquals("Cross-composition syncedToken update must not recompose sibling entry B", baselineB, renderB)
        } finally {
            teardown(controller, recomposer, scope)
        }
    }

    @Test
    fun topLayer_fallsBackInlineWhenNoHostProvided() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        val frameClock = BroadcastFrameClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + frameClock)
        val recomposer = Recomposer(scope.coroutineContext)

        var show by mutableStateOf(false)

        try {
            mount(activity, scope, recomposer) {
                AgentAppTheme(appearance = AppearanceSettings(), provideGlassHost = false) {
                    PlainParamTopLayerWrapper(
                        show = show,
                        bottomPx = 10f,
                        onObserved = { _, _ -> },
                    )
                }
            }
            pumpFrames(activity, frameClock, count = 4)
            assertFalse("popup-open" in collectAllTexts(activity))

            show = true
            pumpFrames(activity, frameClock, count = 4)
            assertTrue("popup-open" in collectAllTexts(activity))
        } finally {
            teardown(controller, recomposer, scope)
        }
    }

    @Test
    fun contextUsageStatsPopover_onMeasuredFeedbackConvergesWithoutLoop() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        val frameClock = BroadcastFrameClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + frameClock)
        val recomposer = Recomposer(scope.coroutineContext)

        var show by mutableStateOf(false)
        var measuredCount = 0
        var lastMeasuredHeight = 0f
        val usage = sampleContextUsage()

        try {
            mount(activity, scope, recomposer) {
                AgentAppTheme(
                    appearance = AppearanceSettings(),
                    provideGlassHost = true,
                ) {
                    Scaffold(
                        modifier = Modifier.fillMaxSize(),
                        bottomBar = {
                            var containerTopPx by remember { mutableFloatStateOf(0f) }
                            var buttonTopPx by remember { mutableFloatStateOf(0f) }
                            var buttonBottomPx by remember { mutableFloatStateOf(0f) }
                            var measuredHeightPx by remember { mutableFloatStateOf(0f) }
                            val anchor = rememberGlassPopupAnchor()
                            val popupLayout = rememberInputBarPopupLayout(
                                inputContainerTopPx = containerTopPx,
                                anchorTopPx = buttonTopPx,
                                anchorBottomPx = buttonBottomPx,
                                measuredHeightPx = measuredHeightPx,
                            )
                            Box(
                                modifier = Modifier.onGloballyPositioned {
                                    containerTopPx = it.boundsInWindow().top
                                },
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .glassPopupAnchor(anchor = anchor, cornerRadius = 17.dp)
                                        .onGloballyPositioned {
                                            val bounds = it.boundsInWindow()
                                            buttonTopPx = bounds.top
                                            buttonBottomPx = bounds.bottom
                                        },
                                )
                                ContextUsageStatsPopoverPopup(
                                    usage = usage,
                                    summaryText = "12K / 128K · 9.4%",
                                    detailText = "12K / 128K · 9.4%",
                                    canCompact = true,
                                    onCompact = {},
                                    onDismissRequest = { show = false },
                                    show = show,
                                    anchor = anchor,
                                    anchorContent = { Box(Modifier.size(16.dp)) },
                                    gap = popupLayout.gap,
                                    maxHeight = popupLayout.maxHeight,
                                    onMeasured = {
                                        measuredCount++
                                        lastMeasuredHeight = it.height
                                        measuredHeightPx = it.height
                                    },
                                )
                            }
                        },
                    ) {
                        Box(Modifier.fillMaxSize())
                    }
                }
            }
            pumpFrames(activity, frameClock, count = 6)

            show = true
            // 跑完入场动画帧使浮层稳定
            pumpFrames(activity, frameClock, count = 40)
            assertTrue("Expected positive measured popup height, got $lastMeasuredHeight", lastMeasuredHeight > 0f)

            val settledCount = measuredCount
            // 稳定后再泵空闲帧，不应出现 onMeasured -> gap 无限反馈重测
            pumpIdleSnapshots(frameClock, count = 10)
            assertEquals(
                "Expected no extra measurement feedback loop once settled",
                settledCount,
                measuredCount,
            )
        } finally {
            teardown(controller, recomposer, scope)
        }
    }

    @Composable
    private fun SubcomposedPopupCaller(
        show: Boolean,
        onObserved: (Boolean, Float) -> Unit,
    ) {
        var bottomPx by remember { mutableFloatStateOf(0f) }
        Box(
            modifier = Modifier
                .size(48.dp)
                .onGloballyPositioned { bottomPx = it.boundsInWindow().bottom },
        )
        PlainParamTopLayerWrapper(
            show = show,
            bottomPx = bottomPx,
            onObserved = onObserved,
        )
    }

    @Composable
    private fun PlainParamTopLayerWrapper(
        show: Boolean,
        bottomPx: Float,
        onObserved: (Boolean, Float) -> Unit,
    ) {
        TopLayer {
            onObserved(show, bottomPx)
            if (show) {
                Text("popup-open")
            }
        }
    }

    @Composable
    private fun PlainStateRetentionCaller(
        show: Boolean,
        onRemembered: (Any) -> Unit,
    ) {
        var bottomPx by remember { mutableFloatStateOf(0f) }
        Box(
            modifier = Modifier
                .size(48.dp)
                .onGloballyPositioned { bottomPx = it.boundsInWindow().bottom },
        )
        TopLayer {
            val token = remember { Any() }
            onRemembered(token)
            if (show && bottomPx >= 0f) {
                Text("retained")
            }
        }
    }

    @Composable
    private fun IsolatedEntryCaller(
        value: Int,
        onRender: (Int) -> Unit,
    ) {
        TopLayer {
            onRender(value)
        }
    }

    private fun sampleContextUsage(): AgentContextUsageUi = AgentContextUsageUi(
        contextTokens = 12_000,
        contextWindow = 128_000,
        sessionStats = SessionStatsSummaryUi(
            turns = 2,
            steps = 3,
            promptTokens = 10_000,
            uncachedInputTokens = 8_000,
            cachedTokens = 2_000,
            outputTokens = 2_000,
            llmMs = 1_500,
            ttftMs = 400,
            ttftSteps = 2,
            decodeMs = 1_000,
            decodeTokens = 2_000,
            hasTokenUsage = true,
        ),
    )

    private fun findContextUsageRingButton(activity: ComponentActivity): SemanticsNode =
        collectSemanticsNodes(activity.window.decorView).firstOrNull { node ->
            node.config.contains(SemanticsActions.OnClick) &&
                node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any {
                    it.contains("12") || it.contains("上下文") || it.contains("Context")
                }
        } ?: error("Expected context usage ring button, nodes=${collectAllTexts(activity)}")

    private fun mount(
        activity: ComponentActivity,
        scope: CoroutineScope,
        recomposer: Recomposer,
        content: @Composable () -> Unit,
    ) {
        scope.launch { recomposer.runRecomposeAndApplyChanges() }
        val composeView = ComposeView(activity).apply {
            setParentCompositionContext(recomposer)
            setContent(content)
        }
        activity.setContentView(composeView)
    }

    private fun teardown(
        controller: org.robolectric.android.controller.ActivityController<ComponentActivity>,
        recomposer: Recomposer,
        scope: CoroutineScope,
    ) {
        recomposer.cancel()
        scope.cancel()
        ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
        controller.pause().stop().destroy()
        ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
    }

    private fun pumpFrames(
        activity: ComponentActivity,
        frameClock: BroadcastFrameClock,
        count: Int = 4,
    ) {
        val looper = shadowOf(Looper.getMainLooper())
        repeat(count) {
            Snapshot.sendApplyNotifications()
            looper.idle()
            ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
            frameClock.sendFrame(SystemClock.uptimeMillis() * 1_000_000L)
            measureAndLayoutActivity(activity)
            looper.idle()
        }
    }

    private fun pumpIdleSnapshots(
        frameClock: BroadcastFrameClock,
        count: Int,
    ) {
        val looper = shadowOf(Looper.getMainLooper())
        repeat(count) {
            Snapshot.sendApplyNotifications()
            looper.idle()
            ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
            frameClock.sendFrame(SystemClock.uptimeMillis() * 1_000_000L)
            looper.idle()
        }
    }

    private fun measureAndLayoutActivity(activity: ComponentActivity) {
        val decor = activity.window.decorView
        forceLayoutTree(decor)
        val widthSpec = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.EXACTLY)
        decor.measure(widthSpec, heightSpec)
        decor.layout(0, 0, 1080, 2400)
    }

    private fun forceLayoutTree(view: View) {
        view.forceLayout()
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                forceLayoutTree(view.getChildAt(i))
            }
        }
    }

    private fun collectAllTexts(activity: ComponentActivity): List<String> =
        collectSemanticsNodes(activity.window.decorView).flatMap { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
                node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        }

    private fun collectSemanticsNodes(root: View): List<SemanticsNode> {
        val result = mutableListOf<SemanticsNode>()
        fun visitView(view: View) {
            if (view is AbstractComposeView) {
                val child = view.getChildAt(0)
                if (child != null) {
                    try {
                        val ownerField = child.javaClass.getMethod("getSemanticsOwner")
                        val semanticsOwner = ownerField.invoke(child)
                        val mergedRoot = semanticsOwner.javaClass
                            .getMethod("getRootSemanticsNode")
                            .invoke(semanticsOwner) as SemanticsNode
                        fun collect(node: SemanticsNode) {
                            result.add(node)
                            node.children.forEach(::collect)
                        }
                        collect(mergedRoot)
                    } catch (_: Throwable) {
                        // 忽略尚未初始化语义树的子视图
                    }
                }
            }
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) {
                    visitView(view.getChildAt(i))
                }
            }
        }
        visitView(root)
        return result
    }
}
