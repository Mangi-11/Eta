package io.github.mangi.eta.ui.screens.terminal

import android.content.ClipData
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.agent.terminal.TerminalKey
import io.github.mangi.eta.agent.terminal.TerminalModifiers
import io.github.mangi.eta.agent.terminal.TerminalMouseAction
import io.github.mangi.eta.ui.layout.horizontalCutoutPadding
import io.github.mangi.eta.ui.state.ConsoleStore
import io.github.mangi.eta.ui.state.UserTerminalStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
        else -> {
            val showConsole = consoleMode && consoleState.ptySupported == true
            AnimatedContent(
                targetState = showConsole,
                transitionSpec = {
                    (fadeIn(tween(180)) + scaleIn(initialScale = 0.985f, animationSpec = tween(200)))
                        .togetherWith(fadeOut(tween(120)))
                },
                label = "terminalModeSwitch",
            ) { isConsole ->
                if (isConsole) {
                    ConsoleScreen(
                        store = consoleStore,
                        terminalStore = terminalStore,
                        onExitConsole = { consoleMode = false },
                        onOpenEnvironment = onOpenEnvironment,
                    )
                } else {
                    UserTerminalScreen(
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
        }
    }
}

/**
 * 控制台：PTY 全屏视图，面向 TUI 与交互式 CLI。
 * 网格画布本身是输入目标，输入法与硬件键盘的输入直接编码为终端字节；键条补齐软键盘没有的按键。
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
    var composing by remember { mutableStateOf("") }
    var isFocused by remember { mutableStateOf(false) }
    var followTrigger by remember { mutableIntStateOf(0) }
    val modifierKeys = remember { ConsoleModifierKeys() }
    val keyboard = remember { ConsoleKeyboardController() }
    val keyboardVisible = WindowInsets.isImeVisible
    val clipboard = LocalClipboard.current
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val inputSink = remember(store, modifierKeys) {
        object : ConsoleInputSink {
            override fun onText(text: String, modifiers: TerminalModifiers) {
                followTrigger += 1
                store.sendText(text, modifierKeys.consume(modifiers))
            }

            override fun onKey(key: TerminalKey, modifiers: TerminalModifiers) {
                followTrigger += 1
                store.sendKey(key, modifierKeys.consume(modifiers))
            }

            override fun onComposingChange(text: String) {
                composing = text
            }

            override fun hasActiveModifiers(): Boolean = modifierKeys.hasActive
        }
    }
    val pasteFromClipboard: () -> Unit = remember(store, clipboard, context, scope, keyboard) {
        {
            scope.launch {
                val clip = runCatching { clipboard.getClipEntry()?.clipData }.getOrNull() ?: return@launch
                val text = (0 until clip.itemCount)
                    .joinToString("") { clip.getItemAt(it).coerceToText(context) }
                if (text.isNotEmpty()) {
                    keyboard.commitComposing()
                    followTrigger += 1
                    store.paste(text)
                }
            }
        }
    }

    // 等待导航入场动效落定后再唤起软键盘，避免页面横滑中途键盘斜向弹出；断开/未就绪占位页自动收起键盘。
    val disconnected = state.exited || state.failMessage != null
    LaunchedEffect(keyboard) {
        delay(280L)
        if (!state.exited && state.failMessage == null) {
            keyboard.show()
        }
    }
    LaunchedEffect(disconnected) {
        if (disconnected) keyboard.hide()
    }
    LaunchedEffect(store, clipboard) {
        store.clipboardWrites.collect { text ->
            try {
                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(null, text)))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // 系统限制写剪贴板时安全降级，避免 OSC 52 引发崩溃。
            }
        }
    }
    LaunchedEffect(store, haptic) {
        store.bellEvents.collect {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }
    LaunchedEffect(isFocused, state.activeSessionId) {
        store.onFocusChanged(isFocused)
    }
    val themeForeground = MiuixTheme.colorScheme.onSurface
    val themeBackground = MiuixTheme.colorScheme.surface
    val isDark = themeBackground.luminance() < 0.5f
    LaunchedEffect(themeForeground, themeBackground, isDark) {
        store.setThemeColors(
            foregroundArgb = themeForeground.toArgb(),
            backgroundArgb = themeBackground.toArgb(),
            cursorArgb = 0,
            palette16Rgb = terminalAnsiPalette16(isDark),
            isDark = isDark,
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MiuixTheme.colorScheme.surface)
            .horizontalCutoutPadding()
            .imePadding()
            .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom)),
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
            onSwitchMode = {
                keyboard.hide()
                onExitConsole()
            },
        )
        ConsoleCanvas(
            state = state,
            composing = composing,
            isFocused = isFocused,
            followTrigger = followTrigger,
            onGridSize = { cols, rows, cellWidthPx, cellHeightPx ->
                store.open(state.environment, cols, rows, cellWidthPx, cellHeightPx)
            },
            onFontSizeChange = store::setFontSizeSp,
            onScrollViewportToRow = store::scrollViewportToRow,
            onScrollViewportToBottom = store::scrollViewportToBottom,
            onSendKey = { key -> store.sendKey(key, TerminalModifiers.NONE) },
            onSendMouseEvent = { button, action, col1, row1 ->
                val modifiers = if (action == TerminalMouseAction.PRESS) {
                    modifierKeys.consume(TerminalModifiers.NONE)
                } else {
                    TerminalModifiers(
                        ctrl = modifierKeys.ctrl == StickyModifier.LOCKED,
                        alt = modifierKeys.alt == StickyModifier.LOCKED,
                    )
                }
                store.sendMouseEvent(button, action, col1, row1, modifiers)
            },
            onSendMousePixelEvent = { button, action, posX, posY, screenW, screenH, cellW, cellH, padL, padT ->
                val modifiers = if (action == TerminalMouseAction.PRESS) {
                    modifierKeys.consume(TerminalModifiers.NONE)
                } else {
                    TerminalModifiers(
                        ctrl = modifierKeys.ctrl == StickyModifier.LOCKED,
                        alt = modifierKeys.alt == StickyModifier.LOCKED,
                    )
                }
                store.sendMousePixelEvent(
                    button = button,
                    action = action,
                    posX = posX,
                    posY = posY,
                    screenWidthPx = screenW,
                    screenHeightPx = screenH,
                    cellWidthPx = cellW,
                    cellHeightPx = cellH,
                    paddingLeftPx = padL,
                    paddingTopPx = padT,
                    modifiers = modifiers,
                )
            },
            onExtractSelectionText = { sRow, sCol, eRow, eCol ->
                store.extractSelectionText(sRow, sCol, eRow, eCol)
            },
            onSelectWordAt = store::selectWordAt,
            onGetHyperlinkAt = store::getHyperlinkAt,
            onPaste = pasteFromClipboard,
            onRequestKeyboard = { keyboard.show() },
            onReconnect = store::reconnect,
            onOpenEnvironment = onOpenEnvironment,
            modifier = Modifier
                .weight(1f)
                .onFocusChanged { isFocused = it.isFocused }
                .consoleTextInput(inputSink, keyboard),
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(0.5.dp)
                .background(MiuixTheme.colorScheme.dividerLine),
        )
        ConsoleKeyBar(
            modifierKeys = modifierKeys,
            keyboardVisible = keyboardVisible,
            onKey = { key ->
                keyboard.commitComposing()
                inputSink.onKey(key, TerminalModifiers.NONE)
            },
            onText = { text ->
                keyboard.commitComposing()
                inputSink.onText(text, TerminalModifiers.NONE)
            },
            onPaste = pasteFromClipboard,
            onToggleKeyboard = { if (keyboardVisible) keyboard.hide() else keyboard.show() },
            onBeforeModifierChange = keyboard::commitComposing,
        )
    }

    DaemonTasksDialog(
        show = showTasks,
        tasks = terminalState.daemonTasks,
        onDismiss = { showTasks = false },
        onStop = terminalStore::stopDaemonTask,
        onLoadLogs = terminalStore::daemonLogs,
        onClearFinished = terminalStore::clearFinishedDaemonTasks,
    )

    SessionListDialog(
        show = showSessions,
        rows = state.sessions.map { session ->
            SessionDialogRow(
                id = session.id,
                environment = session.environment,
                subtitle = session.title,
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

/** 深浅主题自适应 16 色 ANSI 调色板（保证浅色界面下黄/青/绿仍具高对比度）。 */
internal fun terminalAnsiPalette16(isDark: Boolean): IntArray =
    if (isDark) DARK_ANSI_PALETTE_16.copyOf() else LIGHT_ANSI_PALETTE_16.copyOf()

private val DARK_ANSI_PALETTE_16: IntArray = intArrayOf(
    0xFF1C1E26.toInt(), 0xFFE55561.toInt(), 0xFF4EC990.toInt(), 0xFFE5C07B.toInt(),
    0xFF569CD6.toInt(), 0xFFC678DD.toInt(), 0xFF56B6C2.toInt(), 0xFFD8DEE9.toInt(),
    0xFF6E7681.toInt(), 0xFFFF6B76.toInt(), 0xFF68DFA6.toInt(), 0xFFF3D08A.toInt(),
    0xFF79B8FF.toInt(), 0xFFDB92F5.toInt(), 0xFF70D6E4.toInt(), 0xFFFFFFFF.toInt(),
)

private val LIGHT_ANSI_PALETTE_16: IntArray = intArrayOf(
    0xFF24292F.toInt(), 0xFFCF222E.toInt(), 0xFF1A7F37.toInt(), 0xFF9A6700.toInt(),
    0xFF0969DA.toInt(), 0xFF8250DF.toInt(), 0xFF1B7C83.toInt(), 0xFF57606A.toInt(),
    0xFF6E7781.toInt(), 0xFFA40E26.toInt(), 0xFF2DA44E.toInt(), 0xFFBF8700.toInt(),
    0xFF218BFF.toInt(), 0xFFA475F9.toInt(), 0xFF3192AA.toInt(), 0xFF1F2328.toInt(),
)
