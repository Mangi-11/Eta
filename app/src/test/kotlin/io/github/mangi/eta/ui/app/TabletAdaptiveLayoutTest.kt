package io.github.mangi.eta.ui.app

import android.content.res.Configuration
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.EtaApp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeWire
import io.github.mangi.eta.data.model.AppearanceSettings
import io.github.mangi.eta.data.model.AppearanceThemeMode
import io.github.mangi.eta.ui.components.chat.resolveHomeGreetingRes
import io.github.mangi.eta.ui.components.pane.ConversationSidePaneScaffold
import java.util.Calendar
import io.github.mangi.eta.ui.components.pane.rememberConversationPaneState
import io.github.mangi.eta.ui.layout.rememberIsWideScreen
import io.github.mangi.eta.ui.layout.rememberWindowWidthDp
import io.github.mangi.eta.ui.model.ConversationModeUi
import io.github.mangi.eta.ui.model.ConversationPaneUiState
import io.github.mangi.eta.ui.model.ConversationSummaryUi
import io.github.mangi.eta.ui.screens.settings.AppearanceSettingsScreen
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowLooper
import org.robolectric.util.ReflectionHelpers
import top.yukonga.miuix.kmp.basic.Text

@RunWith(RobolectricTestRunner::class)
@Config(application = EtaApp::class, sdk = [36], qualifiers = "w960dp-h600dp-xhdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class TabletAdaptiveLayoutTest {
    private var frameTimeNanos: Long = 16_000_000L

    @Test
    @Config(qualifiers = "w600dp-h960dp-xhdpi")
    fun rememberIsWideScreenUsesUnscaledPlatformDensityWhenAppDensityScaled() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        val frameClock = BroadcastFrameClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + frameClock)
        val recomposer = Recomposer(scope.coroutineContext)

        var appearance by mutableStateOf(
            AppearanceSettings(
                themeMode = AppearanceThemeMode.LIGHT,
                densityScale = 1.1f,
            ),
        )
        var observedWide by mutableStateOf(false)
        var observedWindowWidthDp by mutableStateOf(0.dp)
        var observedAppDensity by mutableStateOf(0f)

        try {
            mountWithDeterministicRecomposer(activity, scope, recomposer) {
                AgentAppTheme(appearance = appearance) {
                    observedWide = rememberIsWideScreen()
                    observedWindowWidthDp = rememberWindowWidthDp()
                    observedAppDensity = LocalDensity.current.density
                    Box(Modifier.fillMaxSize())
                }
            }
            pumpFrames(activity, frameClock, frames = 4)

            // 600dp 窗口在 xhdpi 下为 1200px；应用内密度放大到 1.1x（2.2f）后，窗口断点仍按系统原始密度 2.0f 判定为宽屏。
            assertEquals(2.2f, observedAppDensity, 0.001f)
            assertEquals(600f, observedWindowWidthDp.value, 0.5f)
            assertTrue("600dp tablet should stay wide when densityScale = 1.1f", observedWide)

            // 窄于 600dp 的窗口即使将应用内密度缩小到 0.8x（1.6f），也不应误触发宽屏布局。
            applyRuntimeQualifiers(activity, "w580dp-h960dp-xhdpi")
            appearance = appearance.copy(densityScale = 0.8f)
            pumpFrames(activity, frameClock, frames = 4)

            assertEquals(1.6f, observedAppDensity, 0.001f)
            assertEquals(580f, observedWindowWidthDp.value, 0.5f)
            assertFalse("580dp window should stay narrow even when densityScale = 0.8f", observedWide)
        } finally {
            tearDownActivity(controller, scope, recomposer)
        }
    }

    @Test
    @Config(qualifiers = "w960dp-h600dp-xhdpi")
    fun tabletDockedConversationSidePaneKeepsSidebarAndChatSimultaneouslyInteractiveAndAnimatesToggle() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        val frameClock = BroadcastFrameClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + frameClock)
        val recomposer = Recomposer(scope.coroutineContext)

        var dockedExpanded by mutableStateOf(true)
        var selectedConversationId: String? = null
        var chatClicks = 0
        val paneState = ConversationPaneUiState(
            conversations = listOf(
                ConversationSummaryUi(
                    id = "conv-tablet-1",
                    title = "平板分栏测试会话",
                    preview = "验证并排交互",
                    timeLabel = "今天",
                    updatedAtMillis = System.currentTimeMillis(),
                    mode = ConversationModeUi.Chat,
                ),
            ),
            selectedConversationId = "conv-tablet-1",
            searchQuery = "",
        )

        try {
            mountWithDeterministicRecomposer(activity, scope, recomposer) {
                AgentAppTheme(appearance = AppearanceSettings(themeMode = AppearanceThemeMode.LIGHT)) {
                    ConversationSidePaneScaffold(
                        state = paneState,
                        paneState = rememberConversationPaneState(initialOpen = false),
                        backHandlerEnabled = true,
                        onSearchChange = {},
                        onNewConversation = {},
                        onConversationSelected = { selectedConversationId = it },
                        onConversationTogglePin = {},
                        onConversationRename = {},
                        onConversationExport = {},
                        onConversationDelete = {},
                        onOpenSettings = {},
                        onOpenModelProviders = {},
                        onOpenPermissions = {},
                        dockedExpanded = dockedExpanded,
                        onToggleDocked = { dockedExpanded = !dockedExpanded },
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .clickable { chatClicks++ },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(text = "主舞台聊天交互区")
                        }
                    }
                }
            }
            pumpFrames(activity, frameClock, frames = 8)

            // 960dp * 0.28 = 268.8dp -> coerceIn(280.dp, 320.dp) = 280.dp = 560px (xhdpi)
            val expectedPaneWidthPx = 560f
            val sidebarRow = findNodeWithText(activity, "平板分栏测试会话")
            val chatStage = findClickableNodeWithText(activity, "主舞台聊天交互区")
            assertNotNull("Docked sidebar conversation item should be visible in semantics", sidebarRow)
            assertNotNull("Docked chat stage should remain in semantics while sidebar is open", chatStage)
            assertEquals(expectedPaneWidthPx, chatStage!!.boundsInWindow.left, 2f)
            assertEquals(1920f - expectedPaneWidthPx, chatStage.boundsInWindow.width, 2f)

            // 停靠展开态下侧栏与主舞台同时响应点击，不存在模态遮罩拦截或语义清空。
            clickByLabel(activity, "平板分栏测试会话")
            clickByLabel(activity, "主舞台聊天交互区")
            assertEquals("conv-tablet-1", selectedConversationId)
            assertEquals(1, chatClicks)

            // 收起停靠侧栏：弹簧过渡期主舞台左边界平滑左移，收起完成后占满全宽且侧栏移出语义树。
            dockedExpanded = false
            pumpFrames(activity, frameClock, frames = 4)
            val midCollapseLeft = findClickableNodeWithText(activity, "主舞台聊天交互区")!!.boundsInWindow.left
            assertTrue(
                "Expected smooth intermediate collapse position between 0 and $expectedPaneWidthPx, got $midCollapseLeft",
                midCollapseLeft in 1f..(expectedPaneWidthPx - 1f),
            )

            pumpFrames(activity, frameClock, frames = 40)
            val collapsedChat = findClickableNodeWithText(activity, "主舞台聊天交互区")!!
            assertEquals(0f, collapsedChat.boundsInWindow.left, 1f)
            assertEquals(1920f, collapsedChat.boundsInWindow.width, 1f)
            assertEquals(
                "Collapsed docked panel semantics must be cleared",
                null,
                findNodeWithText(activity, "平板分栏测试会话"),
            )

            // 再次展开停靠侧栏：平滑恢复并排分栏尺寸与双侧可交互态。
            dockedExpanded = true
            pumpFrames(activity, frameClock, frames = 40)
            val reExpandedChat = findClickableNodeWithText(activity, "主舞台聊天交互区")!!
            assertEquals(expectedPaneWidthPx, reExpandedChat.boundsInWindow.left, 2f)
            assertNotNull(findNodeWithText(activity, "平板分栏测试会话"))
        } finally {
            tearDownActivity(controller, scope, recomposer)
        }
    }

    @Test
    @Config(qualifiers = "w960dp-h600dp-xhdpi")
    fun dualPaneSettingsRendersSideBySideSuppressesRootDetailBackAndMigratesAcrossRotation() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        val appInfo = activity.application.applicationInfo
        val previousLocaleConfig = ReflectionHelpers.getField<Int>(appInfo, "localeConfigRes")
        val frameClock = BroadcastFrameClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + frameClock)
        val recomposer = Recomposer(scope.coroutineContext)

        try {
            shadowOf(RuntimeEnvironment.getApplication()).declareComponentUnbindable(
                AgentRuntimeWire.serviceIntent().component,
            )
            ReflectionHelpers.setField(appInfo, "localeConfigRes", R.xml.locales_config)
            mountWithDeterministicRecomposer(activity, scope, recomposer) {
                AgentAppTheme(
                    appearance = AppearanceSettings(themeMode = AppearanceThemeMode.LIGHT),
                    provideGlassHost = true,
                ) {
                    AgentAppRoot()
                }
            }
            pumpFrames(activity, frameClock, frames = 12)

            val settingsRouteLabel = activity.getString(R.string.route_settings)
            val homePromptLabel = activity.getString(
                resolveHomeGreetingRes(Calendar.getInstance().get(Calendar.HOUR_OF_DAY)),
            )
            assertNotNull("Tablet Home docked sidebar should expose Settings button", findNodeWithLabel(activity, settingsRouteLabel))
            assertNotNull("Tablet Home chat stage should render simultaneously", findNodeWithText(activity, homePromptLabel))

            // 从平板停靠侧栏进入设置页：左侧主列表与右侧空状态提示并排呈现。
            clickByLabel(activity, settingsRouteLabel)
            pumpFrames(activity, frameClock, frames = 40)

            val settingsTitle = activity.getString(R.string.ui_set_up_7debf9)
            val emptyHint = activity.getString(R.string.settings_select_item_hint)
            val backLabel = activity.getString(R.string.action_back)
            val appearanceTitle = activity.getString(R.string.appearance_title)
            val speechTitle = activity.getString(R.string.speech_settings_title)
            val speechRecognitionTitle = activity.getString(R.string.speech_recognition_title)

            val leftTitleBounds = findNodeWithText(activity, settingsTitle)?.boundsInWindow
            val hintBounds = findNodeWithText(activity, emptyHint)?.boundsInWindow
            assertNotNull("Expected left master Settings title", leftTitleBounds)
            assertNotNull("Expected right detail placeholder hint", hintBounds)
            assertTrue(
                "Master Settings and detail placeholder must sit side-by-side: left=$leftTitleBounds right=$hintBounds",
                leftTitleBounds!!.right < hintBounds!!.left,
            )
            assertEquals("Only left master pane should show back button initially", 1, findBackButtons(activity, backLabel).size)

            // 点击左侧条目在右栏打开根详情页（depth == 1）：隐藏冗余顶栏返回键。
            scrollAndClickInMasterSettings(activity, frameClock, appearanceTitle)
            pumpFrames(activity, frameClock, frames = 12)

            assertEquals("Empty placeholder should disappear once detail item opens", null, findNodeWithText(activity, emptyHint))
            val lightPreviewBounds = findNodeWithText(activity, activity.getString(R.string.appearance_theme_light))?.boundsInWindow
            assertNotNull("Appearance detail content should render in right pane", lightPreviewBounds)
            assertTrue(
                "Right detail content must render to the right of master list",
                lightPreviewBounds!!.left > leftTitleBounds.right,
            )
            assertEquals(
                "Right root detail page (depth == 1) must hide redundant TopBarBackButton",
                1,
                findBackButtons(activity, backLabel).size,
            )

            // 切换到语音设置并在右栏继续深入三级页（depth == 2）：右栏显示返回键，点击仅退回语音根详情页。
            scrollAndClickInMasterSettings(activity, frameClock, speechTitle)
            pumpFrames(activity, frameClock, frames = 12)
            assertEquals(1, findBackButtons(activity, backLabel).size)

            clickByLabel(activity, speechRecognitionTitle)
            pumpFrames(activity, frameClock, frames = 40)

            val nestedBackButtons = findBackButtons(activity, backLabel).sortedBy { it.boundsInWindow.left }
            assertEquals(
                "Drilling into 3rd-level detail (depth == 2) must show right-pane TopBarBackButton",
                2,
                nestedBackButtons.size,
            )
            assertTrue(
                "Right-pane back button should sit in the right detail pane",
                nestedBackButtons[1].boundsInWindow.left > 600f,
            )

            // 旋至窄屏竖屏（420dp < 761dp）：无缝将右栏详情栈迁移回主导航栈，保留当前三级子页面不丢失。
            applyRuntimeQualifiers(activity, "w420dp-h880dp-xhdpi")
            pumpFrames(activity, frameClock, frames = 12)

            assertNotNull(
                "Active 3rd-level detail title must survive wide -> narrow rotation",
                findNodeWithText(activity, speechRecognitionTitle),
            )
            assertEquals(
                "Master Settings list should not remain side-by-side on narrow screen",
                null,
                findNodeWithText(activity, settingsTitle),
            )
            // 窄屏下顶层三级详情页自带返回按钮，且左移脱离右栏范围（x < 100px）。
            val narrowTopBackButton = findBackButtons(activity, backLabel).last()
            assertTrue(
                "Expected full-screen detail back button near left edge on narrow screen, got ${narrowTopBackButton.boundsInWindow}",
                narrowTopBackButton.boundsInWindow.left < 100f,
            )

            // 再旋回平板横屏（960dp >= 761dp）：主导航栈尾部详情路径自动迁回右栏并恢复双栏主从视图。
            applyRuntimeQualifiers(activity, "w960dp-h600dp-xhdpi")
            pumpFrames(activity, frameClock, frames = 12)

            assertNotNull("Master Settings should reappear on left after rotating back to wide", findNodeWithText(activity, settingsTitle))
            assertNotNull("3rd-level SpeechRecognition detail must stay active on right after rotating back to wide", findNodeWithText(activity, speechRecognitionTitle))
            val restoredBackButtons = findBackButtons(activity, backLabel).sortedBy { it.boundsInWindow.left }
            assertEquals(2, restoredBackButtons.size)

            // 点击右栏返回按钮：退回语音根详情页（depth == 1），右栏返回键隐藏。
            val poppedRight = restoredBackButtons[1].config[SemanticsActions.OnClick].action?.invoke()
            assertEquals(true, poppedRight)
            pumpFrames(activity, frameClock, frames = 40)
            assertEquals(1, findBackButtons(activity, backLabel).size)

            // 点击左栏返回按钮退出设置页：退场滑出动画期间右栏不得闪烁回“选择一个设置项”空状态。
            val exitSettingsButton = findBackButtons(activity, backLabel).single()
            assertEquals(true, exitSettingsButton.config[SemanticsActions.OnClick].action?.invoke())
            pumpFrames(activity, frameClock, frames = 3)
            assertEquals(
                "Exiting Dual-Pane Settings must not flash empty placeholder mid-transition",
                null,
                findNodeWithText(activity, emptyHint),
            )
            pumpFrames(activity, frameClock, frames = 40)
            assertNotNull("Should return to Home after exiting Settings", findNodeWithText(activity, homePromptLabel))

            // 退场彻底卸载后重新打开设置页：右栏已清理完毕并恢复初始空状态提示。
            clickByLabel(activity, settingsRouteLabel)
            pumpFrames(activity, frameClock, frames = 40)
            assertNotNull("Re-opening Dual-Pane Settings should start with clean placeholder", findNodeWithText(activity, emptyHint))
        } finally {
            ReflectionHelpers.setField(appInfo, "localeConfigRes", previousLocaleConfig)
            tearDownActivity(controller, scope, recomposer)
        }
    }

    @Test
    @Config(qualifiers = "w800dp-h600dp-xhdpi")
    fun appearanceSettingsUsesContainerWidthRatherThanGlobalWindowWidthForPreviewRatio() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        val frameClock = BroadcastFrameClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + frameClock)
        val recomposer = Recomposer(scope.coroutineContext)
        var constrainToDetailPane by mutableStateOf(true)

        try {
            mountWithDeterministicRecomposer(activity, scope, recomposer) {
                AgentAppTheme(appearance = AppearanceSettings(themeMode = AppearanceThemeMode.LIGHT)) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        Box(
                            modifier = if (constrainToDetailPane) {
                                Modifier.width(460.dp).fillMaxHeight()
                            } else {
                                Modifier.fillMaxSize()
                            },
                        ) {
                            AppearanceSettingsScreen(onBack = {})
                        }
                    }
                }
            }
            pumpFrames(activity, frameClock, frames = 6)

            val lightLabel = activity.getString(R.string.appearance_theme_light)
            val narrowPaneCardBounds: Rect = findClickableNodeWithLabel(activity, lightLabel)!!.boundsInWindow
            assertTrue(
                "460dp Dual-Pane detail container should keep 1:1 preview card (taller than wide), got $narrowPaneCardBounds",
                narrowPaneCardBounds.height > narrowPaneCardBounds.width,
            )

            constrainToDetailPane = false
            pumpFrames(activity, frameClock, frames = 6)
            val fullTabletCardBounds: Rect = findClickableNodeWithLabel(activity, lightLabel)!!.boundsInWindow
            assertTrue(
                "800dp full-width container (>= 560dp) should switch to 2:1 wide preview card, got $fullTabletCardBounds",
                fullTabletCardBounds.width > fullTabletCardBounds.height,
            )
        } finally {
            tearDownActivity(controller, scope, recomposer)
        }
    }

    private fun scrollAndClickInMasterSettings(
        activity: ComponentActivity,
        frameClock: BroadcastFrameClock,
        targetLabel: String,
    ) {
        for (index in 0..12 step 3) {
            val existing = findClickableNodeWithLabel(activity, targetLabel)
            if (existing != null) {
                val clicked = existing.config[SemanticsActions.OnClick].action?.invoke()
                assertEquals(true, clicked)
                return
            }
            val masterLazyList = collectSemanticsNodes(activity.window.decorView)
                .lastOrNull { node ->
                    node.boundsInWindow.left < 760f &&
                        node.config.contains(SemanticsActions.ScrollToIndex)
                } ?: break
            val scrolled = masterLazyList.config[SemanticsActions.ScrollToIndex].action?.invoke(index)
            assertEquals(true, scrolled)
            pumpFrames(activity, frameClock, frames = 4)
        }
        clickByLabel(activity, targetLabel)
    }

    private fun applyRuntimeQualifiers(activity: ComponentActivity, qualifiers: String) {
        RuntimeEnvironment.setQualifiers(qualifiers)
        val appResources = RuntimeEnvironment.getApplication().resources
        val newConfig = Configuration(appResources.configuration)
        @Suppress("DEPRECATION")
        activity.resources.updateConfiguration(newConfig, appResources.displayMetrics)
        activity.onConfigurationChanged(newConfig)
        dispatchConfigurationChangedTree(activity.window.decorView, newConfig)
    }

    private fun dispatchConfigurationChangedTree(view: View, newConfig: Configuration) {
        view.dispatchConfigurationChanged(newConfig)
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                dispatchConfigurationChangedTree(view.getChildAt(i), newConfig)
            }
        }
    }

    private fun mountWithDeterministicRecomposer(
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

    private fun tearDownActivity(
        controller: org.robolectric.android.controller.ActivityController<ComponentActivity>,
        scope: CoroutineScope,
        recomposer: Recomposer,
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
        frames: Int = 4,
    ) {
        val looper = shadowOf(Looper.getMainLooper())
        repeat(frames) {
            Snapshot.sendApplyNotifications()
            looper.idle()
            ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
            frameTimeNanos += 16_000_000L
            frameClock.sendFrame(frameTimeNanos)
            measureAndLayoutActivity(activity)
            looper.idle()
        }
    }

    private fun measureAndLayoutActivity(activity: ComponentActivity) {
        val metrics = activity.resources.displayMetrics
        val widthPx = metrics.widthPixels
        val heightPx = metrics.heightPixels
        val decor = activity.window.decorView
        forceLayoutTree(decor)
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY),
        )
        decor.layout(0, 0, widthPx, heightPx)
    }

    private fun forceLayoutTree(view: View) {
        view.forceLayout()
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                forceLayoutTree(view.getChildAt(i))
            }
        }
    }

    private fun findBackButtons(activity: ComponentActivity, backLabel: String): List<SemanticsNode> =
        collectSemanticsNodes(activity.window.decorView).filter { node ->
            node.config.contains(SemanticsActions.OnClick) &&
                node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it == backLabel }
        }

    private fun findNodeWithText(activity: ComponentActivity, text: String): SemanticsNode? =
        collectSemanticsNodes(activity.window.decorView).firstOrNull { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text }
        }

    private fun findNodeWithLabel(activity: ComponentActivity, label: String): SemanticsNode? =
        collectSemanticsNodes(activity.window.decorView).firstOrNull { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label } ||
                node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it == label }
        }

    private fun findClickableNodeWithText(activity: ComponentActivity, text: String): SemanticsNode? =
        collectSemanticsNodes(activity.window.decorView).firstOrNull { node ->
            node.config.contains(SemanticsActions.OnClick) &&
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text }
        }

    private fun findClickableNodeWithLabel(activity: ComponentActivity, label: String): SemanticsNode? =
        collectSemanticsNodes(activity.window.decorView).firstOrNull { node ->
            node.config.contains(SemanticsActions.OnClick) && (
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label } ||
                    node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it == label }
                )
        }

    private fun clickByLabel(activity: ComponentActivity, label: String) {
        val target = findClickableNodeWithLabel(activity, label)
            ?: error("Expected clickable node with label '$label'")
        val clicked = target.config[SemanticsActions.OnClick].action?.invoke()
        assertEquals(true, clicked)
    }

    private fun collectSemanticsNodes(root: View, unmerged: Boolean = false): List<SemanticsNode> {
        val result = mutableListOf<SemanticsNode>()
        fun visitView(view: View) {
            if (view is AbstractComposeView) {
                val child = view.getChildAt(0)
                if (child != null) {
                    val semanticsOwner = runCatching {
                        child.javaClass.getMethod("getSemanticsOwner").invoke(child)
                    }.getOrNull()
                    if (semanticsOwner != null) {
                        val rootMethod = if (unmerged) "getUnmergedRootSemanticsNode" else "getRootSemanticsNode"
                        val rootNode = runCatching {
                            semanticsOwner.javaClass.getMethod(rootMethod).invoke(semanticsOwner) as SemanticsNode
                        }.getOrNull()
                        if (rootNode != null) {
                            fun collect(node: SemanticsNode) {
                                result.add(node)
                                node.children.forEach(::collect)
                            }
                            collect(rootNode)
                        }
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
