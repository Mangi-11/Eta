package io.github.mangi.eta.agent.model.catalog

import io.github.mangi.eta.data.repository.AgentMemoryStore
import org.json.JSONArray
import org.json.JSONObject

/** 声明持久记忆的有界读取与原子局部更新工具。 */
internal object AgentMemoryToolCatalog {
    fun appendTo(tools: JSONArray, writable: Boolean = true) {
        tools
            .put(
                AgentToolSchema.function(
                    name = "memory_get",
                    description = "读取跨会话持久记忆 MEMORY.md。当 <memory_headings> 中有与当前话题相关的章节，或需要了解用户详细背景、经历、偏好、回答记住了什么或冲突刷新时调用；优先用 query 按需检索，避免整文件通读。",
                    parameters = JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject()
                                .put(
                                    "query",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("maxLength", 500)
                                        .put("description", "可选的全文检索词（不区分大小写）。"),
                                )
                                .put(
                                    "start_line",
                                    JSONObject()
                                        .put("type", "integer")
                                        .put("minimum", 1)
                                        .put("description", "未传 query 时的分页起始行（从 1 开始，默认 1）。"),
                                )
                                .put(
                                    "max_chars",
                                    JSONObject()
                                        .put("type", "integer")
                                        .put("minimum", AgentMemoryStore.MIN_READ_CHARS)
                                        .put("maximum", AgentMemoryStore.MAX_READ_CHARS)
                                        .put("description", "最多返回字符数，默认 12000，上限 32000。"),
                                ),
                        ),
                ),
            )
        if (!writable) return
        tools
            .put(
                AgentToolSchema.function(
                    name = "memory_write",
                    description = "原子更新持久记忆 MEMORY.md。仅保存跨对话复用的长期事实、偏好、关系与持续项目，禁止保存密钥、凭据、验证码或一次性请求。保持 '# 核心记忆' 精炼，优先替换已有章节并纠偏，不盲目重复追加。revision 使用最近一次 memory_write/memory_get 返回值或会话快照值。",
                    parameters = JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject()
                                .put(
                                    "mode",
                                    JSONObject()
                                        .put("type", "string")
                                        .put(
                                            "enum",
                                            JSONArray()
                                                .put("replace_range")
                                                .put("append")
                                                .put("clear"),
                                        )
                                        .put("description", "replace_range 替换起止行（含两端，1 起始）；append 追加独立章节；clear 清空全部记忆。"),
                                )
                                .put(
                                    "revision",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("minLength", 64)
                                        .put("maxLength", 64)
                                        .put("description", "最近一次 memory_write/memory_get 或会话快照返回的 64 位 SHA-256 revision。"),
                                )
                                .put(
                                    "start_line",
                                    JSONObject()
                                        .put("type", "integer")
                                        .put("minimum", 1)
                                        .put("description", "replace_range 必填，起始行号（从 1 开始，含）。"),
                                )
                                .put(
                                    "end_line",
                                    JSONObject()
                                        .put("type", "integer")
                                        .put("minimum", 1)
                                        .put("description", "replace_range 必填，结束行号（从 1 开始，含）。"),
                                )
                                .put(
                                    "content",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("maxLength", AgentMemoryStore.MAX_WRITE_CONTENT_CHARS)
                                        .put("description", "替换或追加的 Markdown 正文，最多 3500 字；replace_range 传空字符串表示删除对应行段。"),
                                ),
                        )
                        .put("required", JSONArray().put("mode").put("revision")),
                ),
            )
    }
}
