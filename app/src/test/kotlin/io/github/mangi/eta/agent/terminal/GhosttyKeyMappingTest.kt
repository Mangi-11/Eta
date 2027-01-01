package io.github.mangi.eta.agent.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 核对 Kotlin 键鼠枚举映射与上游 `libghostty-vt` 1.1.0 C ABI 头文件（`key/event.h`、`mouse/event.h`）精确整数值一致。
 */
class GhosttyKeyMappingTest {

    @Test
    fun functionalAndArrowKeysMatchLibghosttyVt110AbiValues() {
        assertEquals(58, GhosttyKeyMapping.toGhosttyKey(TerminalKey.ENTER))
        assertEquals(64, GhosttyKeyMapping.toGhosttyKey(TerminalKey.TAB))
        assertEquals(53, GhosttyKeyMapping.toGhosttyKey(TerminalKey.BACKSPACE))
        assertEquals(120, GhosttyKeyMapping.toGhosttyKey(TerminalKey.ESCAPE))

        assertEquals(75, GhosttyKeyMapping.toGhosttyKey(TerminalKey.DOWN))
        assertEquals(76, GhosttyKeyMapping.toGhosttyKey(TerminalKey.LEFT))
        assertEquals(77, GhosttyKeyMapping.toGhosttyKey(TerminalKey.RIGHT))
        assertEquals(78, GhosttyKeyMapping.toGhosttyKey(TerminalKey.UP))

        assertEquals(68, GhosttyKeyMapping.toGhosttyKey(TerminalKey.DELETE))
        assertEquals(69, GhosttyKeyMapping.toGhosttyKey(TerminalKey.END))
        assertEquals(71, GhosttyKeyMapping.toGhosttyKey(TerminalKey.HOME))
        assertEquals(72, GhosttyKeyMapping.toGhosttyKey(TerminalKey.INSERT))
        assertEquals(73, GhosttyKeyMapping.toGhosttyKey(TerminalKey.PAGE_DOWN))
        assertEquals(74, GhosttyKeyMapping.toGhosttyKey(TerminalKey.PAGE_UP))

        // F1..F12 严格为 121..132
        val fKeys = listOf(
            TerminalKey.F1, TerminalKey.F2, TerminalKey.F3, TerminalKey.F4,
            TerminalKey.F5, TerminalKey.F6, TerminalKey.F7, TerminalKey.F8,
            TerminalKey.F9, TerminalKey.F10, TerminalKey.F11, TerminalKey.F12,
        )
        fKeys.forEachIndexed { idx, key ->
            assertEquals(121 + idx, GhosttyKeyMapping.toGhosttyKey(key))
        }
    }

    @Test
    fun modifiersAndMouseEnumsMatchLibghosttyVt110AbiValues() {
        assertEquals(0, GhosttyKeyMapping.toGhosttyMods(TerminalModifiers.NONE))
        assertEquals(1, GhosttyKeyMapping.toGhosttyMods(TerminalModifiers(shift = true)))
        assertEquals(2, GhosttyKeyMapping.toGhosttyMods(TerminalModifiers(ctrl = true)))
        assertEquals(4, GhosttyKeyMapping.toGhosttyMods(TerminalModifiers(alt = true)))
        assertEquals(7, GhosttyKeyMapping.toGhosttyMods(TerminalModifiers(ctrl = true, alt = true, shift = true)))

        // 鼠标按钮（特别核对 RIGHT=2, MIDDLE=3, WHEEL_UP=4, WHEEL_DOWN=5）
        assertEquals(0, GhosttyKeyMapping.toGhosttyMouseButton(TerminalMouseButton.NONE))
        assertEquals(1, GhosttyKeyMapping.toGhosttyMouseButton(TerminalMouseButton.LEFT))
        assertEquals(2, GhosttyKeyMapping.toGhosttyMouseButton(TerminalMouseButton.RIGHT))
        assertEquals(3, GhosttyKeyMapping.toGhosttyMouseButton(TerminalMouseButton.MIDDLE))
        assertEquals(4, GhosttyKeyMapping.toGhosttyMouseButton(TerminalMouseButton.WHEEL_UP))
        assertEquals(5, GhosttyKeyMapping.toGhosttyMouseButton(TerminalMouseButton.WHEEL_DOWN))

        // 鼠标动作
        assertEquals(0, GhosttyKeyMapping.toGhosttyMouseAction(TerminalMouseAction.PRESS))
        assertEquals(1, GhosttyKeyMapping.toGhosttyMouseAction(TerminalMouseAction.RELEASE))
        assertEquals(2, GhosttyKeyMapping.toGhosttyMouseAction(TerminalMouseAction.DRAG))

        // 按键动作
        assertEquals(0, GhosttyKeyAction.RELEASE.code)
        assertEquals(1, GhosttyKeyAction.PRESS.code)
        assertEquals(2, GhosttyKeyAction.REPEAT.code)
    }

    @Test
    fun characterSpecsMapLettersDigitsSymbolsAndControlCombosAccurately() {
        // Ctrl+c -> KEY_C(22), CTRL(2), unshifted='c', utf8="c"
        val ctrlC = GhosttyKeyMapping.specForCodePoint('c'.code, TerminalModifiers(ctrl = true))
        assertEquals(22, ctrlC.ghosttyKey)
        assertEquals(GhosttyMods.CTRL, ctrlC.mods)
        assertEquals(GhosttyMods.NONE, ctrlC.consumedMods)
        assertEquals('c'.code, ctrlC.unshiftedCodepoint)
        assertEquals("c", ctrlC.utf8Text)

        // Alt+b -> KEY_B(21), ALT(4), unshifted='b', utf8="b"
        val altB = GhosttyKeyMapping.specForCodePoint('b'.code, TerminalModifiers(alt = true))
        assertEquals(21, altB.ghosttyKey)
        assertEquals(GhosttyMods.ALT, altB.mods)
        assertEquals('b'.code, altB.unshiftedCodepoint)
        assertEquals("b", altB.utf8Text)

        // 纯大写 'A' -> KEY_A(20), mods=SHIFT, consumedMods=SHIFT, unshifted='a', utf8="A"
        val upperA = GhosttyKeyMapping.specForCodePoint('A'.code, TerminalModifiers.NONE)
        assertEquals(20, upperA.ghosttyKey)
        assertEquals(GhosttyMods.SHIFT, upperA.mods)
        assertEquals(GhosttyMods.SHIFT, upperA.consumedMods)
        assertEquals('a'.code, upperA.unshiftedCodepoint)
        assertEquals("A", upperA.utf8Text)

        // Ctrl+Shift+C -> 保留 CTRL|SHIFT，不标记 consumedMods
        val ctrlShiftC = GhosttyKeyMapping.specForCodePoint('C'.code, TerminalModifiers(ctrl = true, shift = true))
        assertEquals(22, ctrlShiftC.ghosttyKey)
        assertEquals(GhosttyMods.CTRL or GhosttyMods.SHIFT, ctrlShiftC.mods)
        assertEquals(GhosttyMods.NONE, ctrlShiftC.consumedMods)
        assertEquals('c'.code, ctrlShiftC.unshiftedCodepoint)

        // Ctrl+Space -> KEY_SPACE(63)
        val ctrlSpace = GhosttyKeyMapping.specForCodePoint(' '.code, TerminalModifiers(ctrl = true))
        assertEquals(63, ctrlSpace.ghosttyKey)
        assertEquals(GhosttyMods.CTRL, ctrlSpace.mods)
        assertEquals(' '.code, ctrlSpace.unshiftedCodepoint)

        // 换行/Tab/Esc 映射到功能键且 utf8Text=null（满足 key/event.h 禁止传入 C0 文本契约）
        val newline = GhosttyKeyMapping.specForCodePoint('\n'.code, TerminalModifiers.NONE)
        assertEquals(GhosttyKey.ENTER, newline.ghosttyKey)
        assertNull(newline.utf8Text)

        val tab = GhosttyKeyMapping.specForCodePoint('\t'.code, TerminalModifiers(shift = true))
        assertEquals(GhosttyKey.TAB, tab.ghosttyKey)
        assertEquals(GhosttyMods.SHIFT, tab.mods)
        assertNull(tab.utf8Text)

        // 非 ASCII 字符映射到 UNIDENTIFIED(0) + 自身码点与 UTF-8 文本
        val cjk = GhosttyKeyMapping.specForCodePoint('中'.code, TerminalModifiers.NONE)
        assertEquals(GhosttyKey.UNIDENTIFIED, cjk.ghosttyKey)
        assertEquals('中'.code, cjk.unshiftedCodepoint)
        assertEquals("中", cjk.utf8Text)
    }
}
