package io.github.mangi.eta.ui.components.chat

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import io.github.mangi.eta.ui.model.ConversationHistoryLoadState
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first

internal const val ChatBottomSentinelKey = "agent-chat-bottom-sentinel"

// Compose LazyList 的 NearestRangeKeyIndexMap 单次向前索引余量下界为 100（滑动窗口 30 + 额外 100）。
// 单帧前插步长限制在 95 以内，确保首条可见消息 100% 命中原生稳定 key 映射，无需调用 requestScrollToItem 抢锁。
private const val MaxSingleFramePrependStep = 95

/** 每次真实上翻最多消费一次预取机会；数据插入和重新测量不产生新的阅读请求。 */
internal class HistoryScrollDemand {
    private var pending by mutableStateOf(false)

    fun onScroll(verticalDistance: Float) {
        if (verticalDistance != 0f) pending = verticalDistance > 0f
    }

    fun canLoad(
        measured: Boolean,
        firstVisibleItemIndex: Int,
        hasEarlier: Boolean,
        enabled: Boolean,
        loadState: ConversationHistoryLoadState,
    ): Boolean = pending && measured && firstVisibleItemIndex <= 3 && hasEarlier &&
        enabled && loadState == ConversationHistoryLoadState.Idle

    fun consume() {
        pending = false
    }
}

internal data class ChatHistoryPaging(
    val scrollConnection: NestedScrollConnection,
    val retry: () -> Unit,
    val visibleEntries: List<AgentTimelineEntry>,
    val hasPendingPrefix: Boolean,
)

private data class HistoryPagingConfiguration(
    val messageCount: Int,
    val hasEarlier: Boolean,
    val loadState: ConversationHistoryLoadState,
    val enabled: Boolean,
    val canReleasePages: Boolean,
    val keepBottomAnchored: Boolean,
    val hasPendingPrefix: Boolean,
)

private class PrependWindowTracker(initialStartIndex: Int) {
    var lastMessageStartIndex: Int = initialStartIndex
    var hiddenPrefixCount by mutableIntStateOf(0)
}

@Composable
internal fun rememberChatHistoryPaging(
    scrollState: LazyListState,
    entries: List<AgentTimelineEntry>,
    messageStartIndex: Int,
    messageCount: Int,
    hasEarlier: Boolean,
    loadState: ConversationHistoryLoadState,
    enabled: Boolean,
    canReleasePages: Boolean,
    keepBottomAnchored: Boolean,
    onBottomAnchorChanged: (Boolean) -> Unit,
    onLoadEarlier: () -> Unit,
    onViewportChanged: (Boolean) -> Unit,
): ChatHistoryPaging {
    val windowTracker = remember { PrependWindowTracker(messageStartIndex) }
    val trackedHidden = windowTracker.hiddenPrefixCount
    val activeHiddenPrefix = when {
        entries.isEmpty() -> 0
        messageStartIndex < windowTracker.lastMessageStartIndex -> Snapshot.withoutReadObservation {
            val layout = scrollState.layoutInfo
            val measured = layout.totalItemsCount > 0 &&
                layout.viewportEndOffset > layout.viewportStartOffset
            if (!measured) {
                0
            } else {
                val oldFirstIndex = scrollState.firstVisibleItemIndex
                val anchorItem = layout.visibleItemsInfo.firstOrNull { it.index == oldFirstIndex }
                    ?: layout.visibleItemsInfo.firstOrNull()
                val anchorKey = anchorItem?.key as? String
                val fullIndex = if (anchorKey != null && anchorKey != ChatBottomSentinelKey) {
                    entries.indexOfFirst { it.key == anchorKey }
                } else {
                    -1
                }
                if (fullIndex > oldFirstIndex + MaxSingleFramePrependStep) {
                    (fullIndex - (oldFirstIndex + MaxSingleFramePrependStep))
                        .coerceAtMost(entries.size - 1)
                } else {
                    0
                }
            }
        }
        messageStartIndex > windowTracker.lastMessageStartIndex -> 0
        else -> trackedHidden.coerceIn(0, entries.size - 1)
    }
    val visibleEntries = if (activeHiddenPrefix > 0) {
        entries.subList(activeHiddenPrefix, entries.size)
    } else {
        entries
    }
    val hasPendingPrefix = activeHiddenPrefix > 0

    SideEffect {
        windowTracker.lastMessageStartIndex = messageStartIndex
        if (windowTracker.hiddenPrefixCount != activeHiddenPrefix) {
            windowTracker.hiddenPrefixCount = activeHiddenPrefix
        }
    }

    if (hasPendingPrefix) {
        LaunchedEffect(activeHiddenPrefix) {
            val expectedVisibleCount = visibleEntries.size
            snapshotFlow { scrollState.layoutInfo.totalItemsCount }
                .first { it >= expectedVisibleCount }
            windowTracker.hiddenPrefixCount =
                (activeHiddenPrefix - MaxSingleFramePrependStep).coerceAtLeast(0)
        }
    }

    val configuration by rememberUpdatedState(HistoryPagingConfiguration(
        messageCount = messageCount,
        hasEarlier = hasEarlier,
        loadState = loadState,
        enabled = enabled,
        canReleasePages = canReleasePages,
        keepBottomAnchored = keepBottomAnchored,
        hasPendingPrefix = hasPendingPrefix,
    ))
    val loadEarlier by rememberUpdatedState(onLoadEarlier)
    val changeBottomAnchor by rememberUpdatedState(onBottomAnchorChanged)
    val viewportChanged by rememberUpdatedState(onViewportChanged)
    val demand = remember { HistoryScrollDemand() }

    val requestEarlier = {
        val current = configuration
        if (current.hasEarlier && current.enabled && !current.hasPendingPrefix &&
            current.loadState != ConversationHistoryLoadState.Loading
        ) {
            demand.consume()
            viewportChanged(false)
            changeBottomAnchor(false)
            loadEarlier()
        }
    }
    val request by rememberUpdatedState(requestEarlier)
    val connection = remember(scrollState) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput) {
                    // 加载在途或前缀分步揭开期间不预存同向下一轮需求，避免补页瞬间手指未动也级联连读。
                    val current = configuration
                    if ((!current.hasPendingPrefix && current.loadState != ConversationHistoryLoadState.Loading) ||
                        available.y < 0f
                    ) {
                        demand.onScroll(available.y)
                    }
                    if (available.y > 0f) viewportChanged(false)
                }
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                // 惯性滚动进入新页顶部时可继续预取；加载在途期间抑制同向预存防级联。
                val current = configuration
                if ((!current.hasPendingPrefix && current.loadState != ConversationHistoryLoadState.Loading) ||
                    consumed.y < 0f
                ) {
                    demand.onScroll(consumed.y)
                }
                return Offset.Zero
            }
        }
    }

    LaunchedEffect(scrollState) {
        snapshotFlow {
            val current = configuration
            val layout = scrollState.layoutInfo
            !current.hasPendingPrefix && demand.canLoad(
                measured = layout.totalItemsCount > 0 && layout.viewportEndOffset > layout.viewportStartOffset,
                firstVisibleItemIndex = scrollState.firstVisibleItemIndex,
                hasEarlier = current.hasEarlier,
                enabled = current.enabled,
                loadState = current.loadState,
            )
        }.distinctUntilChanged().collect { ready -> if (ready) request() }
    }

    LaunchedEffect(scrollState) {
        snapshotFlow {
            val current = configuration
            val layout = scrollState.layoutInfo
            val atLatest = current.enabled && current.canReleasePages && current.keepBottomAnchored &&
                !current.hasPendingPrefix &&
                layout.totalItemsCount > 0 && layout.viewportEndOffset > layout.viewportStartOffset &&
                !scrollState.canScrollForward && !scrollState.isScrollInProgress
            atLatest to current.messageCount
        }.distinctUntilChanged().collect { (atLatest, _) -> viewportChanged(atLatest) }
    }

    return ChatHistoryPaging(
        scrollConnection = connection,
        retry = requestEarlier,
        visibleEntries = visibleEntries,
        hasPendingPrefix = hasPendingPrefix,
    )
}
