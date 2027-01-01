package io.github.mangi.eta.agent.model.catalog

import org.json.JSONArray
import org.json.JSONObject

internal object AgentBrowserToolCatalog {
    fun appendTo(tools: JSONArray) {
        tools.put(
            AgentToolSchema.function(
                name = "browser_use",
                description = "Control Eta's built-in shared agent browser without leaving the app. Defaults to desktop viewport (1280x800); executes one action per call. Typically navigate first, then use snapshot for compact interactive refs (e1 / f1:e1) with click/fill/select_option/set_checked, or get_readable for page prose. Use screenshot(annotate=true) for complex visual layouts and set_viewport_mode(mode=\"mobile\") when mobile layout is needed. Use open_uri to hand a URI off to an external app.",
                parameters = JSONObject()
                    .put("type", "object")
                    .put(
                        "properties",
                        JSONObject()
                            .put(
                                "action",
                                JSONObject()
                                    .put("type", "string")
                                    .put("description", "Browser action to execute.")
                                    .put(
                                        "enum",
                                        JSONArray()
                                            .put("navigate")
                                            .put("snapshot")
                                            .put("get_readable")
                                            .put("get_text")
                                            .put("find_elements")
                                            .put("click")
                                            .put("fill")
                                            .put("type")
                                            .put("select_option")
                                            .put("set_checked")
                                            .put("press_key")
                                            .put("scroll")
                                            .put("swipe")
                                            .put("screenshot")
                                            .put("get_page_info")
                                            .put("go_back")
                                            .put("go_forward")
                                            .put("reload")
                                            .put("wait_for")
                                            .put("wait_for_selector")
                                            .put("handle_dialog")
                                            .put("set_viewport_mode"),
                                    ),
                            )
                            .put(
                                "url",
                                JSONObject()
                                    .put("type", "string")
                                    .put("description", "Target URL for navigate."),
                            )
                            .put(
                                "ref",
                                JSONObject()
                                    .put("type", "string")
                                    .put("description", "Short element ref from snapshot (e.g. e1 or cross-frame f1:e1); prefer over CSS selector."),
                            )
                            .put(
                                "snapshot_id",
                                JSONObject()
                                    .put("type", "string")
                                    .put("description", "Paired snapshot_id for ref staleness validation."),
                            )
                            .put(
                                "selector",
                                JSONObject()
                                    .put("type", "string")
                                    .put("description", "CSS selector for click, fill, type, select_option, set_checked, get_text, find_elements, or wait_for."),
                            )
                            .put(
                                "scope",
                                JSONObject()
                                    .put("type", "string")
                                    .put("enum", JSONArray().put("viewport").put("document"))
                                    .put("description", "snapshot scan scope: viewport (default) or document."),
                            )
                            .put(
                                "filter_role",
                                JSONObject()
                                    .put("type", "string")
                                    .put("description", "Filter snapshot elements by ARIA role (e.g. button, link, textbox)."),
                            )
                            .put(
                                "filter_text",
                                JSONObject()
                                    .put("type", "string")
                                    .put("description", "Filter snapshot elements by visible name or text."),
                            )
                            .put(
                                "limit",
                                JSONObject()
                                    .put("type", "integer")
                                    .put("description", "Max elements returned by snapshot (default 90, max 150)."),
                            )
                            .put(
                                "text",
                                JSONObject()
                                    .put("type", "string")
                                    .put("description", "Text to enter (fill/type), wait for (wait_for), or reply to a prompt (handle_dialog). Sent only to the tool, hidden from trace summaries."),
                            )
                            .put(
                                "submit",
                                JSONObject()
                                    .put("type", "boolean")
                                    .put("description", "Submit the enclosing form after fill or type (default false)."),
                            )
                            .put(
                                "append",
                                JSONObject()
                                    .put("type", "boolean")
                                    .put("description", "Append to existing input value instead of replacing during type (default false)."),
                            )
                            .put(
                                "click_type",
                                JSONObject()
                                    .put("type", "string")
                                    .put("enum", JSONArray().put("single").put("double").put("long"))
                                    .put("description", "Click kind: single (default), double, or long."),
                            )
                            .put(
                                "safe_visual",
                                JSONObject()
                                    .put("type", "boolean")
                                    .put("description", "Probe nearby interactive elements before coordinate click to avoid misses (default false)."),
                            )
                            .put(
                                "coordinate_x",
                                JSONObject()
                                    .put("type", "integer")
                                    .put("description", "Viewport X coordinate for click, fill, or type (paired with coordinate_y)."),
                            )
                            .put(
                                "coordinate_y",
                                JSONObject()
                                    .put("type", "integer")
                                    .put("description", "Viewport Y coordinate for click, fill, or type (paired with coordinate_x)."),
                            )
                            .put(
                                "value",
                                JSONObject()
                                    .put("type", "string")
                                    .put("description", "Option value for select_option."),
                            )
                            .put(
                                "label",
                                JSONObject()
                                    .put("type", "string")
                                    .put("description", "Visible option label for select_option."),
                            )
                            .put(
                                "index",
                                JSONObject()
                                    .put("type", "integer")
                                    .put("description", "0-based option index for select_option."),
                            )
                            .put(
                                "checked",
                                JSONObject()
                                    .put("type", "boolean")
                                    .put("description", "Target checked state for set_checked."),
                            )
                            .put(
                                "key",
                                JSONObject()
                                    .put("type", "string")
                                    .put("description", "Key name for press_key (e.g. Enter, Tab, Escape, Backspace, ArrowDown)."),
                            )
                            .put(
                                "amount",
                                JSONObject()
                                    .put("type", "integer")
                                    .put("description", "Scroll distance in pixels for scroll."),
                            )
                            .put(
                                "direction",
                                JSONObject()
                                    .put("type", "string")
                                    .put("enum", JSONArray().put("up").put("down").put("left").put("right"))
                                    .put("description", "Direction for scroll (up/down) or swipe (up/down/left/right)."),
                            )
                            .put(
                                "start_x",
                                JSONObject()
                                    .put("type", "number")
                                    .put("description", "Swipe start X (0..1 normalized or pixels)."),
                            )
                            .put(
                                "start_y",
                                JSONObject()
                                    .put("type", "number")
                                    .put("description", "Swipe start Y (0..1 normalized or pixels)."),
                            )
                            .put(
                                "end_x",
                                JSONObject()
                                    .put("type", "number")
                                    .put("description", "Swipe end X (0..1 normalized or pixels)."),
                            )
                            .put(
                                "end_y",
                                JSONObject()
                                    .put("type", "number")
                                    .put("description", "Swipe end Y (0..1 normalized or pixels)."),
                            )
                            .put(
                                "duration_ms",
                                JSONObject()
                                    .put("type", "integer")
                                    .put("description", "Swipe duration in ms (default 340)."),
                            )
                            .put(
                                "offset",
                                JSONObject()
                                    .put("type", "integer")
                                    .put("description", "Starting offset for snapshot, get_readable, or get_text (default 0)."),
                            )
                            .put(
                                "max_chars",
                                JSONObject()
                                    .put("type", "integer")
                                    .put("description", "Max text characters returned by get_readable or get_text."),
                            )
                            .put(
                                "read_image",
                                JSONObject()
                                    .put("type", "boolean")
                                    .put("description", "Attach the screenshot image for visual inspection (default true)."),
                            )
                            .put(
                                "annotate",
                                JSONObject()
                                    .put("type", "boolean")
                                    .put("description", "Overlay numbered Set-of-Marks badges on interactive elements in screenshot (default false)."),
                            )
                            .put(
                                "crop_x",
                                JSONObject()
                                    .put("type", "number")
                                    .put("description", "Screenshot crop origin X (0..1 normalized or pixels)."),
                            )
                            .put(
                                "crop_y",
                                JSONObject()
                                    .put("type", "number")
                                    .put("description", "Screenshot crop origin Y (0..1 normalized or pixels)."),
                            )
                            .put(
                                "crop_width",
                                JSONObject()
                                    .put("type", "number")
                                    .put("description", "Screenshot crop width (0..1 normalized or pixels)."),
                            )
                            .put(
                                "crop_height",
                                JSONObject()
                                    .put("type", "number")
                                    .put("description", "Screenshot crop height (0..1 normalized or pixels)."),
                            )
                            .put(
                                "role",
                                JSONObject()
                                    .put("type", "string")
                                    .put("description", "Target element ARIA role for wait_for."),
                            )
                            .put(
                                "name",
                                JSONObject()
                                    .put("type", "string")
                                    .put("description", "Target element accessible name keyword for wait_for."),
                            )
                            .put(
                                "url_contains",
                                JSONObject()
                                    .put("type", "string")
                                    .put("description", "URL substring to wait for in wait_for."),
                            )
                            .put(
                                "state",
                                JSONObject()
                                    .put("type", "string")
                                    .put("enum", JSONArray().put("visible").put("hidden").put("enabled").put("present").put("absent"))
                                    .put("description", "Expected condition state for wait_for (default visible)."),
                            )
                            .put(
                                "stable_ms",
                                JSONObject()
                                    .put("type", "integer")
                                    .put("description", "Debounce duration in ms that the wait_for condition must stay satisfied (default 0)."),
                            )
                            .put(
                                "accept",
                                JSONObject()
                                    .put("type", "boolean")
                                    .put("description", "Accept (true) or dismiss (false) the web dialog in handle_dialog."),
                            )
                            .put(
                                "mode",
                                JSONObject()
                                    .put("type", "string")
                                    .put("enum", JSONArray().put("mobile").put("desktop"))
                                    .put("description", "Target viewport mode for set_viewport_mode: desktop (default) or mobile."),
                            )
                            .put(
                                "timeout_ms",
                                JSONObject()
                                    .put("type", "integer")
                                    .put("description", "Timeout in ms for navigate, wait_for, or wait_for_selector."),
                            ),
                    )
                    .put("required", JSONArray().put("action")),
            ),
        )
    }
}
