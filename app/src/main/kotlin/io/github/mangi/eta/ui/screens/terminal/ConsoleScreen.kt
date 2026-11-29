package io.github.mangi.eta.ui.screens.terminal

import android.content.ClipData
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.terminal.TerminalKey
import io.github.mangi.eta.agent.terminal.TerminalModifiers
import io.github.mangi.eta.ui.components.EtaMonospace
import io.github.mangi.eta.ui.state.ConsoleStore
import io.github.mangi.eta.ui.state.ConsoleUiState
import io.github.mangi.eta.ui.state.UserTerminalStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 终端入口：PTY 可用时默认进入交互式控制台，块式终端作为“跑一条命令看结果”的简洁模式。 */
@Composable
internal fun TerminalEntryScreen(
    terminalStore: UserTerminalStore,
    consoleStore: ConsoleStore,
    onOpenEnvironment: () -> Unit,
) {
    val consoleState by consoleStore.uiState.collectAsStateWithLifecycle()
    var consoleMode by rememberSaveable { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        terminalStore.refreshLinuxReady()
        consoleStore.refreshLinuxEnvironment()
        consoleStore.probePtySupport()
    }
    when {
        // 探测只检查随包组件，结果几乎立即返回；期间留白，避免先闪出块式终端再切换。
        consoleState.ptySupported == null -> Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MiuixTheme.colorScheme.surface),
        )
        consoleMode && consoleState.ptySupported == true -> ConsoleScreen(
            store = consoleStore,
            terminalStore = terminalStore,
            onExitConsole = { consoleMode = false },
            onOpenEnvironment = onOpenEnvironment,
        )
        else -> UserTerminalScreen(
            store = terminalStore,
            onOpenEnvironment = onOpenEnvironment,
            onOpenConsole = if (consoleState.ptySupported == true) {
                { consoleMode = true }
            } else {
                null
            },
        )
    }
}

/**
 * 控制台：PTY 全屏视图，面向 TUI 与交互式 CLI。
 * 网格区域本身是输入目标，输入法与硬件键盘的输入直接编码为终端字节；键条补齐软键盘没有的按键。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ConsoleScreen(
    store: ConsoleStore,
    terminalStore: UserTerminalStore,
    onExitConsole: () -> Unit,
    onOpenEnvironment: () -> Unit,
) {
    val state by store.uiState.collectAsStateWithLifecycle()
    val terminalState by terminalStore.uiState.collectAsStateWithLifecycle()
    var showTasks by remember { mutableStateOf(false) }
    var showSessions by remember { mutableStateOf(false) }
    var composing by remember(state.activeSessionId) { mutableStateOf("") }
    var followBottom by remember(state.activeSessionId) { mutableStateOf(ConsoleFollowBottom.FOLLOWING) }
    var selection by remember(state.activeSessionId) { mutableStateOf<ConsoleGridSelection?>(null) }
    val modifierKeys = remember { ConsoleModifierKeys() }
    val keyboard = remember { ConsoleKeyboardController() }
    val keyboardVisible = WindowInsets.isImeVisible
    val clipboard = LocalClipboard.current
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val inputSink = remember(store, modifierKeys, state.activeSessionId) {
        object : ConsoleInputSink {
            override fun onText(text: String, modifiers: TerminalModifiers) {
                if (selection != null || text.isEmpty()) return
                followBottom = followBottom.onTerminalInput()
                store.sendText(text, modifierKeys.consume(modifiers))
            }

            override fun onKey(key: TerminalKey, modifiers: TerminalModifiers) {
                if (selection != null) return
                followBottom = followBottom.onTerminalInput()
                store.sendKey(key, modifierKeys.consume(modifiers))
            }

            override fun onComposingChange(text: String) {
                composing = text
            }
        }
    }
    BackHandler(enabled = selection != null) { selection = null }
    LaunchedEffect(keyboard) { keyboard.show() }
    val themeForeground = MiuixTheme.colorScheme.onSurface
    val themeBackground = MiuixTheme.colorScheme.surface
    LaunchedEffect(themeForeground, themeBackground) {
        store.setThemeColors(themeForeground.toArgb().toLong() and 0xFFFFFFFFL, themeBackground.toArgb().toLong() and 0xFFFFFFFFL)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MiuixTheme.colorScheme.surface)
            .imePadding()
            .navigationBarsPadding(),
    ) {
        TerminalToolbar(
            environment = state.environment,
            linuxEnvironment = state.linuxEnvironment,
            onSwitchEnvironment = store::switchEnvironment,
            sessionCount = state.sessions.size,
            daemonRunning = terminalState.daemonTasks.any { it.running },
            onOpenSessions = { showSessions = true },
            onOpenTasks = {
                terminalStore.refreshDaemonTasks()
                showTasks = true
            },
            modeTarget = TerminalModeTarget.BLOCKS,
            onSwitchMode = onExitConsole,
        )
        ConsoleGrid(
            state = state,
            composing = composing,
            followBottom = followBottom,
            selection = selection,
            onUserScroll = { deltaY, atBottom -> followBottom = followBottom.onUserScroll(deltaY, atBottom) },
            onStartSelection = {
                selection = it
                composing = ""
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                keyboard.hide()
            },
            onMoveSelection = { range -> selection = selection?.copy(range = range) },
            onDismissSelection = { selection = null },
            onTap = keyboard::show,
            onScroll = store::sendScroll,
            onGridSize = { cols, rows -> store.open(state.environment, cols, rows) },
            onReconnect = store::reconnect,
            onOpenEnvironment = onOpenEnvironment,
            modifier = Modifier
                .weight(1f)
                .consoleTextInput(inputSink, keyboard),
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(0.5.dp)
                .background(MiuixTheme.colorScheme.dividerLine),
        )
        val selected = selection
        if (selected != null) {
            ConsoleSelectionBar(
                onCopy = {
                    val text = selected.range.text(selected.frame.lines)
                    selection = null
                    scope.launch {
                        clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(null, text)))
                        haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                    }
                },
                onSelectAll = { selection = selected.copy(range = ConsoleSelectionRange.all(selected.frame.lines)) },
                onCancel = { selection = null },
            )
        } else {
            ConsoleKeyBar(
                modifierKeys = modifierKeys,
                keyboardVisible = keyboardVisible,
                onKey = { inputSink.onKey(it, TerminalModifiers.NONE) },
                onText = { inputSink.onText(it, TerminalModifiers.NONE) },
                onPaste = {
                    val sessionId = state.activeSessionId
                    scope.launch {
                        val clip = clipboard.getClipEntry()?.clipData ?: return@launch
                        val text = (0 until clip.itemCount)
                            .joinToString("") { clip.getItemAt(it).coerceToText(context) }
                        if (text.isNotEmpty() && selection == null && store.uiState.value.activeSessionId == sessionId) {
                            followBottom = followBottom.onTerminalInput()
                            store.paste(text)
                        }
                    }
                },
                onToggleKeyboard = { if (keyboardVisible) keyboard.hide() else keyboard.show() },
            )
        }
    }

    DaemonTasksDialog(
        show = showTasks,
        tasks = terminalState.daemonTasks,
        onDismiss = { showTasks = false },
        onStop = terminalStore::stopDaemonTask,
        onLoadLogs = terminalStore::daemonLogs,
    )

    SessionListDialog(
        show = showSessions,
        rows = state.sessions.map { session ->
            SessionDialogRow(
                id = session.id,
                environment = session.environment,
                subtitle = "",
                active = session.id == state.activeSessionId,
                running = !session.exited,
                alive = !session.exited,
            )
        },
        onDismiss = { showSessions = false },
        onSelect = store::switchSession,
        onRestart = store::restartSession,
        onClose = store::closeSession,
        onNew = store::newSession,
    )
}

private val GRID_HORIZONTAL_PADDING = 8.dp

/** 软键盘动画期间网格高度逐帧变化；停稳后再同步尺寸，避免程序被连续的 SIGWINCH 反复重绘。 */
private const val RESIZE_SETTLE_MS = 120L

@Composable
private fun ConsoleGrid(
    state: ConsoleUiState,
    composing: String,
    followBottom: ConsoleFollowBottom,
    selection: ConsoleGridSelection?,
    onUserScroll: (deltaY: Float, atBottom: Boolean) -> Unit,
    onStartSelection: (ConsoleGridSelection) -> Unit,
    onMoveSelection: (ConsoleSelectionRange) -> Unit,
    onDismissSelection: () -> Unit,
    onTap: () -> Unit,
    onScroll: (up: Boolean, col: Int, row: Int, steps: Int) -> Unit,
    onGridSize: (cols: Int, rows: Int) -> Unit,
    onReconnect: () -> Unit,
    onOpenEnvironment: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val cellStyle = MiuixTheme.textStyles.footnote1.copy(fontFamily = EtaMonospace)
    val glyphs = remember(textMeasurer, cellStyle) { ConsoleGlyphCache(textMeasurer, cellStyle) }
    val metrics = remember(glyphs) { glyphs.metrics() }
    val colors = MiuixTheme.colorScheme
    val palette = remember(colors.onSurface, colors.surface, colors.primary) {
        ConsolePalette(
            foreground = colors.onSurface,
            background = colors.surface,
            composing = colors.primary,
            selection = colors.primary.copy(alpha = 0.28f),
        )
    }
    val currentOnGridSize by rememberUpdatedState(onGridSize)
    val hasSession by rememberUpdatedState(state.activeSessionId != null)
    // The main-screen scroll position survives visits to the alternate screen.
    val (mainListState, altListState) = key(state.activeSessionId) {
        rememberLazyListState() to rememberLazyListState()
    }
    val selecting = selection != null
    val frame = selection?.frame ?: state.frame
    val listState = if (frame.altScreenActive) altListState else mainListState
    val nativeScroll = !frame.altScreenActive && (selecting || !frame.mouseTrackingActive)
    val trackUserScroll by rememberUpdatedState(nativeScroll && !selecting)
    val reportUserScroll by rememberUpdatedState(onUserScroll)
    val mainHistoryHead = remember(mainListState) { mutableStateOf<Long?>(null) }
    val scrollConnection = remember(listState) {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (!trackUserScroll) return Offset.Zero
                val deltaY = if (source == NestedScrollSource.UserInput) {
                    // Pulling into history must actually move the list. A swipe at the latest row can relock.
                    if (consumed.y != 0f) consumed.y else minOf(available.y, 0f)
                } else {
                    // A native fling can finish the trip back to the bottom.
                    minOf(consumed.y, 0f)
                }
                if (deltaY != 0f) reportUserScroll(deltaY, !listState.canScrollForward)
                return Offset.Zero
            }
        }
    }

    SideEffect {
        if (frame.altScreenActive || selecting) return@SideEffect
        val previousHead = mainHistoryHead.value
        val nextHead = frame.lines.firstOrNull()?.id
        mainHistoryHead.value = nextHead
        if (followBottom != ConsoleFollowBottom.READING_HISTORY || previousHead == null || nextHead == null ||
            previousHead == nextHead || listState.isScrollInProgress
        ) return@SideEffect

        // A large trim can move the reading position beyond LazyColumn's nearby key lookup.
        val visible = listState.layoutInfo.visibleItemsInfo
        val first = visible.firstOrNull() ?: return@SideEffect
        if (frame.lines.getOrNull(first.index)?.id == first.key) return@SideEffect
        val newIndices = frame.lines.withIndex().associate { (index, line) -> line.id to index }
        for (item in visible) {
            val id = item.key as? Long ?: continue
            val newIndex = newIndices[id] ?: continue
            listState.requestScrollToItem(newIndex, -item.offset)
            return@SideEffect
        }
        // Every visible row was evicted. Open the oldest remaining row.
        listState.requestScrollToItem(0)
    }

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val cols = with(density) { ((maxWidth - GRID_HORIZONTAL_PADDING * 2).toPx() / metrics.width).toInt() }
        val rows = with(density) { (maxHeight.toPx() / metrics.height).toInt() }
        LaunchedEffect(cols, rows, state.environment, selecting) {
            // Hiding the IME for selection should not resize the live TUI mid-gesture.
            if (cols <= 0 || rows <= 0 || selecting) return@LaunchedEffect
            if (hasSession) delay(RESIZE_SETTLE_MS)
            currentOnGridSize(cols, rows)
        }

        LaunchedEffect(listState, frame.version, maxWidth, maxHeight, metrics, followBottom, selecting) {
            followBottom.anchorIndex(frame.lines.size, frame.altScreenActive, selecting)?.let { index ->
                // At the end of the list, LazyColumn backfills earlier rows to fill the viewport.
                listState.requestScrollToItem(index)
            }
        }
        // Keep frozen lines under the finger as hiding the IME makes more vertical space available.
        val bottomPadding = if (selection != null && !frame.altScreenActive) {
            (maxHeight - selection.viewportHeight).coerceAtLeast(0.dp)
        } else {
            0.dp
        }
        val range = selection?.range
        val cursorLineIndex = frame.lines.size - frame.screenRows + frame.cursorRow
        val arrangement = if (!frame.altScreenActive && followBottom == ConsoleFollowBottom.FOLLOWING) {
            Arrangement.Bottom
        } else {
            Arrangement.Top
        }
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .nestedScroll(scrollConnection)
                .consoleGridGestures(
                    listState = listState,
                    metrics = metrics,
                    horizontalPadding = GRID_HORIZONTAL_PADDING,
                    viewportHeight = maxHeight,
                    frame = frame,
                    selection = selection,
                    onStartSelection = onStartSelection,
                    onMoveSelection = onMoveSelection,
                    onDismissSelection = onDismissSelection,
                    onTap = onTap,
                    onScroll = onScroll,
                ),
            contentPadding = PaddingValues(
                start = GRID_HORIZONTAL_PADDING,
                end = GRID_HORIZONTAL_PADDING,
                bottom = bottomPadding,
            ),
            verticalArrangement = arrangement,
            userScrollEnabled = nativeScroll,
        ) {
            itemsIndexed(
                items = frame.lines,
                key = { _, line -> line.id },
                contentType = { _, _ -> "console-line" },
            ) { index, line ->
                val onCursorLine = !selecting && state.connected && index == cursorLineIndex
                ConsoleGridLine(
                    line = line,
                    cursorCol = if (onCursorLine && frame.cursorVisible) frame.cursorCol else null,
                    composing = if (onCursorLine) composing else "",
                    composingCol = frame.cursorCol,
                    palette = palette,
                    metrics = metrics,
                    glyphs = glyphs,
                    selectedColumns = range?.columnsIn(index, line.cells),
                    startHandleCol = range?.start?.takeIf { it.lineIndex == index }?.col,
                    endHandleCol = range?.end?.takeIf { it.lineIndex == index }?.col,
                )
            }
        }

        if (!selecting && (state.exited || state.failMessage != null)) {
            TerminalPlaceholder(
                icon = Icons.Rounded.Terminal,
                message = state.failMessage ?: stringResource(R.string.terminal_session_closed),
                actionText = stringResource(R.string.terminal_reconnect),
                onAction = onReconnect,
                secondaryActionText = state.failMessage?.let { stringResource(R.string.terminal_open_environment) },
                onSecondaryAction = onOpenEnvironment,
                modifier = Modifier.background(colors.surface),
            )
        }
    }
}

@Composable
private fun ConsoleSelectionBar(onCopy: () -> Unit, onSelectAll: () -> Unit, onCancel: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val margin = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
        TextButton(
            text = stringResource(R.string.terminal_selection_copy),
            onClick = onCopy,
            colors = ButtonDefaults.textButtonColorsPrimary(),
            minWidth = 0.dp,
            minHeight = 36.dp,
            insideMargin = margin,
        )
        TextButton(
            text = stringResource(R.string.terminal_selection_select_all),
            onClick = onSelectAll,
            minWidth = 0.dp,
            minHeight = 36.dp,
            insideMargin = margin,
        )
        TextButton(
            text = stringResource(R.string.action_cancel),
            onClick = onCancel,
            minWidth = 0.dp,
            minHeight = 36.dp,
            insideMargin = margin,
        )
    }
}
