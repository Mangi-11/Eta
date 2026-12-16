package io.github.mangi.eta.ui.screens.characters

import android.app.Application
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.roleplay.CharacterBookEntryDraft
import io.github.mangi.eta.data.model.AppearanceSettings
import io.github.mangi.eta.data.model.AppearanceThemeMode
import io.github.mangi.eta.ui.app.AgentAppTheme
import io.github.mangi.eta.ui.state.CharacterLibraryStore
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
@LooperMode(LooperMode.Mode.PAUSED)
class CharacterWorldbookEditorTest {

    @Test
    fun expandedEntryEditorStacksControlsVerticallyWithoutOverlapAndAlignsHorizontalMargins() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        val frameClock = BroadcastFrameClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + frameClock)
        val recomposer = Recomposer(scope.coroutineContext)

        try {
            val store = CharacterLibraryStore(activity, scope).apply {
                prepareEditor(null)
                updateWorldbook { book ->
                    book.copy(
                        name = "测试世界书",
                        entries = listOf(
                            CharacterBookEntryDraft(
                                name = "学院设定",
                                content = "坐落在海崖之上的魔法学院。",
                                keys = listOf("学院"),
                                secondaryKeys = listOf("图书馆"),
                                insertionOrder = 10,
                            ),
                        ),
                    )
                }
            }
            var expandedEntry by mutableStateOf<Int?>(0)

            mount(activity, scope, recomposer) {
                AgentAppTheme(appearance = AppearanceSettings(themeMode = AppearanceThemeMode.LIGHT)) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        CharacterWorldbookSection(
                            store = store,
                            expanded = true,
                            expandedEntry = expandedEntry,
                            onToggleExpanded = {},
                            onExpandEntry = { expandedEntry = it },
                        )
                    }
                }
            }

            pumpFrames(activity, frameClock, frames = 25)

            val contentGroup = findNodeBoundsByExactText(activity, activity.getString(R.string.character_worldbook_field_content))
            val titleField = findEditableFieldBoundsByText(activity, "学院设定")
            val contentField = findEditableFieldBoundsByText(activity, "坐落在海崖之上的魔法学院。")
            val triggerGroup = findNodeBoundsByExactText(activity, activity.getString(R.string.character_worldbook_group_trigger))
            val primaryKeysField = findEditableFieldBoundsByText(activity, "学院")
            val secondaryKeysField = findEditableFieldBoundsByText(activity, "图书馆")
            val selectiveSwitch = findNodeBoundsByExactText(activity, activity.getString(R.string.character_worldbook_selective_title))
            val insertionGroup = findNodeBoundsByExactText(activity, activity.getString(R.string.character_worldbook_group_insertion))
            val constantSwitch = findNodeBoundsByExactText(activity, activity.getString(R.string.character_worldbook_constant_title))
            val beforeCharSwitch = findNodeBoundsByExactText(activity, activity.getString(R.string.character_worldbook_before_char_title))
            val insertionOrderField = findEditableFieldBoundsByText(activity, "10")
            val removeButton = findClickableBoundsByText(activity, activity.getString(R.string.character_worldbook_remove_entry))

            val orderedBounds = listOf(
                "contentGroup" to contentGroup,
                "titleField" to titleField,
                "contentField" to contentField,
                "triggerGroup" to triggerGroup,
                "primaryKeysField" to primaryKeysField,
                "secondaryKeysField" to secondaryKeysField,
                "selectiveSwitch" to selectiveSwitch,
                "insertionGroup" to insertionGroup,
                "constantSwitch" to constantSwitch,
                "beforeCharSwitch" to beforeCharSwitch,
                "insertionOrderField" to insertionOrderField,
                "removeButton" to removeButton,
            )

            orderedBounds.zipWithNext().forEach { (prev, next) ->
                assertTrue(
                    "Expected ${prev.first} (${prev.second}) to be strictly above ${next.first} (${next.second})",
                    prev.second.bottom <= next.second.top + 0.5f,
                )
            }

            // 卡片内分组标题、输入框与底部按钮共享统一的 16.dp 水平内边距基准线。
            val expectedLeft = contentGroup.left
            val alignedLefts = listOf(
                "triggerGroup" to triggerGroup.left,
                "insertionGroup" to insertionGroup.left,
                "titleField" to titleField.left,
                "primaryKeysField" to primaryKeysField.left,
                "insertionOrderField" to insertionOrderField.left,
                "removeButton" to removeButton.left,
            )
            alignedLefts.forEach { (name, left) ->
                assertTrue(
                    "Expected $name left=$left to align with contentGroup left=$expectedLeft",
                    abs(left - expectedLeft) <= 1f,
                )
            }

            // 输入框与移除按钮在卡片内具有一致的右边界，不再突出到卡片外边距。
            assertTrue(
                "Expected titleField right=${titleField.right} to align with removeButton right=${removeButton.right}",
                abs(titleField.right - removeButton.right) <= 1f,
            )

            // 点击条目头部可收起编辑区，再次点击可重新展开。
            clickByText(activity, "学院设定")
            pumpFrames(activity, frameClock, frames = 25)
            assertNull(expandedEntry)
            assertNull(findClickableNodeByText(activity, activity.getString(R.string.character_worldbook_remove_entry)))

            clickByText(activity, "学院设定")
            pumpFrames(activity, frameClock, frames = 25)
            assertEquals(0, expandedEntry)
            assertTrue(findClickableNodeByText(activity, activity.getString(R.string.character_worldbook_remove_entry)) != null)
        } finally {
            recomposer.cancel()
            scope.cancel()
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun removingExpandedEntryKeepsRemainingEntryCollapsedWithoutGhostEditor() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        val frameClock = BroadcastFrameClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + frameClock)
        val recomposer = Recomposer(scope.coroutineContext)

        try {
            val store = CharacterLibraryStore(activity, scope).apply {
                prepareEditor(null)
                updateWorldbook { book ->
                    book.copy(
                        entries = listOf(
                            CharacterBookEntryDraft(name = "条目甲", content = "甲内容"),
                            CharacterBookEntryDraft(name = "条目乙", content = "乙内容"),
                        ),
                    )
                }
            }
            var expandedEntry by mutableStateOf<Int?>(0)

            mount(activity, scope, recomposer) {
                AgentAppTheme(appearance = AppearanceSettings(themeMode = AppearanceThemeMode.LIGHT)) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        CharacterWorldbookSection(
                            store = store,
                            expanded = true,
                            expandedEntry = expandedEntry,
                            onToggleExpanded = {},
                            onExpandEntry = { expandedEntry = it },
                        )
                    }
                }
            }

            pumpFrames(activity, frameClock, frames = 25)
            val removeLabel = activity.getString(R.string.character_worldbook_remove_entry)
            clickByText(activity, removeLabel)
            // 仅推进 1 帧即可验证：若槽位键未隔离，旧 index=0 的退场动画会立刻挂到新条目乙上。
            pumpFrames(activity, frameClock, frames = 1)

            assertNull(expandedEntry)
            val remaining = store.draft?.worldbookDraft()?.entries.orEmpty()
            assertEquals(1, remaining.size)
            assertEquals("条目乙", remaining.single().name)
            assertNull(findClickableNodeByText(activity, removeLabel))
            assertTrue(collectAllTexts(activity).any { it == "条目乙" })
        } finally {
            recomposer.cancel()
            scope.cancel()
            controller.pause().stop().destroy()
        }
    }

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
            frameClock.sendFrame(SystemClock.uptimeMillis() * 1_000_000L)
            measureAndLayoutActivity(activity)
            looper.idle()
        }
    }

    private fun measureAndLayoutActivity(activity: ComponentActivity) {
        val decor = activity.window.decorView
        forceLayoutTree(decor)
        val widthSpec = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(4800, View.MeasureSpec.EXACTLY)
        decor.measure(widthSpec, heightSpec)
        decor.layout(0, 0, 1080, 4800)
    }

    private fun forceLayoutTree(view: View) {
        view.forceLayout()
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                forceLayoutTree(view.getChildAt(i))
            }
        }
    }

    private fun findNodeBoundsByExactText(activity: ComponentActivity, text: String): Rect =
        collectSemanticsNodes(activity.window.decorView, merged = false).firstOrNull { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text }
        }?.boundsInRoot ?: error("Expected text node '$text'. Available: ${collectAllTexts(activity)}")

    private fun findEditableFieldBoundsByText(activity: ComponentActivity, text: String): Rect =
        collectSemanticsNodes(activity.window.decorView, merged = true).firstOrNull { node ->
            node.config.getOrNull(SemanticsProperties.EditableText)?.text == text
        }?.boundsInRoot ?: error("Expected editable node '$text'. Available: ${collectAllTexts(activity)}")

    private fun findClickableNodeByText(activity: ComponentActivity, text: String): SemanticsNode? =
        collectSemanticsNodes(activity.window.decorView, merged = true).firstOrNull { node ->
            node.config.contains(SemanticsActions.OnClick) &&
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text }
        }

    private fun findClickableBoundsByText(activity: ComponentActivity, text: String): Rect =
        findClickableNodeByText(activity, text)?.boundsInRoot
            ?: error("Expected clickable node '$text'. Available: ${collectAllTexts(activity)}")

    private fun clickByText(activity: ComponentActivity, text: String) {
        val node = findClickableNodeByText(activity, text)
            ?: error("Expected clickable node '$text'. Available: ${collectAllTexts(activity)}")
        val invoked = node.config[SemanticsActions.OnClick].action?.invoke()
        assertEquals(true, invoked)
    }

    private fun collectAllTexts(activity: ComponentActivity): List<String> =
        collectSemanticsNodes(activity.window.decorView, merged = false).flatMap { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
                listOfNotNull(node.config.getOrNull(SemanticsProperties.EditableText)?.text)
        }

    private fun collectSemanticsNodes(root: View, merged: Boolean): List<SemanticsNode> {
        val result = mutableListOf<SemanticsNode>()
        fun visitView(view: View) {
            if (view is AbstractComposeView) {
                val child = view.getChildAt(0)
                if (child != null) {
                    val ownerMethod = child.javaClass.methods.firstOrNull {
                        it.name == "getSemanticsOwner" && it.parameterCount == 0
                    }
                    val semanticsOwner = ownerMethod?.invoke(child)
                    val rootMethod = if (merged) "getRootSemanticsNode" else "getUnmergedRootSemanticsNode"
                    val rootNode = semanticsOwner?.javaClass
                        ?.getMethod(rootMethod)
                        ?.invoke(semanticsOwner) as? SemanticsNode
                    if (rootNode != null) {
                        fun collect(node: SemanticsNode) {
                            result.add(node)
                            node.children.forEach(::collect)
                        }
                        collect(rootNode)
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
