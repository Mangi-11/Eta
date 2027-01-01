package io.github.mangi.eta.agent.terminal.files

import io.github.mangi.eta.agent.tool.requiredText
import org.json.JSONArray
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
                    maxBytes = args.optInt("max_bytes", 50_000),
                    startLine = if (args.has("start_line") && !args.isNull("start_line")) args.getInt("start_line") else null,
                    maxLines = args.optInt("max_lines", 2_000),
                )
                FileToolExecutionResult(
                    content = raw,
                    activityPayload = runCatching { FileActivityPayload.fromReadResult(JSONObject(raw)) }.getOrNull(),
                )
            }
            "write_file" -> {
                val content = args.requiredText("content")
                val raw = operations.writeFile(args.requiredText("path"), content, args.optBoolean("append", false))
                FileToolExecutionResult(
                    content = raw,
                    activityPayload = runCatching { FileActivityPayload.fromWriteResult(JSONObject(raw), content) }.getOrNull(),
                )
            }
            "edit_file" -> {
                val edits = parseEdits(args)
                operations.editFileDetailed(
                    path = args.requiredText("path"),
                    edits = edits,
                    replaceAll = args.optBoolean("replace_all", false),
                )
            }
            "list_directory" -> {
                val raw = operations.listDirectory(
                    path = path,
                    showHidden = args.optBoolean("show_hidden", false),
                    limit = args.optInt("limit", 80),
                    offset = args.optInt("offset", 0),
                )
                FileToolExecutionResult(
                    content = raw,
                    activityPayload = runCatching { FileActivityPayload.fromListDirectoryResult(JSONObject(raw)) }.getOrNull(),
                )
            }
            "glob_files" -> {
                val pattern = args.requiredText("pattern")
                val raw = operations.globFiles(
                    path = path,
                    pattern = pattern,
                    limit = args.optInt("limit", 80),
                    cursor = args.optString("cursor").takeIf(String::isNotEmpty),
                    includeHidden = args.optBoolean("include_hidden", false),
                )
                FileToolExecutionResult(
                    content = raw,
                    activityPayload = runCatching { FileActivityPayload.fromGlobResult(JSONObject(raw), pattern) }.getOrNull(),
                )
            }
            "grep_files" -> {
                val query = args.requiredText("query")
                val glob = args.optString("glob", "**/*")
                val raw = operations.grepFiles(
                    path = path,
                    query = query,
                    glob = glob,
                    limit = args.optInt("limit", 50),
                    cursor = args.optString("cursor").takeIf(String::isNotEmpty),
                    includeHidden = args.optBoolean("include_hidden", false),
                    caseSensitive = args.optBoolean("case_sensitive", true),
                )
                FileToolExecutionResult(
                    content = raw,
                    activityPayload = runCatching { FileActivityPayload.fromGrepResult(JSONObject(raw), query, glob) }.getOrNull(),
                )
            }
            else -> throw FileToolException("UNKNOWN_TOOL", "未知文件工具")
        }
    }

    /** 解析批量 `edits` 数组或单条 `old_text`/`new_text`，兼容模型把数组序列化成字符串或使用驼峰键。 */
    internal fun parseEdits(args: JSONObject): List<FileTextEdit> {
        val result = mutableListOf<FileTextEdit>()
        if (args.has("edits") && !args.isNull("edits")) {
            when (val raw = args.get("edits")) {
                is JSONArray -> appendEditsArray(raw, result)
                is JSONObject -> result += parseEditObject(raw)
                is String -> {
                    val trimmed = raw.trim()
                    if (trimmed.startsWith('[')) {
                        val arr = runCatching { JSONArray(trimmed) }.getOrNull()
                            ?: throw FileToolException("INVALID_ARGUMENT", "edits 必须是有效的替换对象数组")
                        appendEditsArray(arr, result)
                    } else if (trimmed.startsWith('{')) {
                        val obj = runCatching { JSONObject(trimmed) }.getOrNull()
                            ?: throw FileToolException("INVALID_ARGUMENT", "edits 必须是有效的替换对象数组")
                        result += parseEditObject(obj)
                    } else {
                        throw FileToolException("INVALID_ARGUMENT", "edits 必须是有效的替换对象数组")
                    }
                }
                else -> throw FileToolException("INVALID_ARGUMENT", "edits 必须是有效的替换对象数组")
            }
        }
        val hasTopOld = args.has("old_text") || args.has("oldText")
        val hasTopNew = args.has("new_text") || args.has("newText")
        if (hasTopOld || hasTopNew) {
            result += parseEditObject(args)
        }
        if (result.isEmpty()) {
            throw FileToolException("EMPTY_MATCH", "请提供 edits 数组或 old_text/new_text")
        }
        return result
    }

    private fun appendEditsArray(array: JSONArray, out: MutableList<FileTextEdit>) {
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index)
                ?: throw FileToolException("INVALID_ARGUMENT", "edits[$index] 必须是对象")
            out += parseEditObject(item)
        }
    }

    private fun parseEditObject(obj: JSONObject): FileTextEdit {
        val oldKey = if (!obj.has("old_text") && obj.has("oldText")) "oldText" else "old_text"
        val newKey = if (!obj.has("new_text") && obj.has("newText")) "newText" else "new_text"
        return FileTextEdit(
            oldText = obj.requiredText(oldKey),
            newText = obj.requiredText(newKey),
        )
    }
}
