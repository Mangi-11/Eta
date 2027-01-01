package io.github.mangi.eta.agent.terminal.files

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.file.AccessDeniedException
import java.nio.file.NoSuchFileException
import java.text.Normalizer
import org.json.JSONArray
import org.json.JSONObject

/** `edit_file` 的单条目标替换。 */
internal data class FileTextEdit(
    val oldText: String,
    val newText: String,
)

internal class AgentFileOperations(
    private val backend: FileToolBackend,
    private val textReader: FileToolTextReader = FileToolTextReader(backend),
) {

    fun statFile(path: String): String = fileToolOperation("stat_file") {
        base("stat_file").put("file", backend.stat(backend.resolve(path)).toJson())
    }

    fun readFile(
        path: String,
        offsetBytes: Long = 0,
        maxBytes: Int = DEFAULT_READ_BYTES,
        startLine: Int? = null,
        maxLines: Int = DEFAULT_READ_LINES,
    ): String = fileToolOperation("read_file") {
        require(offsetBytes >= 0 && maxBytes > 0 && maxLines > 0)
        require(startLine == null || (startLine > 0 && offsetBytes == 0L))
        val stat = regularFile(path)
        var offset = offsetBytes
        var line: Int? = if (offset == 0L) 1 else null
        if (startLine != null && startLine > 1) {
            while (line!! < startLine && offset < stat.sizeBytes) {
                backend.checkActive()
                val chunk = textReader.read(stat, offset, SCAN_CHUNK_BYTES)
                if (chunk.bytesConsumed == 0) break
                var consumedChars = 0
                while (consumedChars < chunk.text.length && line < startLine) {
                    val newline = chunk.text.indexOf('\n', consumedChars)
                    if (newline < 0) {
                        consumedChars = chunk.text.length
                        break
                    }
                    consumedChars = newline + 1
                    line++
                }
                offset += chunk.text.substring(0, consumedChars).toByteArray(Charsets.UTF_8).size
            }
        }
        val effectiveMaxBytes = maxBytes.coerceAtMost(MAX_READ_OUTPUT_BYTES)
        val chunk = if (offset >= stat.sizeBytes) {
            FileToolTextChunk("", 0, eof = true)
        } else {
            textReader.read(stat, offset, effectiveMaxBytes)
        }
        var end = chunk.text.length
        var newlineCount = 0
        val lineLimit = maxLines.coerceAtMost(MAX_READ_LINES)
        for (index in chunk.text.indices) {
            if (chunk.text[index] == '\n') {
                newlineCount++
                if (newlineCount == lineLimit) {
                    end = index + 1
                    break
                }
            }
        }
        val content = chunk.text.substring(0, end)
        val consumed = content.toByteArray(Charsets.UTF_8).size
        val nextOffset = offset + consumed
        val truncated = nextOffset < stat.sizeBytes
        val newlines = content.count { it == '\n' }
        base("read_file").put("path", stat.path).put("revision", stat.revision)
            .put("size_bytes", stat.sizeBytes).put("offset_bytes", offset).put("bytes_read", consumed)
            .put("next_offset_bytes", nextOffset).put("content", content)
            .put("start_line", line ?: JSONObject.NULL).put("next_line", line?.plus(newlines) ?: JSONObject.NULL)
            .put("line_count", newlines + if (content.isNotEmpty() && !content.endsWith('\n')) 1 else 0)
            .put("line_truncated", truncated && content.isNotEmpty() && !content.endsWith('\n'))
            .put("start_line_reached", startLine == null || line!! >= startLine)
            .put("truncated", truncated)
            .put("stop_reason", if (!truncated) "eof" else if (end < chunk.text.length) "line_limit" else "byte_limit")
    }

    fun listDirectory(
        path: String,
        showHidden: Boolean = false,
        limit: Int = 80,
        offset: Int = 0,
    ): String = fileToolOperation("list_directory") {
        require(limit > 0 && offset >= 0)
        val resolved = backend.resolve(path)
        val page = backend.list(resolved, offset, limit.coerceAtMost(200))
        val entries = JSONArray()
        val result = base("list_directory").put("path", resolved).put("revision", page.revision)
            .put("entries", entries).put("offset", offset).put("next_offset", page.nextOffset)
            .put("truncated", false).put("has_more", false).put("stop_reason", "output_limit")
        // 先保留最长状态字段的空间，分页必须停在尚未发布的条目前，不能截断完整 JSON。
        var outputChars = result.toString().length
        if (outputChars > MAX_DIRECTORY_JSON_CHARS) throw FileToolException("FILE_OUTPUT_LIMIT", "目录路径和元数据超过输出预算")
        var consumed = 0
        var outputLimited = false
        for (entry in page.entries) {
            backend.checkActive()
            if (!showHidden && entry.name.startsWith('.')) {
                consumed++
                continue
            }
            val item = entry.toJson()
            val cost = item.toString().length + if (entries.length() == 0) 0 else 1
            if (outputChars + cost > MAX_DIRECTORY_JSON_CHARS) {
                if (entries.length() == 0) throw FileToolException("FILE_OUTPUT_LIMIT", "单个目录条目超过输出预算")
                outputLimited = true
                break
            }
            entries.put(item)
            outputChars += cost
            consumed++
        }
        val hasMore = page.hasMore || consumed < page.entries.size
        val nextOffset = if (consumed == page.entries.size) page.nextOffset else offset + consumed
        result.put("next_offset", nextOffset).put("truncated", hasMore).put("has_more", hasMore)
            .put("stop_reason", when { !hasMore -> "eof"; outputLimited -> "output_limit"; else -> "entry_limit" })
    }

    fun writeFile(path: String, content: String, append: Boolean = false): String =
        fileToolOperation("write_file") {
            val bytes = encodeUtf8(content)
            val result = backend.write(backend.resolve(path), bytes, append = append)
            base("write_file").put("path", result.stat.path).put("revision", result.stat.revision)
                .put("mode", if (append) "append" else "overwrite").put("bytes_written", bytes.size)
                .put("size_bytes", result.stat.sizeBytes).put("atomic", result.atomic)
        }

    fun editFile(
        path: String,
        oldText: String,
        newText: String,
        replaceAll: Boolean = false,
    ): String = editFileDetailed(path, listOf(FileTextEdit(oldText, newText)), replaceAll).content

    fun editFile(
        path: String,
        edits: List<FileTextEdit>,
    ): String = editFileDetailed(path, edits, replaceAll = false).content

    fun editFileDetailed(
        path: String,
        oldText: String,
        newText: String,
        replaceAll: Boolean = false,
    ): FileToolExecutionResult = editFileDetailed(path, listOf(FileTextEdit(oldText, newText)), replaceAll)

    fun editFileDetailed(
        path: String,
        edits: List<FileTextEdit>,
        replaceAll: Boolean = false,
    ): FileToolExecutionResult {
        var activityPayload: FileActivityPayload? = null
        val content = fileToolOperation("edit_file") {
            if (edits.isEmpty()) throw FileToolException("EMPTY_MATCH", "edits 不能为空；创建文件请使用 write_file")
            if (replaceAll && edits.size > 1) {
                throw FileToolException("INVALID_ARGUMENT", "replace_all=true 仅支持单条替换，多处修改请使用 edits 数组")
            }
            edits.forEachIndexed { index, edit ->
                if (edit.oldText.isEmpty()) {
                    val label = if (edits.size == 1) "old_text" else "edits[$index].old_text"
                    throw FileToolException("EMPTY_MATCH", "$label 不能为空；创建文件请使用 write_file")
                }
                validateUtf8String(edit.oldText)
                validateUtf8String(edit.newText)
            }
            val stat = regularFile(path)
            if (stat.sizeBytes > MAX_EDIT_FILE_BYTES) {
                throw FileToolException("FILE_TOO_LARGE", "文件超过 ${MAX_EDIT_FILE_BYTES / (1024 * 1024)} MiB，无法整文件载入编辑")
            }
            val originalBytes = if (stat.sizeBytes == 0L) {
                ByteArray(0)
            } else {
                backend.readBytes(stat.path, 0L, stat.sizeBytes.toInt())
            }
            if (originalBytes.any { it == 0.toByte() }) {
                throw FileToolException("BINARY_FILE", "文件包含二进制内容，请使用终端工具处理")
            }
            val originalFull = decodeStrictUtf8(originalBytes)
            val hasBom = originalFull.startsWith('\uFEFF')
            val originalBody = if (hasBom) originalFull.substring(1) else originalFull

            val planned = planReplacements(originalBody, edits, replaceAll)
            val updatedBody = applyReplacementsToOriginal(originalBody, planned)
            val updatedFull = if (hasBom) "\uFEFF$updatedBody" else updatedBody
            val replacementBytes = encodeUtf8(updatedFull)
            val result = backend.write(stat.path, replacementBytes, append = false)

            val diffSpans = mapToOriginalSpans(originalBody, planned)
            val diff = FileActivityDiff.computeSpansDiff(originalBody, diffSpans)
            val json = base("edit_file").put("path", result.stat.path).put("revision", result.stat.revision)
                .put("replacements", planned.size).put("bytes_written", replacementBytes.size)
                .put("atomic", result.atomic)
            activityPayload = FileActivityPayload.fromEditResult(json, diff)
            json
        }
        return FileToolExecutionResult(content = content, activityPayload = activityPayload)
    }

    fun globFiles(path: String, pattern: String, limit: Int = 80, cursor: String? = null, includeHidden: Boolean = false): String =
        FileToolSearch(backend).glob(path, pattern, limit, cursor, includeHidden)

    fun grepFiles(
        path: String,
        query: String,
        glob: String = "**/*",
        limit: Int = 50,
        cursor: String? = null,
        includeHidden: Boolean = false,
        caseSensitive: Boolean = true,
    ): String = FileToolSearch(backend).grep(path, query, glob, limit, cursor, includeHidden, caseSensitive)

    /**
     * 在 LF 归一化视图上定位全部替换区间：优先精确匹配，失败时回退到行尾空白/全角引号/特殊连字符归一化匹配，
     * 并保持未触及行的原始字节和换行风格不变。
     */
    private fun planReplacements(
        originalBody: String,
        edits: List<FileTextEdit>,
        replaceAll: Boolean,
    ): List<LfReplacement> {
        val lfOriginal = normalizeToLf(originalBody)
        var fuzzyOriginal: String? = null
        fun fuzzyBody(): String = fuzzyOriginal ?: normalizeForFuzzyMatch(lfOriginal).also { fuzzyOriginal = it }

        if (replaceAll && edits.size == 1) {
            val edit = edits.single()
            val lfOld = normalizeToLf(edit.oldText)
            val lfNew = normalizeToLf(edit.newText)
            val exactOffsets = findAllOccurrences(lfOriginal, lfOld)
            if (exactOffsets.isNotEmpty()) {
                return exactOffsets.map { LfReplacement(it, lfOld.length, lfNew) }
            }
            val fBody = fuzzyBody()
            val fOld = normalizeForFuzzyMatch(lfOld)
            val fuzzyOffsets = findAllOccurrences(fBody, fOld)
            if (fuzzyOffsets.isEmpty()) {
                throw FileToolException("MATCH_NOT_FOUND", "未找到 old_text，文件未修改；请重新读取并使用原文")
            }
            val rawFuzzy = fuzzyOffsets.map { LfReplacement(it, fOld.length, lfNew) }
            return widenToOriginalLines(lfOriginal, fBody, rawFuzzy)
        }

        val resolved = mutableListOf<LfReplacement>()
        for ((index, edit) in edits.withIndex()) {
            backend.checkActive()
            val lfOld = normalizeToLf(edit.oldText)
            val lfNew = normalizeToLf(edit.newText)
            val label = if (edits.size == 1) "old_text" else "edits[$index].old_text"

            val exactOffsets = findAllOccurrences(lfOriginal, lfOld)
            if (exactOffsets.size == 1) {
                resolved += LfReplacement(exactOffsets.single(), lfOld.length, lfNew)
                continue
            }
            if (exactOffsets.size > 1) {
                val hint = if (edits.size == 1) "或明确 replace_all=true" else ""
                throw FileToolException("AMBIGUOUS_MATCH", "$label 命中 ${exactOffsets.size} 处，请提供更多上下文$hint")
            }

            // 精确匹配未命中时，回退至轻量归一化匹配（兼容行尾空格、弯引号与特殊空白字符）。
            val fBody = fuzzyBody()
            val fOld = normalizeForFuzzyMatch(lfOld)
            val fuzzyOffsets = findAllOccurrences(fBody, fOld)
            if (fuzzyOffsets.isEmpty()) {
                throw FileToolException("MATCH_NOT_FOUND", "未找到 $label，文件未修改；请重新读取并使用原文")
            }
            if (fuzzyOffsets.size > 1) {
                val hint = if (edits.size == 1) "或明确 replace_all=true" else ""
                throw FileToolException("AMBIGUOUS_MATCH", "$label 命中 ${fuzzyOffsets.size} 处，请提供更多上下文$hint")
            }
            val widened = widenToOriginalLines(
                lfOriginal = lfOriginal,
                fuzzyBase = fBody,
                replacements = listOf(LfReplacement(fuzzyOffsets.single(), fOld.length, lfNew)),
            )
            resolved += widened
        }

        val sorted = resolved.sortedBy { it.start }
        for (i in 1 until sorted.size) {
            val prev = sorted[i - 1]
            val curr = sorted[i]
            if (curr.start < prev.start + prev.length) {
                throw FileToolException("OVERLAPPING_EDITS", "多条替换区间存在重叠或嵌套，请合并为单条 edit")
            }
        }
        return sorted
    }

    private fun findAllOccurrences(haystack: String, needle: String): List<Int> {
        if (needle.isEmpty()) return emptyList()
        val offsets = mutableListOf<Int>()
        var pos = 0
        while (true) {
            val idx = haystack.indexOf(needle, pos)
            if (idx < 0) break
            offsets += idx
            pos = idx + needle.length
        }
        return offsets
    }

    private fun widenToOriginalLines(
        lfOriginal: String,
        fuzzyBase: String,
        replacements: List<LfReplacement>,
    ): List<LfReplacement> {
        val originalLines = lineSpans(lfOriginal)
        val baseLines = lineSpans(fuzzyBase)
        if (originalLines.size != baseLines.size) {
            throw FileToolException("MATCH_NOT_FOUND", "归一化后行数不一致，无法安全定位替换行")
        }

        data class LineGroup(
            var startLine: Int,
            var endLineExclusive: Int,
            val items: MutableList<LfReplacement>,
        )

        val groups = mutableListOf<LineGroup>()
        for (rep in replacements.sortedBy { it.start }) {
            val startLine = lineIndexAt(baseLines, rep.start)
            val endOffset = (rep.start + rep.length).coerceAtLeast(rep.start + 1)
            var endLine = startLine
            while (endLine < baseLines.size && baseLines[endLine].second < endOffset) endLine++
            val endExclusive = (endLine + 1).coerceAtMost(baseLines.size)
            val prev = groups.lastOrNull()
            if (prev != null && startLine < prev.endLineExclusive) {
                prev.endLineExclusive = maxOf(prev.endLineExclusive, endExclusive)
                prev.items += rep
            } else {
                groups += LineGroup(startLine, endExclusive, mutableListOf(rep))
            }
        }

        return groups.map { group ->
            val baseStart = baseLines[group.startLine].first
            val baseEnd = baseLines[group.endLineExclusive - 1].second
            val origStart = originalLines[group.startLine].first
            val origEnd = originalLines[group.endLineExclusive - 1].second
            var slice = fuzzyBase.substring(baseStart, baseEnd)
            for (rep in group.items.sortedByDescending { it.start }) {
                val localStart = rep.start - baseStart
                slice = slice.substring(0, localStart) + rep.newText + slice.substring(localStart + rep.length)
            }
            LfReplacement(origStart, origEnd - origStart, slice)
        }
    }

    private fun lineSpans(text: String): List<Pair<Int, Int>> {
        if (text.isEmpty()) return emptyList()
        val spans = mutableListOf<Pair<Int, Int>>()
        var start = 0
        for (i in text.indices) {
            if (text[i] == '\n') {
                spans += start to (i + 1)
                start = i + 1
            }
        }
        if (start < text.length) spans += start to text.length
        return spans
    }

    private fun lineIndexAt(spans: List<Pair<Int, Int>>, offset: Int): Int {
        for (i in spans.indices) {
            if (offset >= spans[i].first && offset < spans[i].second) return i
        }
        return (spans.size - 1).coerceAtLeast(0)
    }

    /** 将 LF 坐标的替换精确映射回原始文本（含 CRLF/CR 保留）。 */
    private fun mapToOriginalSpans(
        original: String,
        replacements: List<LfReplacement>,
    ): List<TextReplacementSpan> {
        var crlfBefore = 0
        var nextCrlf = original.indexOf("\r\n")
        fun toOriginalOffset(lfOffset: Int): Int {
            while (nextCrlf != -1 && nextCrlf - crlfBefore < lfOffset) {
                crlfBefore++
                nextCrlf = original.indexOf("\r\n", nextCrlf + 2)
            }
            return (lfOffset + crlfBefore).coerceIn(0, original.length)
        }
        return replacements.map { rep ->
            val origStart = toOriginalOffset(rep.start)
            val origEnd = toOriginalOffset(rep.start + rep.length)
            val ending = lineEndingAt(original, origStart)
            val adaptedNew = if (ending == "\n") rep.newText else rep.newText.replace("\n", ending)
            TextReplacementSpan(origStart, origEnd, adaptedNew)
        }
    }

    private fun applyReplacementsToOriginal(
        original: String,
        replacements: List<LfReplacement>,
    ): String {
        val spans = mapToOriginalSpans(original, replacements)
        return buildString(original.length) {
            var pos = 0
            for (span in spans) {
                append(original, pos, span.start)
                append(span.newText)
                pos = span.endExclusive
            }
            append(original, pos, original.length)
        }
    }

    private fun lineEndingAt(content: String, offset: Int): String {
        var lf = content.indexOf('\n', offset)
        if (lf < 0) lf = content.lastIndexOf('\n', offset.coerceAtMost((content.length - 1).coerceAtLeast(0)))
        if (lf < 0) return if ('\r' in content) "\r" else "\n"
        return if (lf > 0 && content[lf - 1] == '\r') "\r\n" else "\n"
    }

    private fun normalizeToLf(text: String): String =
        text.replace("\r\n", "\n").replace('\r', '\n')

    private fun normalizeForFuzzyMatch(text: String): String {
        val nfkc = Normalizer.normalize(text, Normalizer.Form.NFKC)
        return buildString(nfkc.length) {
            val lines = nfkc.split('\n')
            lines.forEachIndexed { idx, line ->
                if (idx > 0) append('\n')
                val trimmed = line.trimEnd()
                for (ch in trimmed) {
                    append(
                        when (ch) {
                            '\u2018', '\u2019', '\u201A', '\u201B' -> '\''
                            '\u201C', '\u201D', '\u201E', '\u201F' -> '"'
                            '\u2010', '\u2011', '\u2012', '\u2013', '\u2014', '\u2015', '\u2212' -> '-'
                            '\u00A0', '\u2002', '\u2003', '\u2004', '\u2005', '\u2006',
                            '\u2007', '\u2008', '\u2009', '\u200A', '\u202F', '\u205F', '\u3000' -> ' '
                            else -> ch
                        },
                    )
                }
            }
        }
    }

    private fun regularFile(path: String): FileToolStat {
        val stat = backend.stat(backend.resolve(path))
        if (stat.kind != FileToolKind.FILE) throw FileToolException("NOT_REGULAR_FILE", "目标不是普通文件")
        return stat
    }

    private fun validateUtf8String(content: String) {
        if (!Charsets.UTF_8.newEncoder().canEncode(content)) {
            throw FileToolException("NOT_UTF8_TEXT", "文本包含无效 Unicode 字符")
        }
    }

    private fun encodeUtf8(content: String): ByteArray {
        validateUtf8String(content)
        return content.toByteArray(Charsets.UTF_8)
    }

    private fun decodeStrictUtf8(bytes: ByteArray): String = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (_: CharacterCodingException) {
        throw FileToolException("NOT_UTF8_TEXT", "内容不是有效 UTF-8 文本")
    }

    private fun base(tool: String): JSONObject = JSONObject().put("ok", true).put("tool", tool)
        .put("environment", backend.environment).put("identity", backend.identity)

    private data class LfReplacement(
        val start: Int,
        val length: Int,
        val newText: String,
    )

    private companion object {
        const val DEFAULT_READ_BYTES = 50_000
        const val MAX_READ_OUTPUT_BYTES = 65_536
        const val SCAN_CHUNK_BYTES = 65_536
        const val DEFAULT_READ_LINES = 2_000
        const val MAX_READ_LINES = 2_000
        const val MAX_EDIT_FILE_BYTES = 16 * 1024 * 1024L
        const val MAX_DIRECTORY_JSON_CHARS = 16_000
    }
}

internal fun FileToolStat.toJson(): JSONObject = JSONObject().put("path", path).put("name", name)
    .put("kind", kind.wireName).put("size_bytes", sizeBytes).put("revision", revision)

internal inline fun fileToolOperation(tool: String, block: () -> JSONObject): String = try {
    block().toString()
} catch (error: FileToolException) {
    JSONObject().put("ok", false).put("tool", tool).put("code", error.code).put("message", error.message).toString()
} catch (_: NoSuchFileException) {
    JSONObject().put("ok", false).put("tool", tool).put("code", "FILE_NOT_FOUND").put("message", "文件或目录不存在").toString()
} catch (_: AccessDeniedException) {
    JSONObject().put("ok", false).put("tool", tool).put("code", "FILE_ACCESS_DENIED").put("message", "文件访问未授权").toString()
} catch (_: SecurityException) {
    JSONObject().put("ok", false).put("tool", tool).put("code", "FILE_ACCESS_DENIED").put("message", "文件访问未授权").toString()
} catch (_: IllegalArgumentException) {
    JSONObject().put("ok", false).put("tool", tool).put("code", "INVALID_ARGUMENT").put("message", "文件工具参数无效").toString()
} catch (_: IOException) {
    JSONObject().put("ok", false).put("tool", tool).put("code", "FILE_IO_ERROR").put("message", "文件读写失败，请检查当前授权和文件状态").toString()
}
