package io.github.mangi.eta.agent.model.catalog

import org.json.JSONArray
import org.json.JSONObject

internal object AgentBrowserToolCatalog {
    fun appendTo(tools: JSONArray) {
        tools.put(
            AgentToolSchema.function(
                name = "browser_use",
                description = "操作 Eta 共享的内置 Agent 浏览器，不会切换到外部浏览器。默认使用桌面视口（1280×800）；一次调用只执行一个 action；通常先 navigate，再用 snapshot 获取紧凑交互语义树与短 ref（e1/f1:e1）进行 click/fill/select_option/set_checked，或用 get_readable 提取正文；遇到复杂视觉界面可调用 screenshot(annotate=true) 叠加编号标注，需要手机端排版时可用 set_viewport_mode(mode=\"mobile\") 切换。需要把 URI 显式交给外部应用时使用 open_uri。",
                parameters = JSONObject()
                    .put("type", "object")
                    .put(
                        "properties",
                        JSONObject()
                            .put(
                                "action",
                                JSONObject()
                                    .put("type", "string")
                                    .put("description", "本次唯一执行的浏览器动作。")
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
                                    .put("description", "navigate 要访问的 URL。"),
                            )
                            .put(
                                "ref",
                                JSONObject()
                                    .put("type", "string")
                                    .put("description", "snapshot 返回的短元素引用（如 e1 或跨帧 f1:e1），优先于 CSS selector 使用。"),
                            )
                            .put(
                                "snapshot_id",
                                JSONObject()
                                    .put("type", "string")
                                    .put("description", "与 ref 配套的 snapshot_id，用于校验页面未过期。"),
                            )
                            .put(
                                "selector",
                                JSONObject()
                                    .put("type", "string")
                                    .put("description", "click、fill、type、select_option、set_checked、get_text、find_elements 或 wait_for 使用的 CSS selector。"),
                            )
                            .put(
                                "scope",
                                JSONObject()
                                    .put("type", "string")
                                    .put("enum", JSONArray().put("viewport").put("document"))
                                    .put("description", "snapshot 扫描范围：viewport（默认，优先当前视口）或 document。"),
                            )
                            .put(
                                "filter_role",
                                JSONObject()
                                    .put("type", "string")
                                    .put("description", "snapshot 按语义角色过滤（如 button、link、textbox）。"),
                            )
                            .put(
                                "filter_text",
                                JSONObject()
                                    .put("type", "string")
                                    .put("description", "snapshot 按可见名称或文本关键字过滤。"),
                            )
                            .put(
                                "limit",
                                JSONObject()
                                    .put("type", "integer")
                                    .put("description", "snapshot 最多返回的元素条数（默认 90，最高 150）。"),
                            )
                            .put(
                                "text",
                                JSONObject()
                                    .put("type", "string")
                                    .put("description", "fill/type 要输入的文本、wait_for 等待的文本，或 handle_dialog 回复 prompt 的文本。只会发送给工具，不会显示在运行摘要中。"),
                            )
                            .put(
                                "submit",
                                JSONObject()
                                    .put("type", "boolean")
                                    .put("description", "fill 或 type 输入后是否提交所在表单，默认 false。"),
                            )
                            .put(
                                "append",
                                JSONObject()
                                    .put("type", "boolean")
                                    .put("description", "type 时是否追加到现有值之后而非覆盖，默认 false。"),
                            )
                            .put(
                                "click_type",
                                JSONObject()
                                    .put("type", "string")
                                    .put("enum", JSONArray().put("single").put("double").put("long"))
                                    .put("description", "click 类型：single（默认）、double 或 long。"),
                            )
                            .put(
                                "safe_visual",
                                JSONObject()
                                    .put("type", "boolean")
                                    .put("description", "使用坐标 click 时是否先探测落点及周边可交互元素，避免点空，默认 false。"),
                            )
                            .put(
                                "coordinate_x",
                                JSONObject()
                                    .put("type", "integer")
                                    .put("description", "click、fill 或 type 的视口 X 坐标，和 coordinate_y 一起使用。"),
                            )
                            .put(
                                "coordinate_y",
                                JSONObject()
                                    .put("type", "integer")
                                    .put("description", "click、fill 或 type 的视口 Y 坐标，和 coordinate_x 一起使用。"),
                            )
                            .put(
                                "value",
                                JSONObject()
                                    .put("type", "string")
                                    .put("description", "select_option 按 option value 选择。"),
                            )
                            .put(
                                "label",
                                JSONObject()
                                    .put("type", "string")
                                    .put("description", "select_option 按可见选项文案选择。"),
                            )
                            .put(
                                "index",
                                JSONObject()
                                    .put("type", "integer")
                                    .put("description", "select_option 按 0 起始索引选择。"),
                            )
                            .put(
                                "checked",
                                JSONObject()
                                    .put("type", "boolean")
                                    .put("description", "set_checked 的目标勾选状态。"),
                            )
                            .put(
                                "key",
                                JSONObject()
                                    .put("type", "string")
                                    .put("description", "press_key 按键名（如 Enter、Tab、Escape、Backspace、ArrowDown）。"),
                            )
                            .put(
                                "amount",
                                JSONObject()
                                    .put("type", "integer")
                                    .put("description", "scroll 的滚动像素量。"),
                            )
                            .put(
                                "direction",
                                JSONObject()
                                    .put("type", "string")
                                    .put("enum", JSONArray().put("up").put("down").put("left").put("right"))
                                    .put("description", "scroll（up/down）或 swipe（up/down/left/right）的方向。"),
                            )
                            .put(
                                "start_x",
                                JSONObject()
                                    .put("type", "number")
                                    .put("description", "swipe 起点 X（0..1 归一化或像素）。"),
                            )
                            .put(
                                "start_y",
                                JSONObject()
                                    .put("type", "number")
                                    .put("description", "swipe 起点 Y（0..1 归一化或像素）。"),
                            )
                            .put(
                                "end_x",
                                JSONObject()
                                    .put("type", "number")
                                    .put("description", "swipe 终点 X（0..1 归一化或像素）。"),
                            )
                            .put(
                                "end_y",
                                JSONObject()
                                    .put("type", "number")
                                    .put("description", "swipe 终点 Y（0..1 归一化或像素）。"),
                            )
                            .put(
                                "duration_ms",
                                JSONObject()
                                    .put("type", "integer")
                                    .put("description", "swipe 滑动持续毫秒数，默认 340。"),
                            )
                            .put(
                                "offset",
                                JSONObject()
                                    .put("type", "integer")
                                    .put("description", "snapshot、get_readable 或 get_text 的起始偏移，默认 0。"),
                            )
                            .put(
                                "max_chars",
                                JSONObject()
                                    .put("type", "integer")
                                    .put("description", "get_readable 或 get_text 最多返回的文本字符数。"),
                            )
                            .put(
                                "read_image",
                                JSONObject()
                                    .put("type", "boolean")
                                    .put("description", "screenshot 时是否把截图附给模型直接查看，默认 true。"),
                            )
                            .put(
                                "annotate",
                                JSONObject()
                                    .put("type", "boolean")
                                    .put("description", "screenshot 时是否在截图副本上叠绘可交互元素编号徽章（Set-of-Marks），默认 false。"),
                            )
                            .put(
                                "crop_x",
                                JSONObject()
                                    .put("type", "number")
                                    .put("description", "screenshot 局部裁剪起点 X（0..1 归一化或像素）。"),
                            )
                            .put(
                                "crop_y",
                                JSONObject()
                                    .put("type", "number")
                                    .put("description", "screenshot 局部裁剪起点 Y（0..1 归一化或像素）。"),
                            )
                            .put(
                                "crop_width",
                                JSONObject()
                                    .put("type", "number")
                                    .put("description", "screenshot 局部裁剪宽度（0..1 归一化或像素）。"),
                            )
                            .put(
                                "crop_height",
                                JSONObject()
                                    .put("type", "number")
                                    .put("description", "screenshot 局部裁剪高度（0..1 归一化或像素）。"),
                            )
                            .put(
                                "role",
                                JSONObject()
                                    .put("type", "string")
                                    .put("description", "wait_for 等待的目标元素语义角色。"),
                            )
                            .put(
                                "name",
                                JSONObject()
                                    .put("type", "string")
                                    .put("description", "wait_for 等待的目标元素名称关键字。"),
                            )
                            .put(
                                "url_contains",
                                JSONObject()
                                    .put("type", "string")
                                    .put("description", "wait_for 等待当前页面 URL 包含的子串。"),
                            )
                            .put(
                                "state",
                                JSONObject()
                                    .put("type", "string")
                                    .put("enum", JSONArray().put("visible").put("hidden").put("enabled").put("present").put("absent"))
                                    .put("description", "wait_for 期望条件状态，默认 visible。"),
                            )
                            .put(
                                "stable_ms",
                                JSONObject()
                                    .put("type", "integer")
                                    .put("description", "wait_for 条件连续保持满足的防抖毫秒数，默认 0。"),
                            )
                            .put(
                                "accept",
                                JSONObject()
                                    .put("type", "boolean")
                                    .put("description", "handle_dialog 时确认（true）或取消（false）网页弹窗。"),
                            )
                            .put(
                                "mode",
                                JSONObject()
                                    .put("type", "string")
                                    .put("enum", JSONArray().put("mobile").put("desktop"))
                                    .put("description", "set_viewport_mode 目标视口模式：desktop（默认）或 mobile。"),
                            )
                            .put(
                                "timeout_ms",
                                JSONObject()
                                    .put("type", "integer")
                                    .put("description", "navigate、wait_for 或 wait_for_selector 的超时毫秒数。"),
                            ),
                    )
                    .put("required", JSONArray().put("action")),
            ),
        )
    }
}
