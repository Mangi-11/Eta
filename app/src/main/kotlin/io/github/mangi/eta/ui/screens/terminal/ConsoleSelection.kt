package io.github.mangi.eta.ui.screens.terminal

import io.github.mangi.eta.agent.terminal.TerminalScreenBuffer.Cell
import io.github.mangi.eta.agent.terminal.TerminalScreenBuffer.RenderLine

internal data class ConsoleCellPosition(val lineIndex: Int, val col: Int) : Comparable<ConsoleCellPosition> {
    override fun compareTo(other: ConsoleCellPosition): Int =
        if (lineIndex == other.lineIndex) col.compareTo(other.col) else lineIndex.compareTo(other.lineIndex)
}

/** Inclusive endpoints, with columns measured in terminal cells. */
internal data class ConsoleSelectionRange(val first: ConsoleCellPosition, val second: ConsoleCellPosition) {
    val start = minOf(first, second)
    val end = maxOf(first, second)

    fun columnsIn(lineIndex: Int, cells: List<Cell>): IntRange? {
        if (lineIndex !in start.lineIndex..end.lineIndex || cells.isEmpty()) return null
        val firstCol = if (lineIndex == start.lineIndex) cells.glyphStart(start.col) else 0
        val lastCol = if (lineIndex == end.lineIndex) cells.glyphStart(end.col) else cells.lastIndex
        return firstCol..lastCol
    }

    fun text(lines: List<RenderLine>): String =
        lines.subList(start.lineIndex, end.lineIndex + 1).mapIndexed { index, line ->
            buildString {
                val columns = columnsIn(start.lineIndex + index, line.cells) ?: return@buildString
                for (col in columns) {
                    val cell = line.cells[col]
                    if (!cell.continuation) append(cell.text)
                }
            }.trimEnd(' ')
        }.joinToString("\n")

    fun extendTokenTo(position: ConsoleCellPosition): ConsoleSelectionRange = when {
        position < start -> ConsoleSelectionRange(position, end)
        position > end -> ConsoleSelectionRange(start, position)
        else -> this
    }

    companion object {
        fun token(line: RenderLine, position: ConsoleCellPosition): ConsoleSelectionRange {
            val cells = line.cells
            val col = cells.glyphStart(position.col)
            var first = col
            var last = col
            if (cells[col].text.isBlank()) {
                val lastContent = cells.indexOfLast { !it.continuation && it.text.isNotBlank() }
                if (lastContent >= 0) {
                    first = 0
                    last = lastContent
                }
            } else {
                while (first > 0) {
                    val previous = cells.glyphStart(first - 1)
                    if (cells[previous].text.isBlank()) break
                    first = previous
                }
                while (true) {
                    val next = cells.glyphEnd(last) + 1
                    if (next >= cells.size || cells[next].text.isBlank()) break
                    last = next
                }
            }
            return ConsoleSelectionRange(position.copy(col = first), position.copy(col = last))
        }

        fun all(lines: List<RenderLine>): ConsoleSelectionRange = ConsoleSelectionRange(
            ConsoleCellPosition(0, 0),
            ConsoleCellPosition(lines.lastIndex, lines.last().cells.glyphStart(lines.last().cells.lastIndex)),
        )
    }
}

internal fun List<Cell>.glyphStart(col: Int): Int {
    val clamped = col.coerceIn(0, lastIndex)
    return if (clamped > 0 && this[clamped].continuation) clamped - 1 else clamped
}

internal fun List<Cell>.glyphEnd(startCol: Int): Int =
    if (getOrNull(startCol + 1)?.continuation == true) startCol + 1 else startCol
