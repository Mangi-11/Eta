package io.github.mangi.eta.agent.tool.personal

import android.content.Context
import io.github.mangi.eta.agent.model.catalog.AgentPatrolToolCatalog
import io.github.mangi.eta.agent.terminal.LinuxDistribution
import io.github.mangi.eta.agent.terminal.LinuxExecutionBackend
import io.github.mangi.eta.agent.terminal.ShellProcessSupervisor
import io.github.mangi.eta.agent.terminal.TerminalEnvironment
import io.github.mangi.eta.agent.terminal.linux.LinuxEnvironmentPaths
import io.github.mangi.eta.agent.terminal.runOneShotShell
import org.json.JSONObject

/** 只执行固定 Folo 查询，绝不将模型提供的文本拼入 shell。 */
internal class FoloUpdatesTool(private val context: Context) : AutoCloseable {
    private val shell = ShellProcessSupervisor()

    fun execute(args: JSONObject): JSONObject {
        val request = Request.parse(args)
            ?: return patrolError("INVALID_ARGUMENT", "请输入有效的 Folo 模式及 0–5 的整数视图")
        val rootfs = LinuxEnvironmentPaths.rootfsDir(context, LinuxDistribution.DEBIAN).absolutePath
        if (LinuxEnvironmentPaths.backendOf(rootfs) != LinuxExecutionBackend.CHROOT ||
            !LinuxEnvironmentPaths.rootfsReady(rootfs)) return unavailable()
        val result = runOneShotShell(shell, identity = "root", command = request.command(), timeoutSeconds = 20,
            environment = TerminalEnvironment.DEBIAN, linuxRootfsPath = rootfs, maxOutputBytes = 512 * 1024)
        if (result.exitCode != 0) return unavailable()
        if (result.outputTruncated) return patrolError("FOLO_OUTPUT_LIMIT", "Folo 输出超过读取上限，请减小 limit")
        return parseResult(result.output.toString(Charsets.UTF_8), request)
    }

    override fun close() {
        shell.beginClosing()
        shell.takeRemainingProcesses().forEach(shell::terminateAndReap)
    }

    internal data class Request(val mode: String, val limit: Int, val view: Int?) {
        fun command(): String = buildString {
            append("folo -f json ")
            if (mode == "subscriptions") append("subscription list") else {
                append("timeline --limit ").append(limit)
                if (mode == "unread") append(" --unread-only")
            }
            view?.let { append(" --view ").append(it) }
        }

        companion object {
            fun parse(args: JSONObject): Request? {
                val mode = args.optString("mode", "unread")
                if (mode !in setOf("unread", "timeline", "subscriptions")) return null
                val view = if (args.has("view") && !args.isNull("view")) {
                    val value = args.opt("view") as? Number ?: return null
                    value.toInt().takeIf { it in 0..5 && it.toDouble() == value.toDouble() } ?: return null
                } else null
                return Request(mode, args.optInt("limit", 20).coerceIn(1, 50), view)
            }
        }
    }

    companion object {
        internal fun parseResult(output: String, request: Request): JSONObject {
            val wrapper = runCatching { JSONObject(output) }.getOrNull() ?: return unavailable()
            if (!wrapper.optBoolean("ok")) return unavailable()
            val key = if (request.mode == "subscriptions") "subscriptions" else "entries"
            val rows = wrapper.optJSONObject("data")?.optJSONArray(key) ?: return unavailable()
            val items = (0 until minOf(rows.length(), request.limit)).mapNotNull { index ->
                val row = rows.optJSONObject(index) ?: return@mapNotNull null
                val feed = row.optJSONObject("feeds") ?: row.optJSONObject("lists") ?: row.optJSONObject("inboxes")
                val entry = row.optJSONObject("entries") ?: row
                JSONObject().put("title", entry.textField("title").ifBlank { feed?.textField("title").orEmpty() })
                    .put("source", feed?.textField("title").orEmpty())
                    .put("url", BrowserHistoryTool.publicUrl(entry.textField("url", 2_048)
                        .ifBlank { feed?.textField("siteUrl", 2_048).orEmpty() }))
                    .put("published_at", entry.textField("publishedAt", 40))
                    .put("summary", entry.textField("description", 600))
                    .put("category", row.textField("category", 100))
            }
            return patrolResult(AgentPatrolToolCatalog.FOLO, items).put("mode", request.mode)
        }

        private fun unavailable() = patrolError("FOLO_UNAVAILABLE", "请检查 Debian chroot、Folo CLI 安装与登录状态")
    }
}
