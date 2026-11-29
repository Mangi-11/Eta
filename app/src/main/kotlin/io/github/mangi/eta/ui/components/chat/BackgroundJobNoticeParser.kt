package io.github.mangi.eta.ui.components.chat

internal data class BackgroundJobNotice(
    val detailText: String,
    val jobId: String? = null,
    val statusLabel: String? = null,
    val exitCode: Int? = null,
    val command: String? = null,
    val elapsed: String? = null,
) {
    val failed: Boolean
        get() = (exitCode != null && exitCode != 0) || statusLabel?.lowercase() in failedJobStatuses
}

internal fun parseBackgroundJobNotice(text: String): BackgroundJobNotice {
    val lines = text.lines()
    val headingIndex = lines.indexOfFirst { it.isNotBlank() && !modelChangeBanner.matches(it.trim()) }
    val heading = lines.getOrNull(headingIndex)?.trim()?.let { line ->
        noticeHeadings.firstNotNullOfOrNull { it.matchEntire(line) }
    } ?: return BackgroundJobNotice(detailText = text)
    val (jobId, statusLabel) = heading.destructured

    var exitCode: Int? = null
    var command: String? = null
    var elapsed: String? = null
    var commandIndex = -1
    for (index in headingIndex + 1 until lines.size) {
        val field = noticeField.matchEntire(lines[index].trim()) ?: continue
        val (label, value) = field.destructured
        // Output can contain lines that look like notice fields.
        when (label.trim().lowercase()) {
            "output tail", "输出末尾", "輸出末尾" -> break
            "exit code", "退出码", "結束碼", "退出碼" -> if (exitCode == null) exitCode = value.toIntOrNull()
            "command", "命令" -> if (command == null && value.isNotEmpty()) {
                command = value
                commandIndex = index
            }
            "elapsed", "耗时", "耗時" -> if (elapsed == null) elapsed = value.takeIf(String::isNotEmpty)
        }
    }

    val detailText = lines.filterIndexed { index, _ -> index != headingIndex && index != commandIndex }
        .joinToString("\n")
        .trim('\n')
    return BackgroundJobNotice(
        detailText = detailText,
        jobId = jobId,
        statusLabel = statusLabel,
        exitCode = exitCode,
        command = command,
        elapsed = elapsed,
    )
}

// Match the persisted AgentJobNotice headings, regardless of the current UI locale.
private val noticeHeadings = listOf(
    Regex("""Background command\s+((?:job|dm)_[\w-]+)\s+(.+)""", RegexOption.IGNORE_CASE),
    Regex("""(?:任务|任務)\s+((?:job|dm)_[\w-]+)\s+的(?:后台|背景)命令\s*(.+)"""),
)
private val modelChangeBanner = Regex(
    """\[(?:Updated from current conversation settings\.|运行配置已按当前会话设置更新：|執行設定已依目前對話更新：).*\]""",
    RegexOption.IGNORE_CASE,
)
private val noticeField = Regex("""([^:：]+)[:：]\s*(.*)""")
private val failedJobStatuses = setOf(
    "ended", "stopped", "failed", "terminated",
    "已终止", "已終止", "被停止", "已停止", "失败", "失敗", "已失败", "已失敗",
)
