package io.github.mangi.eta.agent.model.catalog

import org.json.JSONArray
import org.json.JSONObject

/**
 * 透明个人心智书房（`FOCUS.md` / `RAPPORT.md` / `MEMORY.md` / `briefs/`）的模型工具 Schema。
 *
 * - 常规会话暴露完整 4 个工具（`mind_read`、`mind_update`、`mind_write_brief`、`mind_forget`）；
 * - 角色扮演会话（`writable = false`）仅暴露只读 `mind_read`，防止虚构剧情污染现实心智卷宗与研究简报。
 */
internal object AgentMindToolCatalog {
    const val READ = "mind_read"
    const val UPDATE = "mind_update"
    const val WRITE_BRIEF = "mind_write_brief"
    const val FORGET = "mind_forget"

    val names: Set<String> = setOf(READ, UPDATE, WRITE_BRIEF, FORGET)
    val writeNames: Set<String> = setOf(UPDATE, WRITE_BRIEF, FORGET)

    fun appendTo(tools: JSONArray, writable: Boolean = true) {
        tools.put(readSchema())
        if (!writable) return
        tools.put(updateSchema())
        tools.put(writeBriefSchema())
        tools.put(forgetSchema())
    }

    private fun readSchema(): JSONObject =
        AgentToolSchema.function(
            name = READ,
            description = "Read personal mind documents and research briefs. volume supports focus (FOCUS.md: ongoing items, recent updates, ideas), rapport (RAPPORT.md: interruption preferences, tone, habits), memory (MEMORY.md), briefs (list briefs or read one by slug), and all (overview of all three). Helpful for open-ended topics or continuing recent threads.",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "volume",
                            JSONObject()
                                .put("type", "string")
                                .put("enum", JSONArray(listOf("focus", "rapport", "memory", "briefs", "all")))
                                .put("description", "Target volume (default focus). With briefs, omit slug to list or pass slug to read one brief."),
                        )
                        .put(
                            "slug",
                            JSONObject()
                                .put("type", "string")
                                .put("maxLength", 64)
                                .put("description", "Brief slug without .md suffix (e.g. 'tokyo-flight-check')."),
                        )
                        .put(
                            "query",
                            JSONObject()
                                .put("type", "string")
                                .put("maxLength", 300)
                                .put("description", "Optional case-insensitive keyword filter."),
                        )
                        .put(
                            "max_chars",
                            JSONObject()
                                .put("type", "integer")
                                .put("minimum", 1_000)
                                .put("maximum", 32_000)
                                .put("description", "Max characters to return (default 12000)."),
                        ),
                ),
        )

    private fun updateSchema(): JSONObject =
        AgentToolSchema.function(
            name = UPDATE,
            description = "Update structured entries in FOCUS.md, RAPPORT.md, or MEMORY.md. Call when the user asks to keep an eye on something, drop a tracked item, adjust communication/reporting preferences, or when an item's status changes. Never store passwords, keys, or OTPs.",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "volume",
                            JSONObject()
                                .put("type", "string")
                                .put("enum", JSONArray(listOf("focus", "rapport", "memory")))
                                .put("description", "Target volume: focus, rapport, or memory."),
                        )
                        .put(
                            "action",
                            JSONObject()
                                .put("type", "string")
                                .put("enum", JSONArray(listOf("upsert", "add", "replace", "remove")))
                                .put("description", "upsert/add inserts or evolves an entry in a section; replace updates by old_text or line range; remove deletes a matching entry or line range."),
                        )
                        .put(
                            "section",
                            JSONObject()
                                .put("type", "string")
                                .put("maxLength", 80)
                                .put("description", "Level-2 section heading (e.g. '正在跟进', '近期动态', '待办想法' in FOCUS.md, or '打扰时机', '回复风格' in RAPPORT.md)."),
                        )
                        .put(
                            "content",
                            JSONObject()
                                .put("type", "string")
                                .put("maxLength", 2_000)
                                .put("description", "Single Markdown entry text without leading '- ' (optional for remove)."),
                        )
                        .put(
                            "old_text",
                            JSONObject()
                                .put("type", "string")
                                .put("maxLength", 2_000)
                                .put("description", "Match keyword for in-place upsert, or existing entry text to target in replace/remove."),
                        )
                        .put(
                            "start_line",
                            JSONObject()
                                .put("type", "integer")
                                .put("minimum", 1)
                                .put("description", "Optional 1-based start line for exact line-range replace/remove."),
                        )
                        .put(
                            "end_line",
                            JSONObject()
                                .put("type", "integer")
                                .put("minimum", 1)
                                .put("description", "Optional 1-based end line (defaults to start_line)."),
                        )
                        .put(
                            "expected_revision",
                            JSONObject()
                                .put("type", "string")
                                .put("minLength", 64)
                                .put("maxLength", 64)
                                .put("description", "Optional 64-char SHA-256 optimistic-lock revision."),
                        ),
                )
                .put("required", JSONArray(listOf("volume", "action"))),
        )

    private fun writeBriefSchema(): JSONObject =
        AgentToolSchema.function(
            name = WRITE_BRIEF,
            description = "Save multi-source research, comparisons, or deep findings as a standalone brief (briefs/<slug>.md) to keep main mind files concise.",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "slug",
                            JSONObject()
                                .put("type", "string")
                                .put("maxLength", 64)
                                .put("description", "Brief slug matching [a-z0-9][a-z0-9_-]{0,63} without .md."),
                        )
                        .put(
                            "title",
                            JSONObject()
                                .put("type", "string")
                                .put("maxLength", 120)
                                .put("description", "Concise brief title."),
                        )
                        .put(
                            "content",
                            JSONObject()
                                .put("type", "string")
                                .put("maxLength", 48_000)
                                .put("description", "Full GFM Markdown body: lead with takeaways and distinguish verified local facts from external links."),
                        )
                        .put(
                            "topic_key",
                            JSONObject()
                                .put("type", "string")
                                .put("maxLength", 128)
                                .put("description", "Optional topic key for retrieval and lifecycle archival."),
                        )
                        .put(
                            "export_to_workspace",
                            JSONObject()
                                .put("type", "boolean")
                                .put("description", "Also copy to workspace briefs/ directory (default false)."),
                        ),
                )
                .put("required", JSONArray(listOf("slug", "title", "content"))),
        )

    private fun forgetSchema(): JSONObject =
        AgentToolSchema.function(
            name = FORGET,
            description = "Cascadingly forget a topic or fact: removes matching entries from MEMORY.md and FOCUS.md, deletes linked briefs, dismisses unread proactive notes, and writes a 30-day hashed suppression tombstone.",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "query",
                            JSONObject()
                                .put("type", "string")
                                .put("maxLength", 300)
                                .put("description", "Keyword or entry snippet to forget."),
                        )
                        .put(
                            "topic_key",
                            JSONObject()
                                .put("type", "string")
                                .put("maxLength", 128)
                                .put("description", "Optional topic key."),
                        )
                        .put(
                            "brief_slug",
                            JSONObject()
                                .put("type", "string")
                                .put("maxLength", 64)
                                .put("description", "Optional linked brief slug."),
                        )
                        .put(
                            "clean_rapport",
                            JSONObject()
                                .put("type", "boolean")
                                .put("description", "Also remove matching entries from RAPPORT.md (default false)."),
                        ),
                )
                .put("required", JSONArray(listOf("query"))),
        )
}
