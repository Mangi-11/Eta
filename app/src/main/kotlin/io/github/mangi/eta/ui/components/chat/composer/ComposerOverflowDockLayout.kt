package io.github.mangi.eta.ui.components.chat.composer

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.ui.components.chat.ChatInputPopupMargin
import io.github.mangi.eta.ui.layout.MaxChatContentWidth
import io.github.mangi.eta.ui.layout.horizontalCutoutPadding

/**
 * 聊天舞台与输入框上方悬浮面板的同窗停靠布局：
 *
 * 1. [stageContent] 占据完整舞台（如聊天 `Scaffold`），[overlayContent] 作为同级兄弟层向上溢出停靠在
 *    输入容器顶部 [gap] 之上，不改变 `Scaffold.bottomBar` 测量高度，避免消息流 `LazyColumn` 重排跳动；
 * 2. 在同一测量周期直接读取 [WindowInsets.ime] 与 [bottomBarInsets]，与底部输入栏同步随软键盘像素级升降；
 * 3. 浮层落在完整舞台坐标系内，触摸命中测试不受负坐标裁剪，且位于消息流 `chatBackdrop` 捕获边界之外，避免自采样；
 * 4. 测量阶段直接通过 `Constraints(maxHeight = availablePx)` 将可用高度传递给 [overlayContent]，首帧即精确夹紧。
 */
@Composable
internal fun ComposerOverflowDockLayout(
    imeAvoidanceEnabled: Boolean,
    bottomBarInsets: WindowInsets,
    anchorHeightPx: () -> Int,
    stageContent: @Composable () -> Unit,
    overlayContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    topSafeInset: Dp = 0.dp,
    bottomBarExtraPadding: Dp = 10.dp,
    horizontalPadding: Dp = 14.dp,
    gap: Dp = ChatInputPopupMargin,
    topMargin: Dp = 12.dp,
) {
    val imeInsets = WindowInsets.ime
    val statusBarInsets = WindowInsets.statusBars

    Layout(
        modifier = modifier.fillMaxSize(),
        content = {
            Box(modifier = Modifier.fillMaxSize()) {
                stageContent()
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalCutoutPadding(),
                contentAlignment = Alignment.BottomCenter,
            ) {
                Box(
                    modifier = Modifier
                        .widthIn(max = MaxChatContentWidth)
                        .fillMaxWidth()
                        .padding(horizontal = horizontalPadding),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    overlayContent()
                }
            }
        },
    ) { measurables, constraints ->
        val stagePlaceable = measurables[0].measure(constraints)
        val layoutWidth = stagePlaceable.width
        val layoutHeight = stagePlaceable.height

        val imeBottomPx = if (imeAvoidanceEnabled) imeInsets.getBottom(this) else 0
        val navBottomPx = bottomBarInsets.getBottom(this)
        // 外层 imePadding() 会消费 ime insets，内层 windowInsetsPadding(bottomBarInsets) 只补未消费差值，
        // 两者叠加的真实底部偏移等价于 maxOf(imeBottomPx, navBottomPx)。
        val effectiveBottomInsetPx = maxOf(imeBottomPx, navBottomPx)
        val extraBottomPx = bottomBarExtraPadding.roundToPx()
        val anchorPx = anchorHeightPx().coerceAtLeast(0)
        val gapPx = gap.roundToPx()
        val topSafePx = maxOf(statusBarInsets.getTop(this), topSafeInset.roundToPx())
        val topMarginPx = topMargin.roundToPx()

        val anchorTopY = (layoutHeight - effectiveBottomInsetPx - extraBottomPx - anchorPx)
            .coerceIn(topSafePx, layoutHeight)
        val availablePx = (anchorTopY - gapPx - topSafePx - topMarginPx).coerceAtLeast(0)

        val overlayPlaceable = measurables[1].measure(
            Constraints(
                minWidth = 0,
                maxWidth = layoutWidth,
                minHeight = 0,
                maxHeight = availablePx,
            ),
        )
        val overlayTopY = (anchorTopY - gapPx - overlayPlaceable.height)
            .coerceAtLeast(topSafePx)

        layout(layoutWidth, layoutHeight) {
            stagePlaceable.placeRelative(0, 0)
            if (overlayPlaceable.width > 0 && overlayPlaceable.height > 0) {
                overlayPlaceable.placeRelative(0, overlayTopY)
            }
        }
    }
}
