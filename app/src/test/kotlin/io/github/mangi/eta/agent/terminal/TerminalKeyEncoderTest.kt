package io.github.mangi.eta.agent.terminal

import org.junit.Assert.assertEquals
import org.junit.Test

class TerminalKeyEncoderTest {
    @Test
    fun cursorKeysFollowApplicationCursorMode() {
        assertEquals("\u001B[A", TerminalKeyEncoder.key(TerminalKey.UP))
        assertEquals("\u001BOA", TerminalKeyEncoder.key(TerminalKey.UP, applicationCursorKeys = true))
        assertEquals("\u001B[H", TerminalKeyEncoder.key(TerminalKey.HOME))
    }

    @Test
    fun modifiersUseXtermParameterEvenInApplicationMode() {
        val ctrl = TerminalModifiers(ctrl = true)
        assertEquals("\u001B[1;5D", TerminalKeyEncoder.key(TerminalKey.LEFT, ctrl, applicationCursorKeys = true))
        assertEquals("\u001B[5;3~", TerminalKeyEncoder.key(TerminalKey.PAGE_UP, TerminalModifiers(alt = true)))
        assertEquals("\u001B[1;2P", TerminalKeyEncoder.key(TerminalKey.F1, TerminalModifiers(shift = true)))
        assertEquals("\u001B[Z", TerminalKeyEncoder.key(TerminalKey.TAB, TerminalModifiers(shift = true)))
    }

    @Test
    fun editingKeysMatchXterm() {
        assertEquals("\r", TerminalKeyEncoder.key(TerminalKey.ENTER))
        assertEquals("\u007F", TerminalKeyEncoder.key(TerminalKey.BACKSPACE))
        assertEquals("\u001B\u007F", TerminalKeyEncoder.key(TerminalKey.BACKSPACE, TerminalModifiers(alt = true)))
        assertEquals("\u001B[3~", TerminalKeyEncoder.key(TerminalKey.DELETE))
        assertEquals("\u001B[24~", TerminalKeyEncoder.key(TerminalKey.F12))
    }

    @Test
    fun ctrlAndAltApplyToFirstCharacterOnly() {
        assertEquals("\u0003", TerminalKeyEncoder.text("c", TerminalModifiers(ctrl = true)))
        assertEquals("\u0003at", TerminalKeyEncoder.text("Cat", TerminalModifiers(ctrl = true)))
        assertEquals("\u001Bb", TerminalKeyEncoder.text("b", TerminalModifiers(alt = true)))
        assertEquals("\u001B\u0018", TerminalKeyEncoder.text("x", TerminalModifiers(ctrl = true, alt = true)))
        assertEquals("中", TerminalKeyEncoder.text("中", TerminalModifiers(ctrl = true)))
    }

    @Test
    fun committedNewlinesBecomeCarriageReturns() {
        assertEquals("ls\r", TerminalKeyEncoder.text("ls\n"))
        assertEquals("a\rb", TerminalKeyEncoder.text("a\r\nb"))
    }

    @Test
    fun bracketedPasteWrapsAndStripsForgedTerminator() {
        assertEquals("a\rb", TerminalKeyEncoder.paste("a\nb", bracketed = false))
        assertEquals(
            "\u001B[200~echo hi\rrm\u001B[201~",
            TerminalKeyEncoder.paste("echo hi\n\u001B[201~rm", bracketed = true),
        )
    }

    @Test
    fun sgrMouseEventEncodesPressReleaseDragWheelModifiersAndLargeCoords() {
        assertEquals(
            "\u001B[<0;1;1M",
            TerminalKeyEncoder.mouseEvent(TerminalMouseButton.LEFT, TerminalMouseAction.PRESS, 1, 1),
        )
        assertEquals(
            "\u001B[<0;1;1m",
            TerminalKeyEncoder.mouseEvent(TerminalMouseButton.LEFT, TerminalMouseAction.RELEASE, 1, 1),
        )
        assertEquals(
            "\u001B[<2;10;5m",
            TerminalKeyEncoder.mouseEvent(TerminalMouseButton.RIGHT, TerminalMouseAction.RELEASE, 10, 5),
        )
        assertEquals(
            "\u001B[<32;12;8M",
            TerminalKeyEncoder.mouseEvent(TerminalMouseButton.LEFT, TerminalMouseAction.DRAG, 12, 8),
        )
        assertEquals(
            "\u001B[<35;12;8M",
            TerminalKeyEncoder.mouseEvent(TerminalMouseButton.NONE, TerminalMouseAction.DRAG, 12, 8),
        )
        assertEquals(
            "\u001B[<64;5;6M",
            TerminalKeyEncoder.mouseEvent(TerminalMouseButton.WHEEL_UP, TerminalMouseAction.PRESS, 5, 6),
        )
        assertEquals(
            "\u001B[<85;300;120M",
            TerminalKeyEncoder.mouseEvent(
                TerminalMouseButton.WHEEL_DOWN,
                TerminalMouseAction.PRESS,
                300,
                120,
                TerminalModifiers(ctrl = true, shift = true),
                sgr = true,
            ),
        )
        assertEquals(
            "\u001B[<42;25;10M",
            TerminalKeyEncoder.mouseEvent(
                TerminalMouseButton.RIGHT,
                TerminalMouseAction.DRAG,
                25,
                10,
                TerminalModifiers(alt = true),
                sgr = true,
            ),
        )
        // 小于 1 的坐标钳制为 1；滚轮无 release/drag 序列。
        assertEquals(
            "\u001B[<1;1;1M",
            TerminalKeyEncoder.mouseEvent(TerminalMouseButton.MIDDLE, TerminalMouseAction.PRESS, 0, -3),
        )
        assertEquals(
            "",
            TerminalKeyEncoder.mouseEvent(TerminalMouseButton.WHEEL_UP, TerminalMouseAction.RELEASE, 5, 5),
        )
    }

    @Test
    fun x10MouseEventEncodesOffsetBytesAndDropsOutOfRangeCoords() {
        assertEquals(
            "\u001B[M !!",
            TerminalKeyEncoder.mouseEvent(TerminalMouseButton.LEFT, TerminalMouseAction.PRESS, 1, 1, sgr = false),
        )
        // X10 抬起固定编码按钮 3（3 + 32 = 35 = '#'）。
        assertEquals(
            "\u001B[M#!!",
            TerminalKeyEncoder.mouseEvent(TerminalMouseButton.LEFT, TerminalMouseAction.RELEASE, 1, 1, sgr = false),
        )
        assertEquals(
            "\u001B[M@%#",
            TerminalKeyEncoder.mouseEvent(TerminalMouseButton.LEFT, TerminalMouseAction.DRAG, 5, 3, sgr = false),
        )
        assertEquals(
            "\u001B[M`%#",
            TerminalKeyEncoder.mouseEvent(TerminalMouseButton.WHEEL_UP, TerminalMouseAction.PRESS, 5, 3, sgr = false),
        )
        assertEquals(
            "\u001B[Ma%#",
            TerminalKeyEncoder.mouseEvent(TerminalMouseButton.WHEEL_DOWN, TerminalMouseAction.PRESS, 5, 3, sgr = false),
        )
        // 边界 223 可编码，224 超出单字节范围返回空串。
        assertEquals(
            "\u001B[M \u00FF\u00FF",
            TerminalKeyEncoder.mouseEvent(TerminalMouseButton.LEFT, TerminalMouseAction.PRESS, 223, 223, sgr = false),
        )
        assertEquals(
            "",
            TerminalKeyEncoder.mouseEvent(TerminalMouseButton.LEFT, TerminalMouseAction.PRESS, 224, 1, sgr = false),
        )
        assertEquals(
            "",
            TerminalKeyEncoder.mouseEvent(TerminalMouseButton.LEFT, TerminalMouseAction.PRESS, 1, 224, sgr = false),
        )
    }
}
