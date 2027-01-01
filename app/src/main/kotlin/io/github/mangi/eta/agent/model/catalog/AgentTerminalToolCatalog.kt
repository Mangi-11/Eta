package io.github.mangi.eta.agent.model.catalog

import org.json.JSONArray
import org.json.JSONObject

internal object AgentTerminalToolCatalog {
    val names = setOf("terminal", "terminal_job", "terminal_daemon")

    fun appendTo(tools: JSONArray) {
        tools.put(
            AgentToolSchema.function(
                name = "terminal",
                description = "Execute a shell command. Pass command directly; default environment, identity, and cwd are in <environment>. " +
                    "To keep shell state (cd/env), call action=open, run with session_id, then action=close. " +
                    "Single commands exit when done (do not background with &); use terminal_job for async commands and terminal_daemon for persistent services. " +
                    "Prefer file tools for reading and editing known files.",
                parameters = parameters(
                    commandProperties()
                        .put("action", action("exec", "open", "close", "check_root")
                            .put("description", "exec (default); open persistent shell; close session; check_root probes/updates Root grant (no command needed, may prompt user)."))
                        .put("session_id", text("Session ID from action=open; inherits its cwd, environment, and identity.")),
                ),
            ),
        )
        tools.put(
            AgentToolSchema.function(
                name = "terminal_job",
                description = "Run a background command that outlives the current reply. start returns job_id immediately and notifies on completion. " +
                    "Actions: start, list, read (status & log tail; full log at output_path), wait, stop. Uses a fresh shell independent of terminal sessions.",
                parameters = parameters(
                    executionProperties()
                        .put("action", action("start", "list", "read", "wait", "stop"))
                        .put("command", text("Full shell command for start."))
                        .put("description", text("Optional short task label for listing and notification."))
                        .put("timeout_ms", integer("Runtime cap in ms for start (default 600000; 0 for no timeout)."))
                        .put("job_id", text("Job ID from start/list for read, wait, stop."))
                        .put("active_only", bool("For list: return only running jobs (default true)."))
                        .put("max_bytes", integer("For read: log tail bytes (default 16000, max 65536; full log in output_path)."))
                        .put("wait_ms", integer("For wait: max wait ms (default 30000, max 60000; timeout does not stop job).")),
                    "action",
                ),
            ),
        )
        tools.put(
            AgentToolSchema.function(
                name = "terminal_daemon",
                description = "Manage persistent background services across runs (e.g. web servers). Actions: start (returns task_id), list, logs, stop.",
                parameters = parameters(
                    executionProperties()
                        .put("action", action("start", "list", "logs", "stop"))
                        .put("command", text("Shell command for start."))
                        .put("task_id", text("Task ID from start/list for logs, stop.")),
                    "action",
                ),
            ),
        )
    }

    private fun executionProperties(): JSONObject = JSONObject()
        .put("environment", text("Execution environment (default android; pass linux for dev/scripts/packages/Linux paths).")
            .put("enum", JSONArray(listOf("android", "linux"))))
        .put("identity", text("Optional host identity (android defaults to root if granted, else user; linux fake-root has no host privileges).")
            .put("enum", JSONArray(listOf("user", "root"))))
        .put("cwd", text("Optional working directory (default environment workspace)."))

    private fun commandProperties(): JSONObject = executionProperties()
        .put("command", text("Shell command to execute."))
        .put("timeout_ms", integer("Timeout in ms (default 30000, max 180000)."))
        .put("merge_stderr", bool("Merge stderr into stdout (default false)."))

    private fun parameters(properties: JSONObject, vararg required: String): JSONObject = JSONObject()
        .put("type", "object")
        .put("properties", properties)
        .put("required", JSONArray(required.toList()))
        .put("additionalProperties", false)

    private fun action(vararg values: String): JSONObject = text("Action to perform.")
        .put("enum", JSONArray(values.toList()))

    private fun text(description: String) = JSONObject().put("type", "string").put("description", description)
    private fun bool(description: String) = JSONObject().put("type", "boolean").put("description", description)
    private fun integer(description: String) = JSONObject().put("type", "integer").put("description", description)
}
