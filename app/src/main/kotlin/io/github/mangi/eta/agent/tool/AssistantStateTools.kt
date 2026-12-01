package io.github.mangi.eta.agent.tool

import io.github.mangi.eta.agent.model.catalog.AgentStateToolCatalog
import io.github.mangi.eta.data.repository.AgentStateFile
import io.github.mangi.eta.data.repository.AgentStateFilesRepository
import io.github.mangi.eta.data.repository.AgentStateWriteResult
import org.json.JSONObject

/** 工具读取有界分页，写入必须匹配刚读取的文件修订。 */
internal object AssistantStateTools {
    fun execute(tool: String, args: JSONObject, writable: Boolean, soulApproved: Boolean): String {
        val file = AgentStateFile.fromName(args.optString("file"))
            ?: return error("INVALID_STATE_FILE", "请选择四件套状态文件")
        return when (tool) {
            AgentStateToolCatalog.READ -> {
                val snapshot = AgentStateFilesRepository.read(file)
                val offset = args.optInt("offset", 0).coerceIn(0, snapshot.content.length)
                val end = (offset + 8000).coerceAtMost(snapshot.content.length)
                JSONObject().put("ok", true).put("file", file.fileName).put("revision", snapshot.revision)
                    .put("byte_size", snapshot.byteSize).put("content", snapshot.content.substring(offset, end))
                    .put("next_offset", if (end < snapshot.content.length) end else JSONObject.NULL).toString()
            }
            AgentStateToolCatalog.WRITE -> {
                if (!writable) return error("STATE_FILE_READ_ONLY", "当前运行没有状态文件写入权限")
                if (file == AgentStateFile.SOUL && !soulApproved) {
                    return error("APPROVAL_REQUIRED", "修改 SOUL.md 需要用户本次批准，请勿重试或绕过审批")
                }
                val revision = args.opt("revision") as? String
                    ?: return error("INVALID_ARGUMENT", "需要最近读取的 revision")
                val content = args.opt("content") as? String
                    ?: return error("INVALID_ARGUMENT", "需要完整的 Markdown 正文")
                val result = AgentStateFilesRepository.write(file, revision, content)
                val response = JSONObject().put("file", file.fileName)
                when (result) {
                    is AgentStateWriteResult.Success -> response.put("ok", true).put("revision", result.snapshot.revision)
                    is AgentStateWriteResult.Conflict -> response.put("ok", false).put("code", "STATE_REVISION_CONFLICT")
                        .put("revision", result.snapshot.revision).put("message", "文件已修改，请重新读取后再编辑")
                }.toString()
            }
            else -> error("UNKNOWN_TOOL", "未知状态工具")
        }
    }

    private fun error(code: String, message: String) =
        JSONObject().put("ok", false).put("code", code).put("message", message).toString()
}
