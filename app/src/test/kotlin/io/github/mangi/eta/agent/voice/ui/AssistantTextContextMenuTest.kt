package io.github.mangi.eta.agent.voice.ui

import android.app.Application
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.contextmenu.data.ProcessTextKey
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuComponent
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuData
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuItem
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuKeys
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuSeparator
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuDataProvider
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import io.github.mangi.eta.data.model.AppearanceSettings
import io.github.mangi.eta.ui.app.AgentAppTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w411dp-h896dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AssistantTextContextMenuTest {
    @Test
    fun filterEntriesDropsEdgeAndDuplicateSeparators() {
        val copyItem = TextContextMenuItem(key = TextContextMenuKeys.CopyKey, label = "复制") {}
        val selectAllItem = TextContextMenuItem(key = TextContextMenuKeys.SelectAllKey, label = "全选") {}
        val pasteItem = TextContextMenuItem(key = TextContextMenuKeys.PasteKey, label = "粘贴") {}
        val components: List<TextContextMenuComponent> = listOf(
            TextContextMenuSeparator,
            copyItem,
            selectAllItem,
            TextContextMenuSeparator,
            TextContextMenuSeparator,
            pasteItem,
            TextContextMenuSeparator,
        )

        val entries = filterAssistantTextMenuEntries(components)

        assertEquals(4, entries.size)
        assertEquals(copyItem, (entries[0] as AssistantTextMenuEntry.Action).item)
        assertEquals(selectAllItem, (entries[1] as AssistantTextMenuEntry.Action).item)
        assertEquals(AssistantTextMenuEntry.Divider, entries[2])
        assertEquals(pasteItem, (entries[3] as AssistantTextMenuEntry.Action).item)
    }

    @Test
    fun filterEntriesDropsProcessTextItemsAndOrphanSeparators() {
        val copyItem = TextContextMenuItem(key = TextContextMenuKeys.CopyKey, label = "复制") {}
        val selectAllItem = TextContextMenuItem(key = TextContextMenuKeys.SelectAllKey, label = "全选") {}
        val processTextItemA = TextContextMenuItem(key = newProcessTextKey(0), label = "朗读") {}
        val processTextItemB = TextContextMenuItem(key = newProcessTextKey(1), label = "搜索") {}
        val components: List<TextContextMenuComponent> = listOf(
            copyItem,
            selectAllItem,
            TextContextMenuSeparator,
            processTextItemA,
            processTextItemB,
            TextContextMenuSeparator,
        )

        val entries = filterAssistantTextMenuEntries(components)

        assertEquals(2, entries.size)
        assertEquals(copyItem, (entries[0] as AssistantTextMenuEntry.Action).item)
        assertEquals(selectAllItem, (entries[1] as AssistantTextMenuEntry.Action).item)
    }

    private fun newProcessTextKey(id: Int): ProcessTextKey =
        ProcessTextKey::class.java
            .getDeclaredConstructor(Int::class.javaPrimitiveType)
            .apply { isAccessible = true }
            .newInstance(id)

    @Test
    fun offsetPrefersCenteredAboveSelectionWhenSpaceAllows() {
        val offset = calculateAssistantTextToolbarOffset(
            selectionBounds = Rect(left = 200f, top = 400f, right = 400f, bottom = 460f),
            toolbarSize = IntSize(width = 220, height = 80),
            viewportSize = IntSize(width = 800, height = 1600),
            safeTopPx = 100,
            safeBottomPx = 1500,
            safeStartPx = 24,
            safeEndPx = 776,
            aboveGapPx = 24,
            belowGapPx = 72,
        )

        assertEquals(IntOffset(190, 296), offset)
    }

    @Test
    fun offsetFlipsBelowSelectionAndClearsHandlesWhenNearTop() {
        val offset = calculateAssistantTextToolbarOffset(
            selectionBounds = Rect(left = 20f, top = 120f, right = 100f, bottom = 180f),
            toolbarSize = IntSize(width = 220, height = 80),
            viewportSize = IntSize(width = 800, height = 1600),
            safeTopPx = 100,
            safeBottomPx = 1500,
            safeStartPx = 24,
            safeEndPx = 776,
            aboveGapPx = 24,
            belowGapPx = 72,
        )

        assertEquals(IntOffset(24, 252), offset)
    }

    @Test
    fun offsetClampsInsideSafeAreaAndIgnoresZeroBounds() {
        assertNull(
            calculateAssistantTextToolbarOffset(
                selectionBounds = Rect.Zero,
                toolbarSize = IntSize(200, 80),
                viewportSize = IntSize(800, 1600),
                safeTopPx = 100,
                safeBottomPx = 1500,
                safeStartPx = 24,
                safeEndPx = 776,
                aboveGapPx = 24,
                belowGapPx = 72,
            ),
        )

        val clamped = calculateAssistantTextToolbarOffset(
            selectionBounds = Rect(left = 740f, top = 80f, right = 790f, bottom = 1480f),
            toolbarSize = IntSize(width = 240, height = 80),
            viewportSize = IntSize(width = 800, height = 1600),
            safeTopPx = 100,
            safeBottomPx = 1500,
            safeStartPx = 24,
            safeEndPx = 776,
            aboveGapPx = 24,
            belowGapPx = 72,
        )

        assertEquals(IntOffset(536, 100), clamped)
    }

    @Test
    fun overlayRendersActionItemsAndClosesWhenActionClosesSession() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val frameClock = BroadcastFrameClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + frameClock)
        val recomposer = Recomposer(scope.coroutineContext)
        val provider = AssistantTextContextMenuToolbarProvider()
        var rootCoords by mutableStateOf<LayoutCoordinates?>(null)
        var copied = false
        var menuFinished = false
        val copyItem = TextContextMenuItem(key = TextContextMenuKeys.CopyKey, label = "复制") {
            copied = true
            close()
        }
        val selectAllItem = TextContextMenuItem(key = TextContextMenuKeys.SelectAllKey, label = "全选") {}
        val dataProvider = object : TextContextMenuDataProvider {
            override fun position(destinationCoordinates: LayoutCoordinates): Offset = Offset(300f, 600f)
            override fun contentBounds(destinationCoordinates: LayoutCoordinates): Rect =
                Rect(left = 260f, top = 580f, right = 420f, bottom = 640f)
            override fun data(): TextContextMenuData = TextContextMenuData(listOf(copyItem, selectAllItem))
        }

        fun advance(frames: Int = 6) {
            var now = 0L
            repeat(frames) {
                now += 16_000_000L
                Snapshot.sendApplyNotifications()
                frameClock.sendFrame(now)
                shadowOf(android.os.Looper.getMainLooper()).idle()
            }
        }

        try {
            scope.launch { recomposer.runRecomposeAndApplyChanges() }
            val view = ComposeView(activity)
            view.setParentCompositionContext(recomposer)
            view.setContent {
                AgentAppTheme(AppearanceSettings()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .onGloballyPositioned { rootCoords = it },
                    ) {
                        provider.Overlay(
                            colors = rememberEtaVoicePanelColors(),
                            anchorCoordinates = { rootCoords },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
            activity.setContentView(view)
            view.measure(
                View.MeasureSpec.makeMeasureSpec(822, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1792, View.MeasureSpec.EXACTLY),
            )
            view.layout(0, 0, 822, 1792)
            advance()

            scope.launch {
                provider.showTextContextMenu(dataProvider)
                menuFinished = true
            }
            advance()

            val root = findRoot(activity.window.decorView) ?: error("未找到 Compose Root")
            val toolbarNode = findByTag(root.semanticsOwner.unmergedRootSemanticsNode, "eta_assistant_text_toolbar")
            assertNotNull("应渲染浮窗文本选择工具栏", toolbarNode)
            val copyNode = findByText(root.semanticsOwner.unmergedRootSemanticsNode, "复制")
            assertNotNull("工具栏应包含复制按钮", copyNode)
            assertFalse(copied)
            assertFalse(menuFinished)

            assertTrue(copyNode!!.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke() == true)
            advance()

            assertTrue("点击复制后应执行回调", copied)
            assertTrue("会话关闭后 showTextContextMenu 应结束", menuFinished)
            assertNull(
                "关闭后工具栏应从树中移除",
                findByTag(root.semanticsOwner.unmergedRootSemanticsNode, "eta_assistant_text_toolbar"),
            )
        } finally {
            provider.cancel()
            recomposer.cancel()
            scope.cancel()
            controller.pause().stop().destroy()
            shadowOf(android.os.Looper.getMainLooper()).idle()
        }
    }

    private fun findRoot(view: View): ViewRootForTest? {
        if (view is ViewRootForTest) return view
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                findRoot(view.getChildAt(index))?.let { return it }
            }
        }
        return null
    }

    private fun findByTag(node: SemanticsNode, tag: String): SemanticsNode? {
        if (node.config.getOrNull(SemanticsProperties.TestTag) == tag) return node
        for (child in node.children) findByTag(child, tag)?.let { return it }
        return null
    }

    private fun findByText(node: SemanticsNode, text: String): SemanticsNode? {
        val texts = node.config.getOrNull(SemanticsProperties.Text)
        if (texts != null && texts.any { it.text == text }) {
            if (node.config.getOrNull(SemanticsActions.OnClick) != null) return node
        }
        if (node.config.getOrNull(SemanticsActions.OnClick) != null && hasTextDescendant(node, text)) {
            return node
        }
        for (child in node.children) findByText(child, text)?.let { return it }
        return null
    }

    private fun hasTextDescendant(node: SemanticsNode, text: String): Boolean {
        val texts = node.config.getOrNull(SemanticsProperties.Text)
        if (texts != null && texts.any { it.text == text }) return true
        return node.children.any { hasTextDescendant(it, text) }
    }
}
