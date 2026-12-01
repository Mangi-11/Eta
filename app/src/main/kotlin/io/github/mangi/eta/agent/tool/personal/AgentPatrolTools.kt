package io.github.mangi.eta.agent.tool.personal

import android.content.Context
import android.os.Environment
import io.github.mangi.eta.agent.device.BoundedRootCommandExecutor
import io.github.mangi.eta.agent.model.catalog.AgentPatrolToolCatalog
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import org.json.JSONArray
import org.json.JSONObject

/** 统一调度结构化巡检，并为原始结果附加敏感标记。 */
internal class AgentPatrolTools(
    private val context: Context,
    private val root: BoundedRootCommandExecutor,
    private val rootAvailable: () -> Boolean,
) : AutoCloseable {
    private val snapshots = AgentPrivateDatabaseTools(context, root)
    private val sharedStorage get() = Environment.getExternalStorageDirectory().toPath()
    private val folo = FoloUpdatesTool(context)

    fun execute(name: String, args: JSONObject): AgentModelClient.ToolResult {
        val result = when (name) {
            AgentPatrolToolCatalog.OBSIDIAN -> ObsidianVaultTool(sharedStorage).execute(args)
            AgentPatrolToolCatalog.FOLO -> folo.execute(args)
            AgentPatrolToolCatalog.READING -> ReadingProgressTool.execute(sharedStorage, snapshots, rootAvailable(), args)
            AgentPatrolToolCatalog.BROWSER -> BrowserHistoryTool.execute(context, snapshots, args)
            AgentPatrolToolCatalog.BATTERY -> TopBatteryAppsTool.execute(context, root, args)
            else -> patrolError("UNKNOWN_TOOL", "未知巡检工具")
        }
        return AgentModelClient.ToolResult(result.toString(), sensitive = true)
    }

    override fun close() = folo.close()
}

internal fun patrolError(code: String, message: String): JSONObject =
    JSONObject().put("ok", false).put("code", code).put("message", message)

internal fun patrolResult(tool: String, items: List<JSONObject>): JSONObject =
    JSONObject().put("ok", true).put("tool", tool).put("items", JSONArray(items)).put("count", items.size)

internal fun JSONObject.textField(name: String, maxLength: Int = 400): String =
    (opt(name) as? String).orEmpty().take(maxLength)
