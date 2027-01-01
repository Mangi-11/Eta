package io.github.mangi.eta.agent.terminal.files

internal enum class DiffLineKind(val wire: String) {
    CONTEXT("ctx"),
    ADD("add"),
    REMOVE("del"),
    HUNK_GAP("gap");

    companion object {
        fun fromWire(value: String): DiffLineKind =
            entries.firstOrNull { it.wire == value } ?: CONTEXT
    }
}

internal data class DiffLine(
    val kind: DiffLineKind,
    val oldLine: Int?,
    val newLine: Int?,
    val text: String,
)

internal data class ComputedFileDiff(
    val lines: List<DiffLine>,
    val addedLines: Int,
    val removedLines: Int,
    val truncated: Boolean,
)

/** 已定位到原文字符区间的单处替换（半开区间 `[start, endExclusive)`）。 */
internal data class TextReplacementSpan(
    val start: Int,
    val endExclusive: Int,
    val newText: String,
)

/**
 * 为精确文件编辑生成带真实 1-based 行号与上下文的统一 Diff。
 *
 * 仅对实际命中的局部区间运行有界 LCS，避免在大文件或大块替换时产生高内存占用。
 */
internal object FileActivityDiff {
    private const val CONTEXT_LINES = 2
    private const val MAX_LCS_CELLS = 40_000
    private const val MAX_OUTPUT_LINES = 120
    private const val MAX_LINE_CHARS = 320

    fun computeEditDiff(
        original: String,
        oldText: String,
        newText: String,
        replaceAll: Boolean,
        maxOutputLines: Int = MAX_OUTPUT_LINES,
    ): ComputedFileDiff {
        if (oldText.isEmpty()) {
            return ComputedFileDiff(emptyList(), addedLines = 0, removedLines = 0, truncated = false)
        }
        val spans = mutableListOf<TextReplacementSpan>()
        var cursor = 0
        while (true) {
            val found = original.indexOf(oldText, cursor)
            if (found < 0) break
            spans += TextReplacementSpan(found, found + oldText.length, newText)
            if (!replaceAll) break
            cursor = found + oldText.length
        }
        return computeSpansDiff(original, spans, maxOutputLines)
    }

    fun computeSpansDiff(
        original: String,
        replacements: List<TextReplacementSpan>,
        maxOutputLines: Int = MAX_OUTPUT_LINES,
    ): ComputedFileDiff {
        if (replacements.isEmpty()) {
            return ComputedFileDiff(emptyList(), addedLines = 0, removedLines = 0, truncated = false)
        }
        val sorted = replacements.sortedBy { it.start }
        val lineStarts = computeLineStarts(original)
        val lineCount = lineStarts.size
        fun lineStart(index: Int): Int = lineStarts[index]
        fun lineEndExclusive(index: Int): Int =
            if (index + 1 < lineCount) lineStarts[index + 1] else original.length

        fun lineOfChar(offset: Int): Int {
            var low = 0
            var high = lineCount - 1
            while (low <= high) {
                val mid = (low + high) ushr 1
                if (lineStarts[mid] <= offset) low = mid + 1 else high = mid - 1
            }
            return high.coerceIn(0, lineCount - 1)
        }

        data class MatchGroup(
            var startLine: Int,
            var endLine: Int,
            val spans: MutableList<TextReplacementSpan>,
        )

        val groups = mutableListOf<MatchGroup>()
        for (span in sorted) {
            val firstLine = lineOfChar(span.start.coerceIn(0, original.length))
            val lastChar = (span.endExclusive - 1).coerceAtLeast(span.start).coerceIn(0, original.length)
            val lastLine = lineOfChar(lastChar)
            val prev = groups.lastOrNull()
            if (prev != null && firstLine <= prev.endLine + CONTEXT_LINES * 2 + 1) {
                prev.endLine = maxOf(prev.endLine, lastLine)
                prev.spans += span
            } else {
                groups += MatchGroup(firstLine, lastLine, mutableListOf(span))
            }
        }

        val result = mutableListOf<DiffLine>()
        var totalAdded = 0
        var totalRemoved = 0
        var lineDelta = 0
        var truncated = false

        for ((groupIndex, group) in groups.withIndex()) {
            val contextStart = (group.startLine - CONTEXT_LINES).coerceAtLeast(0)
            val contextEnd = (group.endLine + CONTEXT_LINES).coerceAtMost(lineCount - 1)
            val sliceStartChar = lineStart(contextStart)
            val sliceEndChar = lineEndExclusive(contextEnd)
            val oldSlice = original.substring(sliceStartChar, sliceEndChar)
            val newSlice = buildString(oldSlice.length) {
                var pos = sliceStartChar
                for (span in group.spans) {
                    append(original, pos, span.start)
                    append(span.newText)
                    pos = span.endExclusive
                }
                append(original, pos, sliceEndChar)
            }

            val oldLines = splitLogicalLines(oldSlice)
            val newLines = splitLogicalLines(newSlice)
            val hunkDiff = diffLines(
                oldLines = oldLines,
                newLines = newLines,
                baseOldLine = contextStart + 1,
                baseNewLine = contextStart + 1 + lineDelta,
            )
            lineDelta += newLines.size - oldLines.size

            val trimmed = trimOuterContext(hunkDiff, CONTEXT_LINES)
            for (line in trimmed) {
                when (line.kind) {
                    DiffLineKind.ADD -> totalAdded++
                    DiffLineKind.REMOVE -> totalRemoved++
                    else -> Unit
                }
            }
            if (!truncated) {
                if (groupIndex > 0 && result.isNotEmpty()) {
                    if (result.size < maxOutputLines) {
                        result += DiffLine(DiffLineKind.HUNK_GAP, null, null, "")
                    } else {
                        truncated = true
                    }
                }
                for (line in trimmed) {
                    if (result.size >= maxOutputLines) {
                        truncated = true
                        break
                    }
                    result += line.copy(text = line.text.trimEnd('\r').clipLine(MAX_LINE_CHARS))
                }
            }
        }

        return ComputedFileDiff(
            lines = result,
            addedLines = totalAdded,
            removedLines = totalRemoved,
            truncated = truncated,
        )
    }

    /** 工具刚启动尚未读盘时，直接根据 old_text / new_text 生成无行号的轻量预览 Diff。 */
    fun computePreviewDiff(
        oldText: String,
        newText: String,
        maxOutputLines: Int = 40,
    ): ComputedFileDiff = computeBatchPreviewDiff(
        edits = if (oldText.isNotEmpty()) listOf(FileTextEdit(oldText, newText)) else emptyList(),
        maxOutputLines = maxOutputLines,
    )

    fun computeBatchPreviewDiff(
        edits: List<FileTextEdit>,
        maxOutputLines: Int = 40,
    ): ComputedFileDiff {
        if (edits.isEmpty()) return ComputedFileDiff(emptyList(), 0, 0, false)
        val out = mutableListOf<DiffLine>()
        var added = 0
        var removed = 0
        var truncated = false
        for ((index, edit) in edits.withIndex()) {
            val raw = diffLines(
                splitLogicalLines(edit.oldText),
                splitLogicalLines(edit.newText),
                baseOldLine = null,
                baseNewLine = null,
            )
            raw.forEach { line ->
                when (line.kind) {
                    DiffLineKind.ADD -> added++
                    DiffLineKind.REMOVE -> removed++
                    else -> Unit
                }
            }
            if (!truncated) {
                if (index > 0 && out.isNotEmpty()) {
                    if (out.size < maxOutputLines) {
                        out += DiffLine(DiffLineKind.HUNK_GAP, null, null, "")
                    } else {
                        truncated = true
                    }
                }
                for (line in raw) {
                    if (out.size >= maxOutputLines) {
                        truncated = true
                        break
                    }
                    out += line.copy(text = line.text.trimEnd('\r').clipLine(MAX_LINE_CHARS))
                }
            }
        }
        return ComputedFileDiff(
            lines = out,
            addedLines = added,
            removedLines = removed,
            truncated = truncated,
        )
    }

    internal fun splitLogicalLines(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        val normalized = if (text.endsWith('\n')) text.dropLast(1) else text
        return normalized.split('\n').map { it.trimEnd('\r') }
    }

    private fun computeLineStarts(text: String): IntArray {
        val starts = ArrayList<Int>(64)
        starts += 0
        for (i in text.indices) {
            if (text[i] == '\n' && i + 1 < text.length) {
                starts += i + 1
            }
        }
        return starts.toIntArray()
    }

    private fun trimOuterContext(lines: List<DiffLine>, keepContext: Int): List<DiffLine> {
        val firstChange = lines.indexOfFirst { it.kind == DiffLineKind.ADD || it.kind == DiffLineKind.REMOVE }
        if (firstChange < 0) return emptyList()
        val lastChange = lines.indexOfLast { it.kind == DiffLineKind.ADD || it.kind == DiffLineKind.REMOVE }
        val from = (firstChange - keepContext).coerceAtLeast(0)
        val to = (lastChange + keepContext).coerceAtMost(lines.lastIndex)
        return lines.subList(from, to + 1)
    }

    private fun diffLines(
        oldLines: List<String>,
        newLines: List<String>,
        baseOldLine: Int?,
        baseNewLine: Int?,
    ): List<DiffLine> {
        var prefix = 0
        val minLen = minOf(oldLines.size, newLines.size)
        while (prefix < minLen && oldLines[prefix] == newLines[prefix]) prefix++

        var suffix = 0
        while (
            suffix < (oldLines.size - prefix) &&
            suffix < (newLines.size - prefix) &&
            oldLines[oldLines.size - 1 - suffix] == newLines[newLines.size - 1 - suffix]
        ) {
            suffix++
        }

        val out = ArrayList<DiffLine>(oldLines.size + newLines.size)
        for (i in 0 until prefix) {
            out += DiffLine(
                kind = DiffLineKind.CONTEXT,
                oldLine = baseOldLine?.plus(i),
                newLine = baseNewLine?.plus(i),
                text = oldLines[i],
            )
        }

        val midOld = oldLines.subList(prefix, oldLines.size - suffix)
        val midNew = newLines.subList(prefix, newLines.size - suffix)
        val midOldBase = baseOldLine?.plus(prefix)
        val midNewBase = baseNewLine?.plus(prefix)

        if (midOld.isEmpty()) {
            midNew.forEachIndexed { idx, line ->
                out += DiffLine(DiffLineKind.ADD, null, midNewBase?.plus(idx), line)
            }
        } else if (midNew.isEmpty()) {
            midOld.forEachIndexed { idx, line ->
                out += DiffLine(DiffLineKind.REMOVE, midOldBase?.plus(idx), null, line)
            }
        } else if (midOld.size.toLong() * midNew.size.toLong() <= MAX_LCS_CELLS) {
            appendLcsDiff(out, midOld, midNew, midOldBase, midNewBase)
        } else {
            midOld.forEachIndexed { idx, line ->
                out += DiffLine(DiffLineKind.REMOVE, midOldBase?.plus(idx), null, line)
            }
            midNew.forEachIndexed { idx, line ->
                out += DiffLine(DiffLineKind.ADD, null, midNewBase?.plus(idx), line)
            }
        }

        val oldSuffixStart = oldLines.size - suffix
        val newSuffixStart = newLines.size - suffix
        for (i in 0 until suffix) {
            out += DiffLine(
                kind = DiffLineKind.CONTEXT,
                oldLine = baseOldLine?.plus(oldSuffixStart + i),
                newLine = baseNewLine?.plus(newSuffixStart + i),
                text = oldLines[oldSuffixStart + i],
            )
        }
        return out
    }

    private fun appendLcsDiff(
        out: MutableList<DiffLine>,
        oldLines: List<String>,
        newLines: List<String>,
        baseOldLine: Int?,
        baseNewLine: Int?,
    ) {
        val m = oldLines.size
        val n = newLines.size
        val cols = n + 1
        val dp = IntArray((m + 1) * cols)
        for (i in m - 1 downTo 0) {
            val rowOffset = i * cols
            val nextRowOffset = (i + 1) * cols
            for (j in n - 1 downTo 0) {
                dp[rowOffset + j] = if (oldLines[i] == newLines[j]) {
                    dp[nextRowOffset + j + 1] + 1
                } else {
                    maxOf(dp[nextRowOffset + j], dp[rowOffset + j + 1])
                }
            }
        }
        var i = 0
        var j = 0
        while (i < m && j < n) {
            when {
                oldLines[i] == newLines[j] -> {
                    out += DiffLine(DiffLineKind.CONTEXT, baseOldLine?.plus(i), baseNewLine?.plus(j), oldLines[i])
                    i++
                    j++
                }
                dp[(i + 1) * cols + j] >= dp[i * cols + j + 1] -> {
                    out += DiffLine(DiffLineKind.REMOVE, baseOldLine?.plus(i), null, oldLines[i])
                    i++
                }
                else -> {
                    out += DiffLine(DiffLineKind.ADD, null, baseNewLine?.plus(j), newLines[j])
                    j++
                }
            }
        }
        while (i < m) {
            out += DiffLine(DiffLineKind.REMOVE, baseOldLine?.plus(i), null, oldLines[i])
            i++
        }
        while (j < n) {
            out += DiffLine(DiffLineKind.ADD, null, baseNewLine?.plus(j), newLines[j])
            j++
        }
    }

    private fun String.clipLine(maxChars: Int): String =
        if (length <= maxChars) this else take(maxChars - 1) + "…"
}
