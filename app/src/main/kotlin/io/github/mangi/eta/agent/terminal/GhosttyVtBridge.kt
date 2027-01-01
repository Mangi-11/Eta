package io.github.mangi.eta.agent.terminal

/**
 * 与 `app/src/main/cpp/eta_ghostty_vt.h` 及上游 `libghostty-vt` 1.1.0 头文件完全对齐的常量定义。
 */
internal object GhosttyVtConstants {
    // 尺寸与协议数组上限
    const val MIN_DIM = 1
    const val MAX_DIM = 1000
    const val MAX_OVERSCAN = 64
    const val META_LEN = 24
    const val STATE_LEN = 10
    const val CELL_STRIDE = 6

    // 坐标空间（对应 GhosttyPointTag / ETA_VT_COORD_*）
    const val COORD_ACTIVE = 0
    const val COORD_VIEWPORT = 1
    const val COORD_SCREEN = 2

    // nativeWrite 返回的状态位掩码（ETA_VT_WRITE_*）
    const val WRITE_PTY_REPLY_PENDING = 1 shl 0
    const val WRITE_CLIPBOARD_PENDING = 1 shl 1
    const val WRITE_BELL_PENDING = 1 shl 2
    const val WRITE_TITLE_CHANGED = 1 shl 3
    const val WRITE_PWD_CHANGED = 1 shl 4
    const val WRITE_SYNC_OUTPUT = 1 shl 5
    const val WRITE_ALT_SCREEN = 1 shl 6

    // meta[0..23] 索引（ETA_VT_META_*）
    const val META_DIRTY = 0
    const val META_COLS = 1
    const val META_VIEWPORT_ROWS = 2
    const val META_CAPTURED_ROWS = 3
    const val META_OVERSCAN_ABOVE = 4
    const val META_OVERSCAN_BELOW = 5
    const val META_TOTAL_ROWS = 6
    const val META_VIEWPORT_TOP_ROW = 7
    const val META_FIRST_CAPTURED_ABS_ROW = 8
    const val META_CURSOR_VIEWPORT_COL = 9
    const val META_CURSOR_VIEWPORT_ROW = 10
    const val META_CURSOR_ACTIVE_COL = 11
    const val META_CURSOR_ACTIVE_ROW = 12
    const val META_CURSOR_STYLE = 13
    const val META_FLAGS = 14
    const val META_MOUSE_TRACKING_MODE = 15
    const val META_KITTY_KEYBOARD_FLAGS = 16
    const val META_DEFAULT_FG_ARGB = 17
    const val META_DEFAULT_BG_ARGB = 18
    const val META_CURSOR_ARGB = 19
    const val META_HYPERLINK_COUNT = 20
    const val META_TEXT_BYTES_LEN = 21
    const val META_HYPERLINKS_BYTES_LEN = 22
    const val META_GENERATION = 23

    // 帧脏状态（GhosttyRenderStateDirty）
    const val DIRTY_FALSE = 0
    const val DIRTY_PARTIAL = 1
    const val DIRTY_FULL = 2

    // 终端与光标标志位（ETA_VT_FLAG_*，打包于 meta[META_FLAGS] 与 state[STATE_FLAGS]）
    const val FLAG_CURSOR_VISIBLE = 1 shl 0
    const val FLAG_CURSOR_BLINKING = 1 shl 1
    const val FLAG_CURSOR_WIDE_TAIL = 1 shl 2
    const val FLAG_CURSOR_PASSWORD_INPUT = 1 shl 3
    const val FLAG_ALT_SCREEN = 1 shl 4
    const val FLAG_VIEWPORT_ACTIVE = 1 shl 5
    const val FLAG_BRACKETED_PASTE = 1 shl 6
    const val FLAG_SYNC_OUTPUT = 1 shl 7
    const val FLAG_APP_CURSOR_KEYS = 1 shl 8
    const val FLAG_FOCUS_REPORTING = 1 shl 9
    const val FLAG_ALT_SCROLL = 1 shl 10
    const val FLAG_SGR_MOUSE = 1 shl 11
    const val FLAG_SGR_PIXELS_MOUSE = 1 shl 12
    const val FLAG_MOUSE_ANY_TRACKING = 1 shl 13
    const val FLAG_REVERSE_VIDEO = 1 shl 14
    const val FLAG_HAS_CURSOR_COLOR = 1 shl 15
    const val FLAG_COLOR_SCHEME_REPORT = 1 shl 16
    const val FLAG_IN_BAND_SIZE_REPORT = 1 shl 17
    const val FLAG_MODIFY_OTHER_KEYS_2 = 1 shl 18
    const val FLAG_BELL_PENDING = 1 shl 19
    const val FLAG_TITLE_CHANGED = 1 shl 20
    const val FLAG_PWD_CHANGED = 1 shl 21
    const val FLAG_CLIPBOARD_PENDING = 1 shl 22
    const val FLAG_PTY_REPLY_PENDING = 1 shl 23

    // 行标志位（ETA_VT_ROW_*，打包于 rowMeta[r * 2]）
    const val ROW_FLAG_DIRTY = 1 shl 0
    const val ROW_FLAG_WRAPPED = 1 shl 1
    const val ROW_FLAG_WRAP_CONTINUATION = 1 shl 2
    const val ROW_FLAG_HAS_HYPERLINK = 1 shl 3
    const val ROW_FLAG_HAS_GRAPHEME = 1 shl 4
    const val ROW_SEMANTIC_SHIFT = 8
    const val ROW_SEMANTIC_MASK = 0x3 shl 8

    // 单元格属性位（ETA_VT_CELL_*，打包于 cells[base + 3]）
    const val CELL_BOLD = 1 shl 0
    const val CELL_ITALIC = 1 shl 1
    const val CELL_FAINT = 1 shl 2
    const val CELL_BLINK = 1 shl 3
    const val CELL_INVERSE = 1 shl 4
    const val CELL_INVISIBLE = 1 shl 5
    const val CELL_STRIKETHROUGH = 1 shl 6
    const val CELL_OVERLINE = 1 shl 7
    const val CELL_UNDERLINE_SHIFT = 8
    const val CELL_UNDERLINE_MASK = 0x7 shl 8
    const val CELL_STYLE_BITS_MASK = 0x07FF
    const val CELL_WIDE_SHIFT = 11
    const val CELL_WIDE_MASK = 0x3 shl 11
    const val CELL_HAS_TEXT = 1 shl 13
    const val CELL_SELECTED = 1 shl 14
    const val CELL_GRAPHEME = 1 shl 15
    const val CELL_HYPERLINK_SHIFT = 16

    // 轻量状态数组索引（ETA_VT_STATE_*，长度 STATE_LEN = 10）
    const val STATE_COLS = 0
    const val STATE_ROWS = 1
    const val STATE_TOTAL_ROWS = 2
    const val STATE_VIEWPORT_TOP_ROW = 3
    const val STATE_CURSOR_ACTIVE_COL = 4
    const val STATE_CURSOR_ACTIVE_ROW = 5
    const val STATE_CURSOR_STYLE = 6
    const val STATE_FLAGS = 7
    const val STATE_MOUSE_TRACKING_MODE = 8
    const val STATE_KITTY_KEYBOARD_FLAGS = 9

    // Kitty 键盘协议位掩码（ghostty/vt/key/encoder.h）
    const val KITTY_KEY_DISABLED = 0
    const val KITTY_KEY_DISAMBIGUATE = 1 shl 0
    const val KITTY_KEY_REPORT_EVENTS = 1 shl 1
    const val KITTY_KEY_REPORT_ALTERNATES = 1 shl 2
    const val KITTY_KEY_REPORT_ALL = 1 shl 3
    const val KITTY_KEY_REPORT_ASSOCIATED = 1 shl 4
}

/** 对应 `GhosttyKeyAction`（`ghostty/vt/key/event.h`）。 */
internal enum class GhosttyKeyAction(val code: Int) {
    RELEASE(0),
    PRESS(1),
    REPEAT(2),
}

/** 对应 `GhosttyMods`（`ghostty/vt/key/event.h`）。 */
internal object GhosttyMods {
    const val NONE = 0
    const val SHIFT = 1 shl 0
    const val CTRL = 1 shl 1
    const val ALT = 1 shl 2
    const val SUPER = 1 shl 3
    const val CAPS_LOCK = 1 shl 4
    const val NUM_LOCK = 1 shl 5
    const val SHIFT_SIDE = 1 shl 6
    const val CTRL_SIDE = 1 shl 7
    const val ALT_SIDE = 1 shl 8
    const val SUPER_SIDE = 1 shl 9
}

/**
 * 对应 `GhosttyKey`（`ghostty/vt/key/event.h`，libghostty-vt 1.1.0 精确 C ABI 枚举值）。
 */
internal object GhosttyKey {
    const val UNIDENTIFIED = 0

    // Writing System Keys (W3C § 3.1.1)
    const val BACKQUOTE = 1
    const val BACKSLASH = 2
    const val BRACKET_LEFT = 3
    const val BRACKET_RIGHT = 4
    const val COMMA = 5
    const val DIGIT_0 = 6
    const val DIGIT_1 = 7
    const val DIGIT_2 = 8
    const val DIGIT_3 = 9
    const val DIGIT_4 = 10
    const val DIGIT_5 = 11
    const val DIGIT_6 = 12
    const val DIGIT_7 = 13
    const val DIGIT_8 = 14
    const val DIGIT_9 = 15
    const val EQUAL = 16
    const val INTL_BACKSLASH = 17
    const val INTL_RO = 18
    const val INTL_YEN = 19
    const val A = 20
    const val B = 21
    const val C = 22
    const val D = 23
    const val E = 24
    const val F = 25
    const val G = 26
    const val H = 27
    const val I = 28
    const val J = 29
    const val K = 30
    const val L = 31
    const val M = 32
    const val N = 33
    const val O = 34
    const val P = 35
    const val Q = 36
    const val R = 37
    const val S = 38
    const val T = 39
    const val U = 40
    const val V = 41
    const val W = 42
    const val X = 43
    const val Y = 44
    const val Z = 45
    const val MINUS = 46
    const val PERIOD = 47
    const val QUOTE = 48
    const val SEMICOLON = 49
    const val SLASH = 50

    // Functional Keys (W3C § 3.1.2)
    const val ALT_LEFT = 51
    const val ALT_RIGHT = 52
    const val BACKSPACE = 53
    const val CAPS_LOCK = 54
    const val CONTEXT_MENU = 55
    const val CONTROL_LEFT = 56
    const val CONTROL_RIGHT = 57
    const val ENTER = 58
    const val META_LEFT = 59
    const val META_RIGHT = 60
    const val SHIFT_LEFT = 61
    const val SHIFT_RIGHT = 62
    const val SPACE = 63
    const val TAB = 64
    const val CONVERT = 65
    const val KANA_MODE = 66
    const val NON_CONVERT = 67

    // Control Pad Section (W3C § 3.2)
    const val DELETE = 68
    const val END = 69
    const val HELP = 70
    const val HOME = 71
    const val INSERT = 72
    const val PAGE_DOWN = 73
    const val PAGE_UP = 74

    // Arrow Pad Section (W3C § 3.3)
    const val ARROW_DOWN = 75
    const val ARROW_LEFT = 76
    const val ARROW_RIGHT = 77
    const val ARROW_UP = 78

    // Numpad Section (W3C § 3.4)
    const val NUM_LOCK = 79
    const val NUMPAD_0 = 80
    const val NUMPAD_9 = 89
    const val NUMPAD_ENTER = 97

    // Function Section (W3C § 3.5)
    const val ESCAPE = 120
    const val F1 = 121
    const val F2 = 122
    const val F3 = 123
    const val F4 = 124
    const val F5 = 125
    const val F6 = 126
    const val F7 = 127
    const val F8 = 128
    const val F9 = 129
    const val F10 = 130
    const val F11 = 131
    const val F12 = 132
}

/** 对应 `GhosttyMouseButton`（`ghostty/vt/mouse/event.h`）。 */
internal object GhosttyMouseButton {
    const val UNKNOWN = 0
    const val LEFT = 1
    const val RIGHT = 2
    const val MIDDLE = 3
    const val WHEEL_UP = 4
    const val WHEEL_DOWN = 5
}

/** 对应 `GhosttyMouseAction`（`ghostty/vt/mouse/event.h`）。 */
internal object GhosttyMouseAction {
    const val PRESS = 0
    const val RELEASE = 1
    const val MOTION = 2
}

/**
 * 原生 `libghostty-vt` JNI 后端抽象；生产默认使用 [GhosttyVtBridge]，单测可注入假实现。
 */
internal interface GhosttyVtBackend {
    val isAvailable: Boolean
    fun libraryVersion(): String
    fun create(cols: Int, rows: Int, maxScrollbackLines: Int): Long
    fun destroy(handle: Long)
    fun reset(handle: Long)
    fun write(handle: Long, data: ByteArray, offset: Int, length: Int): Int
    fun resize(handle: Long, cols: Int, rows: Int, cellWidthPx: Int, cellHeightPx: Int): Boolean
    fun scrollViewportDelta(handle: Long, deltaRows: Int)
    fun scrollViewportToTop(handle: Long)
    fun scrollViewportToBottom(handle: Long)
    fun scrollViewportToRow(handle: Long, row: Int)
    fun setThemeColors(
        handle: Long,
        fgArgb: Int,
        bgArgb: Int,
        cursorArgb: Int,
        paletteRgb: IntArray?,
        isDark: Boolean,
    ): Boolean
    fun drainPtyResponses(handle: Long): ByteArray?
    fun drainClipboardWrites(handle: Long): Array<String>?
    fun consumeBellCount(handle: Long): Int
    fun getTitle(handle: Long): String
    fun getPwd(handle: Long): String
    fun snapshotFrame(
        handle: Long,
        overscanAbove: Int,
        overscanBelow: Int,
        onlyIfDirty: Boolean,
    ): Array<Any>?
    fun getTerminalState(handle: Long): IntArray?
    fun encodeKey(
        handle: Long,
        ghosttyKey: Int,
        action: Int,
        mods: Int,
        consumedMods: Int,
        unshiftedCodepoint: Int,
        utf8Text: String?,
        composing: Boolean,
    ): ByteArray?
    fun encodeMouse(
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
    ): ByteArray?
    fun encodeMouseCell(
        handle: Long,
        button: Int,
        action: Int,
        mods: Int,
        col1Based: Int,
        row1Based: Int,
        anyButtonPressed: Boolean,
    ): ByteArray?
    fun encodePaste(handle: Long, text: String): ByteArray?
    fun isPasteSafe(text: String): Boolean
    fun encodeFocus(handle: Long, focused: Boolean): ByteArray?
    fun getHyperlinkAt(handle: Long, coordSpace: Int, row: Int, col: Int): String?
    fun extractSelectionText(
        handle: Long,
        coordSpace: Int,
        startRow: Int,
        startCol: Int,
        endRow: Int,
        endCol: Int,
        rectangle: Boolean,
    ): String
    fun selectWordAt(handle: Long, coordSpace: Int, row: Int, col: Int): IntArray?
    fun getTailPlainText(handle: Long, maxLines: Int, maxChars: Int): String
}

/**
 * 官方 `libghostty-vt` JNI 桥接单例。
 *
 * - 类全名与 28 个 `@JvmStatic private external fun` 与 `eta_ghostty_vt.c`、`eta_ghostty_vt.map`、
 *   `proguard-rules.pro` 严格一一对应（静态绑定 `jclass`）。
 * - 一次性探测加载 `libeta_ghostty_vt.so`；在宿主 JVM 单测环境缺失 ARM64 动态库时静默标记不可用。
 */
internal object GhosttyVtBridge : GhosttyVtBackend {
    private const val LIB_NAME = "eta_ghostty_vt"
    private const val MAX_MOUSE_COORD_PX = 10_000_000f

    override val isAvailable: Boolean by lazy {
        try {
            System.loadLibrary(LIB_NAME)
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    override fun libraryVersion(): String =
        if (isAvailable) nativeLibraryVersion() else "unavailable"

    override fun create(cols: Int, rows: Int, maxScrollbackLines: Int): Long {
        if (!isAvailable) return 0L
        if (cols !in GhosttyVtConstants.MIN_DIM..GhosttyVtConstants.MAX_DIM) return 0L
        if (rows !in GhosttyVtConstants.MIN_DIM..GhosttyVtConstants.MAX_DIM) return 0L
        if (maxScrollbackLines < 0) return 0L
        return nativeCreate(cols, rows, maxScrollbackLines)
    }

    override fun destroy(handle: Long) {
        if (!isAvailable || handle == 0L) return
        nativeDestroy(handle)
    }

    override fun reset(handle: Long) {
        if (!isAvailable || handle == 0L) return
        nativeReset(handle)
    }

    override fun write(handle: Long, data: ByteArray, offset: Int, length: Int): Int {
        if (!isAvailable || handle == 0L) return 0
        if (offset < 0 || length < 0 || offset > data.size || length > data.size - offset) return 0
        return nativeWrite(handle, data, offset, length)
    }

    override fun resize(handle: Long, cols: Int, rows: Int, cellWidthPx: Int, cellHeightPx: Int): Boolean {
        if (!isAvailable || handle == 0L) return false
        if (cols !in GhosttyVtConstants.MIN_DIM..GhosttyVtConstants.MAX_DIM) return false
        if (rows !in GhosttyVtConstants.MIN_DIM..GhosttyVtConstants.MAX_DIM) return false
        return nativeResize(handle, cols, rows, cellWidthPx.coerceAtLeast(0), cellHeightPx.coerceAtLeast(0))
    }

    override fun scrollViewportDelta(handle: Long, deltaRows: Int) {
        if (!isAvailable || handle == 0L || deltaRows == 0) return
        nativeScrollViewportDelta(handle, deltaRows)
    }

    override fun scrollViewportToTop(handle: Long) {
        if (!isAvailable || handle == 0L) return
        nativeScrollViewportToTop(handle)
    }

    override fun scrollViewportToBottom(handle: Long) {
        if (!isAvailable || handle == 0L) return
        nativeScrollViewportToBottom(handle)
    }

    override fun scrollViewportToRow(handle: Long, row: Int) {
        if (!isAvailable || handle == 0L) return
        nativeScrollViewportToRow(handle, row.coerceAtLeast(0))
    }

    override fun setThemeColors(
        handle: Long,
        fgArgb: Int,
        bgArgb: Int,
        cursorArgb: Int,
        paletteRgb: IntArray?,
        isDark: Boolean,
    ): Boolean {
        if (!isAvailable || handle == 0L) return false
        val safePalette = paletteRgb?.takeIf { it.size >= 16 }
        return nativeSetThemeColors(handle, fgArgb, bgArgb, cursorArgb, safePalette, isDark)
    }

    override fun drainPtyResponses(handle: Long): ByteArray? {
        if (!isAvailable || handle == 0L) return null
        return nativeDrainPtyResponses(handle)
    }

    override fun drainClipboardWrites(handle: Long): Array<String>? {
        if (!isAvailable || handle == 0L) return null
        return nativeDrainClipboardWrites(handle)
    }

    override fun consumeBellCount(handle: Long): Int {
        if (!isAvailable || handle == 0L) return 0
        return nativeConsumeBellCount(handle)
    }

    override fun getTitle(handle: Long): String {
        if (!isAvailable || handle == 0L) return ""
        return nativeGetTitle(handle)
    }

    override fun getPwd(handle: Long): String {
        if (!isAvailable || handle == 0L) return ""
        return nativeGetPwd(handle)
    }

    override fun snapshotFrame(
        handle: Long,
        overscanAbove: Int,
        overscanBelow: Int,
        onlyIfDirty: Boolean,
    ): Array<Any>? {
        if (!isAvailable || handle == 0L) return null
        val above = overscanAbove.coerceIn(0, GhosttyVtConstants.MAX_OVERSCAN)
        val below = overscanBelow.coerceIn(0, GhosttyVtConstants.MAX_OVERSCAN)
        return nativeSnapshotFrame(handle, above, below, onlyIfDirty)
    }

    override fun getTerminalState(handle: Long): IntArray? {
        if (!isAvailable || handle == 0L) return null
        return nativeGetTerminalState(handle)
    }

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
        if (!isAvailable || handle == 0L) return null
        if (ghosttyKey < 0 || action !in 0..GhosttyKeyAction.REPEAT.code) return null
        return nativeEncodeKey(
            handle,
            ghosttyKey,
            action,
            mods and 0xFFFF,
            consumedMods and 0xFFFF,
            unshiftedCodepoint,
            utf8Text,
            composing,
        )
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
        if (!isAvailable || handle == 0L) return null
        if (!posX.isFinite() || !posY.isFinite()) return null
        if (kotlin.math.abs(posX) > MAX_MOUSE_COORD_PX || kotlin.math.abs(posY) > MAX_MOUSE_COORD_PX) return null
        if (screenWidthPx <= 0 || screenHeightPx <= 0 || cellWidthPx <= 0 || cellHeightPx <= 0) return null
        if (paddingLeftPx < 0 || paddingTopPx < 0) return null
        if (button < 0 || action !in 0..GhosttyMouseAction.MOTION) return null
        return nativeEncodeMouse(
            handle,
            button,
            action,
            mods and 0xFFFF,
            posX,
            posY,
            screenWidthPx,
            screenHeightPx,
            cellWidthPx,
            cellHeightPx,
            paddingLeftPx,
            paddingTopPx,
            anyButtonPressed,
        )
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
        if (!isAvailable || handle == 0L) return null
        if (button < 0 || action !in 0..GhosttyMouseAction.MOTION) return null
        return nativeEncodeMouseCell(
            handle,
            button,
            action,
            mods and 0xFFFF,
            col1Based,
            row1Based,
            anyButtonPressed,
        )
    }

    override fun encodePaste(handle: Long, text: String): ByteArray? {
        if (!isAvailable || handle == 0L || text.isEmpty()) return null
        return nativeEncodePaste(handle, text)
    }

    override fun isPasteSafe(text: String): Boolean {
        if (text.isEmpty()) return true
        if (!isAvailable) return fallbackIsPasteSafe(text)
        return nativeIsPasteSafe(text)
    }

    override fun encodeFocus(handle: Long, focused: Boolean): ByteArray? {
        if (!isAvailable || handle == 0L) return null
        return nativeEncodeFocus(handle, focused)
    }

    override fun getHyperlinkAt(handle: Long, coordSpace: Int, row: Int, col: Int): String? {
        if (!isAvailable || handle == 0L || row < 0 || col < 0) return null
        if (coordSpace !in GhosttyVtConstants.COORD_ACTIVE..GhosttyVtConstants.COORD_SCREEN) return null
        return nativeGetHyperlinkAt(handle, coordSpace, row, col)
    }

    override fun extractSelectionText(
        handle: Long,
        coordSpace: Int,
        startRow: Int,
        startCol: Int,
        endRow: Int,
        endCol: Int,
        rectangle: Boolean,
    ): String {
        if (!isAvailable || handle == 0L) return ""
        if (coordSpace !in GhosttyVtConstants.COORD_ACTIVE..GhosttyVtConstants.COORD_SCREEN) return ""
        return nativeExtractSelectionText(handle, coordSpace, startRow, startCol, endRow, endCol, rectangle)
    }

    override fun selectWordAt(handle: Long, coordSpace: Int, row: Int, col: Int): IntArray? {
        if (!isAvailable || handle == 0L || row < 0 || col < 0) return null
        if (coordSpace !in GhosttyVtConstants.COORD_ACTIVE..GhosttyVtConstants.COORD_SCREEN) return null
        return nativeSelectWordAt(handle, coordSpace, row, col)
    }

    override fun getTailPlainText(handle: Long, maxLines: Int, maxChars: Int): String {
        if (!isAvailable || handle == 0L) return ""
        return nativeGetTailPlainText(handle, maxLines.coerceAtLeast(0), maxChars.coerceAtLeast(0))
    }

    internal fun fallbackIsPasteSafe(text: String): Boolean {
        if (text.contains('\n') || text.contains('\r')) return false
        if (text.contains("\u001B[201~")) return false
        return true
    }

    @JvmStatic
    private external fun nativeLibraryVersion(): String

    @JvmStatic
    private external fun nativeCreate(cols: Int, rows: Int, maxScrollbackLines: Int): Long

    @JvmStatic
    private external fun nativeDestroy(handle: Long)

    @JvmStatic
    private external fun nativeReset(handle: Long)

    @JvmStatic
    private external fun nativeWrite(handle: Long, data: ByteArray, offset: Int, length: Int): Int

    @JvmStatic
    private external fun nativeResize(
        handle: Long,
        cols: Int,
        rows: Int,
        cellWidthPx: Int,
        cellHeightPx: Int,
    ): Boolean

    @JvmStatic
    private external fun nativeScrollViewportDelta(handle: Long, deltaRows: Int)

    @JvmStatic
    private external fun nativeScrollViewportToTop(handle: Long)

    @JvmStatic
    private external fun nativeScrollViewportToBottom(handle: Long)

    @JvmStatic
    private external fun nativeScrollViewportToRow(handle: Long, row: Int)

    @JvmStatic
    private external fun nativeSetThemeColors(
        handle: Long,
        fgArgb: Int,
        bgArgb: Int,
        cursorArgb: Int,
        paletteRgb: IntArray?,
        isDark: Boolean,
    ): Boolean

    @JvmStatic
    private external fun nativeDrainPtyResponses(handle: Long): ByteArray?

    @JvmStatic
    private external fun nativeDrainClipboardWrites(handle: Long): Array<String>?

    @JvmStatic
    private external fun nativeConsumeBellCount(handle: Long): Int

    @JvmStatic
    private external fun nativeGetTitle(handle: Long): String

    @JvmStatic
    private external fun nativeGetPwd(handle: Long): String

    @JvmStatic
    private external fun nativeSnapshotFrame(
        handle: Long,
        overscanAbove: Int,
        overscanBelow: Int,
        onlyIfDirty: Boolean,
    ): Array<Any>?

    @JvmStatic
    private external fun nativeGetTerminalState(handle: Long): IntArray?

    @JvmStatic
    private external fun nativeEncodeKey(
        handle: Long,
        ghosttyKey: Int,
        action: Int,
        mods: Int,
        consumedMods: Int,
        unshiftedCodepoint: Int,
        utf8Text: String?,
        composing: Boolean,
    ): ByteArray?

    @JvmStatic
    private external fun nativeEncodeMouse(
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
    ): ByteArray?

    @JvmStatic
    private external fun nativeEncodeMouseCell(
        handle: Long,
        button: Int,
        action: Int,
        mods: Int,
        col1Based: Int,
        row1Based: Int,
        anyButtonPressed: Boolean,
    ): ByteArray?

    @JvmStatic
    private external fun nativeEncodePaste(handle: Long, text: String): ByteArray?

    @JvmStatic
    private external fun nativeIsPasteSafe(text: String): Boolean

    @JvmStatic
    private external fun nativeEncodeFocus(handle: Long, focused: Boolean): ByteArray?

    @JvmStatic
    private external fun nativeGetHyperlinkAt(
        handle: Long,
        coordSpace: Int,
        row: Int,
        col: Int,
    ): String?

    @JvmStatic
    private external fun nativeExtractSelectionText(
        handle: Long,
        coordSpace: Int,
        startRow: Int,
        startCol: Int,
        endRow: Int,
        endCol: Int,
        rectangle: Boolean,
    ): String

    @JvmStatic
    private external fun nativeSelectWordAt(
        handle: Long,
        coordSpace: Int,
        row: Int,
        col: Int,
    ): IntArray?

    @JvmStatic
    private external fun nativeGetTailPlainText(
        handle: Long,
        maxLines: Int,
        maxChars: Int,
    ): String
}
