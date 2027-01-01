package io.github.mangi.eta.agent.model.catalog

import org.json.JSONArray
import org.json.JSONObject

/** 文本输入、等待与系统操作工具 schema。 */
internal object AgentTextSystemToolCatalog {
    fun appendTo(tools: JSONArray) {
        tools
            .put(
                AgentToolSchema.function(
                    name = "type_text",
                    description = "Write text into an input field with readback verification (pass CJK, emoji, and long text directly without clipboard). mode=replace replaces all text (default; empty string clears), append inserts at cursor. Omit index when focused, or pass an editable node's index+observation_id. submit=true presses IME enter; if submitted=false, tap the send button instead of retyping.",
                    parameters = JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject()
                                .put("text", JSONObject().put("type", "string").put("maxLength", 4_000))
                                .put(
                                    "mode",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("enum", JSONArray().put("replace").put("append"))
                                        .put("description", "replace (default) or append at cursor."),
                                )
                                .put(
                                    "index",
                                    JSONObject()
                                        .put("type", "integer")
                                        .put("description", "Optional editable node index (replace only; requires observation_id from the same observation)."),
                                )
                                .put(
                                    "observation_id",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("description", "Required when index is set; from the same recent observation."),
                                )
                                .put(
                                    "submit",
                                    JSONObject()
                                        .put("type", "boolean")
                                        .put("description", "Press IME enter after writing (default false)."),
                                ),
                        )
                        .put("required", JSONArray().put("text")),
                ),
            )
            .put(
                AgentToolSchema.function(
                    name = "set_clipboard",
                    description = "Write text to the system clipboard for user pasting or cross-app copy; use type_text directly for typing into fields.",
                    parameters = JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject()
                                .put(
                                    "text",
                                    JSONObject().put("type", "string").put("maxLength", 20_000),
                                ),
                        )
                        .put("required", JSONArray().put("text")),
                ),
            )
            .put(
                AgentToolSchema.function(
                    name = "get_clipboard",
                    description = "Read text from the system clipboard (may fail under Android background restrictions).",
                    parameters = JSONObject()
                        .put("type", "object")
                        .put("properties", JSONObject()),
                ),
            )
            .put(
                AgentToolSchema.function(
                    name = "press_key",
                    description = "Press a system key or global action. BACK/HOME/RECENTS/NOTIFICATIONS/QUICK_SETTINGS use accessibility actions; ENTER uses IME enter.",
                    parameters = JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject()
                                .put(
                                    "button",
                                    JSONObject()
                                        .put("type", "string")
                                        .put(
                                            "enum",
                                            JSONArray()
                                                .put("BACK")
                                                .put("HOME")
                                                .put("ENTER")
                                                .put("RECENTS")
                                                .put("PASTE")
                                                .put("NOTIFICATIONS")
                                                .put("QUICK_SETTINGS"),
                                        ),
                                ),
                        )
                        .put("required", JSONArray().put("button")),
                ),
            )
            .put(
                AgentToolSchema.function(
                    name = "wait",
                    description = "Wait briefly and return a fresh UI snapshot in after; prefer wait_for_text or wait_for_package when waiting for a specific state.",
                    parameters = JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject()
                                .put(
                                    "duration_ms",
                                    JSONObject()
                                        .put("type", "integer")
                                        .put("description", "Duration in ms, 100–30000 (default 1000)."),
                                ),
                        ),
                ),
            )
            .put(
                AgentToolSchema.function(
                    name = "wait_for_text",
                    description = "Wait until matching text or content-desc appears on screen; returns fresh UI nodes and observation_id in after.",
                    parameters = JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject()
                                .put("text", JSONObject().put("type", "string"))
                                .put(
                                    "timeout_ms",
                                    JSONObject()
                                        .put("type", "integer")
                                        .put("description", "Max wait in ms, 500–60000 (default 10000)."),
                                )
                                .put(
                                    "include_desc",
                                    JSONObject()
                                        .put("type", "boolean")
                                        .put("description", "Also match content-desc (default true)."),
                                )
                                .put(
                                    "match",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("enum", JSONArray().put("contains").put("exact").put("prefix").put("regex"))
                                        .put("description", "Match mode (default contains)."),
                                ),
                        )
                        .put("required", JSONArray().put("text")),
                ),
            )
            .put(
                AgentToolSchema.function(
                    name = "wait_for_package",
                    description = "Wait until a specified Android package enters the foreground; returns fresh UI nodes and observation_id in after.",
                    parameters = JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject()
                                .put("package_name", JSONObject().put("type", "string"))
                                .put(
                                    "timeout_ms",
                                    JSONObject()
                                        .put("type", "integer")
                                        .put("description", "Max wait in ms, 500–60000 (default 10000)."),
                                ),
                        )
                        .put("required", JSONArray().put("package_name")),
                ),
            )
            .put(
                AgentToolSchema.function(
                    name = "open_system_panel",
                    description = "Open the notification shade or quick settings panel.",
                    parameters = JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject()
                                .put(
                                    "panel",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("enum", JSONArray().put("notifications").put("quick_settings")),
                                ),
                        )
                        .put("required", JSONArray().put("panel")),
                ),
            )
    }
}
