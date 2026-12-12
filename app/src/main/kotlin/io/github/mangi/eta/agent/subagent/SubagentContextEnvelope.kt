package io.github.mangi.eta.agent.subagent

import io.github.mangi.eta.agent.terminal.TerminalEnvironment
import io.github.mangi.eta.agent.terminal.TerminalExecutionContext
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/**
 * 构建首条 `user` 消息头部的 `<subagent_context>` 运行时信封。
 *
 * 将子分身身份、边界契约与当前设备时间/工作区状态放入首轮用户侧输入而非改写系统提示头部，
 * 使主会话与所有子分身的 `System Prompt + Tools Schema` 前缀保持逐字节一致，同时省去首轮调用
 * `get_current_context` 的额外往返延迟。
 */
internal object SubagentContextEnvelope {
    fun wrapInitialPrompt(
        subagentId: String,
        description: String,
        prompt: String,
        readonly: Boolean,
        forked: Boolean,
        rootAvailable: Boolean,
        terminalToolsEnabled: Boolean,
        executionContext: TerminalExecutionContext?,
        now: ZonedDateTime = ZonedDateTime.now(ZoneId.systemDefault()),
    ): String = buildString(prompt.length + 768) {
        appendLine("<subagent_context>")
        append("subagent_id: ").appendLine(subagentId)
        append("task_title: ").appendLine(description)
        appendLine("delegation_depth: 1/1 (do not call `subagent` again; execute directly)")
        append("context_mode: ").appendLine(if (forked) "fork (seeded with parent completed turns)" else "fresh (clean history)")
        append("access_mode: ").appendLine(if (readonly) "readonly" else "full")
        append("device_time: ").append(now.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME))
            .append(" (")
            .append(now.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.SIMPLIFIED_CHINESE))
            .append(", ")
            .append(now.zone.id)
            .appendLine(")")
        append("root_status: ").appendLine(if (rootAvailable) "granted" else "unconfirmed")
        if (executionContext != null) {
            append("android_cwd: ").appendLine(
                executionContext.androidCwdFor(executionContext.identityFor(TerminalEnvironment.ANDROID, rootAvailable)),
            )
            if (terminalToolsEnabled && !readonly) {
                append("linux_cwd: ").append(executionContext.effectiveLinuxCwd)
                    .append(" (env=").append(executionContext.linuxEnvironment.wireName)
                    .append(", ready=").append(executionContext.linuxReady)
                    .appendLine(")")
            }
        }
        appendLine()
        append("运行契约：你是主 Agent 派发的子智能体，收到的指令来自主 Agent 而非终端用户。")
        append("主 Agent 看不到你的中间思考与工具原始结果，只能收到你结束时的最后一条回复。")
        append("不要向终端用户直接提问；缺少前置条件或遇到权限限制时，在最终回复中清晰说明证据与缺口。")
        if (readonly) {
            append("当前处于只读取证锁（readonly=true）：文件写入/编辑、终端命令执行、设备与个人数据写操作、网页表单输入及屏幕 GUI 手势均已在执行器边界锁定拒绝，请仅调用只读检索与读取工具高效取证。")
        } else {
            append("当前处于可执行模式：不可嵌套调用 subagent，也不可修改长期记忆（memory_write）、安装技能、创建持久守护进程（terminal_daemon）或管理定时任务。")
            append("离屏浏览器（browser_use）已自动隔离至当前子分身专属会话；屏幕 GUI 工具受全局互斥锁排队保护，仅在确需操作无接口第三方应用时优先于后台虚拟屏执行，严禁替用户完成支付、密码输入或不可逆外发确认。")
        }
        appendLine()
        appendLine("</subagent_context>")
        appendLine()
        append(prompt)
    }
}
