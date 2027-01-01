package io.github.mangi.eta.agent.terminal

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GhosttyTerminalEngineTest {

    private class FakeGhosttyBackend(
        override val isAvailable: Boolean = true,
    ) : GhosttyVtBackend {
        var nextHandle = 100L
        var destroyedHandles = mutableListOf<Long>()
        var resetCount = 0

        var writeStatusToReturn = 0
        var lastWriteBytes: ByteArray? = null
        var pendingPtyReply: ByteArray? = null
        var pendingClipboard: Array<String>? = null
        var pendingBellCount = 0
        var currentTitle = ""
        var currentPwd = ""

        var lastResizeArgs: List<Int>? = null
        var resizeResult = true

        var scrollLog = mutableListOf<String>()
        var themeCalls = mutableListOf<Triple<Int, Int, Boolean>>()
        var themeMode2031Reply: ByteArray? = null

        var generation = 1
        var dirtyState = GhosttyVtConstants.DIRTY_FULL
        var snapshotSyncFlag = false
        var snapshotReturnNull = false
        var snapshotCalls = 0
        var lastOverscan: Pair<Int, Int>? = null

        var lastKeyArgs: List<Any?>? = null
        var encodedKeyReply: ByteArray? = byteArrayOf(0x1B, '['.code.toByte(), 'A'.code.toByte())
        var lastMouseCellArgs: List<Any?>? = null
        var lastMousePixelArgs: List<Any?>? = null
        var encodedMouseReply: ByteArray? = "\u001B[<0;5;3M".toByteArray()
        var encodedPasteReply: ByteArray? = "\u001B[200~hi\u001B[201~".toByteArray()
        var pasteSafeResult = true
        var encodedFocusReply: ByteArray? = "\u001B[I".toByteArray()

        var hyperlinkResult: String? = "https://eta.dev"
        var selectionResult = "selected text"
        var selectWordResult: IntArray? = intArrayOf(2, 4, 2, 8)
        var tailPlainTextResult = "tail line"

        var drainPtyCalls = 0
        var drainClipboardCalls = 0
        var consumeBellCalls = 0
        var getTitleCalls = 0
        var getPwdCalls = 0

        override fun libraryVersion(): String = "1.1.0-fake"

        override fun create(cols: Int, rows: Int, maxScrollbackLines: Int): Long = nextHandle++

        override fun destroy(handle: Long) {
            destroyedHandles.add(handle)
        }

        override fun reset(handle: Long) {
            resetCount++
            generation++
        }

        override fun write(handle: Long, data: ByteArray, offset: Int, length: Int): Int {
            lastWriteBytes = data.copyOfRange(offset, offset + length)
            generation++
            dirtyState = GhosttyVtConstants.DIRTY_PARTIAL
            return writeStatusToReturn
        }

        override fun resize(handle: Long, cols: Int, rows: Int, cellWidthPx: Int, cellHeightPx: Int): Boolean {
            lastResizeArgs = listOf(cols, rows, cellWidthPx, cellHeightPx)
            if (resizeResult) {
                generation++
                dirtyState = GhosttyVtConstants.DIRTY_FULL
            }
            return resizeResult
        }

        override fun scrollViewportDelta(handle: Long, deltaRows: Int) {
            scrollLog.add("delta:$deltaRows")
            generation++
            dirtyState = GhosttyVtConstants.DIRTY_FULL
        }

        override fun scrollViewportToTop(handle: Long) {
            scrollLog.add("top")
            generation++
            dirtyState = GhosttyVtConstants.DIRTY_FULL
        }

        override fun scrollViewportToBottom(handle: Long) {
            scrollLog.add("bottom")
            generation++
            dirtyState = GhosttyVtConstants.DIRTY_FULL
        }

        override fun scrollViewportToRow(handle: Long, row: Int) {
            scrollLog.add("row:$row")
            generation++
            dirtyState = GhosttyVtConstants.DIRTY_FULL
        }

        override fun setThemeColors(
            handle: Long,
            fgArgb: Int,
            bgArgb: Int,
            cursorArgb: Int,
            paletteRgb: IntArray?,
            isDark: Boolean,
        ): Boolean {
            themeCalls.add(Triple(fgArgb, bgArgb, isDark))
            generation++
            dirtyState = GhosttyVtConstants.DIRTY_FULL
            if (themeMode2031Reply != null) {
                pendingPtyReply = themeMode2031Reply
                return true
            }
            return false
        }

        override fun drainPtyResponses(handle: Long): ByteArray? {
            drainPtyCalls++
            return pendingPtyReply.also { pendingPtyReply = null }
        }

        override fun drainClipboardWrites(handle: Long): Array<String>? {
            drainClipboardCalls++
            return pendingClipboard.also { pendingClipboard = null }
        }

        override fun consumeBellCount(handle: Long): Int {
            consumeBellCalls++
            return pendingBellCount.also { pendingBellCount = 0 }
        }

        override fun getTitle(handle: Long): String {
            getTitleCalls++
            return currentTitle
        }

        override fun getPwd(handle: Long): String {
            getPwdCalls++
            return currentPwd
        }

        override fun snapshotFrame(
            handle: Long,
            overscanAbove: Int,
            overscanBelow: Int,
            onlyIfDirty: Boolean,
        ): Array<Any>? {
            snapshotCalls++
            lastOverscan = overscanAbove to overscanBelow
            if (snapshotReturnNull) return null
            if (onlyIfDirty && dirtyState == GhosttyVtConstants.DIRTY_FALSE) return null

            val cols = 4
            val rows = 2
            val meta = IntArray(GhosttyVtConstants.META_LEN)
            meta[GhosttyVtConstants.META_DIRTY] = dirtyState
            meta[GhosttyVtConstants.META_COLS] = cols
            meta[GhosttyVtConstants.META_VIEWPORT_ROWS] = rows
            meta[GhosttyVtConstants.META_CAPTURED_ROWS] = rows
            meta[GhosttyVtConstants.META_TOTAL_ROWS] = rows
            meta[GhosttyVtConstants.META_CURSOR_STYLE] = TerminalCursorStyle.BLOCK.code
            meta[GhosttyVtConstants.META_FLAGS] = GhosttyVtConstants.FLAG_CURSOR_VISIBLE or
                GhosttyVtConstants.FLAG_VIEWPORT_ACTIVE or
                (if (snapshotSyncFlag) GhosttyVtConstants.FLAG_SYNC_OUTPUT else 0)
            meta[GhosttyVtConstants.META_GENERATION] = generation

            val rowIds = longArrayOf(1L, 0L, 2L, 0L)
            val rowMeta = intArrayOf(GhosttyVtConstants.ROW_FLAG_DIRTY, 0, GhosttyVtConstants.ROW_FLAG_DIRTY, 1)
            val cells = IntArray(rows * cols * GhosttyVtConstants.CELL_STRIDE)
            dirtyState = GhosttyVtConstants.DIRTY_FALSE
            return arrayOf(meta, rowIds, rowMeta, cells, ByteArray(0), intArrayOf(0), ByteArray(0))
        }

        override fun getTerminalState(handle: Long): IntArray? = null

        override fun encodeKey(
            handle: Long,
            ghosttyKey: Int,
            action: Int,
            mods: Int,
            consumedMods: Int,
            unshiftedCodepoint: Int,
            utf8Text: String?,
            composing: Boolean,
        ): ByteArray? {
            lastKeyArgs = listOf(ghosttyKey, action, mods, consumedMods, unshiftedCodepoint, utf8Text, composing)
            return encodedKeyReply
        }

        override fun encodeMouse(
            handle: Long,
            button: Int,
            action: Int,
            mods: Int,
            posX: Float,
            posY: Float,
            screenWidthPx: Int,
            screenHeightPx: Int,
            cellWidthPx: Int,
            cellHeightPx: Int,
            paddingLeftPx: Int,
            paddingTopPx: Int,
            anyButtonPressed: Boolean,
        ): ByteArray? {
            lastMousePixelArgs = listOf(
                button, action, mods, posX, posY, screenWidthPx, screenHeightPx, cellWidthPx, cellHeightPx, paddingLeftPx, paddingTopPx, anyButtonPressed,
            )
            return encodedMouseReply
        }

        override fun encodeMouseCell(
            handle: Long,
            button: Int,
            action: Int,
            mods: Int,
            col1Based: Int,
            row1Based: Int,
            anyButtonPressed: Boolean,
        ): ByteArray? {
            lastMouseCellArgs = listOf(button, action, mods, col1Based, row1Based, anyButtonPressed)
            return encodedMouseReply
        }

        override fun encodePaste(handle: Long, text: String): ByteArray? = encodedPasteReply

        override fun isPasteSafe(text: String): Boolean = pasteSafeResult

        override fun encodeFocus(handle: Long, focused: Boolean): ByteArray? = encodedFocusReply

        override fun getHyperlinkAt(handle: Long, coordSpace: Int, row: Int, col: Int): String? = hyperlinkResult

        override fun extractSelectionText(
            handle: Long,
            coordSpace: Int,
            startRow: Int,
            startCol: Int,
            endRow: Int,
            endCol: Int,
            rectangle: Boolean,
        ): String = selectionResult

        override fun selectWordAt(handle: Long, coordSpace: Int, row: Int, col: Int): IntArray? = selectWordResult

        override fun getTailPlainText(handle: Long, maxLines: Int, maxChars: Int): String = tailPlainTextResult
    }

    @Test
    fun lifecycleCloseIsIdempotentAndBlocksFurtherCalls() {
        val fake = FakeGhosttyBackend()
        val engine = GhosttyTerminalEngine.tryCreate(80, 24, 3_000, backend = fake)!!
        assertTrue(engine.isNativeBacked)
        assertFalse(engine.isClosed)
        assertEquals(80, engine.cols)
        assertEquals(24, engine.rows)

        engine.close()
        engine.close()
        assertTrue(engine.isClosed)
        assertEquals(listOf(100L), fake.destroyedHandles)

        // 关闭后全部操作均安全空操作
        assertFalse(engine.resize(40, 10, 10, 20))
        assertNull(engine.drainPtyResponses())
        assertNull(engine.snapshotFrame())
        assertNull(engine.encodeKey(TerminalKey.ENTER))
        assertEquals("", engine.extractSelectionText(GhosttyVtConstants.COORD_SCREEN, 0, 0, 0, 5))
    }

    @Test
    fun writeDrainsOnlySignaledSideEffectsByBitmask() {
        val fake = FakeGhosttyBackend()
        val engine = GhosttyTerminalEngine.tryCreate(80, 24, 500, backend = fake)!!

        // 无副作用标志位时不触发任何 drain JNI 调用
        fake.writeStatusToReturn = 0
        val emptyEffects = engine.write("hello".toByteArray())
        assertNull(emptyEffects.ptyResponses)
        assertTrue(emptyEffects.clipboardWrites.isEmpty())
        assertEquals(0, emptyEffects.bellCount)
        assertNull(emptyEffects.title)
        assertNull(emptyEffects.pwd)
        assertEquals(0, fake.drainPtyCalls)
        assertEquals(0, fake.drainClipboardCalls)
        assertEquals(0, fake.consumeBellCalls)
        assertEquals(0, fake.getTitleCalls)
        assertEquals(0, fake.getPwdCalls)

        // 全副作用置位时逐项按需排空
        fake.pendingPtyReply = "\u001B[1;1R".toByteArray()
        fake.pendingClipboard = arrayOf("clip-1", "clip-2")
        fake.pendingBellCount = 2
        fake.currentTitle = "Eta Term"
        fake.currentPwd = "file://host/work"
        fake.writeStatusToReturn = GhosttyVtConstants.WRITE_PTY_REPLY_PENDING or
            GhosttyVtConstants.WRITE_CLIPBOARD_PENDING or
            GhosttyVtConstants.WRITE_BELL_PENDING or
            GhosttyVtConstants.WRITE_TITLE_CHANGED or
            GhosttyVtConstants.WRITE_PWD_CHANGED or
            GhosttyVtConstants.WRITE_ALT_SCREEN

        val effects = engine.write("x".toByteArray())
        assertArrayEquals("\u001B[1;1R".toByteArray(), effects.ptyResponses)
        assertEquals(listOf("clip-1", "clip-2"), effects.clipboardWrites)
        assertEquals(2, effects.bellCount)
        assertEquals("Eta Term", effects.title)
        assertEquals("file://host/work", effects.pwd)
        assertTrue(effects.alternateScreenActive)
        assertFalse(effects.syncOutputActive)
        engine.close()
    }

    @Test
    fun syncOutputMode2026DefersFramesWithSafetyTimeoutAndFlushesImmediatelyOnEnd() {
        var nowMs = 1_000L
        val fake = FakeGhosttyBackend()
        val engine = GhosttyTerminalEngine.tryCreate(
            cols = 40,
            rows = 12,
            maxScrollbackLines = 500,
            backend = fake,
            syncOutputTimeoutMs = 80L,
            clockMs = { nowMs },
        )!!

        // 开启 Mode 2026：80ms 内暂缓发布中间帧
        fake.writeStatusToReturn = GhosttyVtConstants.WRITE_SYNC_OUTPUT
        fake.snapshotSyncFlag = true
        val effOn = engine.write("partial".toByteArray())
        assertTrue(effOn.syncOutputActive)
        assertEquals(80L, engine.remainingSyncOutputHoldMs())
        assertNull(engine.snapshotFrame(onlyIfDirty = true, respectSyncOutput = true))
        assertEquals(0, fake.snapshotCalls)

        // 40ms 后仍在暂缓期
        nowMs += 40L
        assertEquals(40L, engine.remainingSyncOutputHoldMs())
        assertNull(engine.snapshotFrame(onlyIfDirty = true, respectSyncOutput = true))
        assertEquals(0, fake.snapshotCalls)

        // 满 80ms 超时安全兜底：允许放行一帧防止卡死画面
        nowMs += 40L
        assertEquals(0L, engine.remainingSyncOutputHoldMs())
        assertNotNull(engine.snapshotFrame(onlyIfDirty = true, respectSyncOutput = true))
        assertEquals(1, fake.snapshotCalls)

        // 收到 Mode 2026 关闭：立即清除挂起并刷出完整帧
        fake.writeStatusToReturn = 0
        fake.snapshotSyncFlag = false
        val effOff = engine.write("done".toByteArray())
        assertFalse(effOff.syncOutputActive)
        assertEquals(0L, engine.remainingSyncOutputHoldMs())
        assertNotNull(engine.snapshotFrame(onlyIfDirty = true, respectSyncOutput = true))
        assertEquals(2, fake.snapshotCalls)
        engine.close()
    }

    @Test
    fun themeColorsAndMode2031DrainReportImmediately() {
        val fake = FakeGhosttyBackend()
        val engine = GhosttyTerminalEngine.tryCreate(80, 24, 500, backend = fake)!!

        // 未启用 Mode 2031：返回 null
        fake.themeMode2031Reply = null
        val palette = IntArray(16) { 0xFF000000.toInt() or it }
        assertNull(
            engine.setThemeColors(
                TerminalThemeColors(0xFF111111.toInt(), 0xFFFFFFFF.toInt(), 0, palette, isDark = false),
            ),
        )

        // 启用 Mode 2031 且深浅色切换：立即排空 CSI ? 997 ; 1 n
        fake.themeMode2031Reply = "\u001B[?997;1n".toByteArray()
        val report = engine.setThemeColors(
            TerminalThemeColors(0xFFEEEEEE.toInt(), 0xFF101010.toInt(), 0xFF00AAFF.toInt(), palette, isDark = true),
        )
        assertArrayEquals("\u001B[?997;1n".toByteArray(), report)
        assertEquals(2, fake.themeCalls.size)
        engine.close()
    }

    @Test
    fun viewportScrollingGenerationDedupAndInputSelectionApis() {
        val fake = FakeGhosttyBackend()
        val engine = GhosttyTerminalEngine.tryCreate(80, 24, 3_000, backend = fake)!!

        // 首次快照成功，二次无脏变化跳过
        val first = engine.snapshotFrame(overscanAbove = 6, overscanBelow = 6, onlyIfDirty = true)!!
        assertEquals(6 to 6, fake.lastOverscan)
        assertNull(engine.snapshotFrame(overscanAbove = 6, overscanBelow = 6, onlyIfDirty = true))

        // 视口滚动递增 generation 并触发新快照
        engine.scrollViewportToRow(12)
        engine.scrollViewportDelta(-3)
        engine.scrollViewportToTop()
        engine.scrollViewportToBottom()
        assertEquals(listOf("row:12", "delta:-3", "top", "bottom"), fake.scrollLog)
        val afterScroll = engine.snapshotFrame(onlyIfDirty = true)!!
        assertTrue(afterScroll.generation > first.generation)

        // resize 透传单元格像素宽高，并支持排空 Mode 2048 带内尺寸报告
        fake.pendingPtyReply = "\u001B[48;30;100;840;1400t".toByteArray()
        assertTrue(engine.resize(100, 30, 14, 28))
        assertEquals(listOf(100, 30, 14, 28), fake.lastResizeArgs)
        assertEquals(100, engine.cols)
        assertEquals(30, engine.rows)
        assertArrayEquals("\u001B[48;30;100;840;1400t".toByteArray(), engine.drainPtyResponses())
        assertNull(engine.drainPtyResponses())

        // 键鼠粘贴焦点编码
        assertArrayEquals(
            byteArrayOf(0x1B, '['.code.toByte(), 'A'.code.toByte()),
            engine.encodeKey(TerminalKey.UP, TerminalModifiers(ctrl = true)),
        )
        assertEquals(GhosttyKey.ARROW_UP, fake.lastKeyArgs?.get(0))
        assertEquals(GhosttyMods.CTRL, fake.lastKeyArgs?.get(2))

        // 多字符 Ctrl+Cat：首字符走原生键编码，剩余字节拼接
        fake.encodedKeyReply = byteArrayOf(0x03)
        assertArrayEquals(
            byteArrayOf(0x03, 'a'.code.toByte(), 't'.code.toByte()),
            engine.encodeText("Cat", TerminalModifiers(ctrl = true)),
        )

        // 鼠标单元格与像素编码
        assertNotNull(engine.encodeMouseCell(TerminalMouseButton.RIGHT, TerminalMouseAction.PRESS, 5, 3, anyButtonPressed = true))
        assertEquals(GhosttyMouseButton.RIGHT, fake.lastMouseCellArgs?.get(0))
        assertNotNull(engine.encodeMouse(TerminalMouseButton.LEFT, TerminalMouseAction.DRAG, 25f, 35f, 800, 480, 10, 20, 8, 0, anyButtonPressed = true))
        assertEquals(GhosttyMouseAction.MOTION, fake.lastMousePixelArgs?.get(1))

        // 粘贴与焦点
        assertArrayEquals("\u001B[200~hi\u001B[201~".toByteArray(), engine.encodePaste("hi"))
        assertTrue(engine.isPasteSafe("hello"))
        assertArrayEquals("\u001B[I".toByteArray(), engine.encodeFocus(true))

        // 选区、选词、超链接与尾部纯文本
        assertEquals("https://eta.dev", engine.getHyperlinkAt(GhosttyVtConstants.COORD_SCREEN, 0, 2))
        assertEquals("selected text", engine.extractSelectionText(GhosttyVtConstants.COORD_SCREEN, 0, 0, 1, 5))
        assertEquals(TerminalSelectionBounds(2, 4, 2, 8), engine.selectWordAt(GhosttyVtConstants.COORD_SCREEN, 2, 5))
        assertEquals("tail line", engine.getTailPlainText(10, 100))

        engine.close()
    }

    @Test
    fun factoryFallsBackGracefullyWhenNativeBackendUnavailable() {
        val unavailable = FakeGhosttyBackend(isAvailable = false)
        val engine = TerminalEngineFactory.create(40, 10, 500, backend = unavailable)
        assertFalse(engine.isNativeBacked)
        val effects = engine.write("hello world\r\nsecond".toByteArray())
        assertFalse(effects.alternateScreenActive)
        val frame = engine.snapshotFrame(onlyIfDirty = true)!!
        assertEquals("hello world", frame.rows[0].plainText())
        assertEquals("second", frame.rows[1].plainText())
        engine.close()
        assertTrue(engine.isClosed)
    }

    @Test
    fun hostJvmBridgeProbesSafelyWithoutCrashingAndRespectsFallbackPasteSafety() {
        // 宿主 JVM 环境无 ARM64 .so，GhosttyVtBridge 必须静默标记不可用且全部入口安全返回空值。
        assertFalse(GhosttyVtBridge.isAvailable)
        assertEquals("unavailable", GhosttyVtBridge.libraryVersion())
        assertEquals(0L, GhosttyVtBridge.create(80, 24, 3_000))
        assertEquals(0, GhosttyVtBridge.write(0L, "abc".toByteArray(), 0, 3))
        assertNull(GhosttyVtBridge.snapshotFrame(0L, 4, 4, true))
        GhosttyVtBridge.destroy(0L)
        assertTrue(GhosttyVtBridge.isPasteSafe("plain text"))
        assertFalse(GhosttyVtBridge.isPasteSafe("rm -rf /\n"))
        assertFalse(GhosttyVtBridge.isPasteSafe("abc\u001B[201~cmd"))
    }

    @Test
    fun fallbackEngineSupportsViewportSlicingOverscanAndSyncOutputTimeout() {
        var nowMs = 500L
        val engine = FallbackTerminalEngine(
            cols = 12,
            rows = 3,
            maxScrollbackLines = 20,
            syncOutputTimeoutMs = 80L,
            clockMs = { nowMs },
        )
        val lines = (0 until 15).joinToString("\r\n") { "L%02d".format(it) }
        engine.write(lines.toByteArray())

        // 默认贴底，仅快照视口 + overscan（不搬运全部行）
        val bottom = engine.snapshotFrame(overscanAbove = 2, overscanBelow = 2, onlyIfDirty = false)!!
        assertEquals(15, bottom.totalRows)
        assertEquals(12, bottom.viewportTopRow)
        assertEquals(2, bottom.overscanAbove)
        assertEquals(0, bottom.overscanBelow)
        assertEquals(5, bottom.capturedRows)
        assertEquals("L10", bottom.rowByAbsoluteRow(10)!!.plainText())
        assertEquals("L14", bottom.rowByAbsoluteRow(14)!!.plainText())
        assertTrue(bottom.viewportActive)

        // 向上滚到第 4 行，检查视口切片与 overscan
        engine.scrollViewportToRow(4)
        val mid = engine.snapshotFrame(overscanAbove = 1, overscanBelow = 1, onlyIfDirty = true)!!
        assertEquals(4, mid.viewportTopRow)
        assertFalse(mid.viewportActive)
        assertEquals(3, mid.firstCapturedAbsRow)
        assertEquals(5, mid.capturedRows)
        assertEquals("L04", mid.rowByViewportY(0)!!.plainText())

        // 回到底部恢复 viewportActive
        engine.scrollViewportToBottom()
        val backBottom = engine.snapshotFrame(overscanAbove = 0, overscanBelow = 0, onlyIfDirty = true)!!
        assertTrue(backBottom.viewportActive)
        assertEquals(12, backBottom.viewportTopRow)

        // Mode 2026 同步输出暂缓与 80ms 超时兜底
        val syncEff = engine.write("\u001B[?2026hframe".toByteArray())
        assertTrue(syncEff.syncOutputActive)
        assertNull(engine.snapshotFrame(onlyIfDirty = true, respectSyncOutput = true))
        nowMs += 80L
        assertNotNull(engine.snapshotFrame(onlyIfDirty = true, respectSyncOutput = true))
        engine.close()
    }
}
