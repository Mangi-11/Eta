package io.github.mangi.eta.ui.screens.terminal

import android.text.Selection
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.CorrectionInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.view.inputmethod.TextAttribute
import io.github.mangi.eta.agent.terminal.TerminalKey
import io.github.mangi.eta.agent.terminal.TerminalKeyEncoder
import io.github.mangi.eta.agent.terminal.TerminalModifiers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ConsoleTextInputTest {

    private class RecordingSink : ConsoleInputSink {
        val texts = mutableListOf<Pair<String, TerminalModifiers>>()
        val keys = mutableListOf<Pair<TerminalKey, TerminalModifiers>>()
        val composingHistory = mutableListOf<String>()
        var latestComposing: String = ""
        var activeModifiers: Boolean = false

        override fun onText(text: String, modifiers: TerminalModifiers) {
            texts += text to modifiers
        }

        override fun onKey(key: TerminalKey, modifiers: TerminalModifiers) {
            keys += key to modifiers
        }

        override fun onComposingChange(text: String) {
            latestComposing = text
            composingHistory += text
        }

        override fun hasActiveModifiers(): Boolean = activeModifiers
    }

    private fun newConnection(
        sink: RecordingSink = RecordingSink(),
        dispatcher: ConsoleKeyDispatcher = ConsoleKeyDispatcher(),
    ): Pair<ConsoleInputConnection, RecordingSink> {
        val view = View(RuntimeEnvironment.getApplication())
        val connection = ConsoleInputConnection(view, { sink }, dispatcher)
        return connection to sink
    }

    @Test
    fun pinyinComposingAndCommitClearsBuffer() {
        val (ic, sink) = newConnection()

        assertTrue(ic.setComposingText("n", 1))
        assertTrue(ic.setComposingText("ni", 1))
        assertTrue(ic.setComposingText("nihao", 1))
        assertEquals("nihao", sink.latestComposing)
        assertTrue(sink.texts.isEmpty())

        assertTrue(ic.commitText("你好", 1))
        assertEquals("", sink.latestComposing)
        assertEquals("", ic.editable?.toString())
        assertEquals(0, Selection.getSelectionStart(ic.editable))
        assertEquals(-1, BaseInputConnection.getComposingSpanStart(ic.editable!!))
        assertEquals(listOf("你好" to TerminalModifiers.NONE), sink.texts)
    }

    @Test
    fun emptyCommitAndEmptyComposingClearActiveCompositionWithoutSendingText() {
        val (ic, sink) = newConnection()

        ic.setComposingText("pinyin", 1)
        assertEquals("pinyin", sink.latestComposing)
        assertTrue(ic.commitText("", 1))
        assertEquals("", sink.latestComposing)
        assertEquals("", ic.editable?.toString())
        assertTrue(sink.texts.isEmpty())

        ic.setComposingText("zhongwen", 1)
        assertEquals("zhongwen", sink.latestComposing)
        assertTrue(ic.setComposingText("", 1))
        assertEquals("", sink.latestComposing)
        assertEquals("", ic.editable?.toString())
        assertEquals(-1, BaseInputConnection.getComposingSpanStart(ic.editable!!))
        assertTrue(sink.texts.isEmpty())

        // null 输入同样安全清零且不抛异常。
        ic.setComposingText("abc", 1)
        assertTrue(ic.commitText(null, 1))
        assertEquals("", sink.latestComposing)
        assertTrue(sink.texts.isEmpty())
    }

    @Test
    fun finishComposingCommitsPendingAndCloseConnectionFlushes() {
        val (ic, sink) = newConnection()

        ic.setComposingText("git", 1)
        assertTrue(ic.finishComposingText())
        assertEquals("", sink.latestComposing)
        assertEquals(listOf("git" to TerminalModifiers.NONE), sink.texts)

        // 空缓冲再次 finish 不重复发送。
        assertTrue(ic.finishComposingText())
        assertEquals(1, sink.texts.size)

        // 即使未配对 endBatchEdit，关闭连接也应刷新并提交组字。
        ic.beginBatchEdit()
        ic.setComposingText("status", 1)
        ic.closeConnection()
        assertEquals("", sink.latestComposing)
        assertEquals(
            listOf("git" to TerminalModifiers.NONE, "status" to TerminalModifiers.NONE),
            sink.texts,
        )
    }

    @Test
    fun deleteSurroundingTextForwardsOnEmptyAndSpillsOverflowFromComposing() {
        val (ic, sink) = newConnection()

        assertTrue(ic.deleteSurroundingText(2, 1))
        assertEquals(
            listOf(
                TerminalKey.BACKSPACE to TerminalModifiers.NONE,
                TerminalKey.BACKSPACE to TerminalModifiers.NONE,
                TerminalKey.DELETE to TerminalModifiers.NONE,
            ),
            sink.keys,
        )

        sink.keys.clear()
        ic.setComposingText("nihao", 1)
        // 组字区内删除不误触终端退格，且保留组字区使后续 setComposingText 仍原地替换。
        assertTrue(ic.deleteSurroundingText(2, 0))
        assertEquals("nih", sink.latestComposing)
        assertEquals("nih", ic.editable?.toString())
        assertTrue(sink.keys.isEmpty())

        assertTrue(ic.setComposingText("ni", 1))
        assertEquals("ni", sink.latestComposing)
        assertEquals("ni", ic.editable?.toString())

        // 删除数量超过光标前字符数：先清空组字区，再把剩余退格转发到终端。
        assertTrue(ic.deleteSurroundingText(4, 0))
        assertEquals("", sink.latestComposing)
        assertEquals("", ic.editable?.toString())
        assertEquals(
            listOf(
                TerminalKey.BACKSPACE to TerminalModifiers.NONE,
                TerminalKey.BACKSPACE to TerminalModifiers.NONE,
            ),
            sink.keys,
        )
    }

    @Test
    fun deleteSurroundingTextRespectsMidCursorSelectionAndNegativeLengths() {
        val (ic, sink) = newConnection()

        ic.setComposingText("abcd", 1)
        assertTrue(ic.setSelection(2, 2))
        assertTrue(ic.deleteSurroundingText(3, 3))
        assertEquals("", sink.latestComposing)
        assertEquals(
            listOf(
                TerminalKey.BACKSPACE to TerminalModifiers.NONE,
                TerminalKey.DELETE to TerminalModifiers.NONE,
            ),
            sink.keys,
        )

        // 光标位于非空组字区起点时，退格直接穿透到终端而不破坏组字内容。
        sink.keys.clear()
        ic.setComposingText("nihao", 0)
        assertEquals(0, Selection.getSelectionStart(ic.editable))
        assertTrue(ic.deleteSurroundingText(1, 0))
        assertEquals("nihao", ic.editable?.toString())
        assertEquals(listOf(TerminalKey.BACKSPACE to TerminalModifiers.NONE), sink.keys)

        sink.keys.clear()
        assertTrue(ic.deleteSurroundingText(-2, -1))
        assertTrue(sink.keys.isEmpty())
    }

    @Test
    fun deleteSurroundingTextInCodePointsDeletesEmojiAndSupplementaryPairsIntact() {
        val (ic, sink) = newConnection()

        // 包含 BMP 字符、Emoji 代理对（U+1F600、U+1F680）与 CJK 扩展 B（U+20000）。
        ic.setComposingText("a\uD83D\uDE00\uD840\uDC00\uD83D\uDE80", 1)

        assertTrue(ic.deleteSurroundingTextInCodePoints(1, 0))
        assertEquals("a\uD83D\uDE00\uD840\uDC00", sink.latestComposing)
        assertTrue(sink.keys.isEmpty())

        assertTrue(ic.deleteSurroundingTextInCodePoints(2, 0))
        assertEquals("a", sink.latestComposing)
        assertTrue(sink.keys.isEmpty())

        // 超过剩余码点数：删完 'a' 后再转发 2 个退格。
        assertTrue(ic.deleteSurroundingTextInCodePoints(3, 0))
        assertEquals("", sink.latestComposing)
        assertEquals(
            listOf(
                TerminalKey.BACKSPACE to TerminalModifiers.NONE,
                TerminalKey.BACKSPACE to TerminalModifiers.NONE,
            ),
            sink.keys,
        )
    }

    @Test
    fun deleteSurroundingTextInCodePointsSupportsForwardAndSkipsLoneSurrogate() {
        val (ic, sink) = newConnection()

        ic.setComposingText("\uD83D\uDE00b", 0)
        assertEquals(0, Selection.getSelectionStart(ic.editable))
        assertTrue(ic.deleteSurroundingTextInCodePoints(0, 1))
        assertEquals("b", sink.latestComposing)
        assertTrue(sink.keys.isEmpty())

        // 遇到非法孤立代理字符时按 Android 契约放弃本次删除，避免破坏内容。
        ic.setComposingText("x\uD83D", 1)
        assertTrue(ic.deleteSurroundingTextInCodePoints(1, 0))
        assertEquals("x\uD83D", sink.latestComposing)
        assertTrue(sink.keys.isEmpty())
    }

    @Test
    fun replaceTextHandlesVoiceGlideCorrectionAndOutOfBoundsRanges() {
        val (ic, sink) = newConnection()
        val attr = TextAttribute.Builder().build()

        // 空缓冲直接语音/滑行上屏。
        assertTrue(ic.replaceText(0, 0, "你好世界", 1, attr))
        assertEquals("", sink.latestComposing)
        assertEquals("", ic.editable?.toString())
        assertEquals(listOf("你好世界" to TerminalModifiers.NONE), sink.texts)

        // 替换整个组字区。
        ic.setComposingText("nihao", 1)
        assertTrue(ic.replaceText(0, 5, "你好", 1, attr))
        assertEquals("", sink.latestComposing)
        assertEquals("你好", sink.texts.last().first)

        // 局部替换组字区中的错词。
        ic.setComposingText("hello wrld", 1)
        assertTrue(ic.replaceText(6, 10, "world", 1, attr))
        assertEquals("", sink.latestComposing)
        assertEquals("hello world", sink.texts.last().first)

        // 倒序与越界范围不抛异常并正确替换。
        ic.setComposingText("teh", 1)
        assertTrue(ic.replaceText(99, -5, "the", 1, null))
        assertEquals("the", sink.texts.last().first)

        // 空文本替换清空组字区而不发送空串。
        val beforeCount = sink.texts.size
        ic.setComposingText("cancel", 1)
        assertTrue(ic.replaceText(0, 6, "", 1, null))
        assertEquals("", sink.latestComposing)
        assertEquals(beforeCount, sink.texts.size)
    }

    @Test
    fun commitCorrectionDoesNotDuplicateSubsequentCommitInBatch() {
        val (ic, sink) = newConnection()

        ic.setComposingText("teh", 1)
        sink.composingHistory.clear()

        assertTrue(ic.beginBatchEdit())
        assertTrue(ic.commitCorrection(CorrectionInfo(0, "teh", "the")))
        assertTrue(ic.commitText("the", 1))
        assertFalse(ic.endBatchEdit())

        assertEquals(listOf("the" to TerminalModifiers.NONE), sink.texts)
        assertEquals(listOf(""), sink.composingHistory)
    }

    @Test
    fun setComposingRegionAndSetSelectionClampSafelyWithoutThrowing() {
        val (ic, sink) = newConnection()

        // 空缓冲越界调用不抛出 IndexOutOfBoundsException。
        assertTrue(ic.setComposingRegion(-5, 20))
        assertTrue(ic.setSelection(-1, 10))
        assertTrue(sink.texts.isEmpty())

        // 非空缓冲支持倒序和越界裁剪。
        ic.setComposingText("ni'hao", 1)
        assertTrue(ic.setComposingRegion(6, 3))
        assertEquals(3, BaseInputConnection.getComposingSpanStart(ic.editable!!))
        assertEquals(6, BaseInputConnection.getComposingSpanEnd(ic.editable!!))
        assertTrue(ic.commitText("好", 1))
        assertEquals(listOf("ni'好" to TerminalModifiers.NONE), sink.texts)

        // 显式零长度范围等价于 finishComposingText；非空越界范围（输入法持有陈旧偏移）不得误提交。
        ic.setComposingText("abc", 1)
        assertTrue(ic.setComposingRegion(10, 20))
        assertEquals("abc", sink.latestComposing)
        assertEquals(0, BaseInputConnection.getComposingSpanStart(ic.editable!!))
        assertEquals(3, BaseInputConnection.getComposingSpanEnd(ic.editable!!))
        assertEquals(1, sink.texts.size)

        assertTrue(ic.setComposingRegion(2, 2))
        assertEquals("", sink.latestComposing)
        assertEquals("abc", sink.texts.last().first)

        // 极端光标偏移值不溢出也不抛异常。
        assertTrue(ic.setComposingText("hi", Int.MAX_VALUE))
        assertTrue(ic.setComposingText("hi", Int.MIN_VALUE))
        assertTrue(ic.commitText("ok", Int.MAX_VALUE, TextAttribute.Builder().build()))
        assertEquals("ok", sink.texts.last().first)
    }

    @Test
    fun staleOffsetComposingRegionAndSelectionSyncPreventDuplicateLetters() {
        val sink = RecordingSink()
        val selectionUpdates = mutableListOf<List<Int>>()
        val extractedUpdates = mutableListOf<Pair<Int, String>>()
        val view = View(RuntimeEnvironment.getApplication())
        val ic = ConsoleInputConnection(
            view = view,
            sink = { sink },
            onUpdateSelection = { ss, se, cs, ce -> selectionUpdates += listOf(ss, se, cs, ce) },
            onUpdateExtractedText = { token, extracted ->
                extractedUpdates += token to (extracted.text?.toString().orEmpty())
            },
        )

        // 输入法注册监控并读取 ExtractedText。
        val req = ExtractedTextRequest().apply { token = 7 }
        val initial = ic.getExtractedText(req, InputConnection.GET_EXTRACTED_TEXT_MONITOR)
        assertEquals("", initial?.text?.toString())
        assertEquals(0, initial?.selectionStart)

        // 模拟第三方输入法每击键先以陈旧偏移调用 setComposingRegion 再 setComposingText。
        ic.beginBatchEdit()
        ic.setComposingText("o", 1)
        ic.endBatchEdit()
        assertEquals(listOf(1, 1, 0, 1), selectionUpdates.last())
        assertEquals(7 to "o", extractedUpdates.last())

        ic.beginBatchEdit()
        ic.setComposingRegion(12, 13)
        ic.setComposingText("op", 1)
        ic.endBatchEdit()

        ic.beginBatchEdit()
        ic.setComposingRegion(12, 14)
        ic.setComposingText("ope", 1)
        ic.endBatchEdit()

        // 整个组字与改字期间不得提前向终端泄漏任何重复前缀。
        assertTrue(sink.texts.isEmpty())
        assertEquals("ope", sink.latestComposing)
        assertEquals(listOf(3, 3, 0, 3), selectionUpdates.last())
        assertEquals("ope", ic.getExtractedText(null, 0)?.text?.toString())

        // 最终确认仅上屏一次，并同步通知输入法选区归零。
        ic.beginBatchEdit()
        ic.commitText("opencode", 1)
        ic.endBatchEdit()
        assertEquals(listOf("opencode" to TerminalModifiers.NONE), sink.texts)
        assertEquals(listOf(0, 0, -1, -1), selectionUpdates.last())
        assertEquals(7 to "", extractedUpdates.last())
    }

    @Test
    fun batchZeroLengthComposingRegionDefersCommitAndActiveModifiersBypassComposing() {
        val sink = RecordingSink()
        var restartCount = 0
        val view = View(RuntimeEnvironment.getApplication())
        val ic = ConsoleInputConnection(
            view = view,
            sink = { sink },
            onRestartInput = { restartCount += 1 },
        )

        // 批处理内先清零区间再紧跟 setComposingText 不得提前上屏。
        ic.setComposingText("op", 1)
        ic.beginBatchEdit()
        ic.setComposingRegion(0, 0)
        ic.setComposingText("ope", 1)
        ic.endBatchEdit()
        assertTrue(sink.texts.isEmpty())
        assertEquals("ope", sink.latestComposing)

        // 批处理内仅清零区间无后续组字时，在 endBatchEdit 提交。
        ic.beginBatchEdit()
        ic.setComposingRegion(0, 0)
        ic.endBatchEdit()
        assertEquals(listOf("ope" to TerminalModifiers.NONE), sink.texts)

        // 键条 Ctrl/Alt 激活时，英文组字输入法发来的 setComposingText("c") 应直发快捷键并重置输入法。
        sink.texts.clear()
        sink.activeModifiers = true
        assertTrue(ic.setComposingText("c", 1))
        assertEquals(listOf("c" to TerminalModifiers.NONE), sink.texts)
        assertEquals("", sink.latestComposing)
        assertEquals(1, restartCount)

        // 随后若输入法回放同一字符的 commitText，应被去重吞掉。
        sink.activeModifiers = false
        assertTrue(ic.commitText("c", 1))
        assertEquals(1, sink.texts.size)

        // 键条按 Tab/符号前调用 commitPendingComposingAndResetIme 会先落盘组字并通知输入法清零。
        ic.setComposingText("sys", 1)
        ic.commitPendingComposingAndResetIme()
        assertEquals(listOf("c" to TerminalModifiers.NONE, "sys" to TerminalModifiers.NONE), sink.texts)
        assertEquals("", sink.latestComposing)
        assertEquals(2, restartCount)
    }

    @Test
    fun keycodeDelDoesNotConflictBetweenComposingAndEmptyBuffer() {
        val (ic, sink) = newConnection()

        ic.setComposingText("a\uD83D\uDE00", 1)
        // 组字非空时退格先按码点删除 Emoji，不误删终端。
        assertTrue(ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL)))
        assertTrue(ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL)))
        assertEquals("a", sink.latestComposing)
        assertTrue(sink.keys.isEmpty())

        assertTrue(ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL)))
        assertTrue(ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL)))
        assertEquals("", sink.latestComposing)
        assertTrue(sink.keys.isEmpty())

        // 组字清空后的下一次退格才发送到终端，抬起事件不重复发送。
        assertTrue(ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL)))
        assertTrue(ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL)))
        assertEquals(listOf(TerminalKey.BACKSPACE to TerminalModifiers.NONE), sink.keys)

        // 组字区意外存在孤立代理字符时，退格仍可按码元删除而不卡死。
        sink.keys.clear()
        ic.setComposingText("\uD83D", 1)
        assertTrue(ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL)))
        assertEquals("", sink.latestComposing)
        assertTrue(sink.keys.isEmpty())

        // 组字非空时按 Enter 先提交组字再发送回车，避免丢字。
        ic.setComposingText("pwd", 1)
        assertTrue(ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)))
        assertEquals(listOf("pwd" to TerminalModifiers.NONE), sink.texts)
        assertEquals(listOf(TerminalKey.ENTER to TerminalModifiers.NONE), sink.keys)
    }

    @Test
    @Suppress("DEPRECATION")
    fun actionMultipleDelDuringComposingSpillsRemainingBackspaces() {
        val (ic, sink) = newConnection()

        ic.setComposingText("ni", 1)
        val repeatedDel = KeyEvent(0L, 0L, KeyEvent.ACTION_MULTIPLE, KeyEvent.KEYCODE_DEL, 3, 0)
        assertTrue(ic.sendKeyEvent(repeatedDel))
        assertEquals("", sink.latestComposing)
        assertEquals(listOf(TerminalKey.BACKSPACE to TerminalModifiers.NONE), sink.keys)
    }

    @Test
    fun hardwareModifierCombinationsPreserveExpectedTerminalSemantics() {
        val dispatcher = ConsoleKeyDispatcher()
        val sink = RecordingSink()

        // Shift+Tab
        assertTrue(dispatcher.dispatch(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_TAB, KeyEvent.META_SHIFT_ON), sink))
        assertTrue(dispatcher.dispatch(keyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_TAB, KeyEvent.META_SHIFT_ON), sink))
        assertEquals(TerminalKey.TAB to TerminalModifiers(shift = true), sink.keys.last())
        assertEquals("\u001B[Z", TerminalKeyEncoder.key(sink.keys.last().first, sink.keys.last().second))

        // Ctrl+Space
        assertTrue(dispatcher.dispatch(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SPACE, KeyEvent.META_CTRL_ON), sink))
        assertEquals(" " to TerminalModifiers(ctrl = true), sink.texts.last())
        assertEquals("\u0000", TerminalKeyEncoder.text(sink.texts.last().first, sink.texts.last().second))

        // Ctrl+Backspace
        assertTrue(dispatcher.dispatch(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL, KeyEvent.META_CTRL_ON), sink))
        assertEquals(TerminalKey.BACKSPACE to TerminalModifiers(ctrl = true), sink.keys.last())
        assertEquals("\b", TerminalKeyEncoder.key(sink.keys.last().first, sink.keys.last().second))

        // Ctrl+Enter
        assertTrue(dispatcher.dispatch(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, KeyEvent.META_CTRL_ON), sink))
        assertEquals(TerminalKey.ENTER to TerminalModifiers(ctrl = true), sink.keys.last())

        // Ctrl+Shift+C 保留 shift 修饰，便于 Kitty 键盘协议区分 Ctrl+C 与 Ctrl+Shift+C
        assertTrue(
            dispatcher.dispatch(
                unicodeKeyEvent(
                    KeyEvent.ACTION_DOWN,
                    KeyEvent.KEYCODE_C,
                    'C'.code,
                    KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON,
                ),
                sink,
            ),
        )
        assertEquals("C" to TerminalModifiers(ctrl = true, shift = true), sink.texts.last())

        // Alt+方向键
        val arrows = listOf(
            KeyEvent.KEYCODE_DPAD_UP to TerminalKey.UP,
            KeyEvent.KEYCODE_DPAD_DOWN to TerminalKey.DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT to TerminalKey.LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT to TerminalKey.RIGHT,
        )
        for ((keyCode, expected) in arrows) {
            assertTrue(dispatcher.dispatch(keyEvent(KeyEvent.ACTION_DOWN, keyCode, KeyEvent.META_ALT_ON), sink))
            assertEquals(expected to TerminalModifiers(alt = true), sink.keys.last())
        }

        // 未识别系统键不消费。
        assertFalse(dispatcher.dispatch(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP, 0), sink))
    }

    @Test
    @Suppress("DEPRECATION")
    fun actionMultipleDeliversComplexStringsAndRepeatedKeys() {
        val dispatcher = ConsoleKeyDispatcher()
        val sink = RecordingSink()

        val textEvent = KeyEvent(0L, "中文终端", KeyCharacterMap.VIRTUAL_KEYBOARD, 0)
        assertTrue(dispatcher.dispatch(textEvent, sink))
        assertEquals(listOf("中文终端" to TerminalModifiers.NONE), sink.texts)

        val repeatedUp = KeyEvent(0L, 0L, KeyEvent.ACTION_MULTIPLE, KeyEvent.KEYCODE_DPAD_UP, 3, KeyEvent.META_ALT_ON)
        assertTrue(dispatcher.dispatch(repeatedUp, sink))
        assertEquals(
            List(3) { TerminalKey.UP to TerminalModifiers(alt = true) },
            sink.keys,
        )
    }

    @Test
    fun combiningAccentDeadKeyComposesFallsBackAndCancelsCleanly() {
        val dispatcher = ConsoleKeyDispatcher()
        val sink = RecordingSink()

        // 死键 ` + e -> è
        val graveDeadDown = unicodeKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_GRAVE, KeyCharacterMap.COMBINING_ACCENT or '`'.code)
        val graveDeadUp = unicodeKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_GRAVE, KeyCharacterMap.COMBINING_ACCENT or '`'.code)
        assertTrue(dispatcher.dispatch(graveDeadDown, sink))
        assertTrue(dispatcher.dispatch(graveDeadUp, sink))
        assertTrue(sink.texts.isEmpty())

        assertTrue(dispatcher.dispatch(unicodeKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_E, 'e'.code), sink))
        assertEquals(listOf("è" to TerminalModifiers.NONE), sink.texts)

        // 无法组合时回退输出两个字符：` + x -> "`x"
        assertTrue(dispatcher.dispatch(graveDeadDown, sink))
        assertTrue(dispatcher.dispatch(unicodeKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_X, 'x'.code), sink))
        assertEquals("`x" to TerminalModifiers.NONE, sink.texts.last())

        // 待组合状态按未修饰退格仅取消重音，不向终端发退格。
        assertTrue(dispatcher.dispatch(graveDeadDown, sink))
        assertTrue(dispatcher.dispatch(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL, 0), sink))
        assertTrue(sink.keys.isEmpty())
        assertTrue(dispatcher.dispatch(unicodeKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_E, 'e'.code), sink))
        assertEquals("e" to TerminalModifiers.NONE, sink.texts.last())

        // 连续两个不同死键：先吐出前一个重音占位符，再等待与后续字母组合。
        val circumflexDeadDown = unicodeKeyEvent(
            KeyEvent.ACTION_DOWN,
            KeyEvent.KEYCODE_6,
            KeyCharacterMap.COMBINING_ACCENT or '^'.code,
        )
        assertTrue(dispatcher.dispatch(graveDeadDown, sink))
        assertTrue(dispatcher.dispatch(circumflexDeadDown, sink))
        assertEquals("`" to TerminalModifiers.NONE, sink.texts.last())
        // 单独按 Shift 修饰键不打断待组合重音，随后的大写 E 组合为 Ê。
        assertFalse(dispatcher.dispatch(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.META_SHIFT_ON), sink))
        assertTrue(dispatcher.dispatch(unicodeKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_E, 'E'.code, KeyEvent.META_SHIFT_ON), sink))
        assertEquals("Ê" to TerminalModifiers.NONE, sink.texts.last())

        // 待组合状态按 Ctrl+C 直接发送控制组合键而不拼接重音。
        assertTrue(dispatcher.dispatch(graveDeadDown, sink))
        assertTrue(dispatcher.dispatch(unicodeKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_C, 'c'.code, KeyEvent.META_CTRL_ON), sink))
        assertEquals("c" to TerminalModifiers(ctrl = true), sink.texts.last())
    }

    @Test
    fun editorInfoAndPerformEditorActionFlushPendingText() {
        val info = EditorInfo()
        configureEditorInfo(info)
        assertEquals(0, info.initialSelStart)
        assertEquals(0, info.initialSelEnd)
        assertEquals("", info.getInitialTextBeforeCursor(16, 0)?.toString())

        val (ic, sink) = newConnection()
        ic.setComposingText("ls", 1)
        assertTrue(ic.performEditorAction(EditorInfo.IME_ACTION_DONE))
        assertEquals(listOf("ls" to TerminalModifiers.NONE), sink.texts)
        assertEquals(listOf(TerminalKey.ENTER to TerminalModifiers.NONE), sink.keys)
        assertEquals(0, ic.getCursorCapsMode(0xFFFF))
    }

    private fun keyEvent(action: Int, keyCode: Int, metaState: Int): KeyEvent =
        KeyEvent(0L, 0L, action, keyCode, 0, metaState)

    private fun unicodeKeyEvent(action: Int, keyCode: Int, unicode: Int, metaState: Int = 0): KeyEvent =
        object : KeyEvent(0L, 0L, action, keyCode, 0, metaState) {
            override fun getUnicodeChar(metaState: Int): Int = unicode
        }
}
