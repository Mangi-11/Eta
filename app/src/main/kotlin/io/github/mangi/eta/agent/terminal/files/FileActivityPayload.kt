package io.github.mangi.eta.agent.terminal.files

import org.json.JSONArray
import org.json.JSONObject

/**
 * 面向聊天时间线与详情弹窗的结构化文件操作载荷，通过 `ToolActivityMessageUi.command`
 * 承载而不改动 Room 表结构，也不污染模型上下文与运行日志。
 */
internal data class FileActivityPayload(
    val tool: String,
    val path: String = "",
    val environment: String = "",
    val mode: String = "",
    val query: String = "",
    val glob: String = "",
    val startLine: Int? = null,
    val lineCount: Int? = null,
    val bytes: Long? = null,
    val fileKind: String = "",
    val addedLines: Int = 0,
    val removedLines: Int = 0,
    val replacements: Int = 0,
    val totalCount: Int = 0,
    val fileCount: Int = 0,
    val truncated: Boolean = false,
    val lines: List<TextLine> = emptyList(),
    val diffLines: List<DiffLine> = emptyList(),
    val grepGroups: List<GrepFileGroup> = emptyList(),
    val entries: List<FileEntryItem> = emptyList(),
) {
    data class TextLine(
        val lineNumber: Int?,
        val text: String,
    )

    data class GrepMatch(
        val line: Long,
        val text: String,
    )

    data class GrepFileGroup(
        val path: String,
        val matches: List<GrepMatch>,
    )

    data class FileEntryItem(
        val name: String,
        val kind: String,
        val sizeBytes: Long? = null,
    )

    val fileName: String
        get() {
            val trimmed = path.trimEnd('/')
            if (trimmed.isEmpty()) return if (path.startsWith('/')) "/" else ""
            val slash = trimmed.lastIndexOf('/')
            return if (slash >= 0) trimmed.substring(slash + 1) else trimmed
        }

    val parentDir: String
        get() {
            val trimmed = path.trimEnd('/')
            val slash = trimmed.lastIndexOf('/')
            return if (slash <= 0) "" else trimmed.substring(0, slash)
        }

    val endLine: Int?
        get() {
            val start = startLine ?: return null
            val count = lineCount?.takeIf { it > 0 } ?: return null
            return start + count - 1
        }

    val hasExpandableBody: Boolean
        get() = lines.isNotEmpty() ||
            diffLines.isNotEmpty() ||
            grepGroups.isNotEmpty() ||
            entries.isNotEmpty() ||
            (tool == "stat_file" && path.isNotBlank())

    fun plainCopyText(): String = when {
        diffLines.isNotEmpty() -> diffLines.joinToString("\n") { line ->
            when (line.kind) {
                DiffLineKind.ADD -> "+ ${line.text}"
                DiffLineKind.REMOVE -> "- ${line.text}"
                DiffLineKind.CONTEXT -> "  ${line.text}"
                DiffLineKind.HUNK_GAP -> "..."
            }
        }
        lines.isNotEmpty() -> lines.joinToString("\n") { it.text }
        grepGroups.isNotEmpty() -> grepGroups.flatMap { group ->
            group.matches.map { "${group.path}:${it.line}: ${it.text}" }
        }.joinToString("\n")
        entries.isNotEmpty() -> entries.joinToString("\n") { entry ->
            if (entry.kind == "directory" && !entry.name.endsWith('/')) "${entry.name}/" else entry.name
        }
        else -> path
    }

    /** 供子智能体步骤条等单行场景使用的脱 JSON 简述。 */
    fun oneLineSummary(): String {
        val target = fileName.ifBlank { path }
        return when (tool) {
            "edit_file" -> buildString {
                if (target.isNotBlank()) append(target)
                if (addedLines > 0 || removedLines > 0) {
                    if (isNotEmpty()) append(' ')
                    append("+$addedLines -$removedLines")
                }
            }
            "write_file" -> buildString {
                if (target.isNotBlank()) append(target)
                lineCount?.takeIf { it > 0 }?.let {
                    if (isNotEmpty()) append(" · ")
                    append("${it} 行")
                }
            }
            "read_file" -> buildString {
                if (target.isNotBlank()) append(target)
                val start = startLine
                val end = endLine
                if (start != null && end != null) append(" :$start-$end")
            }
            "grep_files" -> buildString {
                if (query.isNotBlank()) append("\"$query\"")
                if (totalCount > 0) {
                    if (isNotEmpty()) append(" · ")
                    append("$totalCount 处")
                }
            }
            "glob_files" -> buildString {
                if (query.isNotBlank()) append(query)
                if (totalCount > 0) {
                    if (isNotEmpty()) append(" · ")
                    append("$totalCount 个")
                }
            }
            else -> target
        }
    }

    /** 供会话导出 Markdown 使用的可读文本，避免直接倾倒内部 JSON。 */
    fun toMarkdownBlock(): String = buildString {
        val headline = buildList {
            if (path.isNotBlank()) add("`$path`")
            if (query.isNotBlank() && tool in setOf("grep_files", "glob_files")) add("`$query`")
            if (tool == "edit_file" && (addedLines > 0 || removedLines > 0)) add("+$addedLines -$removedLines")
        }.joinToString(" · ")
        if (headline.isNotBlank()) append(headline)
        val preview = when {
            diffLines.isNotEmpty() -> "\n\n```diff\n${plainCopyText()}\n```"
            lines.isNotEmpty() -> "\n\n```\n${plainCopyText()}\n```"
            else -> ""
        }
        append(preview)
    }

    fun encodeForWire(maxChars: Int = WIRE_BUDGET_CHARS): String {
        val tiers = listOf(
            ShrinkSpec(maxItems = 80, maxLineChars = 240, maxEntries = 60),
            ShrinkSpec(maxItems = 40, maxLineChars = 180, maxEntries = 36),
            ShrinkSpec(maxItems = 16, maxLineChars = 120, maxEntries = 16),
            ShrinkSpec(maxItems = 0, maxLineChars = 0, maxEntries = 0),
        )
        for (tier in tiers) {
            val encoded = shrink(tier).toJson().toString()
            if (encoded.length <= maxChars) return encoded
        }
        return copy(
            path = path.takeLastSafe(240),
            query = query.takeSafe(120),
            glob = glob.takeSafe(80),
            truncated = true,
            lines = emptyList(),
            diffLines = emptyList(),
            grepGroups = emptyList(),
            entries = emptyList(),
        ).toJson().toString()
    }

    private data class ShrinkSpec(
        val maxItems: Int,
        val maxLineChars: Int,
        val maxEntries: Int,
    )

    private fun shrink(spec: ShrinkSpec): FileActivityPayload {
        if (spec.maxItems == 0) {
            val lost = lines.isNotEmpty() || diffLines.isNotEmpty() || grepGroups.isNotEmpty() || entries.isNotEmpty()
            return copy(
                truncated = truncated || lost,
                lines = emptyList(),
                diffLines = emptyList(),
                grepGroups = emptyList(),
                entries = emptyList(),
            )
        }
        var didTruncate = truncated
        val nextLines = if (lines.size > spec.maxItems) {
            didTruncate = true
            headTailLines(lines, spec.maxItems)
        } else {
            lines
        }.map { it.copy(text = it.text.clipLine(spec.maxLineChars)) }

        val nextDiff = if (diffLines.size > spec.maxItems) {
            didTruncate = true
            headTailDiff(diffLines, spec.maxItems)
        } else {
            diffLines
        }.map { it.copy(text = it.text.clipLine(spec.maxLineChars)) }

        val nextGrep = if (grepGroups.isEmpty()) {
            emptyList()
        } else {
            var remaining = spec.maxEntries
            buildList {
                for (group in grepGroups) {
                    if (remaining <= 0) {
                        didTruncate = true
                        break
                    }
                    val taken = group.matches.take(remaining).map {
                        it.copy(text = it.text.clipLine(spec.maxLineChars))
                    }
                    if (taken.size < group.matches.size) didTruncate = true
                    remaining -= taken.size
                    if (taken.isNotEmpty()) add(GrepFileGroup(group.path, taken))
                }
            }
        }

        val nextEntries = if (entries.size > spec.maxEntries) {
            didTruncate = true
            entries.take(spec.maxEntries)
        } else {
            entries
        }

        return copy(
            truncated = didTruncate,
            lines = nextLines,
            diffLines = nextDiff,
            grepGroups = nextGrep,
            entries = nextEntries,
        )
    }

    private fun toJson(): JSONObject = JSONObject().apply {
        put("schema", SCHEMA_V1)
        put("tool", tool)
        if (path.isNotEmpty()) put("path", path)
        if (environment.isNotEmpty()) put("env", environment)
        if (mode.isNotEmpty()) put("mode", mode)
        if (query.isNotEmpty()) put("query", query)
        if (glob.isNotEmpty()) put("glob", glob)
        startLine?.let { put("start_line", it) }
        lineCount?.let { put("line_count", it) }
        bytes?.let { put("bytes", it) }
        if (fileKind.isNotEmpty()) put("file_kind", fileKind)
        if (addedLines > 0) put("added", addedLines)
        if (removedLines > 0) put("removed", removedLines)
        if (replacements > 0) put("replacements", replacements)
        if (totalCount > 0) put("total_count", totalCount)
        if (fileCount > 0) put("file_count", fileCount)
        if (truncated) put("truncated", true)
        if (lines.isNotEmpty()) {
            put(
                "lines",
                JSONArray().apply {
                    lines.forEach { item ->
                        put(
                            JSONObject().apply {
                                item.lineNumber?.let { put("n", it) }
                                put("t", item.text)
                            },
                        )
                    }
                },
            )
        }
        if (diffLines.isNotEmpty()) {
            put(
                "diff",
                JSONArray().apply {
                    diffLines.forEach { item ->
                        put(
                            JSONObject().apply {
                                put("k", item.kind.wire)
                                item.oldLine?.let { put("o", it) }
                                item.newLine?.let { put("n", it) }
                                if (item.text.isNotEmpty()) put("t", item.text)
                            },
                        )
                    }
                },
            )
        }
        if (grepGroups.isNotEmpty()) {
            put(
                "grep",
                JSONArray().apply {
                    grepGroups.forEach { group ->
                        put(
                            JSONObject()
                                .put("p", group.path)
                                .put(
                                    "m",
                                    JSONArray().apply {
                                        group.matches.forEach { m ->
                                            put(JSONObject().put("l", m.line).put("t", m.text))
                                        }
                                    },
                                ),
                        )
                    }
                },
            )
        }
        if (entries.isNotEmpty()) {
            put(
                "entries",
                JSONArray().apply {
                    entries.forEach { entry ->
                        put(
                            JSONObject().apply {
                                put("n", entry.name)
                                put("k", entry.kind)
                                entry.sizeBytes?.let { put("s", it) }
                            },
                        )
                    }
                },
            )
        }
    }

    companion object {
        const val SCHEMA_V1 = "eta_file_activity_v1"
        const val WIRE_BUDGET_CHARS = 12_000
        private const val MAX_INITIAL_LINES = 40

        fun isEncoded(raw: String?): Boolean =
            raw != null && raw.startsWith("{") && raw.contains("\"$SCHEMA_V1\"")

        fun decode(raw: String?): FileActivityPayload? {
            if (!isEncoded(raw)) return null
            return runCatching {
                val obj = JSONObject(raw!!)
                if (obj.optString("schema") != SCHEMA_V1) return null
                val tool = obj.optString("tool").takeIf { it.isNotBlank() } ?: return null
                val lines = obj.optJSONArray("lines")?.let { arr ->
                    (0 until arr.length()).mapNotNull { i ->
                        arr.optJSONObject(i)?.let { item ->
                            TextLine(
                                lineNumber = if (item.has("n") && !item.isNull("n")) item.optInt("n") else null,
                                text = item.optString("t"),
                            )
                        }
                    }
                }.orEmpty()
                val diffLines = obj.optJSONArray("diff")?.let { arr ->
                    (0 until arr.length()).mapNotNull { i ->
                        arr.optJSONObject(i)?.let { item ->
                            DiffLine(
                                kind = DiffLineKind.fromWire(item.optString("k")),
                                oldLine = if (item.has("o") && !item.isNull("o")) item.optInt("o") else null,
                                newLine = if (item.has("n") && !item.isNull("n")) item.optInt("n") else null,
                                text = item.optString("t"),
                            )
                        }
                    }
                }.orEmpty()
                val grepGroups = obj.optJSONArray("grep")?.let { arr ->
                    (0 until arr.length()).mapNotNull { i ->
                        arr.optJSONObject(i)?.let { group ->
                            val matchesArr = group.optJSONArray("m")
                            val matches = if (matchesArr != null) {
                                (0 until matchesArr.length()).mapNotNull { j ->
                                    matchesArr.optJSONObject(j)?.let { m ->
                                        GrepMatch(line = m.optLong("l"), text = m.optString("t"))
                                    }
                                }
                            } else {
                                emptyList()
                            }
                            GrepFileGroup(path = group.optString("p"), matches = matches)
                        }
                    }
                }.orEmpty()
                val entries = obj.optJSONArray("entries")?.let { arr ->
                    (0 until arr.length()).mapNotNull { i ->
                        arr.optJSONObject(i)?.let { entry ->
                            FileEntryItem(
                                name = entry.optString("n"),
                                kind = entry.optString("k", "file"),
                                sizeBytes = if (entry.has("s") && !entry.isNull("s")) entry.optLong("s") else null,
                            )
                        }
                    }
                }.orEmpty()
                FileActivityPayload(
                    tool = tool,
                    path = obj.optString("path"),
                    environment = obj.optString("env"),
                    mode = obj.optString("mode"),
                    query = obj.optString("query"),
                    glob = obj.optString("glob"),
                    startLine = if (obj.has("start_line") && !obj.isNull("start_line")) obj.optInt("start_line") else null,
                    lineCount = if (obj.has("line_count") && !obj.isNull("line_count")) obj.optInt("line_count") else null,
                    bytes = if (obj.has("bytes") && !obj.isNull("bytes")) obj.optLong("bytes") else null,
                    fileKind = obj.optString("file_kind"),
                    addedLines = obj.optInt("added", 0),
                    removedLines = obj.optInt("removed", 0),
                    replacements = obj.optInt("replacements", 0),
                    totalCount = obj.optInt("total_count", 0),
                    fileCount = obj.optInt("file_count", 0),
                    truncated = obj.optBoolean("truncated", false),
                    lines = lines,
                    diffLines = diffLines,
                    grepGroups = grepGroups,
                    entries = entries,
                )
            }.getOrNull()
        }

        fun sanitizeForWire(raw: String, maxChars: Int): String? =
            decode(raw)?.encodeForWire(maxChars)

        /** 工具开始执行时即刻投影路径、参数和编辑/写入预览，让运行中时间线即可读。 */
        fun initialFromArguments(toolName: String, argumentsJson: String): FileActivityPayload? =
            runCatching {
                val args = JSONObject(argumentsJson.ifBlank { "{}" })
                val path = args.optString("path").trim()
                val env = args.optString("environment").trim().lowercase()
                when (toolName) {
                    "read_file" -> FileActivityPayload(
                        tool = toolName,
                        path = path,
                        environment = env,
                        startLine = if (args.has("start_line") && !args.isNull("start_line")) args.optInt("start_line") else null,
                    )
                    "write_file" -> {
                        val content = args.optString("content")
                        val rawLines = FileActivityDiff.splitLogicalLines(content)
                        val mode = if (args.optBoolean("append", false)) "append" else "overwrite"
                        FileActivityPayload(
                            tool = toolName,
                            path = path,
                            environment = env,
                            mode = mode,
                            startLine = 1,
                            lineCount = rawLines.size,
                            addedLines = rawLines.size,
                            truncated = rawLines.size > MAX_INITIAL_LINES,
                            lines = rawLines.take(MAX_INITIAL_LINES).mapIndexed { i, t -> TextLine(i + 1, t) },
                        )
                    }
                    "edit_file" -> {
                        val oldText = args.optString("old_text")
                        val newText = args.optString("new_text")
                        val preview = if (oldText.isNotEmpty()) {
                            FileActivityDiff.computePreviewDiff(oldText, newText, maxOutputLines = MAX_INITIAL_LINES)
                        } else {
                            ComputedFileDiff(emptyList(), 0, 0, false)
                        }
                        FileActivityPayload(
                            tool = toolName,
                            path = path,
                            environment = env,
                            addedLines = preview.addedLines,
                            removedLines = preview.removedLines,
                            truncated = preview.truncated,
                            diffLines = preview.lines,
                        )
                    }
                    "grep_files" -> FileActivityPayload(
                        tool = toolName,
                        path = path,
                        environment = env,
                        query = args.optString("query"),
                        glob = args.optString("glob").takeUnless { it == "**/*" }.orEmpty(),
                    )
                    "glob_files" -> FileActivityPayload(
                        tool = toolName,
                        path = path,
                        environment = env,
                        query = args.optString("pattern"),
                    )
                    "list_directory", "stat_file" -> FileActivityPayload(
                        tool = toolName,
                        path = path,
                        environment = env,
                    )
                    else -> null
                }
            }.getOrNull()

        fun fromReadResult(json: JSONObject): FileActivityPayload? {
            if (!json.optBoolean("ok", false)) return null
            val content = json.optString("content")
            val rawLines = FileActivityDiff.splitLogicalLines(content)
            val startLine = if (json.has("start_line") && !json.isNull("start_line")) json.optInt("start_line") else null
            val lineCount = json.optInt("line_count", rawLines.size)
            val truncated = json.optBoolean("truncated", false)
            return FileActivityPayload(
                tool = "read_file",
                path = json.optString("path"),
                environment = json.optString("environment"),
                startLine = startLine,
                lineCount = lineCount,
                bytes = json.optLong("bytes_read", -1L).takeIf { it >= 0L },
                truncated = truncated,
                lines = rawLines.mapIndexed { index, text ->
                    TextLine(lineNumber = startLine?.plus(index), text = text)
                },
            )
        }

        fun fromWriteResult(json: JSONObject, content: String): FileActivityPayload? {
            if (!json.optBoolean("ok", false)) return null
            val rawLines = FileActivityDiff.splitLogicalLines(content)
            val mode = json.optString("mode", "overwrite")
            return FileActivityPayload(
                tool = "write_file",
                path = json.optString("path"),
                environment = json.optString("environment"),
                mode = mode,
                startLine = if (mode == "append") null else 1,
                lineCount = rawLines.size,
                bytes = json.optLong("bytes_written", -1L).takeIf { it >= 0L },
                addedLines = rawLines.size,
                lines = rawLines.mapIndexed { index, text ->
                    TextLine(lineNumber = if (mode == "append") null else index + 1, text = text)
                },
            )
        }

        fun fromEditResult(
            json: JSONObject,
            diff: ComputedFileDiff,
        ): FileActivityPayload? {
            if (!json.optBoolean("ok", false)) return null
            return FileActivityPayload(
                tool = "edit_file",
                path = json.optString("path"),
                environment = json.optString("environment"),
                bytes = json.optLong("bytes_written", -1L).takeIf { it >= 0L },
                addedLines = diff.addedLines,
                removedLines = diff.removedLines,
                replacements = json.optInt("replacements", 0),
                truncated = diff.truncated,
                diffLines = diff.lines,
            )
        }

        fun fromListDirectoryResult(json: JSONObject): FileActivityPayload? {
            if (!json.optBoolean("ok", false)) return null
            val array = json.optJSONArray("entries") ?: JSONArray()
            val items = (0 until array.length()).mapNotNull { i ->
                array.optJSONObject(i)?.let { item ->
                    FileEntryItem(
                        name = item.optString("name"),
                        kind = item.optString("kind", "file"),
                        sizeBytes = if (item.has("size_bytes") && !item.isNull("size_bytes")) item.optLong("size_bytes") else null,
                    )
                }
            }
            return FileActivityPayload(
                tool = "list_directory",
                path = json.optString("path"),
                environment = json.optString("environment"),
                totalCount = items.size,
                truncated = json.optBoolean("has_more", false) || json.optBoolean("truncated", false),
                entries = items,
            )
        }

        fun fromStatResult(json: JSONObject): FileActivityPayload? {
            if (!json.optBoolean("ok", false)) return null
            val file = json.optJSONObject("file") ?: return null
            return FileActivityPayload(
                tool = "stat_file",
                path = file.optString("path"),
                environment = json.optString("environment"),
                fileKind = file.optString("kind"),
                bytes = if (file.has("size_bytes") && !file.isNull("size_bytes")) file.optLong("size_bytes") else null,
            )
        }

        fun fromGlobResult(json: JSONObject, pattern: String): FileActivityPayload? {
            if (!json.optBoolean("ok", false)) return null
            val matches = json.optJSONArray("matches") ?: JSONArray()
            val items = (0 until matches.length()).mapNotNull { i ->
                matches.optJSONObject(i)?.let { item ->
                    val name = item.optString("relative_path").ifBlank { item.optString("path") }
                    FileEntryItem(name = name, kind = "file")
                }
            }
            return FileActivityPayload(
                tool = "glob_files",
                path = json.optString("path"),
                environment = json.optString("environment"),
                query = pattern,
                totalCount = json.optInt("count", items.size),
                truncated = json.optBoolean("truncated", false) || json.optBoolean("partial", false),
                entries = items,
            )
        }

        fun fromGrepResult(json: JSONObject, query: String, glob: String): FileActivityPayload? {
            if (!json.optBoolean("ok", false)) return null
            val matches = json.optJSONArray("matches") ?: JSONArray()
            val grouped = linkedMapOf<String, MutableList<GrepMatch>>()
            for (i in 0 until matches.length()) {
                val item = matches.optJSONObject(i) ?: continue
                val filePath = item.optString("relative_path").ifBlank { item.optString("path") }
                val line = item.optLong("line", 0L)
                val text = item.optString("text")
                grouped.getOrPut(filePath) { mutableListOf() }.add(GrepMatch(line = line, text = text))
            }
            val groups = grouped.map { (file, list) -> GrepFileGroup(path = file, matches = list) }
            return FileActivityPayload(
                tool = "grep_files",
                path = json.optString("path"),
                environment = json.optString("environment"),
                query = query,
                glob = glob.takeUnless { it == "**/*" }.orEmpty(),
                totalCount = json.optInt("count", matches.length()),
                fileCount = groups.size,
                truncated = json.optBoolean("truncated", false) || json.optBoolean("partial", false),
                grepGroups = groups,
            )
        }

        fun formatByteSize(bytes: Long): String = when {
            bytes < 1024L -> "$bytes B"
            bytes < 1024L * 1024L -> {
                val kb = bytes / 1024.0
                if (kb >= 10) "${kb.toInt()} KB" else String.format(java.util.Locale.US, "%.1f KB", kb).replace(".0 KB", " KB")
            }
            else -> {
                val mb = bytes / (1024.0 * 1024.0)
                String.format(java.util.Locale.US, "%.1f MB", mb).replace(".0 MB", " MB")
            }
        }

        private fun headTailLines(items: List<TextLine>, maxItems: Int): List<TextLine> {
            val head = (maxItems + 1) / 2
            val tail = maxItems - head
            return items.take(head) + items.takeLast(tail)
        }

        private fun headTailDiff(items: List<DiffLine>, maxItems: Int): List<DiffLine> {
            if (maxItems < 3) return items.take(maxItems)
            val head = (maxItems - 1 + 1) / 2
            val tail = (maxItems - 1) - head
            return items.take(head) + DiffLine(DiffLineKind.HUNK_GAP, null, null, "") + items.takeLast(tail)
        }

        private fun String.clipLine(maxChars: Int): String =
            if (length <= maxChars) this else take((maxChars - 1).coerceAtLeast(1)) + "…"

        private fun String.takeSafe(maxChars: Int): String =
            if (length <= maxChars) this else take(maxChars)

        private fun String.takeLastSafe(maxChars: Int): String =
            if (length <= maxChars) this else "…" + takeLast((maxChars - 1).coerceAtLeast(1))
    }
}
