package io.github.mangi.eta.agent.terminal

/**
 * 终端选区文本提取、选词边界与链接识别纯函数，不依赖 Android/Compose。
 */

/**
 * 按起止行列（含端点）提取选中文本：
 * - 自动归一化反向选区；
 * - 正确处理宽字符及其 continuation 占位格；
 * - 裁剪行尾多余空白网格填充；
 * - `wrapped == true` 的软换行无缝拼接，不插入伪 `\n`。
 */
internal fun extractSelectionText(
    lines: List<TerminalScreenBuffer.RenderLine>,
    startRow: Int,
    startCol: Int,
    endRow: Int,
    endCol: Int,
): String {
    if (lines.isEmpty()) return ""
    var r0 = startRow.coerceIn(0, lines.lastIndex)
    var c0 = startCol
    var r1 = endRow.coerceIn(0, lines.lastIndex)
    var c1 = endCol
    if (r0 > r1 || (r0 == r1 && c0 > c1)) {
        val tmpR = r0
        val tmpC = c0
        r0 = r1
        c0 = c1
        r1 = tmpR
        c1 = tmpC
    }

    val out = StringBuilder()
    for (row in r0..r1) {
        val line = lines[row]
        val cells = line.cells
        val isLastRow = row == r1
        if (cells.isNotEmpty()) {
            val rawFrom = if (row == r0) c0 else 0
            val rawTo = if (isLastRow) c1 else cells.lastIndex
            if (rawFrom <= cells.lastIndex && rawTo >= 0) {
                var from = rawFrom.coerceIn(0, cells.lastIndex)
                val to = rawTo.coerceIn(0, cells.lastIndex)
                if (from <= to) {
                    if (cells[from].continuation && from > 0) from--
                    val lineText = StringBuilder(to - from + 1)
                    for (col in from..to) {
                        val cell = cells[col]
                        if (!cell.continuation) lineText.append(cell.text)
                    }
                    // 软换行延续到下一行时保留行尾真实空格；显式换行或落在行尾填充区时裁剪尾随空格。
                    val shouldTrimTrailingSpaces = if (!isLastRow) {
                        !line.wrapped
                    } else {
                        to >= lastNonSpaceCol(cells)
                    }
                    if (shouldTrimTrailingSpaces) {
                        var len = lineText.length
                        while (len > 0 && lineText[len - 1] == ' ') len--
                        lineText.setLength(len)
                    }
                    out.append(lineText)
                }
            }
        }
        if (!isLastRow && !line.wrapped) {
            out.append('\n')
        }
    }
    return out.toString()
}

/**
 * 计算长按/双击在 [line] 第 [col] 列处的选词列区间（含宽字符 continuation 列）：
 * 优先匹配 OSC 8 超链接与 `http(s)://` URL，其次按路径/英文标识符或连续中文词段扩展；
 * 落在空白或越界时返回 null。
 */
internal fun wordRangeAt(line: TerminalScreenBuffer.RenderLine, col: Int): IntRange? {
    val cells = line.cells
    if (col !in cells.indices) return null
    val anchor = resolveCellLead(cells, col)
    val anchorCell = cells[anchor]
    if (anchorCell.text.isBlank()) return null

    // 1. OSC 8 显式超链接：整段选中。
    val hyperlink = anchorCell.hyperlink?.takeIf { it.isNotBlank() }
    if (hyperlink != null) {
        var left = anchor
        while (left > 0 && cells[resolveCellLead(cells, left - 1)].hyperlink == hyperlink) {
            left = resolveCellLead(cells, left - 1)
        }
        var right = cellEndCol(cells, anchor)
        while (right + 1 < cells.size && cells[right + 1].hyperlink == hyperlink) {
            right = cellEndCol(cells, right + 1)
        }
        return left..right
    }

    // 2. 纯文本 http:// / https:// URL：完整选中（不含尾部标点与多余闭括号）。
    findPlainUrlAt(line, anchor)?.let { return it.colRange }

    // 3. 按字符类别向左右扩展（路径/标识符、连续中文词段、或单个符号）。
    val kind = classifyCell(anchorCell)
    if (kind == TokenKind.OTHER) {
        return anchor..cellEndCol(cells, anchor)
    }

    var left = anchor
    while (left > 0) {
        val prevLead = resolveCellLead(cells, left - 1)
        if (classifyCell(cells[prevLead]) != kind) break
        left = prevLead
    }
    var right = cellEndCol(cells, anchor)
    while (right + 1 < cells.size) {
        val nextLead = right + 1
        if (classifyCell(cells[nextLead]) != kind) break
        right = cellEndCol(cells, nextLead)
    }

    // 英文/路径词段去掉句末单个尾随句点（保留 `..`、`/.` 等相对路径）；若用户直接点在句点上则只选该句点。
    if (kind == TokenKind.WORD_OR_PATH && right > left && cells[right].text == ".") {
        val prevText = cells[resolveCellLead(cells, right - 1)].text
        if (prevText != "." && prevText != "/") {
            if (anchor == right) return right..right
            right = cellEndCol(cells, resolveCellLead(cells, right - 1))
        }
    }

    return left..right
}

/**
 * 识别 [line] 第 [col] 列对应的链接目标：
 * 优先返回单元格附着的 OSC 8 `hyperlink`，否则识别覆盖该列的 `http://` / `https://` 链接并剔除尾部标点与多余括号。
 */
internal fun linkAt(line: TerminalScreenBuffer.RenderLine, col: Int): String? {
    val cells = line.cells
    if (col !in cells.indices) return null
    val anchor = resolveCellLead(cells, col)
    cells[anchor].hyperlink?.takeIf { it.isNotBlank() }?.let { return it }
    return findPlainUrlAt(line, anchor)?.url
}

private enum class TokenKind {
    WORD_OR_PATH,
    CJK_WORD,
    OTHER,
}

private data class UrlMatch(
    val colRange: IntRange,
    val url: String,
)

private fun resolveCellLead(cells: List<TerminalScreenBuffer.Cell>, col: Int): Int =
    if (cells[col].continuation && col > 0) col - 1 else col

private fun cellEndCol(cells: List<TerminalScreenBuffer.Cell>, leadCol: Int): Int =
    if (leadCol + 1 < cells.size && cells[leadCol + 1].continuation) leadCol + 1 else leadCol

private fun lastNonSpaceCol(cells: List<TerminalScreenBuffer.Cell>): Int {
    for (i in cells.lastIndex downTo 0) {
        val cell = cells[i]
        if (cell.continuation) return i
        if (cell.text.isNotEmpty() && cell.text != " ") return i
    }
    return -1
}

private fun classifyCell(cell: TerminalScreenBuffer.Cell): TokenKind {
    if (cell.text.isBlank()) return TokenKind.OTHER
    val cp = cell.text.codePointAt(0)
    return when {
        isCjkWordCodePoint(cp) -> TokenKind.CJK_WORD
        isWordOrPathCodePoint(cp) -> TokenKind.WORD_OR_PATH
        else -> TokenKind.OTHER
    }
}

private fun isCjkWordCodePoint(cp: Int): Boolean =
    cp in 0x3400..0x4DBF || // CJK Ext A
        cp in 0x4E00..0x9FFF || // CJK Unified
        cp in 0xF900..0xFAFF || // CJK Compatibility Ideographs
        cp in 0x3040..0x309F || // Hiragana
        cp in 0x30A0..0x30FF || // Katakana
        cp in 0xAC00..0xD7AF || // Hangul Syllables
        cp in 0x20000..0x2FFFD ||
        cp in 0x30000..0x3FFFD

private fun isWordOrPathCodePoint(cp: Int): Boolean =
    cp in 'a'.code..'z'.code ||
        cp in 'A'.code..'Z'.code ||
        cp in '0'.code..'9'.code ||
        cp == '_'.code ||
        cp == '-'.code ||
        cp == '.'.code ||
        cp == '/'.code ||
        cp == '~'.code ||
        cp == '+'.code ||
        cp == '@'.code ||
        (cp >= 0x80 && !isCjkPunctuation(cp) && Character.isLetterOrDigit(cp))

private fun isCjkPunctuation(cp: Int): Boolean =
    cp in 0x3000..0x303F || // CJK 标点与符号
        cp in 0xFE30..0xFE4F ||
        cp in 0xFF00..0xFF60 || // 全角 ASCII 与标点
        cp in 0xFFE0..0xFFEE ||
        cp in 0x2018..0x201F // 弯引号

private fun findPlainUrlAt(line: TerminalScreenBuffer.RenderLine, anchorCol: Int): UrlMatch? {
    val cells = line.cells
    val text = StringBuilder(cells.size)
    val startCols = ArrayList<Int>(cells.size)
    val endCols = ArrayList<Int>(cells.size)

    for (c in cells.indices) {
        val cell = cells[c]
        if (cell.continuation) continue
        val endCol = cellEndCol(cells, c)
        val cellText = cell.text
        for (i in cellText.indices) {
            text.append(cellText[i])
            startCols.add(c)
            endCols.add(endCol)
        }
    }

    val raw = text.toString()
    var searchFrom = 0
    while (searchFrom < raw.length) {
        val httpIdx = raw.indexOf("http://", searchFrom)
        val httpsIdx = raw.indexOf("https://", searchFrom)
        val start = when {
            httpIdx < 0 && httpsIdx < 0 -> break
            httpIdx < 0 -> httpsIdx
            httpsIdx < 0 -> httpIdx
            else -> minOf(httpIdx, httpsIdx)
        }
        val schemeLen = if (raw.startsWith("https://", start)) 8 else 7

        // 避免匹配嵌入英文标识符中的片段（如 `myhttp://`），但允许中文后紧跟 URL。
        if (start > 0 && isAsciiIdentifierChar(raw[start - 1])) {
            searchFrom = start + schemeLen
            continue
        }

        var end = start + schemeLen
        while (end < raw.length) {
            val cp = raw.codePointAt(end)
            if (!isUrlCandidateChar(cp)) break
            end += Character.charCount(cp)
        }

        val trimmedEnd = trimTrailingUrlNoise(raw, start, end)
        if (trimmedEnd > start + schemeLen && raw[start + schemeLen] != '/') {
            val colStart = startCols[start]
            val colEnd = endCols[trimmedEnd - 1]
            if (anchorCol in colStart..colEnd) {
                return UrlMatch(colStart..colEnd, raw.substring(start, trimmedEnd))
            }
        }
        searchFrom = maxOf(end, start + schemeLen)
    }
    return null
}

private fun isAsciiIdentifierChar(ch: Char): Boolean =
    ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '_'

private fun isUrlCandidateChar(cp: Int): Boolean {
    if (cp <= 0x20 || cp == 0x7F) return false
    if (cp == '<'.code || cp == '>'.code || cp == '"'.code || cp == '`'.code) return false
    if (isCjkPunctuation(cp) || isCjkWordCodePoint(cp)) return false
    return !Character.isWhitespace(cp)
}

/**
 * 迭代剥离 URL 尾部的句末标点与不成对闭括号，同时保留路径中成对出现的括号。
 */
private fun trimTrailingUrlNoise(text: String, start: Int, end: Int): Int {
    var cursor = end
    while (cursor > start) {
        val last = text[cursor - 1]
        val shouldDrop = when (last) {
            '.', ',', ';', ':', '!', '?', '\'', '"', '`' -> true
            ')' -> countChar(text, start, cursor, ')') > countChar(text, start, cursor, '(')
            ']' -> countChar(text, start, cursor, ']') > countChar(text, start, cursor, '[')
            '}' -> countChar(text, start, cursor, '}') > countChar(text, start, cursor, '{')
            else -> false
        }
        if (!shouldDrop) break
        cursor--
    }
    return cursor
}

private fun countChar(text: String, start: Int, end: Int, target: Char): Int {
    var count = 0
    for (i in start until end) {
        if (text[i] == target) count++
    }
    return count
}
