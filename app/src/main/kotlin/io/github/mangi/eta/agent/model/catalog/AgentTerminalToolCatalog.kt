package io.github.mangi.eta.agent.model.catalog

import io.github.mangi.eta.agent.terminal.BackgroundTerminalJobs
import org.json.JSONArray
import org.json.JSONObject

internal object AgentTerminalToolCatalog {
    val names = setOf("terminal", "terminal_job", "terminal_daemon")

    fun appendTo(tools: JSONArray) {
        tools.put(
            AgentToolSchema.function(
                name = "terminal",
                description = "执行 Shell 命令，默认环境、身份与目录见运行上下文；已知文件优先用文件工具。" +
                    "保留 Shell 状态用 open → session_id exec → close，会话不随 environment 参数切换；exit=127 时查看 environment_hint。" +
                    "勿用 & 挂后台；长命令用 promote_on_timeout 自动升级，不要自己 sleep 轮询；跨运行服务用 terminal_daemon。完成后系统会自动唤醒并继续当前对话，无需下一轮先 read 全部输出；需要细节时用 from_offset 只取增量。用户明确要求完成后不要打扰时用 background_delivery=quiet。",
                parameters = parameters(
                    commandProperties()
                        .put("action", action("exec", "open", "close", "check_root")
                            .put("description", "默认 exec 执行命令；open 创建持久 Shell；close 关闭会话；check_root 用固定的 su -c 'id -u' 检测并更新 Root 授权，不需要 command，可能显示系统授权请求。"))
                        .put("session_id", text("open 返回的会话 ID。exec 沿用会话的目录、环境和身份；切换目录请在会话中执行 cd。"))
                        .put("promote_on_timeout", bool("exec 未传 session_id 时可选，默认 false。显式 true 时，超过 timeout_ms 自动保留为后台命令，返回 status=promoted 和 job_id；用 terminal_job 的 read/wait/stop 继续查看或控制。"))
                        .put("background_delivery", text("仅 promote_on_timeout=true 时生效，否则忽略；默认 wakeup 完成后自动继续当前对话。用户明确要求完成后不要打扰时选 quiet，只发通知，不唤醒新回合。")
                            .put("enum", JSONArray(listOf("wakeup", "quiet"))).put("default", "wakeup")),
                ),
            ),
        )
        tools.put(
            AgentToolSchema.function(
                name = "terminal_job",
                description = "后台命令使用独立 Shell，不继承 terminal 会话，回复后继续执行。start 返回 job_id；完成后系统自动唤醒并继续当前对话，无法唤醒时降级通知，通知可用性见 completion_notifications_enabled。" +
                    "list 查状态，read 读日志，依赖结果时 wait，stop 终止；状态含 elapsed_ms 和精简 output_tail。" +
                    "无需在下一轮先 read 全部输出；read 用 from_offset 只取增量。完整日志在 output_path；启动后可继续工作或回复，无需自己 sleep 轮询。",
                parameters = parameters(
                    executionProperties()
                        .put("action", action("start", "list", "read", "wait", "stop"))
                        .put("command", text("start 要执行的完整命令。"))
                        .put("description", text("可选的简短任务说明，用于列表和完成通知。"))
                        .put("background_delivery", text("start 的完成投递方式，默认 wakeup 继续当前对话；quiet 仅通知。")
                            .put("enum", JSONArray(listOf("wakeup", "quiet"))).put("default", "wakeup"))
                        .put("timeout_ms", integer("start 的命令运行上限，默认 ${BackgroundTerminalJobs.DEFAULT_TIMEOUT_MS} 毫秒（30 分钟）；0 表示不设超时。"))
                        .put("job_id", text("start 或 list 返回的任务 ID；read、wait、stop 使用。"))
                        .put("active_only", bool("list 是否只返回运行中的任务，默认 true。"))
                        .put("max_bytes", integer("read 返回的日志尾部字节数，默认 16000，最多 65536；完整日志保存在 output_path。"))
                        .put("from_offset", integer("read 可选的绝对 UTF-8 字节偏移；完成通报后仅在需要细节时读取增量，不必先读全部输出。返回 next_offset、total_bytes、lossy。按 next_offset 继续读取；落后于内存环时 lossy=true，较早输出仍可从 output_path 读取。"))
                        .put("cursor", integer("read 的 from_offset 别名。"))
                        .put("incremental", bool("read 可选，默认 false；不传偏移且为 true 时使用并推进宿主消费游标。默认读取仍返回日志尾部。"))
                        .put("wait_ms", integer("wait 最长等待毫秒数，默认 30000，最多 60000；等待超时不会停止命令。")),
                    "action",
                ),
            ),
        )
        tools.put(
            AgentToolSchema.function(
                name = "terminal_daemon",
                description = "管理需要跨 Agent 运行保留的后台服务，例如 Web 服务。start 启动并返回 task_id，" +
                    "list 查看任务，logs 读取日志，stop 停止任务。服务不会随当前运行结束自动回收，" +
                    "但仍可能因进程退出、系统回收、权限变化或设备重启而终止。",
                parameters = parameters(
                    executionProperties()
                        .put("action", action("start", "list", "logs", "stop"))
                        .put("command", text("start 要执行的命令，使用实际环境支持的 Shell 语法。"))
                        .put("task_id", text("start 或 list 返回的任务 ID；logs、stop 使用。")),
                    "action",
                ),
            ),
        )
    }

    private fun executionProperties(): JSONObject = JSONObject()
        .put("environment", text("默认 android，用于系统/应用/设备；Git、Python/Node、jq/rg/curl、包管理、构建和 APK 分析显式用 linux。共享目录映射与路径见运行上下文。")
            .put("enum", JSONArray(listOf("android", "linux"))))
        .put("identity", text("可选的宿主执行身份；Android 已确认 Root 授权时默认 root，否则 user。已授权时无需先尝试 user 或重复检测；显式 user 使用 Eta App UID。Linux 内模拟 root 不提供 Android 特权。")
            .put("enum", JSONArray(listOf("user", "root"))))
        .put("cwd", text("可选工作目录；省略时使用当前环境默认工作区，相对路径也以默认工作区为基准。"))

    private fun commandProperties(): JSONObject = executionProperties()
        .put("command", text("要执行的命令，使用实际环境支持的 Shell 语法。"))
        .put("timeout_ms", integer("命令超时毫秒，默认 30000，最多 180000。安装、构建或长脚本请配合 promote_on_timeout 自动升级为后台任务，或用 terminal_job。超时会终止进程树；会话命令超时也会关闭会话。检查 timed_out/code；exit 143 可能是 SIGTERM，单凭退出码不代表工具超时。"))
        .put("merge_stderr", bool("是否把 stderr 合并到 stdout，默认 false。"))

    private fun parameters(properties: JSONObject, vararg required: String): JSONObject = JSONObject()
        .put("type", "object")
        .put("properties", properties)
        .put("required", JSONArray(required.toList()))
        .put("additionalProperties", false)

    private fun action(vararg values: String): JSONObject = text("要执行的动作。")
        .put("enum", JSONArray(values.toList()))

    private fun text(description: String) = JSONObject().put("type", "string").put("description", description)
    private fun bool(description: String) = JSONObject().put("type", "boolean").put("description", description)
    private fun integer(description: String) = JSONObject().put("type", "integer").put("description", description)
}
