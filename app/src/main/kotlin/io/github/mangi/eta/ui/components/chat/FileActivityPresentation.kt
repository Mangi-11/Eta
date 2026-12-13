package io.github.mangi.eta.ui.components.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.overlay.toolDisplayName
import io.github.mangi.eta.agent.terminal.files.DiffLine
import io.github.mangi.eta.agent.terminal.files.DiffLineKind
import io.github.mangi.eta.agent.terminal.files.FileActivityPayload

/** 折叠行右侧的紧凑徽标：始终保留在标题右侧，不被窄屏省略截断。 */
@Immutable
internal sealed interface ToolRowBadgeUi {
    @Immutable
    data class DiffStat(val added: Int, val removed: Int) : ToolRowBadgeUi

    @Immutable
    data class AddedCount(val added: Int) : ToolRowBadgeUi

    @Immutable
    data class MutedText(val text: String) : ToolRowBadgeUi

    @Immutable
    data class ErrorPill(val text: String) : ToolRowBadgeUi
}

@Immutable
internal data class FileActivityRowPresentation(
    val title: String,
    val subtitle: String?,
    val badge: ToolRowBadgeUi?,
    val sheetTitle: String,
)

@Immutable
internal sealed interface InlineDiffItem {
    @Immutable
    data class Line(val diffLine: DiffLine) : InlineDiffItem

    @Immutable
    data class Fold(val hiddenLines: Int) : InlineDiffItem
}

@Immutable
internal data class InlineDiffSlice(
    val items: List<InlineDiffItem>,
    val hiddenLines: Int,
)

@Immutable
internal sealed interface InlineTextLineItem {
    @Immutable
    data class Line(val textLine: FileActivityPayload.TextLine) : InlineTextLineItem

    @Immutable
    data class Gap(val hiddenLines: Int) : InlineTextLineItem
}

@Immutable
internal data class InlineTextSlice(
    val items: List<InlineTextLineItem>,
    val hiddenLines: Int,
)

@Immutable
internal sealed interface InlineGrepItem {
    @Immutable
    data class FileHeader(val path: String, val matchCount: Int) : InlineGrepItem

    @Immutable
    data class Match(val line: Long, val text: String) : InlineGrepItem

    @Immutable
    data class Fold(val hiddenMatches: Int) : InlineGrepItem
}

@Immutable
internal data class InlineGrepSlice(
    val items: List<InlineGrepItem>,
    val hiddenMatches: Int,
)

@Immutable
internal sealed interface InlineEntryItem {
    @Immutable
    data class Entry(val item: FileActivityPayload.FileEntryItem) : InlineEntryItem

    @Immutable
    data class Fold(val hiddenItems: Int) : InlineEntryItem
}

@Immutable
internal data class InlineEntrySlice(
    val items: List<InlineEntryItem>,
    val hiddenItems: Int,
)

@Composable
internal fun rememberFileActivityRowPresentation(
    payload: FileActivityPayload,
    argumentsSummary: String,
    outcome: String?,
    running: Boolean,
    failed: Boolean,
): FileActivityRowPresentation {
    val fileName = payload.fileName
    val fallbackTitle = argumentsSummary.ifBlank { toolDisplayName(payload.tool) }
    val title = when (payload.tool) {
        "edit_file" -> if (fileName.isNotBlank()) {
            stringResource(R.string.file_activity_title_edit, fileName)
        } else {
            fallbackTitle
        }
        "write_file" -> if (fileName.isNotBlank()) {
            val res = if (payload.mode == "append") {
                R.string.file_activity_title_append
            } else {
                R.string.file_activity_title_write
            }
            stringResource(res, fileName)
        } else {
            fallbackTitle
        }
        "read_file" -> if (fileName.isNotBlank()) {
            val base = stringResource(R.string.file_activity_title_read, fileName)
            val start = payload.startLine
            val end = payload.endLine
            when {
                start != null && end != null -> "$base :$start–$end"
                start != null -> "$base :$start+"
                else -> base
            }
        } else {
            fallbackTitle
        }
        "grep_files" -> if (payload.query.isNotBlank()) {
            stringResource(R.string.file_activity_title_grep, payload.query)
        } else {
            fallbackTitle
        }
        "glob_files" -> if (payload.query.isNotBlank()) {
            stringResource(R.string.file_activity_title_glob, payload.query)
        } else {
            fallbackTitle
        }
        "list_directory" -> {
            val dirName = fileName.ifBlank { "/" }
            stringResource(R.string.file_activity_title_list, dirName)
        }
        "stat_file" -> if (fileName.isNotBlank()) {
            stringResource(R.string.file_activity_title_stat, fileName)
        } else {
            fallbackTitle
        }
        else -> fallbackTitle
    }

    val sheetTitle = when {
        fileName.isNotBlank() -> fileName
        payload.query.isNotBlank() -> title
        else -> fallbackTitle
    }

    val badge = if (failed) {
        null
    } else {
        when (payload.tool) {
            "edit_file" -> if (payload.addedLines > 0 || payload.removedLines > 0) {
                ToolRowBadgeUi.DiffStat(payload.addedLines, payload.removedLines)
            } else {
                null
            }
            "write_file" -> {
                val count = payload.lineCount ?: payload.addedLines
                when {
                    count > 0 -> ToolRowBadgeUi.AddedCount(count)
                    payload.bytes != null -> ToolRowBadgeUi.MutedText(FileActivityPayload.formatByteSize(payload.bytes))
                    else -> null
                }
            }
            "read_file" -> {
                val count = payload.lineCount
                when {
                    count != null && count > 0 -> ToolRowBadgeUi.MutedText(
                        pluralStringResource(R.plurals.file_activity_badge_lines, count, count),
                    )
                    payload.bytes != null -> ToolRowBadgeUi.MutedText(FileActivityPayload.formatByteSize(payload.bytes))
                    else -> null
                }
            }
            "grep_files" -> if (payload.totalCount > 0) {
                ToolRowBadgeUi.MutedText(
                    pluralStringResource(R.plurals.file_activity_badge_matches, payload.totalCount, payload.totalCount),
                )
            } else {
                null
            }
            "glob_files" -> if (payload.totalCount > 0) {
                ToolRowBadgeUi.MutedText(
                    pluralStringResource(R.plurals.file_activity_badge_files, payload.totalCount, payload.totalCount),
                )
            } else {
                null
            }
            "list_directory" -> if (payload.totalCount > 0) {
                ToolRowBadgeUi.MutedText(
                    pluralStringResource(R.plurals.file_activity_badge_items, payload.totalCount, payload.totalCount),
                )
            } else {
                null
            }
            "stat_file" -> payload.bytes?.let {
                ToolRowBadgeUi.MutedText(FileActivityPayload.formatByteSize(it))
            }
            else -> null
        }
    }

    val envLabel = "Linux".takeIf { payload.environment.equals("linux", ignoreCase = true) }
    val shortDir = shortParentDir(payload.path)
    val truncatedLabel = stringResource(R.string.trace_res_truncated).takeIf { payload.truncated }

    val subtitle = when {
        failed -> outcome
        running -> listOfNotNull(envLabel, shortDir.takeIf { it.isNotBlank() }).joinToString(" · ")
            .takeIf { it.isNotBlank() }
        else -> when (payload.tool) {
            "edit_file" -> buildList {
                if (payload.replacements > 1) {
                    add(pluralStringResource(R.plurals.file_activity_replacements, payload.replacements, payload.replacements))
                }
                if (shortDir.isNotBlank()) add(shortDir)
                envLabel?.let(::add)
                truncatedLabel?.let(::add)
            }.joinToString(" · ").takeIf { it.isNotBlank() }
            "write_file" -> buildList {
                val hasLineBadge = (payload.lineCount ?: payload.addedLines) > 0
                if (shortDir.isNotBlank()) add(shortDir)
                if (hasLineBadge) payload.bytes?.let { add(FileActivityPayload.formatByteSize(it)) }
                envLabel?.let(::add)
            }.joinToString(" · ").takeIf { it.isNotBlank() } ?: outcome
            "read_file" -> buildList {
                val hasLineBadge = (payload.lineCount ?: 0) > 0
                if (shortDir.isNotBlank()) add(shortDir)
                if (hasLineBadge) payload.bytes?.let { add(FileActivityPayload.formatByteSize(it)) }
                envLabel?.let(::add)
                truncatedLabel?.let(::add)
            }.joinToString(" · ").takeIf { it.isNotBlank() } ?: outcome
            "grep_files" -> buildList {
                if (payload.totalCount == 0) {
                    add(stringResource(R.string.trace_res_no_matches))
                } else if (payload.fileCount > 0) {
                    add(pluralStringResource(R.plurals.file_activity_matched_files, payload.fileCount, payload.fileCount))
                }
                if (payload.glob.isNotBlank()) add(payload.glob)
                val scopeDir = shortPathTail(payload.path, maxSegments = 2)
                if (scopeDir.isNotBlank()) add(scopeDir)
                envLabel?.let(::add)
                truncatedLabel?.let(::add)
            }.joinToString(" · ").takeIf { it.isNotBlank() }
            "glob_files" -> buildList {
                if (payload.totalCount == 0) add(stringResource(R.string.trace_file_no_files))
                val scopeDir = shortPathTail(payload.path, maxSegments = 2)
                if (scopeDir.isNotBlank()) add(scopeDir)
                envLabel?.let(::add)
                truncatedLabel?.let(::add)
            }.joinToString(" · ").takeIf { it.isNotBlank() }
            "list_directory" -> buildList {
                if (payload.totalCount == 0) add(stringResource(R.string.trace_file_dir_empty))
                if (shortDir.isNotBlank()) add(shortDir)
                envLabel?.let(::add)
                truncatedLabel?.let(::add)
            }.joinToString(" · ").takeIf { it.isNotBlank() }
            "stat_file" -> buildList {
                val kindLabel = localizedFileKind(payload.fileKind)
                if (kindLabel.isNotBlank()) add(kindLabel)
                if (shortDir.isNotBlank()) add(shortDir)
                envLabel?.let(::add)
            }.joinToString(" · ").takeIf { it.isNotBlank() } ?: outcome
            else -> outcome
        }
    }

    return FileActivityRowPresentation(
        title = title,
        subtitle = subtitle,
        badge = badge,
        sheetTitle = sheetTitle,
    )
}

@Composable
internal fun localizedFileKind(kind: String): String = when (kind.lowercase()) {
    "file" -> stringResource(R.string.file_activity_kind_file)
    "directory" -> stringResource(R.string.trace_file_kind_dir)
    "symlink" -> stringResource(R.string.trace_file_kind_symlink)
    "" -> ""
    else -> stringResource(R.string.trace_file_kind_other)
}

internal fun shortParentDir(path: String): String {
    val trimmed = path.trim().trimEnd('/')
    val slash = trimmed.lastIndexOf('/')
    if (slash <= 0) return ""
    val parent = trimmed.substring(0, slash)
    return shortPathTail(parent, maxSegments = 2)
}

internal fun shortPathTail(path: String, maxSegments: Int = 2): String {
    val normalized = path.trim().trimEnd('/')
    if (normalized.isEmpty()) return ""
    val segments = normalized.split('/').filter { it.isNotEmpty() }
    if (segments.isEmpty()) return if (normalized.startsWith('/')) "/" else ""
    if (segments.size <= maxSegments) {
        return if (normalized.startsWith('/')) "/${segments.joinToString("/")}" else segments.joinToString("/")
    }
    return "…/${segments.takeLast(maxSegments).joinToString("/")}"
}

/** 卡片顶栏优先保留末尾文件名，避免长路径在窄屏被截掉最关键的文件名。 */
internal fun compactDisplayPath(path: String, maxChars: Int = 46): String {
    val trimmed = path.trim()
    if (trimmed.length <= maxChars) return trimmed
    val segments = trimmed.trimEnd('/').split('/').filter { it.isNotEmpty() }
    if (segments.size <= 1) return "…" + trimmed.takeLast((maxChars - 1).coerceAtLeast(1))
    val kept = ArrayDeque<String>()
    var len = 2 // "…/"
    for (index in segments.lastIndex downTo 0) {
        val seg = segments[index]
        val extra = seg.length + if (kept.isEmpty()) 0 else 1
        if (kept.isNotEmpty() && len + extra > maxChars) break
        kept.addFirst(seg)
        len += extra
    }
    val tail = kept.joinToString("/")
    return if (kept.size == segments.size) {
        if (trimmed.startsWith('/')) "/$tail" else tail
    } else {
        "…/$tail"
    }
}

internal fun sliceDiffForInline(
    diffLines: List<DiffLine>,
    head: Int = 5,
    tail: Int = 5,
): InlineDiffSlice {
    if (diffLines.size <= head + tail) {
        return InlineDiffSlice(
            items = diffLines.map(InlineDiffItem::Line),
            hiddenLines = 0,
        )
    }
    val headPart = diffLines.take(head).dropLastWhile { it.kind == DiffLineKind.HUNK_GAP }
    val tailPart = diffLines.takeLast(tail).dropWhile { it.kind == DiffLineKind.HUNK_GAP }
    val hidden = diffLines
        .subList(headPart.size, diffLines.size - tailPart.size)
        .count { it.kind != DiffLineKind.HUNK_GAP }
        .coerceAtLeast(1)
    val items = buildList {
        headPart.forEach { add(InlineDiffItem.Line(it)) }
        add(InlineDiffItem.Fold(hidden))
        tailPart.forEach { add(InlineDiffItem.Line(it)) }
    }
    return InlineDiffSlice(items = items, hiddenLines = hidden)
}

internal fun sliceTextLinesForInline(
    lines: List<FileActivityPayload.TextLine>,
    head: Int = 5,
    tail: Int = 5,
): InlineTextSlice {
    if (lines.size <= head + tail) {
        val items = expandTextLinesWithGaps(lines)
        return InlineTextSlice(items = items, hiddenLines = 0)
    }
    val headPart = lines.take(head)
    val tailPart = lines.takeLast(tail)
    val lastHeadNo = headPart.lastOrNull()?.lineNumber
    val firstTailNo = tailPart.firstOrNull()?.lineNumber
    val hidden = if (lastHeadNo != null && firstTailNo != null && firstTailNo > lastHeadNo + 1) {
        firstTailNo - lastHeadNo - 1
    } else {
        (lines.size - headPart.size - tailPart.size).coerceAtLeast(1)
    }
    val items = buildList {
        addAll(expandTextLinesWithGaps(headPart))
        add(InlineTextLineItem.Gap(hidden))
        addAll(expandTextLinesWithGaps(tailPart))
    }
    return InlineTextSlice(items = items, hiddenLines = hidden)
}

/** 识别传输预算首尾抽样造成的行号跳变，避免相邻展示不连续的源码行。 */
internal fun expandTextLinesWithGaps(lines: List<FileActivityPayload.TextLine>): List<InlineTextLineItem> {
    if (lines.isEmpty()) return emptyList()
    return buildList(lines.size + 1) {
        var prevNo: Int? = null
        lines.forEach { line ->
            val currentNo = line.lineNumber
            if (prevNo != null && currentNo != null && currentNo > prevNo + 1) {
                add(InlineTextLineItem.Gap(currentNo - prevNo - 1))
            }
            add(InlineTextLineItem.Line(line))
            prevNo = currentNo
        }
    }
}

internal fun sliceGrepForInline(
    groups: List<FileActivityPayload.GrepFileGroup>,
    head: Int = 4,
    tail: Int = 4,
): InlineGrepSlice {
    data class FlatMatch(
        val path: String,
        val groupCount: Int,
        val match: FileActivityPayload.GrepMatch,
    )
    val flat = groups.flatMap { group ->
        group.matches.map { match -> FlatMatch(group.path, group.matches.size, match) }
    }
    if (flat.size <= head + tail) {
        val items = buildList {
            groups.forEach { group ->
                add(InlineGrepItem.FileHeader(group.path, group.matches.size))
                group.matches.forEach { add(InlineGrepItem.Match(it.line, it.text)) }
            }
        }
        return InlineGrepSlice(items = items, hiddenMatches = 0)
    }
    val headItems = flat.take(head)
    val tailItems = flat.takeLast(tail)
    val hidden = (flat.size - headItems.size - tailItems.size).coerceAtLeast(1)
    val items = buildList {
        var lastHeader: String? = null
        headItems.forEach { entry ->
            if (entry.path != lastHeader) {
                add(InlineGrepItem.FileHeader(entry.path, entry.groupCount))
                lastHeader = entry.path
            }
            add(InlineGrepItem.Match(entry.match.line, entry.match.text))
        }
        add(InlineGrepItem.Fold(hidden))
        // 多文件结果被折叠隔开时，尾段重新补出所属文件头，防止归属混淆。
        var tailHeader: String? = if (groups.size == 1) lastHeader else null
        tailItems.forEach { entry ->
            if (entry.path != tailHeader) {
                add(InlineGrepItem.FileHeader(entry.path, entry.groupCount))
                tailHeader = entry.path
            }
            add(InlineGrepItem.Match(entry.match.line, entry.match.text))
        }
    }
    return InlineGrepSlice(items = items, hiddenMatches = hidden)
}

internal fun sliceEntriesForInline(
    entries: List<FileActivityPayload.FileEntryItem>,
    head: Int = 4,
    tail: Int = 4,
): InlineEntrySlice {
    if (entries.size <= head + tail) {
        return InlineEntrySlice(items = entries.map(InlineEntryItem::Entry), hiddenItems = 0)
    }
    val headPart = entries.take(head)
    val tailPart = entries.takeLast(tail)
    val hidden = (entries.size - headPart.size - tailPart.size).coerceAtLeast(1)
    val items = buildList {
        headPart.forEach { add(InlineEntryItem.Entry(it)) }
        add(InlineEntryItem.Fold(hidden))
        tailPart.forEach { add(InlineEntryItem.Entry(it)) }
    }
    return InlineEntrySlice(items = items, hiddenItems = hidden)
}

/** 终端命令折叠标题取首条非注释命令，便于手机端一眼扫清实际执行的指令。 */
internal fun extractTerminalFirstCommand(command: String?): String? {
    if (command.isNullOrBlank()) return null
    val lines = command.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
    if (lines.isEmpty()) return null
    val chosen = lines.firstOrNull { !it.startsWith('#') } ?: lines.first()
    val collapsed = chosen.replace(WHITESPACE_REGEX, " ").trim()
    return collapsed.takeIf { it.isNotEmpty() }
}

internal fun extractTerminalExitCode(resultSummary: String?): Int? {
    val firstLine = resultSummary?.lineSequence()?.firstOrNull()?.trim().orEmpty()
    if (firstLine.isEmpty()) return null
    val match = TERMINAL_EXIT_CODE_REGEX.find(firstLine) ?: return null
    return match.groupValues.getOrNull(1)?.toIntOrNull()
}

/** 当终端首行仅是退出码且已由右侧错误徽标表达时，副标题改取 stderr/stdout 末行细节。 */
internal fun terminalFailureDetailLine(resultSummary: String?): String? {
    val lines = resultSummary?.lines()?.map(String::trim)?.filter(String::isNotEmpty).orEmpty()
    if (lines.size <= 1) return null
    return lines.drop(1).lastOrNull { it != "…" }
}

private val WHITESPACE_REGEX = Regex("\\s+")
private val TERMINAL_EXIT_CODE_REGEX = Regex(
    pattern = "(?:退出码|退出碼|結束代碼|exit\\s+code)\\s*(-?\\d+)",
    option = RegexOption.IGNORE_CASE,
)
