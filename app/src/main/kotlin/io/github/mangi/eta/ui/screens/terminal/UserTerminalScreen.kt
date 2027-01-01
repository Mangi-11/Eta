package io.github.mangi.eta.ui.screens.terminal

import android.content.ClipData
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.terminal.isLinux
import io.github.mangi.eta.ui.state.TerminalBlockUi
import io.github.mangi.eta.ui.state.UserTerminalStore
import io.github.mangi.eta.ui.components.EtaMonospace
import io.github.mangi.eta.ui.components.TopLayer
import io.github.mangi.eta.ui.components.ansiPlainText
import io.github.mangi.eta.ui.components.ansiToAnnotatedString
import io.github.mangi.eta.ui.components.captureGlassBackdrop
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.components.rememberGlassBackdrop
import io.github.mangi.eta.ui.layout.horizontalCutoutPadding
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.glass.GlassDropdownPopup
import top.yukonga.miuix.kmp.glass.GlassPopupItem
import io.github.mangi.eta.ui.components.rememberSymbolVector
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Computer
import top.yukonga.miuix.kmp.icon.symbol.Copy
import top.yukonga.miuix.kmp.icon.symbol.Prohibit
import top.yukonga.miuix.kmp.icon.symbol.Reset
import top.yukonga.miuix.kmp.icon.symbol.Send
import top.yukonga.miuix.kmp.squircle.squircleBackground
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 用户手动终端：块式输出（命令、输出、退出码），给人用；与 AI 工具调用的任务模型分开。
 * 会话由 [UserTerminalStore] 持有，离开页面后正在运行的命令仍在常驻会话里继续。
 */
@Composable
internal fun UserTerminalScreen(
    store: UserTerminalStore,
    onOpenEnvironment: () -> Unit,
    onOpenConsole: (() -> Unit)? = null,
) {
    val state by store.uiState.collectAsStateWithLifecycle()
    val input = remember { TextFieldState() }
    var showTasks by remember { mutableStateOf(false) }
    var showSessions by remember { mutableStateOf(false) }
    var followTrigger by remember { mutableIntStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current

    // 从安装页返回后刷新 Linux 就绪态，引导页才会自动让位给终端；守护任务状态一并刷新。
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                store.refreshLinuxReady()
                store.refreshDaemonTasks()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val showLinuxGuide = state.environment.isLinux && !state.linuxReady

    fun submit() {
        val command = input.text.toString().trim()
        if (command.isEmpty()) return
        followTrigger += 1
        // 运行中输入发给前台进程 stdin，否则作为新命令执行。
        if (state.running) {
            store.sendInput(command)
        } else {
            store.send(command)
        }
        input.clearText()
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
            daemonRunning = state.daemonTasks.any { it.running },
            onOpenSessions = { showSessions = true },
            onOpenTasks = {
                store.refreshDaemonTasks()
                showTasks = true
            },
            modeTarget = if (onOpenConsole != null) TerminalModeTarget.CONSOLE else null,
            onSwitchMode = { onOpenConsole?.invoke() },
        )
        val bodyMode = when {
            showLinuxGuide -> 0
            state.blocks.isEmpty() -> 1
            else -> 2
        }
        AnimatedContent(
            targetState = bodyMode,
            transitionSpec = { fadeIn(tween(160)).togetherWith(fadeOut(tween(110))) },
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            label = "blockTerminalBody",
        ) { mode ->
            when (mode) {
                0 -> LinuxGuide(onOpenEnvironment = onOpenEnvironment)
                1 -> EmptyHint(state.failMessage)
                else -> BlockList(
                    sessionId = state.activeSessionId,
                    blocks = state.blocks,
                    followTrigger = followTrigger,
                    onReinput = { input.setTextAndPlaceCursorAtEnd(it) },
                )
            }
        }
        if (!showLinuxGuide) {
            InputPanel(
                input = input,
                cwd = state.cwd,
                running = state.running,
                onSubmit = ::submit,
                onStop = store::stop,
            )
        }
    }

    DaemonTasksDialog(
        show = showTasks,
        tasks = state.daemonTasks,
        onDismiss = { showTasks = false },
        onStop = store::stopDaemonTask,
        onLoadLogs = store::daemonLogs,
        onClearFinished = store::clearFinishedDaemonTasks,
    )

    SessionListDialog(
        show = showSessions,
        rows = state.sessions.map { session ->
            SessionDialogRow(
                id = session.id,
                environment = session.environment,
                subtitle = session.cwd,
                active = session.id == state.activeSessionId,
                running = session.running,
                alive = session.alive,
            )
        },
        onDismiss = { showSessions = false },
        onSelect = store::switchSession,
        onRestart = store::restartSession,
        onClose = store::closeSession,
        onNew = store::newSession,
    )
}

private const val BLOCK_BOTTOM_SENTINEL_KEY = "terminal-block-bottom-sentinel"

@Composable
private fun BlockList(
    sessionId: String?,
    blocks: List<TerminalBlockUi>,
    followTrigger: Int,
    onReinput: (String) -> Unit,
) {
    key(sessionId) {
        val listState = rememberLazyListState(initialFirstVisibleItemIndex = blocks.size)
        val tail = blocks.lastOrNull()
        val contentKey = remember(
            blocks.size,
            tail?.id,
            tail?.revision,
            tail?.running,
            tail?.exitCode,
            tail?.truncated,
        ) {
            listOf(blocks.size, tail?.id, tail?.revision, tail?.running, tail?.exitCode, tail?.truncated)
        }
        val autoFollow = rememberTerminalAutoFollow(listState = listState, contentKey = contentKey)
        LaunchedEffect(followTrigger) {
            if (followTrigger > 0) {
                autoFollow.snapToBottom()
            }
        }
        val listBackdrop = rememberGlassBackdrop()
        val fadeColor = MiuixTheme.colorScheme.surface
        val scrollButtonTransition = updateTransition(
            targetState = autoFollow.showScrollToBottom,
            label = "blockListScrollToBottom",
        )
        val buttonActive = scrollButtonTransition.currentState || scrollButtonTransition.targetState
        Box(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .nestedScroll(autoFollow.nestedScrollConnection)
                    .fadingTop(visible = { listState.canScrollBackward }, color = fadeColor)
                    .captureGlassBackdrop(if (buttonActive) listBackdrop else null),
                // 尾部 1.dp 哨兵与 14.dp 间距共同构成底边距，既保持原留白，也让单块高于整屏时能直接滚到块尾。
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 0.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                items(items = blocks, key = { it.id }) { block ->
                    Box(modifier = Modifier.animateItem()) {
                        if (block.isSystem) {
                            SystemBlock(block)
                        } else {
                            CommandBlock(block = block, onReinput = onReinput)
                        }
                    }
                }
                item(key = BLOCK_BOTTOM_SENTINEL_KEY, contentType = "terminal-bottom-sentinel") {
                    Spacer(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(1.dp),
                    )
                }
            }
            TerminalScrollToBottomButton(
                transition = scrollButtonTransition,
                backdrop = listBackdrop,
                onClick = { autoFollow.scrollToBottom(animate = true) },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 12.dp),
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CommandBlock(
    block: TerminalBlockUi,
    onReinput: (String) -> Unit,
) {
    var showMenu by remember { mutableStateOf(false) }
    var blockBounds by remember { mutableStateOf(Rect.Zero) }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val colors = MiuixTheme.colorScheme
    val exitCode = block.exitCode
    val failed = exitCode != null && exitCode != 0
    Box {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .onGloballyPositioned { blockBounds = it.boundsInWindow() }
                .combinedClickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                    onLongClick = { showMenu = true },
                ),
        ) {
            if (block.cwdAtStart.isNotEmpty()) {
                Text(
                    text = block.cwdAtStart,
                    style = MiuixTheme.textStyles.footnote2.copy(fontFamily = EtaMonospace),
                    color = colors.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = blockHeader(block.command, promptColor = if (failed) colors.error else colors.primary),
                style = MiuixTheme.textStyles.body2.copy(fontFamily = EtaMonospace),
                color = colors.onSurface,
                modifier = Modifier.padding(top = 2.dp),
            )
            if (block.output.isNotEmpty()) {
                val parsedOutput = remember(block.output) { ansiToAnnotatedString(block.output) }
                Text(
                    text = parsedOutput,
                    style = MiuixTheme.textStyles.footnote1.copy(fontFamily = EtaMonospace),
                    color = colors.onSurface.copy(alpha = 0.86f),
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            BlockFooter(block = block, failed = failed)
        }
        BlockMenu(
            show = showMenu,
            hasOutput = block.output.isNotEmpty(),
            anchorBounds = blockBounds,
            onDismiss = { showMenu = false },
            onCopyCommand = { scope.launch { clipboard.setPlainText(block.command) } },
            onCopyOutput = { scope.launch { clipboard.setPlainText(ansiPlainText(block.output)) } },
            onReinput = { onReinput(block.command) },
        )
    }
}

@Composable
private fun BlockFooter(block: TerminalBlockUi, failed: Boolean) {
    val colors = MiuixTheme.colorScheme
    val labels = buildList {
        if (failed) add(stringResource(R.string.terminal_exit_code, block.exitCode ?: 0) to colors.error)
        if (block.truncated) add(stringResource(R.string.terminal_output_truncated) to colors.onSurfaceVariantSummary)
    }
    if (!block.running && labels.isEmpty()) return
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.padding(top = 6.dp),
    ) {
        if (block.running) {
            InfiniteProgressIndicator(size = 12.dp)
            Text(
                text = stringResource(R.string.terminal_running),
                style = MiuixTheme.textStyles.footnote2,
                color = colors.onSurfaceVariantSummary,
            )
        }
        labels.forEach { (text, color) ->
            Text(text = text, style = MiuixTheme.textStyles.footnote2, color = color)
        }
    }
}

@Composable
private fun blockHeader(command: String, promptColor: Color): AnnotatedString =
    remember(command, promptColor) {
        buildAnnotatedString {
            withStyle(SpanStyle(color = promptColor, fontWeight = FontWeight.Bold)) { append("❯ ") }
            append(command)
        }
    }

private suspend fun Clipboard.setPlainText(text: String) {
    setClipEntry(ClipEntry(ClipData.newPlainText(null, text)))
}

@Composable
private fun BlockMenu(
    show: Boolean,
    hasOutput: Boolean,
    anchorBounds: Rect,
    onDismiss: () -> Unit,
    onCopyCommand: () -> Unit,
    onCopyOutput: () -> Unit,
    onReinput: () -> Unit,
) {
    val copyCommandText = stringResource(R.string.terminal_copy_command)
    val copyOutputText = stringResource(R.string.terminal_copy_output)
    val reinputText = stringResource(R.string.terminal_reinput)
    val overlayBackdrop = currentGlassOverlayBackdrop()
    TopLayer {
        GlassDropdownPopup(
            show = show,
            onDismissRequest = onDismiss,
            anchorBounds = anchorBounds,
            backdrop = overlayBackdrop,
        ) {
            val copyIcon = rememberSymbolVector(MiuixIcons.Symbol.Copy)
            GlassPopupItem(
                text = copyCommandText,
                icon = copyIcon,
                onClick = {
                    onDismiss()
                    onCopyCommand()
                },
            )
            GlassPopupItem(
                text = copyOutputText,
                icon = copyIcon,
                enabled = hasOutput,
                onClick = {
                    onDismiss()
                    onCopyOutput()
                },
            )
            GlassPopupItem(
                text = reinputText,
                icon = rememberSymbolVector(MiuixIcons.Symbol.Reset),
                onClick = {
                    onDismiss()
                    onReinput()
                },
            )
        }
    }
}

@Composable
private fun SystemBlock(block: TerminalBlockUi) {
    Text(
        text = block.output,
        style = MiuixTheme.textStyles.footnote2,
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth(),
    )
}

/**
 * 底部输入区：当前目录在上、命令输入在下。回车直接执行；
 * 运行中输入框为空时尾部按钮变为停止，有内容时发送到前台进程的 stdin。
 */
@Composable
private fun InputPanel(
    input: TextFieldState,
    cwd: String,
    running: Boolean,
    onSubmit: () -> Unit,
    onStop: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val canSend = input.text.isNotBlank()
    val stopMode = running && !canSend
    val actionBackground by animateColorAsState(
        targetValue = when {
            stopMode -> colors.error.copy(alpha = 0.12f)
            canSend -> colors.primary
            else -> Color.Transparent
        },
        animationSpec = tween(150),
        label = "terminalActionBg",
    )
    val actionTint by animateColorAsState(
        targetValue = when {
            stopMode -> colors.error
            canSend -> colors.onPrimary
            else -> colors.disabledOnSurface
        },
        animationSpec = tween(150),
        label = "terminalActionTint",
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 10.dp),
    ) {
        AnimatedVisibility(
            visible = cwd.isNotEmpty(),
            enter = expandVertically(expandFrom = Alignment.Bottom, animationSpec = tween(160)) + fadeIn(tween(150)),
            exit = shrinkVertically(shrinkTowards = Alignment.Bottom, animationSpec = tween(120)) + fadeOut(tween(100)),
        ) {
            Text(
                text = cwd,
                style = MiuixTheme.textStyles.footnote2.copy(fontFamily = EtaMonospace),
                color = colors.onSurfaceVariantSummary,
                maxLines = 1,
                overflow = TextOverflow.StartEllipsis,
                modifier = Modifier.padding(start = 6.dp, end = 6.dp, bottom = 6.dp),
            )
        }
        TextField(
            state = input,
            lineLimits = TextFieldLineLimits.SingleLine,
            modifier = Modifier.fillMaxWidth(),
            label = stringResource(
                if (running) R.string.terminal_input_running_hint else R.string.terminal_input_hint,
            ),
            useLabelAsPlaceholder = true,
            keyboardOptions = KeyboardOptions(
                imeAction = ImeAction.Send,
                autoCorrectEnabled = false,
            ),
            onKeyboardAction = { onSubmit() },
            textStyle = MiuixTheme.textStyles.body2.copy(fontFamily = EtaMonospace),
            trailingIcon = {
                IconButton(
                    onClick = if (stopMode) onStop else onSubmit,
                    enabled = stopMode || canSend,
                    minWidth = 36.dp,
                    minHeight = 36.dp,
                    backgroundColor = actionBackground,
                    cornerRadius = 18.dp,
                    modifier = Modifier.padding(end = 8.dp),
                ) {
                    AnimatedContent(
                        targetState = stopMode,
                        transitionSpec = {
                            (fadeIn(tween(140)) + scaleIn(initialScale = 0.82f, animationSpec = tween(150)))
                                .togetherWith(fadeOut(tween(100)) + scaleOut(targetScale = 0.82f, animationSpec = tween(100)))
                        },
                        label = "terminalActionIcon",
                    ) { isStop ->
                        Icon(
                            painter = rememberSymbolPainter(
                                if (isStop) MiuixIcons.Symbol.Prohibit else MiuixIcons.Symbol.Send,
                            ),
                            contentDescription = stringResource(
                                if (isStop) R.string.terminal_stop else R.string.terminal_send,
                            ),
                            modifier = Modifier.size(18.dp),
                            tint = actionTint,
                        )
                    }
                }
            },
        )
    }
}

/** 列表顶部存在已滚出内容时叠加柔和渐隐，避免软键盘顶起列表时文字被硬裁切。 */
private fun Modifier.fadingTop(visible: () -> Boolean, color: Color): Modifier = drawWithContent {
    drawContent()
    if (visible()) {
        val fadeHeight = 16.dp.toPx()
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(color, Color.Transparent),
                startY = 0f,
                endY = fadeHeight,
            ),
            topLeft = Offset.Zero,
            size = Size(size.width, fadeHeight),
        )
    }
}

@Composable
private fun LinuxGuide(onOpenEnvironment: () -> Unit) {
    TerminalPlaceholder(
        icon = MiuixIcons.Symbol.Computer,
        message = stringResource(R.string.terminal_linux_not_ready),
        actionText = stringResource(R.string.terminal_open_environment),
        onAction = onOpenEnvironment,
    )
}

@Composable
private fun EmptyHint(message: String? = null) {
    TerminalPlaceholder(
        icon = MiuixIcons.Symbol.Computer,
        message = message ?: stringResource(R.string.terminal_empty_hint),
    )
}

/** 终端区域的居中占位：空态、环境未就绪与会话断开共用同一种层级与留白。 */
@Composable
internal fun TerminalPlaceholder(
    icon: VariableSymbol,
    message: String,
    modifier: Modifier = Modifier,
    actionText: String? = null,
    onAction: (() -> Unit)? = null,
    secondaryActionText: String? = null,
    onSecondaryAction: (() -> Unit)? = null,
) {
    val colors = MiuixTheme.colorScheme
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 40.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier
                .size(52.dp)
                .squircleBackground(colors.surfaceContainer, 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = rememberSymbolPainter(icon),
                contentDescription = null,
                modifier = Modifier.size(26.dp),
                tint = colors.onSurfaceVariantSummary,
            )
        }
        Text(
            text = message,
            style = MiuixTheme.textStyles.footnote1,
            color = colors.onSurfaceVariantSummary,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 14.dp),
        )
        if (actionText != null && onAction != null) {
            TextButton(
                text = actionText,
                onClick = onAction,
                colors = ButtonDefaults.textButtonColorsPrimary(),
                modifier = Modifier.padding(top = 18.dp),
            )
        }
        if (secondaryActionText != null && onSecondaryAction != null) {
            TextButton(
                text = secondaryActionText,
                onClick = onSecondaryAction,
                modifier = Modifier.padding(top = 12.dp),
            )
        }
    }
}
