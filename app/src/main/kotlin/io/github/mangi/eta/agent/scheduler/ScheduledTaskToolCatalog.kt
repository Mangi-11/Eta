package io.github.mangi.eta.agent.scheduler

import io.github.mangi.eta.agent.model.catalog.AgentToolSchema
import org.json.JSONArray
import org.json.JSONObject

/**
 * 定时任务相关的模型工具 Schema。
 *
 * - 常规对话中暴露 [TOOL_MANAGE]（`scheduled_tasks`），支持自然语言创建、查看、开关、修改、删除与立即试跑；
 * - 无人值守定时任务执行期间隐藏创建能力以防递归自繁殖，仅暴露自作用域的 [TOOL_UPDATE_MEMO] 与 [TOOL_REPORT]。
 */
internal object ScheduledTaskToolCatalog {
    const val TOOL_MANAGE = "scheduled_tasks"
    const val TOOL_UPDATE_MEMO = "scheduled_task_update_memo"
    const val TOOL_REPORT = "scheduled_task_report"

    val manageNames = setOf(TOOL_MANAGE)
    val selfRunNames = setOf(TOOL_UPDATE_MEMO, TOOL_REPORT)

    fun appendManageTool(tools: JSONArray) {
        tools.put(manageToolSchema())
    }

    fun appendSelfRunTools(tools: JSONArray) {
        tools.put(updateMemoToolSchema())
        tools.put(reportToolSchema())
    }

    private fun manageToolSchema(): JSONObject {
        val properties = JSONObject()
            .put(
                "action",
                JSONObject()
                    .put("type", "string")
                    .put("enum", JSONArray(listOf("list", "create", "update", "delete", "run_now")))
                    .put(
                        "description",
                        "Operation: list, create, update (edit or toggle), delete, or run_now (test run immediately).",
                    ),
            )
            .put(
                "task_id",
                JSONObject()
                    .put("type", "string")
                    .put("maxLength", 128)
                    .put("description", "Target task ID (required for update, delete, run_now)."),
            )
            .put(
                "name",
                JSONObject()
                    .put("type", "string")
                    .put("maxLength", 80)
                    .put("description", "Short task name (e.g. 'Daily Evening Brief', 'Restock Monitor')."),
            )
            .put(
                "prompt",
                JSONObject()
                    .put("type", "string")
                    .put("maxLength", 8000)
                    .put("description", "Self-contained instructions executed by Eta on each trigger, specifying goal, sources, and output format."),
            )
            .put(
                "trigger_kind",
                JSONObject()
                    .put("type", "string")
                    .put("enum", JSONArray(listOf("once", "daily", "weekdays", "weekly", "interval", "cron")))
                    .put("description", "Schedule kind: once, daily, weekdays, weekly, interval, or 5-field cron."),
            )
            .put(
                "hour",
                JSONObject()
                    .put("type", "integer")
                    .put("minimum", 0)
                    .put("maximum", 23)
                    .put("description", "Local hour (0-23) for daily, weekdays, or weekly."),
            )
            .put(
                "minute",
                JSONObject()
                    .put("type", "integer")
                    .put("minimum", 0)
                    .put("maximum", 59)
                    .put("description", "Local minute (0-59) for daily, weekdays, or weekly."),
            )
            .put(
                "days_of_week",
                JSONObject()
                    .put("type", "array")
                    .put("items", JSONObject().put("type", "integer").put("minimum", 1).put("maximum", 7))
                    .put("description", "Days of week (1=Mon .. 7=Sun) for weekly."),
            )
            .put(
                "interval_minutes",
                JSONObject()
                    .put("type", "integer")
                    .put("minimum", ScheduledTaskScheduleCalculator.MIN_INTERVAL_MINUTES)
                    .put("maximum", ScheduledTaskScheduleCalculator.MAX_INTERVAL_MINUTES)
                    .put("description", "Fixed interval in minutes (min 5) for interval."),
            )
            .put(
                "delay_minutes",
                JSONObject()
                    .put("type", "integer")
                    .put("minimum", 1)
                    .put("maximum", 43_200)
                    .put("description", "Relative delay in minutes for once (e.g. 60 for 1 hour later)."),
            )
            .put(
                "trigger_at",
                JSONObject()
                    .put("type", "string")
                    .put("maxLength", 64)
                    .put("description", "Absolute trigger time (ISO-8601 or local yyyy-MM-dd HH:mm) for once."),
            )
            .put(
                "cron",
                JSONObject()
                    .put("type", "string")
                    .put("maxLength", 80)
                    .put("description", "Standard 5-field cron expression (min hour dom mon dow, e.g. '0 9 * * 1-5') for cron."),
            )
            .put(
                "delivery_mode",
                JSONObject()
                    .put("type", "string")
                    .put("enum", JSONArray(listOf("always", "on_change", "silent")))
                    .put("description", "Notification policy: always (briefings/reminders), on_change (monitors), or silent (archive only)."),
            )
            .put(
                "show_running_notification",
                JSONObject()
                    .put("type", "boolean")
                    .put("description", "Show foreground progress notification while running (default false)."),
            )
            .put(
                "session_mode",
                JSONObject()
                    .put("type", "string")
                    .put("enum", JSONArray(listOf("isolated", "dedicated")))
                    .put("description", "Session archival: isolated (separate archive per run, default) or dedicated (fixed thread)."),
            )
            .put(
                "enabled",
                JSONObject()
                    .put("type", "boolean")
                    .put("description", "Whether the task is enabled (default true on create; toggle on update)."),
            )
            .put(
                "allow_gui",
                JSONObject()
                    .put("type", "boolean")
                    .put("description", "Allow background third-party app GUI automation (default false for safe lock-screen runs)."),
            )
            .put(
                "timeout_seconds",
                JSONObject()
                    .put("type", "integer")
                    .put("minimum", 30)
                    .put("maximum", 1800)
                    .put("description", "Per-run wall-clock timeout in seconds (default 300)."),
            )

        return AgentToolSchema.function(
            name = TOOL_MANAGE,
            description = "Manage local Eta scheduled tasks: list, create, update, toggle, delete, or run now. Use when the user asks to automate something on a schedule, after a delay, or turn recent work into a recurring task. Clarify ambiguous timing before creating, and report the schedule, delivery mode, and next run time in plain language.",
            parameters = JSONObject()
                .put("type", "object")
                .put("properties", properties)
                .put("required", JSONArray(listOf("action"))),
        )
    }

    private fun updateMemoToolSchema(): JSONObject {
        val properties = JSONObject()
            .put(
                "content",
                JSONObject()
                    .put("type", "string")
                    .put("maxLength", 16_000)
                    .put("description", "Full text for this task's private memo (e.g. last check timestamp, cursor ID, or price baseline; empty string clears)."),
            )
        return AgentToolSchema.function(
            name = TOOL_UPDATE_MEMO,
            description = "Update this scheduled task's private memo to persist cursors, baselines, or reported summaries across runs and avoid duplicate alerts. Never store secrets or credentials.",
            parameters = JSONObject()
                .put("type", "object")
                .put("properties", properties)
                .put("required", JSONArray(listOf("content"))),
        )
    }

    private fun reportToolSchema(): JSONObject {
        val properties = JSONObject()
            .put(
                "outcome",
                JSONObject()
                    .put("type", "string")
                    .put("enum", JSONArray(listOf("deliver", "no_change")))
                    .put("description", "deliver notifies the user; no_change stays silent when nothing notable changed."),
            )
            .put(
                "summary",
                JSONObject()
                    .put("type", "string")
                    .put("maxLength", 300)
                    .put("description", "1-2 sentence concise summary for notification preview and run timeline."),
            )
        return AgentToolSchema.function(
            name = TOOL_REPORT,
            description = "Report the structured delivery outcome to the scheduler: pass outcome=\"no_change\" in on_change mode when nothing changed to stay silent, or outcome=\"deliver\" with a concise summary when notifying the user.",
            parameters = JSONObject()
                .put("type", "object")
                .put("properties", properties)
                .put("required", JSONArray(listOf("outcome", "summary"))),
        )
    }
}
