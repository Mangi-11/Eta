package io.github.mangi.eta.agent.voice.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.MutatorMutex
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.contextmenu.data.ProcessTextKey
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuComponent
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuData
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuItem
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuSeparator
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuSession
import androidx.compose.foundation.text.contextmenu.modifier.filterTextContextMenuComponents
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuDataProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import kotlinx.coroutines.channels.Channel
import top.yukonga.miuix.kmp.basic.Text

/**
 * 浮窗专用的文本选择工具栏提供者。
 *
 * 非 Activity 的 `TYPE_APPLICATION_OVERLAY` 窗口没有 `DecorView`，无法启动系统浮动 `ActionMode`；
 * 这里直接在浮窗根布局上渲染胶囊工具栏，统一服务回复区的 `SelectionContainer` 与输入栏的 `BasicTextField`。
 */
@Stable
internal class AssistantTextContextMenuToolbarProvider : TextContextMenuProvider {
    private val mutatorMutex = MutatorMutex()
    private var activeSession by mutableStateOf<SessionImpl?>(null)

    override suspend fun showTextContextMenu(dataProvider: TextContextMenuDataProvider) {
        val localSession = SessionImpl(dataProvider)
        mutatorMutex.mutate {
            try {
                activeSession = localSession
                localSession.awaitClose()
            } finally {
                if (activeSession === localSession) {
                    activeSession = null
                }
            }
        }
    }

    fun cancel() {
        activeSession?.close()
    }

    @Composable
    fun Overlay(
        colors: EtaVoicePanelColors,
        anchorCoordinates: () -> LayoutCoordinates?,
        modifier: Modifier = Modifier,
    ) {
        val currentSession = activeSession ?: return
        val data = currentSession.dataProvider.data()
        val entries = filterAssistantTextMenuEntries(data)
        if (entries.isEmpty()) return

        val haptics = LocalHapticFeedback.current
        val statusBars = WindowInsets.statusBars
        val navigationBars = WindowInsets.navigationBars
        val ime = WindowInsets.ime
        val displayCutout = WindowInsets.displayCutout

        val enterAlpha = remember(currentSession) { Animatable(0f) }
        LaunchedEffect(currentSession) {
            enterAlpha.animateTo(1f, tween(120))
        }

        Layout(
            modifier = modifier,
            content = {
                Row(
                    modifier = Modifier
                        .graphicsLayer {
                            val p = enterAlpha.value
                            alpha = p
                            val scale = 0.94f + 0.06f * p
                            scaleX = scale
                            scaleY = scale
                        }
                        .testTag("eta_assistant_text_toolbar")
                        .assistantCapsule(
                            surfaceColor = colors.focusedInput,
                            strokeColor = colors.chipStroke,
                            dark = colors.dark,
                            elevation = AssistantCapsuleElevation.Chip,
                        )
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    entries.forEach { entry ->
                        when (entry) {
                            is AssistantTextMenuEntry.Action -> {
                                val interactionSource = remember(entry.item.key) { MutableInteractionSource() }
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .assistantButtonFeedback(
                                            dark = colors.dark,
                                            interactionSource = interactionSource,
                                            enabled = true,
                                        )
                                        .semantics { role = Role.Button }
                                        .clickable(
                                            interactionSource = interactionSource,
                                            indication = null,
                                            role = Role.Button,
                                            onClick = {
                                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                with(entry.item) { currentSession.onClick() }
                                            },
                                        )
                                        .padding(horizontal = 12.dp, vertical = 7.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = entry.item.label,
                                        color = colors.inputPrimary,
                                        fontSize = 13.5.sp,
                                        lineHeight = 16.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                    )
                                }
                            }
                            AssistantTextMenuEntry.Divider -> {
                                Box(
                                    modifier = Modifier
                                        .padding(horizontal = 2.dp)
                                        .width(0.5.dp)
                                        .height(14.dp)
                                        .background(colors.chipStroke),
                                )
                            }
                        }
                    }
                }
            },
        ) { measurables, constraints ->
            val edgeMarginPx = 12.dp.roundToPx()
            val aboveGapPx = 12.dp.roundToPx()
            // 翻转到选区下方时留出拖动手柄高度，防止工具栏遮挡蓝色水滴手柄。
            val belowGapPx = 36.dp.roundToPx()

            val safeStart = maxOf(
                navigationBars.getLeft(this, layoutDirection),
                displayCutout.getLeft(this, layoutDirection),
            ) + edgeMarginPx
            val safeEnd = constraints.maxWidth - maxOf(
                navigationBars.getRight(this, layoutDirection),
                displayCutout.getRight(this, layoutDirection),
            ) - edgeMarginPx
            val maxToolbarWidth = (safeEnd - safeStart).coerceAtLeast(0)
            val toolbarConstraints = Constraints(
                maxWidth = maxToolbarWidth,
                maxHeight = constraints.maxHeight,
            )
            val placeable = measurables.first().measure(toolbarConstraints)
            val viewportSize = IntSize(constraints.maxWidth, constraints.maxHeight)

            layout(viewportSize.width, viewportSize.height) {
                val coords = anchorCoordinates()?.takeIf { it.isAttached } ?: return@layout
                val selectionBounds = currentSession.dataProvider.contentBounds(coords)
                val safeTop = statusBars.getTop(this@Layout) + edgeMarginPx
                val safeBottom = viewportSize.height -
                    maxOf(ime.getBottom(this@Layout), navigationBars.getBottom(this@Layout)) -
                    edgeMarginPx
                val offset = calculateAssistantTextToolbarOffset(
                    selectionBounds = selectionBounds,
                    toolbarSize = IntSize(placeable.width, placeable.height),
                    viewportSize = viewportSize,
                    safeTopPx = safeTop,
                    safeBottomPx = safeBottom,
                    safeStartPx = safeStart,
                    safeEndPx = safeEnd,
                    aboveGapPx = aboveGapPx,
                    belowGapPx = belowGapPx,
                ) ?: return@layout
                placeable.place(offset.x, offset.y)
            }
        }
    }

    private class SessionImpl(val dataProvider: TextContextMenuDataProvider) : TextContextMenuSession {
        private val closeChannel = Channel<Unit>(capacity = Channel.CONFLATED)

        override fun close() {
            closeChannel.trySend(Unit)
        }

        suspend fun awaitClose() {
            closeChannel.receive()
        }
    }
}

@Composable
internal fun rememberAssistantTextContextMenuToolbarProvider(): AssistantTextContextMenuToolbarProvider {
    val provider = remember { AssistantTextContextMenuToolbarProvider() }
    DisposableEffect(provider) {
        onDispose { provider.cancel() }
    }
    return provider
}

internal sealed interface AssistantTextMenuEntry {
    data class Action(val item: TextContextMenuItem) : AssistantTextMenuEntry
    data object Divider : AssistantTextMenuEntry
}

private val assistantTextContextMenuFilter: (TextContextMenuComponent) -> Boolean = { component ->
    component.key !is ProcessTextKey
}

/**
 * 过滤浮窗内无法安全执行的文本菜单项。
 *
 * `ACTION_PROCESS_TEXT` 菜单项由 Compose Foundation 直接使用 `LocalContext.startActivity` 启动且不带
 * `FLAG_ACTIVITY_NEW_TASK`，在 Service 承载的 `TYPE_APPLICATION_OVERLAY` 窗口中点击会直接抛出
 * `AndroidRuntimeException`。
 */
internal fun Modifier.filterAssistantTextContextMenuComponents(): Modifier =
    filterTextContextMenuComponents(assistantTextContextMenuFilter)

/** 仅保留浮窗内可安全交互的 [TextContextMenuItem]，并去除首尾或连续分隔符。 */
internal fun filterAssistantTextMenuEntries(data: TextContextMenuData): List<AssistantTextMenuEntry> =
    filterAssistantTextMenuEntries(data.components)

internal fun filterAssistantTextMenuEntries(
    components: List<TextContextMenuComponent>,
): List<AssistantTextMenuEntry> {
    val result = mutableListOf<AssistantTextMenuEntry>()
    var pendingDivider = false
    for (component in components) {
        when (component) {
            is TextContextMenuItem -> {
                if (!assistantTextContextMenuFilter(component)) continue
                if (pendingDivider && result.isNotEmpty()) {
                    result += AssistantTextMenuEntry.Divider
                }
                pendingDivider = false
                result += AssistantTextMenuEntry.Action(component)
            }
            TextContextMenuSeparator -> {
                if (result.isNotEmpty()) {
                    pendingDivider = true
                }
            }
            else -> Unit
        }
    }
    return result
}

/**
 * 计算浮动工具栏在浮窗根坐标中的左上角偏移。
 *
 * 优先置于选区上方；上方空间不足时翻转至选区下方并避让拖动手柄；若上下均受限则夹紧在安全区内。
 */
internal fun calculateAssistantTextToolbarOffset(
    selectionBounds: Rect,
    toolbarSize: IntSize,
    viewportSize: IntSize,
    safeTopPx: Int,
    safeBottomPx: Int,
    safeStartPx: Int,
    safeEndPx: Int,
    aboveGapPx: Int,
    belowGapPx: Int,
): IntOffset? {
    if (viewportSize.width <= 0 || viewportSize.height <= 0) return null
    if (toolbarSize.width <= 0 || toolbarSize.height <= 0) return null
    if (
        selectionBounds.left.isNaN() ||
        selectionBounds.top.isNaN() ||
        selectionBounds.right.isNaN() ||
        selectionBounds.bottom.isNaN()
    ) {
        return null
    }
    if (selectionBounds.width <= 0f && selectionBounds.height <= 0f) return null

    val maxX = (safeEndPx - toolbarSize.width).coerceAtLeast(safeStartPx)
    val maxY = (safeBottomPx - toolbarSize.height).coerceAtLeast(safeTopPx)
    val centeredX = (selectionBounds.center.x - toolbarSize.width * 0.5f).roundToInt()
    val x = centeredX.coerceIn(safeStartPx, maxX)

    val aboveY = selectionBounds.top.roundToInt() - toolbarSize.height - aboveGapPx
    val belowY = selectionBounds.bottom.roundToInt() + belowGapPx
    val y = when {
        aboveY >= safeTopPx -> aboveY.coerceAtMost(maxY)
        belowY + toolbarSize.height <= safeBottomPx -> belowY.coerceAtLeast(safeTopPx)
        else -> aboveY.coerceIn(safeTopPx, maxY)
    }
    return IntOffset(x, y)
}
