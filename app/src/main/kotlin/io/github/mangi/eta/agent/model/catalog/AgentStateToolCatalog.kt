package io.github.mangi.eta.agent.model.catalog

import io.github.mangi.eta.data.repository.AgentStateFile
import org.json.JSONArray
import org.json.JSONObject

internal enum class AssistantStateToolAccess { NONE, READ, WRITE }

/** 状态工具只接受固定文件名，读操作返回写入所需版本。 */
internal object AgentStateToolCatalog {
    const val READ = "assistant_state_read"
    const val WRITE = "assistant_state_write"
    val names = setOf(READ, WRITE)

    fun appendTo(tools: JSONArray, writable: Boolean) {
        fun file() = JSONObject().put("type", "string").put("enum", JSONArray(AgentStateFile.entries.map { it.fileName }))
        fun string() = JSONObject().put("type", "string")
        tools.put(AgentToolSchema.function(READ, "Read an assistant Markdown state file and its SHA-256 revision. Use offset to page long files.",
            JSONObject().put("type", "object").put("properties", JSONObject()
                .put("file", file()).put("offset", JSONObject().put("type", "integer").put("minimum", 0)))
                .put("required", JSONArray(listOf("file")))))
        if (writable) tools.put(AgentToolSchema.function(WRITE,
            "Replace a state file at an exact revision from assistant_state_read. SOUL.md requires user approval. Never store credentials.",
            JSONObject().put("type", "object").put("properties", JSONObject()
                .put("file", file()).put("revision", string()).put("content", string()))
                .put("required", JSONArray(listOf("file", "revision", "content")))))
    }
}
