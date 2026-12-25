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
            description = "读取主动智能与记忆文档及探索笔记。volume 支持 focus（FOCUS.md：正在跟进、近期动态、待办想法）、" +
                "rapport（RAPPORT.md：打扰时机、回复风格、偏好记录）、memory（MEMORY.md：长期记忆）、" +
                "briefs（探索笔记目录或按 slug 读取单篇全文）与 all（三份概览）。" +
                "面对开放话题、模糊近况或延续近期事项时可先读取 focus 或 briefs 了解上下文。",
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
                                .put("description", "目标卷宗，默认 focus；传 briefs 且不带 slug 时返回简报列表，带 slug 时读取对应简报全文。"),
                        )
                        .put(
                            "slug",
                            JSONObject()
                                .put("type", "string")
                                .put("maxLength", 64)
                                .put("description", "要读取的研究简报标识（不含 .md 后缀，如 'tokyo-flight-check'）。"),
                        )
                        .put(
                            "query",
                            JSONObject()
                                .put("type", "string")
                                .put("maxLength", 300)
                                .put("description", "可选的关键词过滤（不区分大小写）。"),
                        )
                        .put(
                            "max_chars",
                            JSONObject()
                                .put("type", "integer")
                                .put("minimum", 1_000)
                                .put("maximum", 32_000)
                                .put("description", "最大返回字符数，默认 12000。"),
                        ),
                ),
        )

    private fun updateSchema(): JSONObject =
        AgentToolSchema.function(
            name = UPDATE,
            description = "结构化更新记忆与关注中的 FOCUS.md（正在跟进 / 近期动态 / 待办想法）、RAPPORT.md（打扰时机 / 回复风格 / 偏好记录）或 MEMORY.md 章节条目。" +
                "当用户明确表示“帮我留意某事”“这事不用再盯了”“以后汇报更精炼/附源码依据”或事项状态演进时调用；禁止保存密码、密钥或一次性验证码。",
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
                                .put("description", "要更新的目标卷宗：focus、rapport 或 memory。"),
                        )
                        .put(
                            "action",
                            JSONObject()
                                .put("type", "string")
                                .put("enum", JSONArray(listOf("upsert", "add", "replace", "remove")))
                                .put("description", "upsert/add 向指定章节合入或原位演进条目；replace 按 old_text 或行区间替换；remove 移除匹配条目或行区间。"),
                        )
                        .put(
                            "section",
                            JSONObject()
                                .put("type", "string")
                                .put("maxLength", 80)
                                .put("description", "二级章节标题（如 FOCUS.md 的 '正在跟进'、'近期动态'、'待办想法'，或 RAPPORT.md 的 '打扰时机'、'回复风格'）。"),
                        )
                        .put(
                            "content",
                            JSONObject()
                                .put("type", "string")
                                .put("maxLength", 2_000)
                                .put("description", "新增或更新后的单条 Markdown 文本（无需手写前导 '- '；remove 时可省略）。"),
                        )
                        .put(
                            "old_text",
                            JSONObject()
                                .put("type", "string")
                                .put("maxLength", 2_000)
                                .put("description", "upsert 状态演进原位取代的匹配关键词，或 replace / remove 要定位的旧条目文本。"),
                        )
                        .put(
                            "start_line",
                            JSONObject()
                                .put("type", "integer")
                                .put("minimum", 1)
                                .put("description", "可选的 1 起始起始行号（用于精确行区间 replace / remove）。"),
                        )
                        .put(
                            "end_line",
                            JSONObject()
                                .put("type", "integer")
                                .put("minimum", 1)
                                .put("description", "可选的 1 起始结束行号（默认等于 start_line）。"),
                        )
                        .put(
                            "expected_revision",
                            JSONObject()
                                .put("type", "string")
                                .put("minLength", 64)
                                .put("maxLength", 64)
                                .put("description", "可选的 64 位 SHA-256 乐观锁版本号。"),
                        ),
                )
                .put("required", JSONArray(listOf("volume", "action"))),
        )

    private fun writeBriefSchema(): JSONObject =
        AgentToolSchema.function(
            name = WRITE_BRIEF,
            description = "将多源探索、方案对比或深度调研成果保存为独立探索笔记（briefs/<slug>.md），保持主文档精炼并提供详实可追溯依据。",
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
                                .put("description", "简报英文短横线标识（匹配 [a-z0-9][a-z0-9_-]{0,63}，不含 .md）。"),
                        )
                        .put(
                            "title",
                            JSONObject()
                                .put("type", "string")
                                .put("maxLength", 120)
                                .put("description", "清晰简明的中文简报标题。"),
                        )
                        .put(
                            "content",
                            JSONObject()
                                .put("type", "string")
                                .put("maxLength", 48_000)
                                .put("description", "完整 GitHub Flavored Markdown 正文：结论前置，区分本机核实事实与外部来源链接。"),
                        )
                        .put(
                            "topic_key",
                            JSONObject()
                                .put("type", "string")
                                .put("maxLength", 128)
                                .put("description", "可选的关联课题键，便于后续检索与生命周期归档。"),
                        )
                        .put(
                            "export_to_workspace",
                            JSONObject()
                                .put("type", "boolean")
                                .put("description", "是否同步导出副本到用户终端工作区 briefs/ 目录，默认 false。"),
                        ),
                )
                .put("required", JSONArray(listOf("slug", "title", "content"))),
        )

    private fun forgetSchema(): JSONObject =
        AgentToolSchema.function(
            name = FORGET,
            description = "级联彻底遗忘指定主题或事实：单次同步清除 MEMORY.md 与 FOCUS.md 匹配条目、删除关联研究简报、关闭未读主动来信，并写入 30 天无明文 SHA-256 静默抑制墓碑防止后台重新提炼。",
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
                                .put("description", "要彻底遗忘的事实关键词或条目片段。"),
                        )
                        .put(
                            "topic_key",
                            JSONObject()
                                .put("type", "string")
                                .put("maxLength", 128)
                                .put("description", "可选的课题标识键。"),
                        )
                        .put(
                            "brief_slug",
                            JSONObject()
                                .put("type", "string")
                                .put("maxLength", 64)
                                .put("description", "可选的关联研究简报 slug。"),
                        )
                        .put(
                            "clean_rapport",
                            JSONObject()
                                .put("type", "boolean")
                                .put("description", "是否同时清理 RAPPORT.md 中包含该关键词的条目，默认 false。"),
                        ),
                )
                .put("required", JSONArray(listOf("query"))),
        )
}
