package io.github.mangi.eta.agent.terminal

/**
 * 字符键映射结果，用于驱动 `nativeEncodeKey`（同时兼容传统模式、DECCKM、modifyOtherKeys 与 Kitty 键盘协议）。
 */
internal data class GhosttyEncodedKeySpec(
    val ghosttyKey: Int,
    val mods: Int,
    val consumedMods: Int,
    val unshiftedCodepoint: Int,
    val utf8Text: String?,
)

/**
 * Eta 终端按键/修饰键/鼠标枚举到 `libghostty-vt` 1.1.0 原生 C ABI 枚举值的精确映射。
 */
internal object GhosttyKeyMapping {

    fun toGhosttyKey(key: TerminalKey): Int = when (key) {
        TerminalKey.ENTER -> GhosttyKey.ENTER
        TerminalKey.TAB -> GhosttyKey.TAB
        TerminalKey.BACKSPACE -> GhosttyKey.BACKSPACE
        TerminalKey.ESCAPE -> GhosttyKey.ESCAPE
        TerminalKey.UP -> GhosttyKey.ARROW_UP
        TerminalKey.DOWN -> GhosttyKey.ARROW_DOWN
        TerminalKey.LEFT -> GhosttyKey.ARROW_LEFT
        TerminalKey.RIGHT -> GhosttyKey.ARROW_RIGHT
        TerminalKey.HOME -> GhosttyKey.HOME
        TerminalKey.END -> GhosttyKey.END
        TerminalKey.PAGE_UP -> GhosttyKey.PAGE_UP
        TerminalKey.PAGE_DOWN -> GhosttyKey.PAGE_DOWN
        TerminalKey.INSERT -> GhosttyKey.INSERT
        TerminalKey.DELETE -> GhosttyKey.DELETE
        TerminalKey.F1 -> GhosttyKey.F1
        TerminalKey.F2 -> GhosttyKey.F2
        TerminalKey.F3 -> GhosttyKey.F3
        TerminalKey.F4 -> GhosttyKey.F4
        TerminalKey.F5 -> GhosttyKey.F5
        TerminalKey.F6 -> GhosttyKey.F6
        TerminalKey.F7 -> GhosttyKey.F7
        TerminalKey.F8 -> GhosttyKey.F8
        TerminalKey.F9 -> GhosttyKey.F9
        TerminalKey.F10 -> GhosttyKey.F10
        TerminalKey.F11 -> GhosttyKey.F11
        TerminalKey.F12 -> GhosttyKey.F12
    }

    fun toGhosttyMods(modifiers: TerminalModifiers): Int {
        var bits = GhosttyMods.NONE
        if (modifiers.shift) bits = bits or GhosttyMods.SHIFT
        if (modifiers.ctrl) bits = bits or GhosttyMods.CTRL
        if (modifiers.alt) bits = bits or GhosttyMods.ALT
        return bits
    }

    fun toGhosttyMouseButton(button: TerminalMouseButton): Int = when (button) {
        TerminalMouseButton.NONE -> GhosttyMouseButton.UNKNOWN
        TerminalMouseButton.LEFT -> GhosttyMouseButton.LEFT
        TerminalMouseButton.RIGHT -> GhosttyMouseButton.RIGHT
        TerminalMouseButton.MIDDLE -> GhosttyMouseButton.MIDDLE
        TerminalMouseButton.WHEEL_UP -> GhosttyMouseButton.WHEEL_UP
        TerminalMouseButton.WHEEL_DOWN -> GhosttyMouseButton.WHEEL_DOWN
    }

    fun toGhosttyMouseAction(action: TerminalMouseAction): Int = when (action) {
        TerminalMouseAction.PRESS -> GhosttyMouseAction.PRESS
        TerminalMouseAction.RELEASE -> GhosttyMouseAction.RELEASE
        TerminalMouseAction.DRAG -> GhosttyMouseAction.MOTION
    }

    /** 构造功能键编码参数（不附带 UTF-8 文本，交由原生编码器按当前终端模式生成序列）。 */
    fun specForTerminalKey(
        key: TerminalKey,
        modifiers: TerminalModifiers = TerminalModifiers.NONE,
    ): GhosttyEncodedKeySpec = GhosttyEncodedKeySpec(
        ghosttyKey = toGhosttyKey(key),
        mods = toGhosttyMods(modifiers),
        consumedMods = GhosttyMods.NONE,
        unshiftedCodepoint = 0,
        utf8Text = null,
    )

    /**
     * 将单个 Unicode 码点与修饰键映射为 `nativeEncodeKey` 参数：
     * - 换行/制表/退格等控制字符映射到对应功能键，不作为 UTF-8 文本透传（符合 `key/event.h` 契约）；
     * - 大写字母及 US 布局上档符号自动还原 `unshiftedCodepoint`，未带 Ctrl/Alt 时标记 `consumedMods = SHIFT`；
     * - 非 ASCII 码点使用 `GHOSTTY_KEY_UNIDENTIFIED` 配合 `unshiftedCodepoint` 与 `utf8Text`。
     */
    fun specForCodePoint(
        codePoint: Int,
        modifiers: TerminalModifiers = TerminalModifiers.NONE,
    ): GhosttyEncodedKeySpec {
        val baseMods = toGhosttyMods(modifiers)
        when (codePoint) {
            '\r'.code, '\n'.code -> return GhosttyEncodedKeySpec(
                ghosttyKey = GhosttyKey.ENTER,
                mods = baseMods,
                consumedMods = GhosttyMods.NONE,
                unshiftedCodepoint = 0,
                utf8Text = null,
            )
            '\t'.code -> return GhosttyEncodedKeySpec(
                ghosttyKey = GhosttyKey.TAB,
                mods = baseMods,
                consumedMods = GhosttyMods.NONE,
                unshiftedCodepoint = 0,
                utf8Text = null,
            )
            0x7F -> return GhosttyEncodedKeySpec(
                ghosttyKey = GhosttyKey.BACKSPACE,
                mods = baseMods,
                consumedMods = GhosttyMods.NONE,
                unshiftedCodepoint = 0,
                utf8Text = null,
            )
            0x1B -> return GhosttyEncodedKeySpec(
                ghosttyKey = GhosttyKey.ESCAPE,
                mods = baseMods,
                consumedMods = GhosttyMods.NONE,
                unshiftedCodepoint = 0,
                utf8Text = null,
            )
        }

        val text = if (codePoint in 0x20..0x7E || (codePoint >= 0x80 && Character.isValidCodePoint(codePoint))) {
            String(Character.toChars(codePoint))
        } else {
            null
        }

        val mapped = mapAsciiCodePoint(codePoint)
        if (mapped != null) {
            val (keyCode, unshifted, shiftedByLayout) = mapped
            val hasCtrlOrAlt = modifiers.ctrl || modifiers.alt
            val effectiveMods = when {
                shiftedByLayout && !hasCtrlOrAlt -> baseMods or GhosttyMods.SHIFT
                else -> baseMods
            }
            val consumedMods = if (shiftedByLayout && !hasCtrlOrAlt) {
                GhosttyMods.SHIFT
            } else {
                GhosttyMods.NONE
            }
            // 带 Ctrl/Alt 时若字符是未主动按 Shift 的大写字母（如粘滞 Ctrl + 大写锁输入），
            // unshifted 传小写码点让原生编码器精确输出对应 C0 控制字节。
            return GhosttyEncodedKeySpec(
                ghosttyKey = keyCode,
                mods = effectiveMods,
                consumedMods = consumedMods,
                unshiftedCodepoint = unshifted,
                utf8Text = text,
            )
        }

        return GhosttyEncodedKeySpec(
            ghosttyKey = GhosttyKey.UNIDENTIFIED,
            mods = baseMods,
            consumedMods = GhosttyMods.NONE,
            unshiftedCodepoint = if (codePoint > 0 && Character.isValidCodePoint(codePoint)) codePoint else 0,
            utf8Text = text,
        )
    }

    private data class AsciiKeyInfo(
        val ghosttyKey: Int,
        val unshiftedCodepoint: Int,
        val shifted: Boolean,
    )

    private fun mapAsciiCodePoint(cp: Int): AsciiKeyInfo? = when (cp) {
        in 'a'.code..'z'.code -> AsciiKeyInfo(GhosttyKey.A + (cp - 'a'.code), cp, shifted = false)
        in 'A'.code..'Z'.code -> AsciiKeyInfo(
            GhosttyKey.A + (cp - 'A'.code),
            cp - 'A'.code + 'a'.code,
            shifted = true,
        )
        in '0'.code..'9'.code -> AsciiKeyInfo(GhosttyKey.DIGIT_0 + (cp - '0'.code), cp, shifted = false)
        ' '.code -> AsciiKeyInfo(GhosttyKey.SPACE, ' '.code, shifted = false)
        '`'.code -> AsciiKeyInfo(GhosttyKey.BACKQUOTE, '`'.code, shifted = false)
        '~'.code -> AsciiKeyInfo(GhosttyKey.BACKQUOTE, '`'.code, shifted = true)
        '-'.code -> AsciiKeyInfo(GhosttyKey.MINUS, '-'.code, shifted = false)
        '_'.code -> AsciiKeyInfo(GhosttyKey.MINUS, '-'.code, shifted = true)
        '='.code -> AsciiKeyInfo(GhosttyKey.EQUAL, '='.code, shifted = false)
        '+'.code -> AsciiKeyInfo(GhosttyKey.EQUAL, '='.code, shifted = true)
        '['.code -> AsciiKeyInfo(GhosttyKey.BRACKET_LEFT, '['.code, shifted = false)
        '{'.code -> AsciiKeyInfo(GhosttyKey.BRACKET_LEFT, '['.code, shifted = true)
        ']'.code -> AsciiKeyInfo(GhosttyKey.BRACKET_RIGHT, ']'.code, shifted = false)
        '}'.code -> AsciiKeyInfo(GhosttyKey.BRACKET_RIGHT, ']'.code, shifted = true)
        '\\'.code -> AsciiKeyInfo(GhosttyKey.BACKSLASH, '\\'.code, shifted = false)
        '|'.code -> AsciiKeyInfo(GhosttyKey.BACKSLASH, '\\'.code, shifted = true)
        ';'.code -> AsciiKeyInfo(GhosttyKey.SEMICOLON, ';'.code, shifted = false)
        ':'.code -> AsciiKeyInfo(GhosttyKey.SEMICOLON, ';'.code, shifted = true)
        '\''.code -> AsciiKeyInfo(GhosttyKey.QUOTE, '\''.code, shifted = false)
        '"'.code -> AsciiKeyInfo(GhosttyKey.QUOTE, '\''.code, shifted = true)
        ','.code -> AsciiKeyInfo(GhosttyKey.COMMA, ','.code, shifted = false)
        '<'.code -> AsciiKeyInfo(GhosttyKey.COMMA, ','.code, shifted = true)
        '.'.code -> AsciiKeyInfo(GhosttyKey.PERIOD, '.'.code, shifted = false)
        '>'.code -> AsciiKeyInfo(GhosttyKey.PERIOD, '.'.code, shifted = true)
        '/'.code -> AsciiKeyInfo(GhosttyKey.SLASH, '/'.code, shifted = false)
        '?'.code -> AsciiKeyInfo(GhosttyKey.SLASH, '/'.code, shifted = true)
        '!'.code -> AsciiKeyInfo(GhosttyKey.DIGIT_1, '1'.code, shifted = true)
        '@'.code -> AsciiKeyInfo(GhosttyKey.DIGIT_2, '2'.code, shifted = true)
        '#'.code -> AsciiKeyInfo(GhosttyKey.DIGIT_3, '3'.code, shifted = true)
        '$'.code -> AsciiKeyInfo(GhosttyKey.DIGIT_4, '4'.code, shifted = true)
        '%'.code -> AsciiKeyInfo(GhosttyKey.DIGIT_5, '5'.code, shifted = true)
        '^'.code -> AsciiKeyInfo(GhosttyKey.DIGIT_6, '6'.code, shifted = true)
        '&'.code -> AsciiKeyInfo(GhosttyKey.DIGIT_7, '7'.code, shifted = true)
        '*'.code -> AsciiKeyInfo(GhosttyKey.DIGIT_8, '8'.code, shifted = true)
        '('.code -> AsciiKeyInfo(GhosttyKey.DIGIT_9, '9'.code, shifted = true)
        ')'.code -> AsciiKeyInfo(GhosttyKey.DIGIT_0, '0'.code, shifted = true)
        else -> null
    }
}
