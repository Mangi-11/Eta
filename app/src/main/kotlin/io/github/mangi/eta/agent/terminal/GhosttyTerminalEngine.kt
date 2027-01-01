package io.github.mangi.eta.agent.terminal

import java.lang.ref.Cleaner
import java.util.concurrent.atomic.AtomicLong

/**
 * 基于官方 `libghostty-vt` JNI 的原生终端引擎实现。
 *
 * 线程与内存安全模型：
 * - [handleRef]（`AtomicLong`）配合 [nativeLock] 串行化全部原生调用与 [close]，杜绝 `eta_vt_destroy` 与并发调用竞态；
 * - [close] 幂等且立即注销 [Cleaner] 兜底，GC 兜底动作 [NativeCleanupAction] 为独立类，不捕获外部实例，避免泄漏。
 */
internal class GhosttyTerminalEngine private constructor(
    initialHandle: Long,
    initialCols: Int,
    initialRows: Int,
    private val backend: GhosttyVtBackend,
    private val syncOutputTimeoutMs: Long,
    private val clockMs: () -> Long,
) : TerminalEngine {

    private val nativeLock = Any()
    private val handleRef = AtomicLong(initialHandle)
    private val cleanable: Cleaner.Cleanable = CLEANER.register(
        this,
        NativeCleanupAction(nativeLock, handleRef, backend),
    )
    private val revisionAllocator = RowRevisionAllocator()

    @Volatile
    private var currentCols: Int = initialCols

    @Volatile
    private var currentRows: Int = initialRows

    private var syncHoldStartedAtMs: Long = -1L
    private var lastFrame: TerminalFrame? = null

    override val isClosed: Boolean get() = handleRef.get() == 0L
    override val isNativeBacked: Boolean get() = true
    override val cols: Int get() = currentCols
    override val rows: Int get() = currentRows

    override fun write(data: ByteArray, offset: Int, length: Int): TerminalWriteEffects = synchronized(nativeLock) {
        val handle = handleRef.get()
        if (handle == 0L) return TerminalWriteEffects()
        if (offset < 0 || length < 0 || offset > data.size || length > data.size - offset) {
            return TerminalWriteEffects()
        }

        val status = backend.write(handle, data, offset, length)
        val syncActive = (status and GhosttyVtConstants.WRITE_SYNC_OUTPUT) != 0
        if (syncActive) {
            if (syncHoldStartedAtMs < 0L) syncHoldStartedAtMs = clockMs()
        } else {
            syncHoldStartedAtMs = -1L
        }

        val ptyResponses = if ((status and GhosttyVtConstants.WRITE_PTY_REPLY_PENDING) != 0) {
            backend.drainPtyResponses(handle)?.takeIf { it.isNotEmpty() }
        } else {
            null
        }
        val clipboardWrites = if ((status and GhosttyVtConstants.WRITE_CLIPBOARD_PENDING) != 0) {
            backend.drainClipboardWrites(handle)?.asList().orEmpty()
        } else {
            emptyList()
        }
        val bellCount = if ((status and GhosttyVtConstants.WRITE_BELL_PENDING) != 0) {
            backend.consumeBellCount(handle).coerceAtLeast(0)
        } else {
            0
        }
        val title = if ((status and GhosttyVtConstants.WRITE_TITLE_CHANGED) != 0) {
            backend.getTitle(handle)
        } else {
            null
        }
        val pwd = if ((status and GhosttyVtConstants.WRITE_PWD_CHANGED) != 0) {
            backend.getPwd(handle)
        } else {
            null
        }

        TerminalWriteEffects(
            ptyResponses = ptyResponses,
            clipboardWrites = clipboardWrites,
            bellCount = bellCount,
            title = title,
            pwd = pwd,
            syncOutputActive = syncActive,
            alternateScreenActive = (status and GhosttyVtConstants.WRITE_ALT_SCREEN) != 0,
        )
    }

    override fun resize(cols: Int, rows: Int, cellWidthPx: Int, cellHeightPx: Int): Boolean = synchronized(nativeLock) {
        val handle = handleRef.get()
        if (handle == 0L) return false
        val clampedCols = cols.coerceIn(GhosttyVtConstants.MIN_DIM, GhosttyVtConstants.MAX_DIM)
        val clampedRows = rows.coerceIn(GhosttyVtConstants.MIN_DIM, GhosttyVtConstants.MAX_DIM)
        val ok = backend.resize(
            handle = handle,
            cols = clampedCols,
            rows = clampedRows,
            cellWidthPx = cellWidthPx.coerceAtLeast(0),
            cellHeightPx = cellHeightPx.coerceAtLeast(0),
        )
        if (ok) {
            currentCols = clampedCols
            currentRows = clampedRows
            syncHoldStartedAtMs = -1L
        }
        ok
    }

    override fun reset() {
        synchronized(nativeLock) {
            val handle = handleRef.get()
            if (handle == 0L) return
            backend.reset(handle)
            syncHoldStartedAtMs = -1L
            lastFrame = null
        }
    }

    override fun scrollViewportDelta(deltaRows: Int) {
        if (deltaRows == 0) return
        synchronized(nativeLock) {
            val handle = handleRef.get()
            if (handle == 0L) return
            backend.scrollViewportDelta(handle, deltaRows)
        }
    }

    override fun scrollViewportToTop() {
        synchronized(nativeLock) {
            val handle = handleRef.get()
            if (handle == 0L) return
            backend.scrollViewportToTop(handle)
        }
    }

    override fun scrollViewportToBottom() {
        synchronized(nativeLock) {
            val handle = handleRef.get()
            if (handle == 0L) return
            backend.scrollViewportToBottom(handle)
        }
    }

    override fun scrollViewportToRow(row: Int) {
        synchronized(nativeLock) {
            val handle = handleRef.get()
            if (handle == 0L) return
            backend.scrollViewportToRow(handle, row.coerceAtLeast(0))
        }
    }

    override fun setThemeColors(theme: TerminalThemeColors): ByteArray? = synchronized(nativeLock) {
        val handle = handleRef.get()
        if (handle == 0L) return null
        val reportQueued = backend.setThemeColors(
            handle = handle,
            fgArgb = theme.foregroundArgb,
            bgArgb = theme.backgroundArgb,
            cursorArgb = theme.cursorArgb,
            paletteRgb = theme.palette16Rgb,
            isDark = theme.isDark,
        )
        if (reportQueued) {
            backend.drainPtyResponses(handle)?.takeIf { it.isNotEmpty() }
        } else {
            null
        }
    }

    override fun drainPtyResponses(): ByteArray? = synchronized(nativeLock) {
        val handle = handleRef.get()
        if (handle == 0L) return null
        backend.drainPtyResponses(handle)?.takeIf { it.isNotEmpty() }
    }

    override fun remainingSyncOutputHoldMs(): Long = synchronized(nativeLock) {
        val started = syncHoldStartedAtMs
        if (started < 0L) return 0L
        (syncOutputTimeoutMs - (clockMs() - started)).coerceAtLeast(0L)
    }

    override fun snapshotFrame(
        overscanAbove: Int,
        overscanBelow: Int,
        onlyIfDirty: Boolean,
        respectSyncOutput: Boolean,
    ): TerminalFrame? = synchronized(nativeLock) {
        val handle = handleRef.get()
        if (handle == 0L) return null

        val nowMs = clockMs()
        if (respectSyncOutput && syncHoldStartedAtMs >= 0L) {
            if (nowMs - syncHoldStartedAtMs < syncOutputTimeoutMs) {
                return null
            }
            // 超时安全兜底：放行一次快照并重置计时，防止异常程序长期开启 Mode 2026 卡死画面。
            syncHoldStartedAtMs = nowMs
        }

        val bundle = backend.snapshotFrame(
            handle = handle,
            overscanAbove = overscanAbove.coerceIn(0, GhosttyVtConstants.MAX_OVERSCAN),
            overscanBelow = overscanBelow.coerceIn(0, GhosttyVtConstants.MAX_OVERSCAN),
            onlyIfDirty = onlyIfDirty,
        ) ?: return null

        val decoded = GhosttyFrameDecoder.decode(
            bundle = bundle,
            previousFrame = lastFrame,
            revisionAllocator = revisionAllocator,
        ) ?: return null

        val prev = lastFrame
        if (onlyIfDirty && prev != null && decoded.generation == prev.generation && decoded.dirty == GhosttyVtConstants.DIRTY_FALSE) {
            return null
        }

        // 与帧内实时标志保持一致（若 Mode 2026 已结束则清除挂起时间戳）。
        if (!decoded.synchronizedOutput) {
            syncHoldStartedAtMs = -1L
        }
        lastFrame = decoded
        decoded
    }

    override fun encodeKey(
        key: TerminalKey,
        modifiers: TerminalModifiers,
        action: GhosttyKeyAction,
        composing: Boolean,
    ): ByteArray? = synchronized(nativeLock) {
        val handle = handleRef.get()
        if (handle == 0L) return null
        val spec = GhosttyKeyMapping.specForTerminalKey(key, modifiers)
        backend.encodeKey(
            handle = handle,
            ghosttyKey = spec.ghosttyKey,
            action = action.code,
            mods = spec.mods,
            consumedMods = spec.consumedMods,
            unshiftedCodepoint = spec.unshiftedCodepoint,
            utf8Text = spec.utf8Text,
            composing = composing,
        )?.takeIf { it.isNotEmpty() }
    }

    override fun encodeText(
        text: String,
        modifiers: TerminalModifiers,
        composing: Boolean,
    ): ByteArray? = synchronized(nativeLock) {
        val handle = handleRef.get()
        if (handle == 0L || text.isEmpty()) return null
        val normalized = text.replace("\r\n", "\r").replace('\n', '\r')
        if (normalized.isEmpty()) return null

        val firstCp = normalized.codePointAt(0)
        val firstLen = Character.charCount(firstCp)
        val isSingleCodePoint = firstLen == normalized.length

        // 无修饰的多字符 IME 组合提交直接原样发送 UTF-8（与 libghostty-vt Kitty/Legacy 对纯文本提交一致）。
        if (!isSingleCodePoint && !modifiers.ctrl && !modifiers.alt) {
            return if (composing) null else normalized.toByteArray(Charsets.UTF_8)
        }

        val spec = GhosttyKeyMapping.specForCodePoint(firstCp, modifiers)
        val encodedFirst = backend.encodeKey(
            handle = handle,
            ghosttyKey = spec.ghosttyKey,
            action = GhosttyKeyAction.PRESS.code,
            mods = spec.mods,
            consumedMods = spec.consumedMods,
            unshiftedCodepoint = spec.unshiftedCodepoint,
            utf8Text = spec.utf8Text,
            composing = composing,
        )

        if (isSingleCodePoint) {
            return encodedFirst?.takeIf { it.isNotEmpty() }
        }

        val restBytes = normalized.substring(firstLen).toByteArray(Charsets.UTF_8)
        if (encodedFirst == null || encodedFirst.isEmpty()) {
            return restBytes.takeIf { it.isNotEmpty() }
        }
        val combined = ByteArray(encodedFirst.size + restBytes.size)
        encodedFirst.copyInto(combined, destinationOffset = 0)
        restBytes.copyInto(combined, destinationOffset = encodedFirst.size)
        combined
    }

    override fun encodeMouseCell(
        button: TerminalMouseButton,
        action: TerminalMouseAction,
        col1Based: Int,
        row1Based: Int,
        modifiers: TerminalModifiers,
        anyButtonPressed: Boolean,
    ): ByteArray? = synchronized(nativeLock) {
        val handle = handleRef.get()
        if (handle == 0L) return null
        backend.encodeMouseCell(
            handle = handle,
            button = GhosttyKeyMapping.toGhosttyMouseButton(button),
            action = GhosttyKeyMapping.toGhosttyMouseAction(action),
            mods = GhosttyKeyMapping.toGhosttyMods(modifiers),
            col1Based = col1Based,
            row1Based = row1Based,
            anyButtonPressed = anyButtonPressed,
        )?.takeIf { it.isNotEmpty() }
    }

    override fun encodeMouse(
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
        modifiers: TerminalModifiers,
        anyButtonPressed: Boolean,
    ): ByteArray? = synchronized(nativeLock) {
        val handle = handleRef.get()
        if (handle == 0L) return null
        backend.encodeMouse(
            handle = handle,
            button = GhosttyKeyMapping.toGhosttyMouseButton(button),
            action = GhosttyKeyMapping.toGhosttyMouseAction(action),
            mods = GhosttyKeyMapping.toGhosttyMods(modifiers),
            posX = posX,
            posY = posY,
            screenWidthPx = screenWidthPx,
            screenHeightPx = screenHeightPx,
            cellWidthPx = cellWidthPx,
            cellHeightPx = cellHeightPx,
            paddingLeftPx = paddingLeftPx,
            paddingTopPx = paddingTopPx,
            anyButtonPressed = anyButtonPressed,
        )?.takeIf { it.isNotEmpty() }
    }

    override fun encodePaste(text: String): ByteArray? = synchronized(nativeLock) {
        val handle = handleRef.get()
        if (handle == 0L || text.isEmpty()) return null
        backend.encodePaste(handle, text)?.takeIf { it.isNotEmpty() }
    }

    override fun isPasteSafe(text: String): Boolean = backend.isPasteSafe(text)

    override fun encodeFocus(focused: Boolean): ByteArray? = synchronized(nativeLock) {
        val handle = handleRef.get()
        if (handle == 0L) return null
        backend.encodeFocus(handle, focused)?.takeIf { it.isNotEmpty() }
    }

    override fun getHyperlinkAt(coordSpace: Int, row: Int, col: Int): String? = synchronized(nativeLock) {
        val handle = handleRef.get()
        if (handle == 0L) return null
        backend.getHyperlinkAt(handle, coordSpace, row, col)?.takeIf { it.isNotBlank() }
    }

    override fun extractSelectionText(
        coordSpace: Int,
        startRow: Int,
        startCol: Int,
        endRow: Int,
        endCol: Int,
        rectangle: Boolean,
    ): String = synchronized(nativeLock) {
        val handle = handleRef.get()
        if (handle == 0L) return ""
        backend.extractSelectionText(handle, coordSpace, startRow, startCol, endRow, endCol, rectangle)
    }

    override fun selectWordAt(coordSpace: Int, row: Int, col: Int): TerminalSelectionBounds? = synchronized(nativeLock) {
        val handle = handleRef.get()
        if (handle == 0L) return null
        val bounds = backend.selectWordAt(handle, coordSpace, row, col) ?: return null
        if (bounds.size < 4) return null
        TerminalSelectionBounds(
            startRow = bounds[0],
            startCol = bounds[1],
            endRow = bounds[2],
            endCol = bounds[3],
        )
    }

    override fun getTailPlainText(maxLines: Int, maxChars: Int): String = synchronized(nativeLock) {
        val handle = handleRef.get()
        if (handle == 0L) return ""
        backend.getTailPlainText(handle, maxLines, maxChars)
    }

    override fun close() {
        synchronized(nativeLock) {
            cleanable.clean()
            lastFrame = null
        }
    }

    /**
     * 独立清理动作，仅持有独立锁对象、原子句柄与后端引用，严禁捕获 [GhosttyTerminalEngine] 实例。
     * 与所有原生调用共用 [nativeLock]，防止 ART 在在途 JNI 调用期间提前触发 Cleaner 导致原生 UAF；
     * 与 `close()` 同线程重入 `synchronized(nativeLock)` 安全无死锁。
     */
    private class NativeCleanupAction(
        private val nativeLock: Any,
        private val handleRef: AtomicLong,
        private val backend: GhosttyVtBackend,
    ) : Runnable {
        override fun run() {
            synchronized(nativeLock) {
                val handle = handleRef.getAndSet(0L)
                if (handle != 0L) {
                    backend.destroy(handle)
                }
            }
        }
    }

    companion object {
        private val CLEANER: Cleaner = Cleaner.create()

        fun tryCreate(
            cols: Int,
            rows: Int,
            maxScrollbackLines: Int,
            backend: GhosttyVtBackend = GhosttyVtBridge,
            syncOutputTimeoutMs: Long = TerminalEngine.DEFAULT_SYNC_OUTPUT_TIMEOUT_MS,
            clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
        ): GhosttyTerminalEngine? {
            if (!backend.isAvailable) return null
            val safeCols = cols.coerceIn(GhosttyVtConstants.MIN_DIM, GhosttyVtConstants.MAX_DIM)
            val safeRows = rows.coerceIn(GhosttyVtConstants.MIN_DIM, GhosttyVtConstants.MAX_DIM)
            val safeScrollback = maxScrollbackLines.coerceAtLeast(0)
            val handle = backend.create(safeCols, safeRows, safeScrollback)
            if (handle == 0L) return null
            return GhosttyTerminalEngine(
                initialHandle = handle,
                initialCols = safeCols,
                initialRows = safeRows,
                backend = backend,
                syncOutputTimeoutMs = syncOutputTimeoutMs,
                clockMs = clockMs,
            )
        }
    }
}
