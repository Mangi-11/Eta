package io.github.mangi.eta.agent.runtime

import android.content.res.Resources
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.overlay.AgentOverlayStatus
import io.github.mangi.eta.agent.overlay.localizedText

/**
 * 执行通知的展示内容：标题说明任务本身，正文说明当前进展，胶囊只放状态词。
 *
 * 正文必须始终非空：ColorOS 流体云按字段重排，但 HyperOS、MagicOS 等直接使用 AOSP 模板，
 * 仅有标题的提升态卡片在这些系统上会让左侧图标压住操作按钮。
 * `public*` 字段用于锁屏，不包含用户任务原文。
 */
internal data class ExecutionNotificationContent(
    val title: String,
    val text: String,
    val publicTitle: String,
    val publicText: String,
    /** 状态栏胶囊短文本；null 表示当前没有 Agent run，不申请提升。 */
    val chipText: String?,
) {
    companion object {
        fun of(
            resources: Resources,
            status: AgentOverlayStatus?,
            taskCount: Int,
            taskTitle: String,
        ): ExecutionNotificationContent {
            val defaultTitle = resources.getString(R.string.execution_title)
            if (status == null) {
                val summary = resources.getQuantityString(R.plurals.execution_summary, taskCount, taskCount)
                return ExecutionNotificationContent(defaultTitle, summary, defaultTitle, summary, chipText = null)
            }
            val chip = status.chipText(resources)
            val publicTitle = if (taskCount > 1) {
                resources.getQuantityString(R.plurals.execution_title_tasks, taskCount, taskCount)
            } else {
                defaultTitle
            }
            return ExecutionNotificationContent(
                title = if (taskCount > 1) publicTitle else taskTitle.ifBlank { defaultTitle },
                text = status.localizedText(resources),
                publicTitle = publicTitle,
                publicText = chip,
                chipText = chip,
            )
        }

        /** 状态栏胶囊约 7 个字符可完整显示；工具名等具体动作只留在正文。 */
        private fun AgentOverlayStatus.chipText(resources: Resources): String = when (this) {
            is AgentOverlayStatus.RunningTool, is AgentOverlayStatus.HostedToolRunning ->
                resources.getString(R.string.execution_chip_running)
            AgentOverlayStatus.Paused -> resources.getString(R.string.overlay_paused)
            AgentOverlayStatus.Stopping -> resources.getString(R.string.overlay_stopping)
            AgentOverlayStatus.GeneratingAnswer -> resources.getString(R.string.execution_chip_answering)
            else -> resources.getString(R.string.overlay_reasoning)
        }
    }
}

/** 取首个非空行并折叠空白，按码点截断；通知标题单行展示，过长原文没有意义且会放大刷新签名。 */
internal fun executionTaskSummary(text: String): String {
    val line = text.lineSequence().map(String::trim).firstOrNull(String::isNotEmpty) ?: return ""
    val collapsed = line.replace(WHITESPACE, " ")
    if (collapsed.codePointCount(0, collapsed.length) <= MAX_TASK_SUMMARY_CODE_POINTS) return collapsed
    return collapsed.substring(0, collapsed.offsetByCodePoints(0, MAX_TASK_SUMMARY_CODE_POINTS)).trimEnd() + "…"
}

private const val MAX_TASK_SUMMARY_CODE_POINTS = 48
private val WHITESPACE = Regex("\\s+")
