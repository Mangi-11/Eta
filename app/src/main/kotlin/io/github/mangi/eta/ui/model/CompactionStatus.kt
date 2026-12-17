package io.github.mangi.eta.ui.model

import io.github.mangi.eta.R
import io.github.mangi.eta.core.AppStrings

/** 上下文压缩标记的运行期三态。 */
internal enum class CompactionStatus {
    Running,
    Succeeded,
    Failed,
}

/**
 * 上下文压缩状态的唯一判定入口：
 * - 新数据优先信任显式持久化的 [CompactionOutcome]，彻底摆脱错误文案猜测；
 * - 历史升级前落库的旧数据（[outcome] == null）按「显式失败文案 -> 结构化成功证据 -> 历史成功文案 -> 失败」兜底，
 *   确保旧库中已被错误文案覆写的失败记录也能正确恢复为失败态，同时不误伤早期无元数据的成功记录。
 */
internal fun resolveCompactionStatus(
    running: Boolean,
    outcome: CompactionOutcome?,
    archiveId: String = "",
    usage: TokenUsageUi? = null,
    summaryText: String? = null,
    coveredUserTurns: Int? = null,
    contextTokens: Int? = null,
    detail: String? = null,
): CompactionStatus {
    if (running) return CompactionStatus.Running
    outcome?.let {
        return when (it) {
            CompactionOutcome.Succeeded -> CompactionStatus.Succeeded
            CompactionOutcome.Failed -> CompactionStatus.Failed
        }
    }
    if (isLegacyExplicitFailureDetail(detail)) return CompactionStatus.Failed
    val hasStructuredSuccess = archiveId.isNotBlank() ||
        usage != null ||
        !summaryText.isNullOrBlank() ||
        (coveredUserTurns != null && coveredUserTurns > 0) ||
        contextTokens != null
    if (hasStructuredSuccess) return CompactionStatus.Succeeded
    val text = detail?.trim().orEmpty()
    if (text.isEmpty() || isLegacySuccessDetail(text)) return CompactionStatus.Succeeded
    return CompactionStatus.Failed
}

internal fun SystemNoticeMessageUi.compactionStatus(): CompactionStatus = resolveCompactionStatus(
    running = running,
    outcome = compactionOutcome,
    archiveId = archiveId,
    usage = usage,
    summaryText = summaryText,
    coveredUserTurns = coveredUserTurns,
    contextTokens = contextTokens,
    detail = detail,
)

private fun isLegacyExplicitFailureDetail(detail: String?): Boolean {
    val text = detail?.trim().orEmpty()
    if (text.isEmpty()) return false
    return text.startsWith("上下文压缩失败") ||
        text.startsWith("上下文压缩已中断") ||
        text.startsWith("上下文压缩已停止") ||
        text.startsWith("上下文壓縮失敗") ||
        text.startsWith("上下文壓縮已中斷") ||
        text.startsWith("上下文壓縮已停止") ||
        text.startsWith("Context compaction failed", ignoreCase = true) ||
        text.startsWith("Context compaction interrupted", ignoreCase = true) ||
        text.startsWith("Context compaction stopped", ignoreCase = true) ||
        text == AppStrings.get(R.string.ui_misc_compaction_failed, "上下文压缩失败") ||
        text == AppStrings.get(R.string.ui_misc_compaction_interrupted, "上下文压缩已中断") ||
        text == AppStrings.get(R.string.ui_misc_compaction_stopped, "上下文压缩已停止")
}

private fun isLegacySuccessDetail(text: String): Boolean =
    text.startsWith("上下文已压缩") ||
        text.startsWith("上下文压缩完成") ||
        text.startsWith("上下文已壓縮") ||
        text.startsWith("上下文壓縮完成") ||
        text.startsWith("Context compacted", ignoreCase = true) ||
        text.startsWith("Context compaction completed", ignoreCase = true) ||
        text == "已压缩" ||
        text == "已壓縮" ||
        text == AppStrings.get(R.string.ui_misc_compaction_completed, "上下文压缩完成") ||
        text == AppStrings.get(R.string.compaction_marker_done, "上下文已压缩")
