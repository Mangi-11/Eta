package io.github.mangi.eta.ui.screens.terminal

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.agent.terminal.TerminalScreenBuffer.RenderLine
import io.github.mangi.eta.ui.state.ConsoleFrame
import kotlin.math.abs

internal data class ConsoleGridSelection(
    val frame: ConsoleFrame,
    val range: ConsoleSelectionRange,
    val viewportHeight: Dp,
)

@Composable
internal fun Modifier.consoleGridGestures(
    listState: LazyListState,
    metrics: ConsoleCellMetrics,
    horizontalPadding: Dp,
    viewportHeight: Dp,
    frame: ConsoleFrame,
    selection: ConsoleGridSelection?,
    onStartSelection: (ConsoleGridSelection) -> Unit,
    onMoveSelection: (ConsoleSelectionRange) -> Unit,
    onDismissSelection: () -> Unit,
    onTap: () -> Unit,
    onScroll: (up: Boolean, col: Int, row: Int, steps: Int) -> Unit,
): Modifier {
    val currentHeight by rememberUpdatedState(viewportHeight)
    val currentFrame by rememberUpdatedState(frame)
    val currentSelection by rememberUpdatedState(selection)
    val startSelection by rememberUpdatedState(onStartSelection)
    val moveSelection by rememberUpdatedState(onMoveSelection)
    val dismissSelection by rememberUpdatedState(onDismissSelection)
    val tap by rememberUpdatedState(onTap)
    val scroll by rememberUpdatedState(onScroll)

    return pointerInput(listState, metrics, horizontalPadding) {
        val padding = horizontalPadding.roundToPx().toFloat()
        val handleRadius = 24.dp.toPx()

        fun cellAt(lines: List<RenderLine>, position: Offset, clampRow: Boolean = false): ConsoleCellPosition? {
            val item = listState.itemAt(position.y, clampRow) ?: return null
            // Frame publication and list measurement can briefly disagree about a surviving row's index.
            val index = if (lines.getOrNull(item.index)?.id == item.key) {
                item.index
            } else {
                lines.indexOfFirst { it.id == item.key }
            }
            val line = lines.getOrNull(index) ?: return null
            val column = ((position.x - padding) / metrics.width).toInt()
            return ConsoleCellPosition(index, line.cells.glyphStart(column))
        }

        awaitEachGesture {
            val down = awaitFirstDown(pass = PointerEventPass.Initial)
            val selected = currentSelection
            val handle = selected?.let { listState.handleAt(it, down.position, padding, metrics, handleRadius) }
            if (handle != null && selected != null) {
                down.consume()
                trackDrag(down.id) { change ->
                    cellAt(selected.frame.lines, change.position + handle.grabOffset, clampRow = true)?.let { cell ->
                        moveSelection(ConsoleSelectionRange(handle.fixed, cell))
                    }
                }
                return@awaitEachGesture
            }

            // A gesture that stops an in-progress native fling belongs to the list.
            awaitPointerEvent(PointerEventPass.Final)
            if (down.isConsumed) return@awaitEachGesture
            val press = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                ConsolePress(awaitTapOrDrag(down))
            }
            if (press == null) {
                val snapshot = currentFrame
                if (selected == null) {
                    val cell = cellAt(snapshot.lines, down.position) ?: return@awaitEachGesture
                    val token = ConsoleSelectionRange.token(snapshot.lines[cell.lineIndex], cell)
                    startSelection(ConsoleGridSelection(snapshot, token, currentHeight))
                    trackDrag(down.id) { change ->
                        cellAt(snapshot.lines, change.position, clampRow = true)?.let { cell ->
                            moveSelection(token.extendTokenTo(cell))
                        }
                    }
                }
                return@awaitEachGesture
            }

            val change = press.change ?: return@awaitEachGesture
            if (!change.pressed) {
                change.consume()
                if (selected == null) {
                    tap()
                } else {
                    val lines = selected.frame.lines
                    val cell = cellAt(lines, change.position)
                    val inside = cell?.let {
                        selected.range.columnsIn(it.lineIndex, lines[it.lineIndex].cells)?.contains(it.col)
                    }
                    if (inside != true) dismissSelection()
                }
                return@awaitEachGesture
            }

            val live = currentFrame
            val travel = change.position - down.position
            if (selected != null || (!live.altScreenActive && !live.mouseTrackingActive) ||
                abs(travel.y) <= abs(travel.x) || live.screenCols <= 0 || live.screenRows <= 0
            ) return@awaitEachGesture

            // Keep the wheel over the panel where the swipe started, even if the finger crosses a split.
            val col = (((down.position.x - padding) / metrics.width).toInt() + 1).coerceIn(1, live.screenCols)
            val firstScreenLine = live.lines.size - live.screenRows
            val row = listState.itemAt(down.position.y, clampRow = true)?.let { it.index - firstScreenLine + 1 }
                ?: (down.position.y / metrics.height).toInt() + 1
            val screenRow = row.coerceIn(1, live.screenRows)
            var remainder = 0f
            fun scrollBy(deltaY: Float) {
                remainder += deltaY
                val steps = (remainder / metrics.height).toInt()
                if (steps == 0) return
                remainder -= steps * metrics.height
                scroll(steps > 0, col, screenRow, abs(steps))
            }

            change.consume()
            scrollBy(travel.y)
            trackDrag(down.id) { move -> scrollBy(move.position.y - move.previousPosition.y) }
        }
    }
}

// A completed pointer wait can be cancelled. A timeout is what starts selection.
private data class ConsolePress(val change: PointerInputChange?)

private suspend fun AwaitPointerEventScope.awaitTapOrDrag(down: PointerInputChange): PointerInputChange? {
    while (true) {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        val change = event.changes.firstOrNull { it.id == down.id } ?: return null
        if (change.isConsumed || event.changes.any { it.id != down.id && it.pressed }) return null
        if (!change.pressed || (change.position - down.position).getDistance() > viewConfiguration.touchSlop) {
            return change
        }
        awaitPointerEvent(PointerEventPass.Final)
        if (change.isConsumed) return null
    }
}

private suspend fun AwaitPointerEventScope.trackDrag(id: PointerId, onMove: (PointerInputChange) -> Unit) {
    while (true) {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        val change = event.changes.firstOrNull { it.id == id } ?: return
        if (change.isConsumed) return
        change.consume()
        if (!change.pressed) return
        if (change.position != change.previousPosition) onMove(change)
    }
}

private fun LazyListState.itemAt(y: Float, clampRow: Boolean): LazyListItemInfo? {
    val items = layoutInfo.visibleItemsInfo
    return items.firstOrNull { y >= it.offset && y < it.offset + it.size }
        ?: if (clampRow) items.minByOrNull { abs(y - (it.offset + it.size / 2f)) } else null
}

private data class ConsoleHandleGrab(val fixed: ConsoleCellPosition, val grabOffset: Offset)

private fun LazyListState.handleAt(
    selection: ConsoleGridSelection,
    position: Offset,
    padding: Float,
    metrics: ConsoleCellMetrics,
    radius: Float,
): ConsoleHandleGrab? {
    val layout = layoutInfo
    val range = selection.range
    var nearestDistance = radius
    var grab: ConsoleHandleGrab? = null
    for (isStart in listOf(true, false)) {
        val endpoint = if (isStart) range.start else range.end
        val line = selection.frame.lines[endpoint.lineIndex]
        val item = layout.visibleItemsInfo.firstOrNull { it.index == endpoint.lineIndex && it.key == line.id } ?: continue
        val center = Offset(padding + metrics.handleX(line.cells, endpoint.col, isStart), item.offset + metrics.handleY)
        if (center.y < 0f || center.y >= layout.viewportEndOffset) continue
        val offset = center - position
        val distance = offset.getDistance()
        if (distance < nearestDistance) {
            nearestDistance = distance
            grab = ConsoleHandleGrab(if (isStart) range.end else range.start, offset)
        }
    }
    return grab
}
