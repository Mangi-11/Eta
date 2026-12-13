package io.github.mangi.eta.agent.terminal.files

import io.github.mangi.eta.agent.tool.requiredText
import org.json.JSONObject

internal data class FileToolExecutionResult(
    val content: String,
    val activityPayload: FileActivityPayload? = null,
)

internal object FileToolDispatcher {
    fun execute(backend: FileToolBackend, name: String, args: JSONObject): String =
        executeDetailed(backend, name, args).content

    fun executeDetailed(backend: FileToolBackend, name: String, args: JSONObject): FileToolExecutionResult {
        val operations = AgentFileOperations(backend)
        val path = if (args.has("path")) args.requiredText("path") else ""
        if ("://" in path) throw FileToolException("UNSUPPORTED_FILE_REFERENCE", "请使用已授权的文件系统路径；文档 URI 需先导入，导入路径对应副本")
        val revision = args.optString("expected_revision").takeIf(String::isNotBlank)
        return when (name) {
            "stat_file" -> {
                val raw = operations.statFile(args.requiredText("path"))
                FileToolExecutionResult(
                    content = raw,
                    activityPayload = runCatching { FileActivityPayload.fromStatResult(JSONObject(raw)) }.getOrNull(),
                )
            }
            "read_file" -> {
                val raw = operations.readFile(
                    path = args.requiredText("path"),
                    offsetBytes = args.optLong("offset_bytes", 0),
                    maxBytes = args.optInt("max_bytes", 16_000),
                    startLine = if (args.has("start_line")) args.getInt("start_line") else null,
                    maxLines = args.optInt("max_lines", 200),
                    expectedRevision = revision,
                )
                FileToolExecutionResult(
                    content = raw,
                    activityPayload = runCatching { FileActivityPayload.fromReadResult(JSONObject(raw)) }.getOrNull(),
                )
            }
            "write_file" -> {
                val content = args.requiredText("content")
                val raw = operations.writeFile(args.requiredText("path"), content, args.optBoolean("append", false), revision)
                FileToolExecutionResult(
                    content = raw,
                    activityPayload = runCatching { FileActivityPayload.fromWriteResult(JSONObject(raw), content) }.getOrNull(),
                )
            }
            "edit_file" -> operations.editFileDetailed(
                path = args.requiredText("path"),
                oldText = args.requiredText("old_text"),
                newText = args.requiredText("new_text"),
                replaceAll = args.optBoolean("replace_all", false),
                expectedRevision = revision,
            )
            "list_directory" -> {
                val raw = operations.listDirectory(path, args.optBoolean("show_hidden", false), args.optInt("limit", 80), args.optInt("offset", 0), revision)
                FileToolExecutionResult(
                    content = raw,
                    activityPayload = runCatching { FileActivityPayload.fromListDirectoryResult(JSONObject(raw)) }.getOrNull(),
                )
            }
            "glob_files" -> {
                val pattern = args.requiredText("pattern")
                val raw = operations.globFiles(path, pattern, args.optInt("limit", 80), args.optString("cursor").takeIf(String::isNotEmpty), args.optBoolean("include_hidden", false))
                FileToolExecutionResult(
                    content = raw,
                    activityPayload = runCatching { FileActivityPayload.fromGlobResult(JSONObject(raw), pattern) }.getOrNull(),
                )
            }
            "grep_files" -> {
                val query = args.requiredText("query")
                val glob = args.optString("glob", "**/*")
                val raw = operations.grepFiles(path, query, glob, args.optInt("limit", 50), args.optString("cursor").takeIf(String::isNotEmpty), args.optBoolean("include_hidden", false), args.optBoolean("case_sensitive", true))
                FileToolExecutionResult(
                    content = raw,
                    activityPayload = runCatching { FileActivityPayload.fromGrepResult(JSONObject(raw), query, glob) }.getOrNull(),
                )
            }
            else -> throw FileToolException("UNKNOWN_TOOL", "未知文件工具")
        }
    }
}
