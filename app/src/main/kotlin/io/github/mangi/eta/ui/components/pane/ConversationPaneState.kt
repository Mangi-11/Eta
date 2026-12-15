package io.github.mangi.eta.ui.components.pane

import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.animateTo
import androidx.compose.foundation.gestures.snapTo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlin.math.abs

internal enum class ConversationPaneAnchor {
    Closed,
    Open,
}

/**
 * 窄屏侧边对话抽屉的单一真相源。
 *
 * 直接持有物理拖拽与动画状态，消除外部布尔值与内部 `AnchoredDraggableState` 双向同步产生的竞态：
 * 无论抽屉处于静止展开、手势滑开惯性动画中途还是半开状态，调用 [close] / [open] / [snapTo]
 * 都会立刻抢占当前过渡并收敛到目标锚点。
 */
@Stable
class ConversationPaneState(
    initialOpen: Boolean = false,
) {
    private val initialAnchor = if (initialOpen) ConversationPaneAnchor.Open else ConversationPaneAnchor.Closed

    internal val dragState: AnchoredDraggableState<ConversationPaneAnchor> = AnchoredDraggableState(
        initialValue = initialAnchor,
        anchors = DraggableAnchors {},
    )

    internal val settleAnimation = spring<Float>(
        dampingRatio = SettleDampingRatio,
        stiffness = SettleStiffness,
        visibilityThreshold = SettleVisibilityThresholdPx,
    )

    private var pendingAnchor by mutableStateOf<ConversationPaneAnchor?>(initialAnchor)
    private var measuredPaneWidthPx: Float = 0f
    private var hasMeasuredAnchors: Boolean = false

    internal val targetAnchor: ConversationPaneAnchor
        get() = pendingAnchor ?: dragState.targetValue

    /** 抽屉当前目标是否为打开（手势越过阈值松手瞬间即更新，无需等待弹簧完全静止）。 */
    val isOpen: Boolean
        get() = targetAnchor == ConversationPaneAnchor.Open

    /** 抽屉是否有任意可见宽度露出屏幕，用于遮罩、焦点/键盘收起与返回拦截。 */
    val isRevealed: Boolean
        get() {
            val currentOffset = dragState.offset
            return if (currentOffset.isNaN()) {
                isOpen
            } else {
                currentOffset > SettleVisibilityThresholdPx
            }
        }

    internal val offset: Float
        get() = dragState.offset

    internal fun updatePaneWidth(widthPx: Float) {
        if (!widthPx.isFinite() || widthPx <= 0f) return
        if (hasMeasuredAnchors && abs(widthPx - measuredPaneWidthPx) < 0.5f) return
        val target = pendingAnchor ?: dragState.targetValue
        pendingAnchor = null
        measuredPaneWidthPx = widthPx
        hasMeasuredAnchors = true
        val anchors = DraggableAnchors {
            ConversationPaneAnchor.Closed at 0f
            ConversationPaneAnchor.Open at widthPx
        }
        dragState.updateAnchors(anchors, newTarget = target)
    }

    suspend fun open() {
        if (!hasMeasuredAnchors) {
            pendingAnchor = ConversationPaneAnchor.Open
            return
        }
        pendingAnchor = null
        dragState.animateTo(ConversationPaneAnchor.Open, settleAnimation)
    }

    suspend fun close() {
        if (!hasMeasuredAnchors) {
            pendingAnchor = ConversationPaneAnchor.Closed
            return
        }
        pendingAnchor = null
        dragState.animateTo(ConversationPaneAnchor.Closed, settleAnimation)
    }

    suspend fun snapTo(open: Boolean) {
        val target = if (open) ConversationPaneAnchor.Open else ConversationPaneAnchor.Closed
        if (!hasMeasuredAnchors) {
            pendingAnchor = target
            return
        }
        pendingAnchor = null
        dragState.snapTo(target)
    }

    companion object {
        internal const val SettleDampingRatio = 1f
        internal const val SettleStiffness = 400f
        internal const val SettleVisibilityThresholdPx = 0.5f
        internal const val SettlePositionThresholdFraction = 0.5f

        val Saver: Saver<ConversationPaneState, Boolean> = Saver(
            save = { it.isOpen },
            restore = { ConversationPaneState(initialOpen = it) },
        )
    }
}

@Composable
fun rememberConversationPaneState(
    initialOpen: Boolean = false,
): ConversationPaneState = rememberSaveable(saver = ConversationPaneState.Saver) {
    ConversationPaneState(initialOpen = initialOpen)
}
