package io.github.mangi.eta.ui.screens.terminal

import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.LayerOutsets
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.size
import io.github.mangi.eta.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.ArrowDown
import top.yukonga.miuix.kmp.material.GlassDefaults
import top.yukonga.miuix.kmp.material.GlassShadows
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal data class TerminalBottomLayout(
    val totalItemsCount: Int,
    val lastVisibleIndex: Int?,
    val lastVisibleBottom: Int?,
    val viewportContentEnd: Int,
    val viewportMeasured: Boolean,
)

internal sealed interface TerminalFollowAction {
    data object None : TerminalFollowAction
    data class JumpToItem(val index: Int) : TerminalFollowAction
    data class ScrollBy(val pixels: Int) : TerminalFollowAction
}

/**
 * 终端跟底锚定策略：
 * - 新输出到达或视口变化（软键盘、SIGWINCH）导致 `!isAtBottom` 时，只要用户未拖动，保持跟底；
 * - 用户拖动离开底部时立即解除锚定，翻看历史不被后续输出拽回；
 * - 用户滑回到底部后恢复自动跟底。
 */
internal fun resolveTerminalKeepBottomAnchored(
    current: Boolean,
    isUserDragging: Boolean,
    isAtBottom: Boolean,
): Boolean = when {
    isUserDragging -> isAtBottom
    isAtBottom -> true
    else -> current
}

/**
 * 结合真实测量后的布局信息计算跟底动作：不依赖副作用先于 measure 执行的隐式时序，
 * 既能跳到新追加的末尾条目，也能在单个输出块高于整屏时把剩余像素滚到底部。
 */
internal fun resolveTerminalFollowAction(
    enabled: Boolean,
    layout: TerminalBottomLayout,
): TerminalFollowAction {
    if (!enabled || !layout.viewportMeasured || layout.totalItemsCount <= 0) {
        return TerminalFollowAction.None
    }
    val lastIndex = layout.totalItemsCount - 1
    val lastVisibleIndex = layout.lastVisibleIndex ?: return TerminalFollowAction.None
    if (lastVisibleIndex < lastIndex) {
        return TerminalFollowAction.JumpToItem(lastIndex)
    }
    val lastVisibleBottom = layout.lastVisibleBottom ?: return TerminalFollowAction.None
    val overflow = lastVisibleBottom - layout.viewportContentEnd
    return if (overflow > 0) {
        TerminalFollowAction.ScrollBy(overflow)
    } else {
        TerminalFollowAction.None
    }
}

private data class TerminalFollowSnapshot(
    val action: TerminalFollowAction,
    val lastVisibleKey: Any?,
    val lastVisibleOffset: Int?,
    val lastVisibleSize: Int?,
    val totalItemsCount: Int,
    val viewportContentEnd: Int,
    val contentKey: Any?,
)

@Stable
internal class TerminalAutoFollowState(
    private val listState: LazyListState,
    private val scope: CoroutineScope,
) {
    var keepBottomAnchored by mutableStateOf(true)
        internal set

    internal var isManualScrolling by mutableStateOf(false)
        private set

    private var manualScrollJob: Job? = null

    val isAtBottom: Boolean by derivedStateOf { !listState.canScrollForward }

    val isListMeasured: Boolean by derivedStateOf {
        val info = listState.layoutInfo
        info.totalItemsCount > 0 &&
            info.viewportEndOffset > info.viewportStartOffset &&
            info.visibleItemsInfo.isNotEmpty()
    }

    val showScrollToBottom: Boolean by derivedStateOf {
        !keepBottomAnchored && !isAtBottom
    }

    /**
     * 在触摸事件分发阶段即感知用户上滑（含单帧快速甩滑），同步解除跟底，
     * 防止 50ms 刷屏在下一帧重组前把用户拽回底部。程序化滚动不经过 NestedScroll。
     */
    val nestedScrollConnection: NestedScrollConnection = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (available.y > 0f && listState.canScrollBackward) {
                keepBottomAnchored = false
            }
            return Offset.Zero
        }
    }

    fun snapToBottom() {
        scrollToBottom(animate = false)
    }

    fun scrollToBottom(animate: Boolean = true) {
        keepBottomAnchored = true
        val total = listState.layoutInfo.totalItemsCount
        if (total <= 0) return
        val targetIndex = total - 1
        manualScrollJob?.cancel()
        manualScrollJob = scope.launch {
            isManualScrolling = true
            try {
                if (animate) {
                    listState.animateScrollToItem(targetIndex)
                } else {
                    listState.scrollToItem(targetIndex)
                }
                val remaining = computeBottomOverflow(listState)
                if (remaining > 0) {
                    if (animate) {
                        listState.animateScrollBy(remaining.toFloat())
                    } else {
                        listState.scroll { scrollBy(remaining.toFloat()) }
                    }
                }
            } catch (cancelled: CancellationException) {
                if (!currentCoroutineContext().isActive) throw cancelled
            } finally {
                isManualScrolling = false
            }
        }
    }

    internal suspend fun performFollowAction(action: TerminalFollowAction) {
        try {
            when (action) {
                TerminalFollowAction.None -> Unit
                is TerminalFollowAction.JumpToItem -> listState.scrollToItem(action.index)
                is TerminalFollowAction.ScrollBy -> listState.scroll { scrollBy(action.pixels.toFloat()) }
            }
        } catch (cancelled: CancellationException) {
            if (!currentCoroutineContext().isActive) throw cancelled
        }
    }

    internal fun snapshotLayout(): TerminalBottomLayout {
        val info = listState.layoutInfo
        val lastVisible = info.visibleItemsInfo.lastOrNull()
        return TerminalBottomLayout(
            totalItemsCount = info.totalItemsCount,
            lastVisibleIndex = lastVisible?.index,
            lastVisibleBottom = lastVisible?.let { it.offset + it.size },
            viewportContentEnd = info.viewportEndOffset - info.afterContentPadding,
            viewportMeasured = info.viewportEndOffset > info.viewportStartOffset && info.visibleItemsInfo.isNotEmpty(),
        )
    }
}

private fun computeBottomOverflow(listState: LazyListState): Int {
    val info = listState.layoutInfo
    val total = info.totalItemsCount
    if (total <= 0) return 0
    val lastVisible = info.visibleItemsInfo.lastOrNull() ?: return 0
    if (lastVisible.index < total - 1) return 0
    val viewportContentEnd = info.viewportEndOffset - info.afterContentPadding
    return (lastVisible.offset + lastVisible.size - viewportContentEnd).coerceAtLeast(0)
}

@Composable
internal fun rememberTerminalAutoFollow(
    listState: LazyListState,
    contentKey: Any?,
): TerminalAutoFollowState {
    val scope = rememberCoroutineScope()
    val state = remember(listState, scope) { TerminalAutoFollowState(listState, scope) }
    val isUserDragging by listState.interactionSource.collectIsDraggedAsState()
    val currentDragging by rememberUpdatedState(isUserDragging)
    val currentContentKey by rememberUpdatedState(contentKey)

    LaunchedEffect(state, state.isListMeasured, isUserDragging, state.isAtBottom, state.keepBottomAnchored) {
        if (!state.isListMeasured) return@LaunchedEffect
        val next = resolveTerminalKeepBottomAnchored(
            current = state.keepBottomAnchored,
            isUserDragging = isUserDragging,
            isAtBottom = state.isAtBottom,
        )
        if (next != state.keepBottomAnchored) {
            state.keepBottomAnchored = next
        }
    }

    LaunchedEffect(state) {
        snapshotFlow {
            val enabled = state.keepBottomAnchored && !currentDragging && !state.isManualScrolling
            val layout = state.snapshotLayout()
            val action = resolveTerminalFollowAction(enabled = enabled, layout = layout)
            if (action == TerminalFollowAction.None) {
                null
            } else {
                val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()
                TerminalFollowSnapshot(
                    action = action,
                    lastVisibleKey = lastVisible?.key,
                    lastVisibleOffset = lastVisible?.offset,
                    lastVisibleSize = lastVisible?.size,
                    totalItemsCount = layout.totalItemsCount,
                    viewportContentEnd = layout.viewportContentEnd,
                    contentKey = currentContentKey,
                )
            }
        }
            .distinctUntilChanged()
            .collect { snapshot ->
                if (snapshot != null) {
                    state.performFollowAction(snapshot.action)
                }
            }
    }

    return state
}

@Composable
internal fun TerminalScrollToBottomButton(
    transition: Transition<Boolean>,
    backdrop: Backdrop?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val alpha = transition.animateFloat(
        transitionSpec = { if (targetState) tween(160) else tween(100) },
        label = "terminalScrollToBottomAlpha",
    ) { visible -> if (visible) 1f else 0f }
    val scale = transition.animateFloat(
        transitionSpec = { if (targetState) tween(180) else tween(120) },
        label = "terminalScrollToBottomScale",
    ) { visible -> if (visible) 1f else 0.84f }

    if (transition.currentState || transition.targetState) {
        val shadow = GlassShadows.Regular
        val shadowOutsets = remember(shadow) {
            val reach = (shadow.radius / GlassDefaults.SourceDensity).dp
            val offsetX = (shadow.offsetX / GlassDefaults.SourceDensity).dp
            val offsetY = (shadow.offsetY / GlassDefaults.SourceDensity).dp
            LayerOutsets(
                left = (reach - offsetX).coerceAtLeast(0.dp),
                top = (reach - offsetY).coerceAtLeast(0.dp),
                right = (reach + offsetX).coerceAtLeast(0.dp),
                bottom = (reach + offsetY).coerceAtLeast(0.dp),
            )
        }
        // 淡入淡出期间在绘制阶段读取进度，并通过 outsets 扩出阴影边界避免被离屏层裁切。
        GlassIconButton(
            onClick = onClick,
            backdrop = backdrop,
            shadow = shadow,
            size = 40.dp,
            modifier = modifier.graphicsLayer {
                this.alpha = alpha.value
                scaleX = scale.value
                scaleY = scale.value
                outsets = shadowOutsets
            },
        ) {
            Icon(
                painter = rememberSymbolPainter(MiuixIcons.Symbol.ArrowDown),
                contentDescription = stringResource(R.string.ui_back_to_bottom_32282e),
                modifier = Modifier.size(18.dp),
                tint = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.85f),
            )
        }
    }
}
