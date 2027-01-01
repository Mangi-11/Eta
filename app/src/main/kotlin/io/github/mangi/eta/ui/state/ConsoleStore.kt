package io.github.mangi.eta.ui.state

import android.content.Context
import androidx.compose.runtime.Immutable
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.terminal.ConsoleSessionController
import io.github.mangi.eta.agent.terminal.GhosttyKeyAction
import io.github.mangi.eta.agent.terminal.GhosttyVtConstants
import io.github.mangi.eta.agent.terminal.TerminalCursorStyle
import io.github.mangi.eta.agent.terminal.TerminalEngine
import io.github.mangi.eta.agent.terminal.TerminalEngineFactory
import io.github.mangi.eta.agent.terminal.TerminalEnvironment
import io.github.mangi.eta.agent.terminal.TerminalFrame
import io.github.mangi.eta.agent.terminal.TerminalKey
import io.github.mangi.eta.agent.terminal.TerminalModifiers
import io.github.mangi.eta.agent.terminal.TerminalMouseAction
import io.github.mangi.eta.agent.terminal.TerminalMouseButton
import io.github.mangi.eta.agent.terminal.TerminalMouseTrackingMode
import io.github.mangi.eta.agent.terminal.TerminalRow
import io.github.mangi.eta.agent.terminal.TerminalRuntime
import io.github.mangi.eta.agent.terminal.TerminalSelectionBounds
import io.github.mangi.eta.agent.terminal.TerminalThemeColors
import io.github.mangi.eta.agent.terminal.isLinux
import io.github.mangi.eta.agent.terminal.linux.LinuxEnvironmentPaths
import io.github.mangi.eta.agent.terminal.linux.SharedFolderMounts
import io.github.mangi.eta.agent.terminal.ptySupported
import io.github.mangi.eta.agent.terminal.terminalEnvironment
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.data.repository.LinuxEnvironmentSettingsRepository
import io.github.mangi.eta.ui.app.TerminalSessionLease
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 控制台一帧不可变视口快照：包装紧凑平面解码的 [TerminalFrame]，
 * 仅携带当前视口与少量 overscan 行，支持 120Hz 零多余分配绘制与按行 ID 缓存复用。
 */
@Immutable
internal data class ConsoleFrame(
    val terminal: TerminalFrame = TerminalFrame.EMPTY,
) {
    val rows: List<TerminalRow> get() = terminal.rows
    val cols: Int get() = terminal.cols
    val screenRows: Int get() = terminal.viewportRows
    val totalRows: Int get() = terminal.totalRows
    val viewportTopRow: Int get() = terminal.viewportTopRow
    val firstCapturedAbsRow: Int get() = terminal.firstCapturedAbsRow
    val overscanAbove: Int get() = terminal.overscanAbove
    val overscanBelow: Int get() = terminal.overscanBelow
    val cursorViewportRow: Int get() = terminal.cursorViewportRow
    val cursorViewportCol: Int get() = terminal.cursorViewportCol
    val cursorRow: Int get() = terminal.cursorActiveRow
    val cursorCol: Int get() = terminal.cursorActiveCol
    val cursorVisible: Boolean get() = terminal.cursorVisible
    val cursorBlinking: Boolean get() = terminal.cursorBlinking
    val cursorWideTail: Boolean get() = terminal.cursorWideTail
    val cursorStyle: TerminalCursorStyle get() = terminal.cursorStyle
    val cursorArgb: Int get() = terminal.cursorArgb
    val hasCursorColor: Boolean get() = terminal.hasCursorColor
    val defaultFgArgb: Int get() = terminal.defaultFgArgb
    val defaultBgArgb: Int get() = terminal.defaultBgArgb
    val reverseVideo: Boolean get() = terminal.reverseVideo
    val mouseTrackingMode: TerminalMouseTrackingMode get() = terminal.mouseTrackingMode
    val sgrMouseMode: Boolean get() = terminal.sgrMouseMode
    val sgrPixelsMouseMode: Boolean get() = terminal.sgrPixelsMouseMode
    val alternateScreenActive: Boolean get() = terminal.alternateScreenActive
    val alternateScrollMode: Boolean get() = terminal.alternateScrollMode
    val viewportActive: Boolean get() = terminal.viewportActive
    val generation: Int get() = terminal.generation
    val hyperlinks: List<String> get() = terminal.hyperlinks

    fun rowByAbsoluteRow(absRow: Int): TerminalRow? = terminal.rowByAbsoluteRow(absRow)
    fun rowByViewportY(viewportY: Int): TerminalRow? = terminal.rowByViewportY(viewportY)
    fun hyperlinkUri(hyperlinkId: Int): String? = terminal.hyperlinkUri(hyperlinkId)
}

@Immutable
internal data class ConsoleSessionUi(
    val id: String,
    val environment: TerminalEnvironment,
    val exited: Boolean = false,
    /** 从项目进入终端时创建的会话所属项目；再次从该项目进入时优先复用。 */
    val projectId: String? = null,
    /** 程序通过 OSC 0/2 设置的会话标题（仅展示，严禁写入日志）。 */
    val title: String = "",
)

@Immutable
internal data class ConsoleUiState(
    val sessions: List<ConsoleSessionUi> = emptyList(),
    val activeSessionId: String? = null,
    /** 环境 tab 的选择；与当前会话环境一致，无会话时表示新建会话的目标环境。 */
    val environment: TerminalEnvironment = TerminalEnvironment.ALPINE,
    val linuxEnvironment: TerminalEnvironment = TerminalEnvironment.ALPINE,
    val connected: Boolean = false,
    val exited: Boolean = false,
    /** null = 探测中；false 时入口回退到块式终端。 */
    val ptySupported: Boolean? = null,
    val failMessage: String? = null,
    /** 当前会话的视口画面；每个会话持有独立的 [TerminalEngine]。 */
    val frame: ConsoleFrame = ConsoleFrame(),
    /** 当前会话记忆的字号（sp）；null 表示采用界面默认等宽字号。 */
    val fontSizeSp: Float? = null,
)

/** 从终端引擎提取一帧视口级渲染快照。 */
internal fun snapshotConsoleFrame(
    engine: TerminalEngine,
    overscanAbove: Int = ConsoleStore.VIEWPORT_OVERSCAN_ABOVE_ROWS,
    overscanBelow: Int = ConsoleStore.VIEWPORT_OVERSCAN_ROWS,
    onlyIfDirty: Boolean = false,
    respectSyncOutput: Boolean = true,
): ConsoleFrame? = engine.snapshotFrame(
    overscanAbove = overscanAbove,
    overscanBelow = overscanBelow,
    onlyIfDirty = onlyIfDirty,
    respectSyncOutput = respectSyncOutput,
)?.let(::ConsoleFrame)

/**
 * 控制台页面的 App 级状态所有者：持有多个 PTY 会话与各自独立的 [TerminalEngine]（Android 真机走原生
 * `libghostty-vt`，宿主 JVM 单测或原生不可用时自动平滑回退）。
 *
 * 字节流在 IO 线程喂入引擎并按需排空 PTY 应答/OSC 52/铃声/标题，按节流与 Mode 2026 同步输出策略
 * 仅向 UI 发布当前视口 + overscan 帧。
 */
internal class ConsoleStore(
    context: Context,
    private val scope: CoroutineScope,
    private val engineFactory: (cols: Int, rows: Int, maxScrollbackLines: Int) -> TerminalEngine = { c, r, sb ->
        TerminalEngineFactory.create(c, r, sb)
    },
) {
    internal companion object {
        const val FLUSH_INTERVAL_MS = 16L
        /** Mode 2026 同步输出期间暂缓发布帧的安全上限；程序漏发结束标记时不至于卡死画面。 */
        const val SYNCHRONIZED_OUTPUT_TIMEOUT_MS = TerminalEngine.DEFAULT_SYNC_OUTPUT_TIMEOUT_MS
        const val SCROLLBACK_LINES = 3_000
        const val VIEWPORT_OVERSCAN_ROWS = TerminalEngine.DEFAULT_OVERSCAN_ROWS
        /** 视口上方预留足够滚回缓冲行，键盘收起展开画布时首帧即连续显现历史行，无顶部白屏与延迟跳入。 */
        const val VIEWPORT_OVERSCAN_ABOVE_ROWS = 32
        const val MIN_FONT_SIZE_SP = 10f
        const val MAX_FONT_SIZE_SP = 24f
        private const val CLIPBOARD_WRITE_BUFFER_CAPACITY = 16
        private const val BELL_BUFFER_CAPACITY = 8
        private const val MAX_DISPLAY_TITLE_LENGTH = 120
        /** 备用屏全屏 TUI resize 后等待其响应 SIGWINCH 重绘的短暂缓冲，避免先刷出裸裁切中间帧。 */
        private const val ALTERNATE_RESIZE_FLUSH_DELAY_MS = 120L
    }

    private data class SessionGeometry(
        val cols: Int,
        val rows: Int,
        val cellWidthPx: Int,
        val cellHeightPx: Int,
    )

    /** 按键与查询应答必须按产生顺序写入 stdin；单并发调度保证 FIFO，又不占用主线程。 */
    private val inputDispatcher = Dispatchers.IO.limitedParallelism(1)

    private val appContext = context.applicationContext
    private val sessionLeases = ConcurrentHashMap<String, TerminalSessionLease>()
    private val controller = ConsoleSessionController(
        logger = AndroidAgentLogger,
        linuxRootfsPathProvider = { environment ->
            environment.linuxDistribution?.let { distribution ->
                LinuxEnvironmentPaths.rootfsDir(appContext, distribution).absolutePath
            }
        },
        linuxSharedMountsProvider = { SharedFolderMounts.current() },
    )
    private val engineLock = Any()
    private val flushLock = Any()
    private val initialLinuxEnvironment =
        LinuxEnvironmentSettingsRepository.current(appContext).terminalEnvironment

    /** 每个会话独立的终端引擎；销毁、重启或关闭 Store 时确定性调用 `close()` 释放原生资源。 */
    private val engines = mutableMapOf<String, TerminalEngine>()

    private var themeColors = TerminalThemeColors(
        foregroundArgb = 0xFF000000.toInt(),
        backgroundArgb = 0xFFFFFFFF.toInt(),
        cursorArgb = 0,
        palette16Rgb = null,
        isDark = false,
    )
    private val sessionSizes = ConcurrentHashMap<String, SessionGeometry>()
    private val sessionFontSizes = ConcurrentHashMap<String, Float>()
    @Volatile private var lastFontSizeSp: Float? = null
    @Volatile private var lastFocused: Boolean = false

    private val _clipboardWrites = MutableSharedFlow<String>(
        extraBufferCapacity = CLIPBOARD_WRITE_BUFFER_CAPACITY,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    /** 当前会话收到的 OSC 52 剪贴板写入请求；仅前台界面收集期间安全写入系统剪贴板。 */
    val clipboardWrites: SharedFlow<String> = _clipboardWrites.asSharedFlow()

    private val _bellEvents = MutableSharedFlow<Unit>(
        extraBufferCapacity = BELL_BUFFER_CAPACITY,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    /** 当前会话收到 BEL 控制字符时发出的轻量提示事件。 */
    val bellEvents: SharedFlow<Unit> = _bellEvents.asSharedFlow()

    private val _uiState = MutableStateFlow(
        ConsoleUiState(
            environment = if (isReady(initialLinuxEnvironment)) {
                initialLinuxEnvironment
            } else {
                TerminalEnvironment.ANDROID
            },
            linuxEnvironment = initialLinuxEnvironment,
        ),
    )
    val uiState: StateFlow<ConsoleUiState> = _uiState.asStateFlow()

    /**
     * 会话启动期间网格尺寸仍会随软键盘变化；这期间只记录最新尺寸，就绪后再同步，只在主线程读写。
     */
    private var creatingSession = false
    private var projectTarget: TerminalProjectTarget? = null

    @Volatile private var lastFlushMs = 0L
    private var flushJob: Job? = null
    private var wasSyncOutputActive = false
    private var lastCols = 0
    private var lastRows = 0
    private var lastCellWidthPx = 0
    private var lastCellHeightPx = 0

    /** 探测 PTY 前提；结果缓存进状态，不支持时入口回退到块式终端。 */
    fun probePtySupport() {
        scope.launch {
            val supported = withContext(Dispatchers.IO) { ptySupported() }
            _uiState.update { it.copy(ptySupported = supported) }
        }
    }

    fun refreshLinuxEnvironment() {
        val selected = LinuxEnvironmentSettingsRepository.current(appContext).terminalEnvironment
        _uiState.update { state ->
            state.copy(
                linuxEnvironment = selected,
                environment = if (state.environment.isLinux) selected else state.environment,
            )
        }
    }

    /**
     * 确保当前有存活会话；网格尺寸或单元格像素尺寸变化重入时只同步尺寸，不重建会话。
     * [environment] 仅用于没有可复用会话时的新建。
     */
    fun open(
        environment: TerminalEnvironment,
        cols: Int,
        rows: Int,
        cellWidthPx: Int = 0,
        cellHeightPx: Int = 0,
    ) {
        if (cols <= 0 || rows <= 0) return
        lastCols = cols
        lastRows = rows
        if (cellWidthPx > 0) lastCellWidthPx = cellWidthPx
        if (cellHeightPx > 0) lastCellHeightPx = cellHeightPx
        val state = _uiState.value
        val activeId = state.activeSessionId
        if (activeId != null && controller.sessionAlive(activeId)) {
            resizeSession(activeId, cols, rows, lastCellWidthPx, lastCellHeightPx)
            return
        }
        if (creatingSession) return
        if (activeId == null) {
            val target = projectTarget
            val reusable = state.sessions.lastOrNull {
                !it.exited && it.environment == environment && (target == null || it.projectId == target.projectId)
            }
            if (reusable != null && controller.sessionAlive(reusable.id)) {
                switchSession(reusable.id)
                return
            }
        }
        createSession(environment, cols, rows, lastCellWidthPx, lastCellHeightPx)
    }

    /**
     * 进入终端时指定项目上下文：已有该项目的存活会话则切过去，否则回到空态，
     * 由网格回调在项目目录新建会话。传 null 只清除项目上下文，不打断当前会话。
     */
    fun focusProject(target: TerminalProjectTarget?) {
        projectTarget = target
        if (target == null) return
        val state = _uiState.value
        val owned = state.sessions.filter { !it.exited && it.projectId == target.projectId }
        val reusable = owned.lastOrNull { it.environment == state.environment } ?: owned.lastOrNull()
        when {
            reusable != null -> if (reusable.id != state.activeSessionId) switchSession(reusable.id)
            state.activeSessionId != null -> _uiState.update {
                it.copy(activeSessionId = null, connected = false, exited = false, failMessage = null, frame = ConsoleFrame())
            }
        }
    }

    /** 以当前环境与最近一次网格尺寸新建会话。 */
    fun newSession() {
        if (lastCols <= 0 || lastRows <= 0) return
        createSession(_uiState.value.environment, lastCols, lastRows, lastCellWidthPx, lastCellHeightPx)
    }

    fun switchSession(sessionId: String) {
        val previousId = _uiState.value.activeSessionId
        val session = _uiState.value.sessions.find { it.id == sessionId } ?: return
        if (previousId != null && previousId != sessionId && lastFocused) {
            sendFocusToSession(previousId, focused = false)
        }
        synchronized(flushLock) {
            flushJob?.cancel()
            flushJob = null
            wasSyncOutputActive = false
        }
        _uiState.update { state ->
            state.copy(
                activeSessionId = sessionId,
                environment = session.environment,
                connected = !session.exited,
                exited = session.exited,
                failMessage = null,
                fontSizeSp = sessionFontSizes[sessionId] ?: lastFontSizeSp,
            )
        }
        // 会话在后台期间网格可能已变化（横竖屏、软键盘），切回时按当前网格同步。
        if (lastCols > 0 && lastRows > 0) {
            resizeSession(sessionId, lastCols, lastRows, lastCellWidthPx, lastCellHeightPx)
        }
        if (lastFocused) {
            sendFocusToSession(sessionId, focused = true)
        }
        flushFrame(sessionId, onlyIfDirty = false, respectSyncOutput = false)
    }

    /** 关闭指定会话；确定性关闭关联原生引擎，并在关闭当前会话时切换到剩余最近的会话。 */
    fun closeSession(sessionId: String) {
        scope.launch(Dispatchers.IO) {
            controller.closeSession(sessionId)
            sessionLeases.remove(sessionId)?.release()
        }
        val removed = synchronized(engineLock) { engines.remove(sessionId) }
        removed?.close()
        sessionSizes.remove(sessionId)
        sessionFontSizes.remove(sessionId)
        _uiState.update { state ->
            val sessions = state.sessions.filterNot { it.id == sessionId }
            if (state.activeSessionId != sessionId) {
                state.copy(sessions = sessions)
            } else {
                val next = sessions.lastOrNull()
                state.copy(
                    sessions = sessions,
                    activeSessionId = next?.id,
                    environment = next?.environment ?: state.environment,
                    connected = next != null && !next.exited,
                    exited = next?.exited == true,
                    failMessage = null,
                    frame = ConsoleFrame(),
                    fontSizeSp = next?.let { sessionFontSizes[it.id] } ?: lastFontSizeSp,
                )
            }
        }
        _uiState.value.activeSessionId?.let {
            flushFrame(it, onlyIfDirty = false, respectSyncOutput = false)
        }
    }

    /** 重启指定会话：终止并释放旧引擎后按原环境与网格尺寸重开。 */
    fun restartSession(sessionId: String) {
        if (creatingSession) return
        val session = _uiState.value.sessions.find { it.id == sessionId } ?: return
        val size = sessionSizes[sessionId] ?: SessionGeometry(lastCols, lastRows, lastCellWidthPx, lastCellHeightPx)
        if (size.cols <= 0 || size.rows <= 0) return
        scope.launch(Dispatchers.IO) {
            controller.closeSession(sessionId)
            sessionLeases.remove(sessionId)?.release()
        }
        val removed = synchronized(engineLock) { engines.remove(sessionId) }
        removed?.close()
        sessionSizes.remove(sessionId)
        sessionFontSizes.remove(sessionId)?.let { lastFontSizeSp = it }
        _uiState.update { state ->
            state.copy(sessions = state.sessions.filterNot { it.id == sessionId })
        }
        createSession(session.environment, size.cols, size.rows, size.cellWidthPx, size.cellHeightPx)
    }

    /** 切换环境 tab：只改目标环境；有该环境的存活会话则切过去，否则由网格回调新建。 */
    fun switchEnvironment(environment: TerminalEnvironment) {
        val state = _uiState.value
        if (state.environment == environment && state.activeSessionId != null) return
        val target = projectTarget
        val reusable = state.sessions.lastOrNull {
            !it.exited && it.environment == environment && (target == null || it.projectId == target.projectId)
        }
        if (reusable != null) {
            switchSession(reusable.id)
        } else {
            _uiState.update {
                it.copy(
                    environment = environment,
                    activeSessionId = null,
                    connected = false,
                    exited = false,
                    failMessage = null,
                    frame = ConsoleFrame(),
                )
            }
        }
    }

    /** 当前会话断开后以同一环境与网格尺寸重连。 */
    fun reconnect() {
        val activeId = _uiState.value.activeSessionId ?: return
        restartSession(activeId)
    }

    fun write(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        val sessionId = _uiState.value.activeSessionId ?: return
        scope.launch(inputDispatcher) { controller.write(sessionId, bytes) }
    }

    fun write(text: String) {
        if (text.isEmpty()) return
        write(text.toByteArray(Charsets.UTF_8))
    }

    /** 功能键交由当前会话原生编码器（自动享 Kitty Keyboard Protocol、DECCKM、modifyOtherKeys）。 */
    fun sendKey(
        key: TerminalKey,
        modifiers: TerminalModifiers = TerminalModifiers.NONE,
        action: GhosttyKeyAction = GhosttyKeyAction.PRESS,
    ) {
        val encoded = activeEngine { it.encodeKey(key, modifiers, action) } ?: return
        write(encoded)
    }

    fun sendText(text: String, modifiers: TerminalModifiers = TerminalModifiers.NONE) {
        if (text.isEmpty()) return
        val encoded = activeEngine { it.encodeText(text, modifiers) } ?: return
        write(encoded)
    }

    fun paste(text: String) {
        if (text.isEmpty()) return
        val encoded = activeEngine { it.encodePaste(text) } ?: return
        write(encoded)
    }

    fun isPasteSafe(text: String): Boolean =
        activeEngine { it.isPasteSafe(text) } ?: true

    /** 焦点变化时按当前会话的 Focus Reporting 模式（?1004）回传 `ESC [ I` / `ESC [ O`。 */
    fun onFocusChanged(focused: Boolean) {
        if (lastFocused == focused) return
        lastFocused = focused
        val sessionId = _uiState.value.activeSessionId ?: return
        sendFocusToSession(sessionId, focused)
    }

    /** 按当前会话的鼠标追踪级别与 SGR/X10 协议发送单元格坐标鼠标事件。 */
    fun sendMouseEvent(
        button: TerminalMouseButton,
        action: TerminalMouseAction,
        col1Based: Int,
        row1Based: Int,
        modifiers: TerminalModifiers = TerminalModifiers.NONE,
        anyButtonPressed: Boolean = action == TerminalMouseAction.PRESS || action == TerminalMouseAction.DRAG,
    ) {
        val encoded = activeEngine { engine ->
            engine.encodeMouseCell(
                button = button,
                action = action,
                col1Based = col1Based,
                row1Based = row1Based,
                modifiers = modifiers,
                anyButtonPressed = anyButtonPressed,
            )
        } ?: return
        write(encoded)
    }

    /** 支持 SGR-Pixels（?1016）等需要精确像素坐标的鼠标事件编码。 */
    fun sendMousePixelEvent(
        button: TerminalMouseButton,
        action: TerminalMouseAction,
        posX: Float,
        posY: Float,
        screenWidthPx: Int,
        screenHeightPx: Int,
        cellWidthPx: Int,
        cellHeightPx: Int,
        paddingLeftPx: Int,
        paddingTopPx: Int,
        modifiers: TerminalModifiers = TerminalModifiers.NONE,
        anyButtonPressed: Boolean = action == TerminalMouseAction.PRESS || action == TerminalMouseAction.DRAG,
    ) {
        val encoded = activeEngine { engine ->
            engine.encodeMouse(
                button = button,
                action = action,
                posX = posX,
                posY = posY,
                screenWidthPx = screenWidthPx,
                screenHeightPx = screenHeightPx,
                cellWidthPx = cellWidthPx,
                cellHeightPx = cellHeightPx,
                paddingLeftPx = paddingLeftPx,
                paddingTopPx = paddingTopPx,
                modifiers = modifiers,
                anyButtonPressed = anyButtonPressed,
            )
        } ?: return
        write(encoded)
    }

    /** 视口级滚动：直接驱动原生视口并即时刷新当前视口 + overscan 快照。 */
    fun scrollViewportToRow(row: Int) {
        val sessionId = _uiState.value.activeSessionId ?: return
        val engine = engineFor(sessionId) ?: return
        engine.scrollViewportToRow(row)
        flushFrame(sessionId, onlyIfDirty = true, respectSyncOutput = false)
    }

    fun scrollViewportDelta(deltaRows: Int) {
        if (deltaRows == 0) return
        val sessionId = _uiState.value.activeSessionId ?: return
        val engine = engineFor(sessionId) ?: return
        engine.scrollViewportDelta(deltaRows)
        flushFrame(sessionId, onlyIfDirty = true, respectSyncOutput = false)
    }

    fun scrollViewportToBottom() {
        val sessionId = _uiState.value.activeSessionId ?: return
        val engine = engineFor(sessionId) ?: return
        engine.scrollViewportToBottom()
        flushFrame(sessionId, onlyIfDirty = true, respectSyncOutput = false)
    }

    fun scrollViewportToTop() {
        val sessionId = _uiState.value.activeSessionId ?: return
        val engine = engineFor(sessionId) ?: return
        engine.scrollViewportToTop()
        flushFrame(sessionId, onlyIfDirty = true, respectSyncOutput = false)
    }

    /** 跨滚回提取选区纯文本（自动按软换行还原并裁剪尾随空白）。 */
    fun extractSelectionText(
        startRow: Int,
        startCol: Int,
        endRow: Int,
        endCol: Int,
        rectangle: Boolean = false,
    ): String = activeEngine { engine ->
        engine.extractSelectionText(
            coordSpace = GhosttyVtConstants.COORD_SCREEN,
            startRow = startRow,
            startCol = startCol,
            endRow = endRow,
            endCol = endCol,
            rectangle = rectangle,
        )
    }.orEmpty()

    /** 原生选词（支持跨软换行边界）。 */
    fun selectWordAt(absRow: Int, col: Int): TerminalSelectionBounds? =
        activeEngine { it.selectWordAt(GhosttyVtConstants.COORD_SCREEN, absRow, col) }

    /** 查询屏幕绝对坐标处的 OSC 8 超链接 URI。 */
    fun getHyperlinkAt(absRow: Int, col: Int): String? =
        activeEngine { it.getHyperlinkAt(GhosttyVtConstants.COORD_SCREEN, absRow, col) }

    /** 记录当前会话缩放后的字号（sp），离开终端页或切换会话后再切回仍保留。 */
    fun setFontSizeSp(fontSizeSp: Float) {
        if (!fontSizeSp.isFinite()) return
        val clamped = fontSizeSp.coerceIn(MIN_FONT_SIZE_SP, MAX_FONT_SIZE_SP)
        lastFontSizeSp = clamped
        _uiState.value.activeSessionId?.let { sessionFontSizes[it] = clamped }
        _uiState.update { it.copy(fontSizeSp = clamped) }
    }

    /**
     * 更新全部会话的主题色与 16 色 ANSI 调色板；
     * 若任意会话开启了 Mode 2031 且深浅色发生变化，立即将生成的颜色方案报告写回对应 PTY。
     */
    fun setThemeColors(
        foregroundArgb: Int,
        backgroundArgb: Int,
        cursorArgb: Int = 0,
        palette16Rgb: IntArray? = null,
        isDark: Boolean = false,
    ) {
        val nextTheme = TerminalThemeColors(
            foregroundArgb = foregroundArgb,
            backgroundArgb = backgroundArgb,
            cursorArgb = cursorArgb,
            palette16Rgb = palette16Rgb?.copyOf(),
            isDark = isDark,
        )
        val entries = synchronized(engineLock) {
            themeColors = nextTheme
            engines.entries.map { it.key to it.value }
        }
        for ((sessionId, engine) in entries) {
            val mode2031Report = engine.setThemeColors(nextTheme)
            if (mode2031Report != null && mode2031Report.isNotEmpty()) {
                scope.launch(inputDispatcher) { controller.write(sessionId, mode2031Report) }
            }
        }
        _uiState.value.activeSessionId?.let { activeId ->
            flushFrame(activeId, onlyIfDirty = true, respectSyncOutput = false)
        }
    }

    private fun sendFocusToSession(sessionId: String, focused: Boolean) {
        val bytes = engineFor(sessionId)?.encodeFocus(focused) ?: return
        if (bytes.isNotEmpty()) {
            scope.launch(inputDispatcher) { controller.write(sessionId, bytes) }
        }
    }

    private fun engineFor(sessionId: String): TerminalEngine? =
        synchronized(engineLock) { engines[sessionId] }

    private fun <T> activeEngine(read: (TerminalEngine) -> T): T? {
        val sessionId = _uiState.value.activeSessionId ?: return null
        val engine = synchronized(engineLock) { engines[sessionId] } ?: return null
        return read(engine)
    }

    /** 终端引擎与 PTY 同步改尺寸（透传单元格像素宽高，支持 XTWINOPS 与 SGR-Pixels）。 */
    private fun resizeSession(
        sessionId: String,
        cols: Int,
        rows: Int,
        cellWidthPx: Int,
        cellHeightPx: Int,
    ) {
        val next = SessionGeometry(cols, rows, cellWidthPx, cellHeightPx)
        val prev = sessionSizes[sessionId]
        if (prev == next) return
        sessionSizes[sessionId] = next
        val engine = engineFor(sessionId)
        val gridChanged = prev == null || prev.cols != cols || prev.rows != rows
        val resized = engine?.resize(cols, rows, cellWidthPx, cellHeightPx) == true
        if (gridChanged) {
            scope.launch(inputDispatcher) { controller.resize(sessionId, cols, rows) }
        }
        if (resized) {
            // Mode 2048（?2048h）开启时 resize 会同步入队带内尺寸报告，立即排空回写 PTY 避免滞留。
            engine.drainPtyResponses()?.takeIf { it.isNotEmpty() }?.let { report ->
                scope.launch(inputDispatcher) { controller.write(sessionId, report) }
            }
        }
        if (resized || gridChanged) {
            val deferForAlternateRedraw =
                sessionId == _uiState.value.activeSessionId &&
                    prev != null &&
                    gridChanged &&
                    _uiState.value.frame.alternateScreenActive
            if (deferForAlternateRedraw) {
                scheduleFlush(sessionId, ALTERNATE_RESIZE_FLUSH_DELAY_MS, replaceExisting = true)
            } else {
                flushFrame(sessionId, onlyIfDirty = true, respectSyncOutput = false)
            }
        }
    }

    fun close() {
        synchronized(flushLock) {
            flushJob?.cancel()
            flushJob = null
        }
        controller.close()
        val toClose = synchronized(engineLock) {
            engines.values.toList().also { engines.clear() }
        }
        toClose.forEach { it.close() }
        sessionLeases.values.forEach { it.release() }
        sessionLeases.clear()
    }

    private fun createSession(
        environment: TerminalEnvironment,
        cols: Int,
        rows: Int,
        cellWidthPx: Int,
        cellHeightPx: Int,
    ) {
        if (cols <= 0 || rows <= 0 || creatingSession) return
        lastCols = cols
        lastRows = rows
        if (cellWidthPx > 0) lastCellWidthPx = cellWidthPx
        if (cellHeightPx > 0) lastCellHeightPx = cellHeightPx
        val capturedCellWidthPx = lastCellWidthPx
        val capturedCellHeightPx = lastCellHeightPx
        creatingSession = true
        _uiState.update { it.copy(connected = false, exited = false, failMessage = null) }
        scope.launch(Dispatchers.IO) {
            try {
                startSession(environment, cols, rows, capturedCellWidthPx, capturedCellHeightPx)
            } finally {
                withContext(NonCancellable + Dispatchers.Main) { creatingSession = false }
            }
            withContext(Dispatchers.Main) {
                // 启动期间网格可能已变化，按最新尺寸同步一次。
                _uiState.value.activeSessionId?.let {
                    resizeSession(it, lastCols, lastRows, lastCellWidthPx, lastCellHeightPx)
                }
            }
        }
    }

    private fun startSession(
        environment: TerminalEnvironment,
        cols: Int,
        rows: Int,
        cellWidthPx: Int,
        cellHeightPx: Int,
    ) {
        val rootfs = environment.linuxDistribution?.let { LinuxEnvironmentPaths.rootfsDir(appContext, it).absolutePath }
        val identity = TerminalRuntime.defaultIdentity(environment, rootfs)
        val lease = if (identity == "user") {
            TerminalSessionLease.acquire(appContext) { sessionId -> scope.launch { closeSession(sessionId) } } ?: run {
                _uiState.update { it.copy(failMessage = appContext.getString(R.string.capability_background_failed)) }
                return
            }
        } else {
            null
        }
        val target = projectTarget
        val result = try {
            controller.open(
                environment = environment,
                identity = identity,
                cwd = target?.cwdFor(environment),
                cols = cols,
                rows = rows,
                onOutput = ::onOutput,
                onExit = { sessionId ->
                    lease?.release()
                    onExit(sessionId)
                },
            )
        } catch (failure: Throwable) {
            lease?.release()
            throw failure
        }
        when (result) {
            is ConsoleSessionController.OpenResult.Ready -> {
                if (lease != null) {
                    sessionLeases[result.sessionId] = lease
                    if (!lease.attach(result.sessionId) || !controller.sessionAlive(result.sessionId)) {
                        controller.closeSession(result.sessionId)
                        sessionLeases.remove(result.sessionId)?.release()
                        _uiState.update { it.copy(failMessage = appContext.getString(R.string.terminal_session_closed)) }
                        return
                    }
                }
                val engine = engineFactory(cols, rows, SCROLLBACK_LINES)
                if (cellWidthPx > 0 && cellHeightPx > 0) {
                    val _ = engine.resize(cols, rows, cellWidthPx, cellHeightPx)
                }
                val initialTheme = synchronized(engineLock) {
                    val replaced = engines.put(result.sessionId, engine)
                    replaced?.close()
                    themeColors
                }
                engine.setThemeColors(initialTheme)?.takeIf { it.isNotEmpty() }?.let { reply ->
                    scope.launch(inputDispatcher) { controller.write(result.sessionId, reply) }
                }
                sessionSizes[result.sessionId] = SessionGeometry(cols, rows, cellWidthPx, cellHeightPx)
                lastFontSizeSp?.let { sessionFontSizes[result.sessionId] = it }
                val initialFrame = snapshotConsoleFrame(engine, onlyIfDirty = false, respectSyncOutput = false)
                    ?: ConsoleFrame()
                _uiState.update { state ->
                    state.copy(
                        sessions = state.sessions + ConsoleSessionUi(
                            id = result.sessionId,
                            environment = environment,
                            projectId = target?.projectId,
                        ),
                        activeSessionId = result.sessionId,
                        environment = environment,
                        connected = true,
                        exited = false,
                        frame = initialFrame,
                        fontSizeSp = sessionFontSizes[result.sessionId] ?: state.fontSizeSp,
                    )
                }
            }
            is ConsoleSessionController.OpenResult.Failed -> {
                lease?.release()
                _uiState.update { it.copy(connected = false, failMessage = result.message) }
            }
        }
    }

    private fun onOutput(sessionId: String, chunk: ByteArray) {
        val engine = engineFor(sessionId) ?: return
        val effects = engine.write(chunk)

        // 查询应答不经过界面，后台会话也要及时回复，否则程序会阻塞在等待上。
        effects.ptyResponses?.let { reply ->
            if (reply.isNotEmpty()) {
                scope.launch(inputDispatcher) { controller.write(sessionId, reply) }
            }
        }

        effects.title?.let { rawTitle ->
            val sanitized = sanitizeDisplayTitle(rawTitle)
            _uiState.update { state ->
                val changed = state.sessions.any { it.id == sessionId && it.title != sanitized }
                if (!changed) {
                    state
                } else {
                    state.copy(
                        sessions = state.sessions.map {
                            if (it.id == sessionId) it.copy(title = sanitized) else it
                        },
                    )
                }
            }
        }

        if (sessionId != _uiState.value.activeSessionId) return

        if (effects.clipboardWrites.isNotEmpty()) {
            effects.clipboardWrites.forEach { _clipboardWrites.tryEmit(it) }
        }
        if (effects.bellCount > 0) {
            _bellEvents.tryEmit(Unit)
        }

        val syncJustEnded: Boolean
        synchronized(flushLock) {
            syncJustEnded = wasSyncOutputActive && !effects.syncOutputActive
            wasSyncOutputActive = effects.syncOutputActive
        }

        when {
            effects.syncOutputActive -> {
                val holdMs = engine.remainingSyncOutputHoldMs()
                if (holdMs > 0L) {
                    scheduleFlush(sessionId, holdMs + 1L, replaceExisting = true)
                } else {
                    flushFrame(sessionId, onlyIfDirty = true, respectSyncOutput = true)
                }
            }
            syncJustEnded -> {
                cancelScheduledFlush()
                flushFrame(sessionId, onlyIfDirty = true, respectSyncOutput = false)
            }
            else -> {
                val now = monotonicMs()
                val elapsed = now - lastFlushMs
                if (elapsed >= FLUSH_INTERVAL_MS) {
                    cancelScheduledFlush()
                    flushFrame(sessionId, onlyIfDirty = true, respectSyncOutput = true)
                } else {
                    scheduleFlush(sessionId, (FLUSH_INTERVAL_MS - elapsed).coerceAtLeast(1L), replaceExisting = false)
                }
            }
        }
    }

    private fun cancelScheduledFlush() {
        synchronized(flushLock) {
            flushJob?.cancel()
            flushJob = null
        }
    }

    private fun scheduleFlush(sessionId: String, delayMs: Long, replaceExisting: Boolean) {
        val jobToStart: Job = synchronized(flushLock) {
            val current = flushJob
            if (current != null && !current.isCompleted) {
                if (!replaceExisting) return
                current.cancel()
            }
            val safeDelayMs = delayMs.coerceAtLeast(1L)
            scope.launch(start = CoroutineStart.LAZY) {
                delay(safeDelayMs)
                val myJob = currentCoroutineContext()[Job]
                val isCurrent = synchronized(flushLock) {
                    if (flushJob === myJob) {
                        flushJob = null
                        true
                    } else {
                        false
                    }
                }
                if (!isCurrent || !currentCoroutineContext().isActive) return@launch
                val engine = engineFor(sessionId) ?: return@launch
                val remainingHoldMs = engine.remainingSyncOutputHoldMs()
                if (remainingHoldMs > 0L) {
                    // 时钟截断或调度提前唤醒导致 Mode 2026 尚未满安全上限时继续按剩余时间重排，杜绝永久停帧。
                    scheduleFlush(sessionId, remainingHoldMs + 1L, replaceExisting = true)
                } else {
                    flushFrame(sessionId, onlyIfDirty = true, respectSyncOutput = true)
                }
            }.also { flushJob = it }
        }
        val _ = jobToStart.start()
    }

    private fun flushFrame(
        sessionId: String,
        onlyIfDirty: Boolean = true,
        respectSyncOutput: Boolean = true,
    ) {
        val engine = engineFor(sessionId) ?: return
        val frame = snapshotConsoleFrame(
            engine = engine,
            overscanAbove = VIEWPORT_OVERSCAN_ABOVE_ROWS,
            overscanBelow = VIEWPORT_OVERSCAN_ROWS,
            onlyIfDirty = onlyIfDirty,
            respectSyncOutput = respectSyncOutput,
        ) ?: return
        if (sessionId != _uiState.value.activeSessionId) return
        lastFlushMs = monotonicMs()
        _uiState.update { it.copy(frame = frame) }
    }

    private fun onExit(sessionId: String) {
        sessionLeases.remove(sessionId)?.release()
        _uiState.update { state ->
            val sessions = state.sessions.map {
                if (it.id == sessionId) it.copy(exited = true) else it
            }
            if (state.activeSessionId == sessionId) {
                state.copy(sessions = sessions, connected = false, exited = true)
            } else {
                state.copy(sessions = sessions)
            }
        }
        flushFrame(sessionId, onlyIfDirty = false, respectSyncOutput = false)
    }

    private fun isReady(environment: TerminalEnvironment): Boolean =
        environment.linuxDistribution?.let { distribution ->
            LinuxEnvironmentPaths.rootfsReady(
                LinuxEnvironmentPaths.rootfsDir(appContext, distribution).absolutePath,
            )
        } ?: false

    private fun sanitizeDisplayTitle(raw: String): String {
        val cleaned = buildString(raw.length.coerceAtMost(MAX_DISPLAY_TITLE_LENGTH)) {
            for (ch in raw) {
                if (length >= MAX_DISPLAY_TITLE_LENGTH) break
                if (ch.code >= 0x20 && ch.code != 0x7F) append(ch)
            }
        }
        return cleaned.trim()
    }

    private fun monotonicMs(): Long = System.nanoTime() / 1_000_000L
}
