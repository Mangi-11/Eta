package io.github.mangi.eta.agent.model.catalog

import org.json.JSONArray
import org.json.JSONObject

/** 屏幕手势与节点交互工具 schema。 */
internal object AgentGestureToolCatalog {
    fun appendTo(tools: JSONArray) {
        tools
            .put(
                AgentToolSchema.function(
                    name = "tap",
                    description = "Tap coordinates (prefer tap_element when a UI node is available).",
                    parameters = JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject()
                                .put("x", JSONObject().put("type", "integer"))
                                .put("y", JSONObject().put("type", "integer"))
                                .put("coordinate_space", AgentToolSchema.coordinateSpace()),
                        )
                        .put("required", JSONArray().put("x").put("y").put("coordinate_space")),
                ),
            )
            .put(
                AgentToolSchema.function(
                    name = "tap_area",
                    description = "Tap the center of a rectangular area; ideal for large buttons, list rows, and visible text blocks.",
                    parameters = JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject()
                                .put("x1", JSONObject().put("type", "integer"))
                                .put("y1", JSONObject().put("type", "integer"))
                                .put("x2", JSONObject().put("type", "integer"))
                                .put("y2", JSONObject().put("type", "integer"))
                                .put("coordinate_space", AgentToolSchema.coordinateSpace()),
                        )
                        .put("required", JSONArray().put("x1").put("y1").put("x2").put("y2").put("coordinate_space")),
                ),
            )
            .put(
                AgentToolSchema.function(
                    name = "tap_element",
                    description = "Tap a UI node from the same recent observe_screen snapshot; re-observe if stale.",
                    parameters = JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject()
                                .put("index", JSONObject().put("type", "integer").put("description", "UI node index"))
                                .put("observation_id", JSONObject().put("type", "string").put("description", "observation_id from the same observation")),
                        )
                        .put("required", JSONArray().put("index").put("observation_id")),
                ),
            )
            .put(
                AgentToolSchema.function(
                    name = "long_press",
                    description = "Long-press coordinates (prefer long_press_element when a UI node is available).",
                    parameters = JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject()
                                .put("x", JSONObject().put("type", "integer"))
                                .put("y", JSONObject().put("type", "integer"))
                                .put(
                                    "duration_ms",
                                    JSONObject()
                                        .put("type", "integer")
                                        .put("description", "Press duration in ms, 300–3000 (default 800)"),
                                )
                                .put("coordinate_space", AgentToolSchema.coordinateSpace()),
                        )
                        .put("required", JSONArray().put("x").put("y").put("coordinate_space")),
                ),
            )
            .put(
                AgentToolSchema.function(
                    name = "long_press_element",
                    description = "Long-press a UI node from the same recent observe_screen snapshot; re-observe if stale.",
                    parameters = JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject()
                                .put("index", JSONObject().put("type", "integer").put("description", "UI node index"))
                                .put("observation_id", JSONObject().put("type", "string").put("description", "observation_id from the same observation"))
                                .put(
                                    "duration_ms",
                                    JSONObject()
                                        .put("type", "integer")
                                        .put("description", "Press duration in ms, 300–3000 (default 800)"),
                                ),
                        )
                        .put("required", JSONArray().put("index").put("observation_id")),
                ),
            )
            .put(
                AgentToolSchema.function(
                    name = "swipe",
                    description = "Drag from start to end coordinates (finger direction) for sliders, carousels, or maps; use scroll for lists.",
                    parameters = JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject()
                                .put("x1", JSONObject().put("type", "integer"))
                                .put("y1", JSONObject().put("type", "integer"))
                                .put("x2", JSONObject().put("type", "integer"))
                                .put("y2", JSONObject().put("type", "integer"))
                                .put(
                                    "duration_ms",
                                    JSONObject()
                                        .put("type", "integer")
                                        .put("description", "Swipe duration in ms, 100–2000 (default 500)"),
                                )
                                .put("coordinate_space", AgentToolSchema.coordinateSpace()),
                        )
                        .put("required", JSONArray().put("x1").put("y1").put("x2").put("y2").put("coordinate_space")),
                ),
            )
            .put(
                AgentToolSchema.function(
                    name = "scroll",
                    description = "Scroll the main list by content direction (down reveals content below, up reveals content above, left/right likewise). moved=false with at_boundary=true means the end is reached; use scroll_element when multiple lists exist.",
                    parameters = JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject()
                                .put(
                                    "direction",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("enum", JSONArray().put("up").put("down").put("left").put("right")),
                                )
                                .put(
                                    "amount",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("enum", JSONArray().put("page").put("small"))
                                        .put("description", "page (default, ~1 screen) or small (nudge item into view)."),
                                ),
                        )
                        .put("required", JSONArray().put("direction")),
                ),
            )
            .put(
                AgentToolSchema.function(
                    name = "scroll_element",
                    description = "Scroll a scrollable UI node by content direction (down reveals content below, up reveals content above) from the same recent observe_screen snapshot; re-observe if stale.",
                    parameters = JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject()
                                .put("index", JSONObject().put("type", "integer").put("description", "Scrollable UI node index"))
                                .put("observation_id", JSONObject().put("type", "string").put("description", "observation_id from the same observation"))
                                .put(
                                    "direction",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("enum", JSONArray().put("up").put("down").put("left").put("right"))
                                        .put("description", "Content direction: down reveals below, up reveals above."),
                                )
                                .put(
                                    "amount",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("enum", JSONArray().put("page").put("small"))
                                        .put("description", "page (default, ~1 screen) or small (nudge item into view)."),
                                ),
                        )
                        .put("required", JSONArray().put("index").put("observation_id").put("direction")),
                ),
            )
    }
}
