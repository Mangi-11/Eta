package io.github.mangi.eta.ui.model

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import io.github.mangi.eta.data.mind.PendingActionProposal

/** 侧栏「主动来信」与首页空态「桌角留笺」共享的主动线索 UI 投影。 */
@Immutable
data class ProactiveDispatchUi(
    val id: String,
    val topicKey: String,
    val title: String,
    val preview: String,
    val originSummary: String = "",
    val briefSlug: String? = null,
    val targetConversationId: String? = null,
    val createdAtMs: Long = 0L,
)

/** Agent 先开口会话内挂载的待决动作提案 UI 状态。 */
@Immutable
data class ProactivePendingActionUi(
    val id: String,
    val title: String,
    val summary: String = "",
    val toolName: String = "",
    val evidenceBriefSlug: String? = null,
    val status: String = PendingActionProposal.STATUS_PENDING,
    val isBusy: Boolean = false,
    val resultMessage: String? = null,
) {
    val isPending: Boolean
        get() = status == PendingActionProposal.STATUS_PENDING
}

/** Agent 先开口会话顶部溯源胶囊与首条回复下方内联操作芯片的状态投影。 */
@Immutable
data class ProactiveConversationLeadUi(
    val dispatchId: String? = null,
    val originSummary: String = "",
    val briefSlug: String? = null,
    val isDismissed: Boolean = false,
    val pendingAction: ProactivePendingActionUi? = null,
)

/** 研究简报轻量索引卡片投影。 */
@Immutable
data class MindBriefSummaryUi(
    val slug: String,
    val title: String,
    val summary: String,
    val byteSize: Int = 0,
    val updatedAtMs: Long = 0L,
    val topicKey: String = "",
)

/** 研究简报全文阅读器投影。 */
@Immutable
data class MindBriefReaderUi(
    val slug: String,
    val title: String,
    val summary: String,
    val content: String,
    val updatedAtMs: Long = 0L,
)

/** 首页空状态静默留心课题与近期简报概览。 */
@Immutable
data class QuietDeskFocusOverviewUi(
    val activeCount: Int = 0,
    val activeItems: List<String> = emptyList(),
    val recentBriefs: List<MindBriefSummaryUi> = emptyList(),
)

/** 首页与聊天流内的主动交互回调组；由 AgentAppState 单例持有以保持参数引用稳定。 */
@Stable
class ProactiveHomeCallbacks(
    val onOpenDispatch: (dispatchId: String) -> Unit = {},
    val onDismissDispatch: (dispatchId: String) -> Unit = {},
    val onMuteDispatchTopic: (dispatchId: String) -> Unit = onDismissDispatch,
    val onApprovePendingAction: (dispatchId: String) -> Unit = {},
    val onRejectPendingAction: (dispatchId: String) -> Unit = {},
    val onLoadBrief: suspend (slug: String) -> MindBriefReaderUi? = { null },
    val onExportBriefToWorkspace: suspend (slug: String) -> String? = { null },
) {
    companion object {
        val Empty = ProactiveHomeCallbacks()
    }
}
