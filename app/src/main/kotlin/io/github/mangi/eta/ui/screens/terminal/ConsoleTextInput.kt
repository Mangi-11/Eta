package io.github.mangi.eta.ui.screens.terminal

import android.text.Editable
import android.text.InputType
import android.text.Selection
import android.view.KeyCharacterMap
import android.view.KeyEvent as AndroidKeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.CorrectionInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.view.inputmethod.TextAttribute
import androidx.compose.runtime.Stable
import kotlin.math.abs
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusRequesterModifierNode
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.focus.requestFocus
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyInputModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.PlatformTextInputModifierNode
import androidx.compose.ui.platform.establishTextInputSession
import io.github.mangi.eta.agent.terminal.TerminalKey
import io.github.mangi.eta.agent.terminal.TerminalModifiers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/** 控制台输入的去向：已上屏文本、功能键与输入法组字预览分开回调。 */
internal interface ConsoleInputSink {
    fun onText(text: String, modifiers: TerminalModifiers)
    fun onKey(key: TerminalKey, modifiers: TerminalModifiers)
    fun onComposingChange(text: String)
    /** 键条上的 Ctrl/Alt 处于激活态时为 true，用于绕过输入法英文组字直发快捷键。 */
    fun hasActiveModifiers(): Boolean = false
}

/** 由界面持有，向已挂载的输入节点请求显示或收起软键盘，并在键条操作前同步输入法组字态。 */
@Stable
internal class ConsoleKeyboardController {
    internal var node: ConsoleTextInputNode? = null

    fun show() {
        node?.requestKeyboard(show = true)
    }

    fun hide() {
        node?.requestKeyboard(show = false)
    }

    /** 键条发送功能键或符号前提交正在组字的文本并重置输入法候选栏；无组字时为零开销空操作。 */
    fun commitComposing() {
        node?.commitComposing()
    }
}

/**
 * 让所在区域成为终端输入目标：获得焦点后直接与输入法建立连接，而不是借助隐藏输入框。
 * 输入框的文本模型会吞掉退格、把组字中的拼音当作输入，也收不到方向键；
 * 这里只把已确认的文本和按键转交 [sink]，编辑器始终保持为空。
 */
internal fun Modifier.consoleTextInput(
    sink: ConsoleInputSink,
    controller: ConsoleKeyboardController,
): Modifier = this then ConsoleTextInputElement(sink, controller) then Modifier.focusTarget()

private data class ConsoleTextInputElement(
    val sink: ConsoleInputSink,
    val controller: ConsoleKeyboardController,
) : ModifierNodeElement<ConsoleTextInputNode>() {
    override fun create() = ConsoleTextInputNode(sink, controller)

    override fun update(node: ConsoleTextInputNode) {
        node.update(sink, controller)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "consoleTextInput"
    }
}

internal class ConsoleTextInputNode(
    private var sink: ConsoleInputSink,
    private var controller: ConsoleKeyboardController,
) : Modifier.Node(),
    PlatformTextInputModifierNode,
    FocusRequesterModifierNode,
    FocusEventModifierNode,
    KeyInputModifierNode {

    private var session: Job? = null
    private var activeConnection: ConsoleInputConnection? = null
    private val keyDispatcher = ConsoleKeyDispatcher()

    /** 只保留最近一次显隐请求；会话尚未建立时留待建立后执行。 */
    private val keyboardRequests = Channel<Boolean>(Channel.CONFLATED)

    fun update(sink: ConsoleInputSink, controller: ConsoleKeyboardController) {
        this.sink = sink
        if (this.controller !== controller) {
            if (this.controller.node === this) this.controller.node = null
            this.controller = controller
            controller.node = this
        }
    }

    override fun onAttach() {
        controller.node = this
    }

    override fun onDetach() {
        if (controller.node === this) controller.node = null
        activeConnection = null
        keyDispatcher.reset()
        session = null
    }

    fun requestKeyboard(show: Boolean) {
        keyboardRequests.trySend(show)
        if (show) requestFocus()
    }

    fun commitComposing() {
        activeConnection?.commitPendingComposingAndResetIme()
    }

    override fun onFocusEvent(focusState: FocusState) {
        if (focusState.isFocused == (session != null)) return
        session?.cancel()
        if (!focusState.isFocused) {
            activeConnection = null
            keyDispatcher.reset()
        }
        session = if (focusState.isFocused) startSession() else null
    }

    private fun startSession(): Job = coroutineScope.launch {
        establishTextInputSession {
            val inputMethodManager = view.context.getSystemService(InputMethodManager::class.java)
            launch {
                for (show in keyboardRequests) {
                    if (show) {
                        inputMethodManager.showSoftInput(view, 0)
                    } else {
                        inputMethodManager.hideSoftInputFromWindow(view.windowToken, 0)
                    }
                }
            }
            startInputMethod { outAttributes ->
                configureEditorInfo(outAttributes)
                ConsoleInputConnection(
                    view = view,
                    sink = { sink },
                    keyDispatcher = keyDispatcher,
                    onUpdateSelection = { selStart, selEnd, compStart, compEnd ->
                        inputMethodManager?.updateSelection(view, selStart, selEnd, compStart, compEnd)
                    },
                    onUpdateExtractedText = { token, extracted ->
                        inputMethodManager?.updateExtractedText(view, token, extracted)
                    },
                    onRestartInput = {
                        inputMethodManager?.restartInput(view)
                    },
                    onClose = { connection ->
                        if (activeConnection === connection) activeConnection = null
                    },
                ).also { activeConnection = it }
            }
        }
    }

    // 硬件键盘的按键经视图分发到焦点节点；软键盘按键走 InputConnection.sendKeyEvent。
    override fun onKeyEvent(event: KeyEvent): Boolean {
        val native = event.nativeKeyEvent
        return activeConnection?.handleKeyEvent(native)
            ?: keyDispatcher.dispatch(native, sink)
    }

    override fun onPreKeyEvent(event: KeyEvent): Boolean = false
}

/**
 * 普通文本类型而非密码类型：密码类型会让多数中文输入法切到英文；
 * 关闭联想与个性化学习，避免自动纠错改写命令，也不让输入法记住终端里敲过的内容。
 * 多行且不带编辑器动作，回车键表现为换行键并由连接转换为终端回车。
 */
internal fun configureEditorInfo(outAttributes: EditorInfo) {
    outAttributes.inputType = InputType.TYPE_CLASS_TEXT or
        InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
        InputType.TYPE_TEXT_FLAG_MULTI_LINE
    outAttributes.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or
        EditorInfo.IME_FLAG_NO_EXTRACT_UI or
        EditorInfo.IME_FLAG_NO_ENTER_ACTION or
        EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
    outAttributes.initialSelStart = 0
    outAttributes.initialSelEnd = 0
    outAttributes.setInitialSurroundingText("")
}

/**
 * 编辑器只承载组字区：组字期间内容留在可编辑缓冲里供输入法改写，
 * 上屏后立即发送并清空。缓冲为空或删除超出组字区时，剩余部分按退格/删除键转发。
 */
internal class ConsoleInputConnection(
    view: View,
    private val sink: () -> ConsoleInputSink,
    private val keyDispatcher: ConsoleKeyDispatcher = ConsoleKeyDispatcher(),
    private val onUpdateSelection: (selStart: Int, selEnd: Int, compStart: Int, compEnd: Int) -> Unit = { _, _, _, _ -> },
    private val onUpdateExtractedText: (token: Int, text: ExtractedText) -> Unit = { _, _ -> },
    private val onRestartInput: () -> Unit = {},
    private val onClose: (ConsoleInputConnection) -> Unit = {},
) : BaseInputConnection(view, true) {

    private var batchDepth = 0
    private var composingDirty = false
    private var selectionDirty = false
    private var finishComposingPending = false
    private var extractedTextToken = -1
    private var extractedTextWithStyles = false
    private var shortcutSuppressedReplay: String? = null

    override fun beginBatchEdit(): Boolean {
        batchDepth += 1
        return true
    }

    override fun endBatchEdit(): Boolean {
        if (batchDepth > 0) batchDepth -= 1
        if (batchDepth == 0) {
            if (finishComposingPending) {
                finishComposingPending = false
                finishComposingText()
            }
            flushPendingUpdates()
        }
        return batchDepth > 0
    }

    override fun closeConnection() {
        batchDepth = 0
        finishComposingPending = false
        extractedTextToken = -1
        shortcutSuppressedReplay = null
        super.closeConnection()
        onClose(this)
    }

    /** 键条发送功能键或符号前提交未上屏组字并通知输入法清零候选态；无组字时直接跳过。 */
    internal fun commitPendingComposingAndResetIme() {
        val content = editable ?: return
        if (content.isEmpty()) return
        finishComposingPending = false
        finishComposingText()
        onRestartInput()
    }

    override fun getExtractedText(request: ExtractedTextRequest?, flags: Int): ExtractedText? {
        val content = editable ?: return null
        if (request != null && (flags and InputConnection.GET_EXTRACTED_TEXT_MONITOR) != 0) {
            extractedTextToken = request.token
            extractedTextWithStyles = (flags and InputConnection.GET_TEXT_WITH_STYLES) != 0
        }
        return buildExtractedText(content, (flags and InputConnection.GET_TEXT_WITH_STYLES) != 0)
    }

    private fun buildExtractedText(content: Editable, withStyles: Boolean): ExtractedText {
        val (selStart, selEnd) = normalizedSelection(content)
        return ExtractedText().apply {
            text = if (withStyles) content.subSequence(0, content.length) else content.toString()
            startOffset = 0
            partialStartOffset = -1
            partialEndOffset = -1
            selectionStart = selStart
            selectionEnd = selEnd
            flags = 0
        }
    }

    override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
        val safeText = text?.toString() ?: ""
        if (shortcutSuppressedReplay != null) {
            val replay = shortcutSuppressedReplay
            shortcutSuppressedReplay = null
            if (safeText == replay && editable.isNullOrEmpty()) {
                return true
            }
        }
        finishComposingPending = false
        return commitEdit { content ->
            val safeCursor = clampCursorPosition(newCursorPosition, content.length)
            super.commitText(safeText, safeCursor)
        }
    }

    /**
     * 适配 Android 14+ 语音上屏、滑行输入与纠错改词的直接替换回调。
     * 父类默认实现只改写内部缓冲而不触发上屏，这里按边界裁剪后替换并立即提交到终端。
     */
    override fun replaceText(
        start: Int,
        end: Int,
        text: CharSequence,
        newCursorPosition: Int,
        textAttribute: TextAttribute?,
    ): Boolean {
        shortcutSuppressedReplay = null
        finishComposingPending = false
        return commitEdit { content ->
            removeComposingSpans(content)
            val len = content.length
            val clampedStart = start.coerceIn(0, len)
            val clampedEnd = end.coerceIn(0, len)
            content.replace(minOf(clampedStart, clampedEnd), maxOf(clampedStart, clampedEnd), text)
        }
    }

    override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
        val content = editable ?: return false
        keyDispatcher.reset()
        finishComposingPending = false
        val safeText = text ?: ""
        val textStr = safeText.toString()
        if (shortcutSuppressedReplay != null) {
            val replay = shortcutSuppressedReplay
            shortcutSuppressedReplay = null
            if (textStr == replay && content.isEmpty()) {
                return true
            }
        }
        // 键条 Ctrl/Alt 激活时，直接把输入法发来的首字符按快捷键提交并重置输入法，
        // 避免带英文组字的输入法把 Ctrl+C 吞成蓝色下划线预编辑文本。
        if (sink().hasActiveModifiers() && content.isEmpty() && textStr.isNotEmpty()) {
            shortcutSuppressedReplay = textStr
            commitEdit { buffer -> buffer.append(textStr) }
            onRestartInput()
            return true
        }
        val safeCursor = clampCursorPosition(newCursorPosition, content.length)
        super.setComposingText(safeText, safeCursor)
        if (content.isEmpty()) {
            removeComposingSpans(content)
            Selection.setSelection(content, 0)
        }
        markStateChanged()
        return true
    }

    override fun setComposingRegion(start: Int, end: Int): Boolean {
        val content = editable ?: return false
        val len = content.length
        if (start == end) {
            // 输入法显式清除组字区间；批处理中暂留既有 span，若同批紧跟 setComposingText 可原地替换，
            // 若直到 endBatchEdit 仍未重启组字则再提交，避免误拼接或提前重复上屏。
            if (batchDepth > 0) {
                finishComposingPending = true
                markStateChanged()
                return true
            }
            return finishComposingText()
        }
        finishComposingPending = false
        val clampedStart = start.coerceIn(0, len)
        val clampedEnd = end.coerceIn(0, len)
        val a = minOf(clampedStart, clampedEnd)
        val b = maxOf(clampedStart, clampedEnd)
        if (a == b) {
            // 非空区间因输入法持有陈旧偏移而被裁空：按区间长度对齐缓冲末尾，绝不误触发 finishComposingText 重复上屏。
            if (len > 0) {
                val spanLen = abs(end - start).coerceIn(1, len)
                super.setComposingRegion(len - spanLen, len)
            }
            markStateChanged()
            return true
        }
        super.setComposingRegion(a, b)
        markStateChanged()
        return true
    }

    override fun setSelection(start: Int, end: Int): Boolean {
        val content = editable ?: return false
        val len = content.length
        if (start < 0 || end < 0 || start > len || end > len) {
            selectionDirty = true
            if (batchDepth == 0) flushPendingUpdates()
            return true
        }
        Selection.setSelection(content, start, end)
        selectionDirty = true
        if (batchDepth == 0) flushPendingUpdates()
        return true
    }

    override fun finishComposingText(): Boolean {
        finishComposingPending = false
        return commitEdit {}
    }

    // 纠错回调只用于高亮提示，实际文本替换由输入法随后通过 commitText/replaceText 发出，不重复上屏。
    override fun commitCorrection(correctionInfo: CorrectionInfo?): Boolean = true

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean =
        deleteSurrounding(beforeLength, afterLength, inCodePoints = false)

    override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean =
        deleteSurrounding(beforeLength, afterLength, inCodePoints = true)

    private fun deleteSurrounding(beforeLength: Int, afterLength: Int, inCodePoints: Boolean): Boolean {
        val before = beforeLength.coerceAtLeast(0)
        val after = afterLength.coerceAtLeast(0)
        if (before == 0 && after == 0) return true

        val content = editable
        if (content.isNullOrEmpty()) {
            forwardDeletes(before, after)
            return true
        }

        val (selStart, selEnd) = normalizedSelection(content)
        val deleteStart: Int
        val deletedBeforeCount: Int
        val deleteEnd: Int
        val deletedAfterCount: Int
        if (inCodePoints) {
            val backward = scanCodePointsBackward(content, selStart, before) ?: return true
            val forward = scanCodePointsForward(content, selEnd, after) ?: return true
            deleteStart = backward.first
            deletedBeforeCount = backward.second
            deleteEnd = forward.first
            deletedAfterCount = forward.second
        } else {
            deletedBeforeCount = minOf(before, selStart)
            deleteStart = selStart - deletedBeforeCount
            deletedAfterCount = minOf(after, content.length - selEnd)
            deleteEnd = selEnd + deletedAfterCount
        }

        val removedBeforeChars = selStart - deleteStart
        val removedAfterChars = deleteEnd - selEnd
        if (removedBeforeChars > 0) {
            content.delete(deleteStart, selStart)
        }
        if (removedAfterChars > 0) {
            content.delete(selEnd - removedBeforeChars, deleteEnd - removedBeforeChars)
        }
        if (removedBeforeChars > 0 || removedAfterChars > 0) {
            if (content.isEmpty()) {
                removeComposingSpans(content)
                Selection.setSelection(content, 0)
            }
            markStateChanged()
        }
        forwardDeletes(before - deletedBeforeCount, after - deletedAfterCount)
        return true
    }

    override fun sendKeyEvent(event: AndroidKeyEvent): Boolean {
        handleKeyEvent(event)
        return true
    }

    override fun performEditorAction(actionCode: Int): Boolean {
        if (!editable.isNullOrEmpty()) finishComposingText()
        sink().onKey(TerminalKey.ENTER, TerminalModifiers.NONE)
        return true
    }

    // 不让输入法依据空缓冲推断句首而自动大写。
    override fun getCursorCapsMode(reqModes: Int): Int = 0

    internal fun handleKeyEvent(event: AndroidKeyEvent): Boolean {
        if (handleComposingKeyEvent(event)) return true
        return keyDispatcher.dispatch(event, sink())
    }

    /** 组字区非空时先消费未修饰的退格/前向删除，避免越过组字区误删终端已有输入。 */
    private fun handleComposingKeyEvent(event: AndroidKeyEvent): Boolean {
        if (editable.isNullOrEmpty()) return false
        val hasCtrlOrAlt = (event.metaState and MODIFIER_META_MASK) != 0
        if (hasCtrlOrAlt) return false

        return when (event.keyCode) {
            AndroidKeyEvent.KEYCODE_DEL -> consumeComposingDelete(event, before = true)
            AndroidKeyEvent.KEYCODE_FORWARD_DEL -> consumeComposingDelete(event, before = false)
            AndroidKeyEvent.KEYCODE_ENTER,
            AndroidKeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (event.action == AndroidKeyEvent.ACTION_DOWN || isActionMultiple(event)) {
                    finishComposingText()
                }
                false
            }
            else -> false
        }
    }

    private fun consumeComposingDelete(event: AndroidKeyEvent, before: Boolean): Boolean {
        return when {
            event.action == AndroidKeyEvent.ACTION_DOWN -> {
                deleteSingleUnitInComposing(before)
                true
            }
            event.action == AndroidKeyEvent.ACTION_UP -> true
            isActionMultiple(event) -> {
                repeat(event.repeatCount.coerceAtLeast(1)) { deleteSingleUnitInComposing(before) }
                true
            }
            else -> false
        }
    }

    private fun deleteSingleUnitInComposing(before: Boolean) {
        val content = editable
        if (content.isNullOrEmpty()) {
            forwardDeletes(if (before) 1 else 0, if (before) 0 else 1)
            return
        }
        val (selStart, selEnd) = normalizedSelection(content)
        val valid = if (before) {
            scanCodePointsBackward(content, selStart, 1) != null
        } else {
            scanCodePointsForward(content, selEnd, 1) != null
        }
        if (valid) {
            deleteSurrounding(if (before) 1 else 0, if (before) 0 else 1, inCodePoints = true)
        } else {
            // 组字区意外残留孤立代理字符时回退按码元删除，避免退格键卡死。
            deleteSurrounding(if (before) 1 else 0, if (before) 0 else 1, inCodePoints = false)
        }
    }

    private inline fun commitEdit(edit: (Editable) -> Unit): Boolean {
        val content = editable ?: return false
        keyDispatcher.reset()
        val committed = editAndCollectCommit(content) { edit(content) }
        markStateChanged()
        if (committed.isNotEmpty()) sink().onText(committed, TerminalModifiers.NONE)
        return true
    }

    private inline fun editAndCollectCommit(content: Editable, edit: () -> Unit): String {
        batchDepth += 1
        return try {
            edit()
            content.toString().also { clearBuffer(content) }
        } finally {
            batchDepth -= 1
        }
    }

    private fun clearBuffer(content: Editable) {
        removeComposingSpans(content)
        if (content.isNotEmpty()) content.clear()
        Selection.setSelection(content, 0)
    }

    private fun markStateChanged() {
        composingDirty = true
        selectionDirty = true
        if (batchDepth == 0) flushPendingUpdates()
    }

    private fun flushPendingUpdates() {
        if (composingDirty) {
            composingDirty = false
            sink().onComposingChange(editable?.toString().orEmpty())
        }
        if (selectionDirty) {
            selectionDirty = false
            val content = editable ?: return
            val (selStart, selEnd) = normalizedSelection(content)
            val compStart = getComposingSpanStart(content)
            val compEnd = getComposingSpanEnd(content)
            onUpdateSelection(selStart, selEnd, compStart, compEnd)
            val token = extractedTextToken
            if (token != -1) {
                onUpdateExtractedText(token, buildExtractedText(content, extractedTextWithStyles))
            }
        }
    }

    private fun forwardDeletes(before: Int, after: Int) {
        repeat(before) { sink().onKey(TerminalKey.BACKSPACE, TerminalModifiers.NONE) }
        repeat(after) { sink().onKey(TerminalKey.DELETE, TerminalModifiers.NONE) }
    }

    private fun normalizedSelection(content: Editable): Pair<Int, Int> {
        val len = content.length
        var start = Selection.getSelectionStart(content)
        var end = Selection.getSelectionEnd(content)
        if (start < 0 || end < 0) {
            start = len
            end = len
        } else {
            start = start.coerceIn(0, len)
            end = end.coerceIn(0, len)
            if (start > end) {
                val tmp = start
                start = end
                end = tmp
            }
        }
        return start to end
    }

    private fun clampCursorPosition(newCursorPosition: Int, contentLength: Int): Int {
        val bound = contentLength.coerceAtMost(Int.MAX_VALUE / 2) + 1
        return newCursorPosition.coerceIn(-bound, bound)
    }
}

/**
 * 硬件与软键盘按键分发器：维护死键组合重音状态，统一处理 ACTION_DOWN/UP/MULTIPLE 与修饰组合键。
 * 只在按下或批量事件时发送，抬起事件对已识别的按键同样消费，避免触发焦点移动。
 */
internal class ConsoleKeyDispatcher {
    private var pendingAccent = 0

    fun reset() {
        pendingAccent = 0
    }

    fun dispatch(event: AndroidKeyEvent, sink: ConsoleInputSink): Boolean {
        val modifiers = extractModifiers(event.metaState)
        if (isActionMultiple(event)) {
            return dispatchMultiple(event, modifiers, sink)
        }
        val key = TERMINAL_KEYS[event.keyCode]
        if (key != null) {
            if (event.action == AndroidKeyEvent.ACTION_DOWN) {
                dispatchTerminalKey(key, modifiers, sink)
            }
            return true
        }
        return dispatchCharacter(
            unicode = resolveUnicodeChar(event),
            modifiers = modifiers,
            emit = event.action == AndroidKeyEvent.ACTION_DOWN,
            count = 1,
            sink = sink,
        )
    }

    @Suppress("DEPRECATION")
    private fun dispatchMultiple(
        event: AndroidKeyEvent,
        modifiers: TerminalModifiers,
        sink: ConsoleInputSink,
    ): Boolean {
        if (event.keyCode == AndroidKeyEvent.KEYCODE_UNKNOWN) {
            val chars = event.characters
            if (chars.isNullOrEmpty()) return false
            emitMultipleText(chars, modifiers, sink)
            return true
        }
        val count = event.repeatCount.coerceAtLeast(1)
        val key = TERMINAL_KEYS[event.keyCode]
        if (key != null) {
            repeat(count) { dispatchTerminalKey(key, modifiers, sink) }
            return true
        }
        return dispatchCharacter(
            unicode = resolveUnicodeChar(event),
            modifiers = modifiers,
            emit = true,
            count = count,
            sink = sink,
        )
    }

    private fun dispatchCharacter(
        unicode: Int,
        modifiers: TerminalModifiers,
        emit: Boolean,
        count: Int,
        sink: ConsoleInputSink,
    ): Boolean {
        if (unicode == 0) return false
        if ((unicode and KeyCharacterMap.COMBINING_ACCENT) != 0) {
            if (emit) {
                val accent = unicode and KeyCharacterMap.COMBINING_ACCENT_MASK
                repeat(count) { handleCombiningAccent(accent, sink) }
            }
            return true
        }
        if (!Character.isValidCodePoint(unicode)) return false
        if (emit) {
            repeat(count) { emitUnicode(unicode, modifiers, sink) }
        }
        return true
    }

    private fun dispatchTerminalKey(
        key: TerminalKey,
        modifiers: TerminalModifiers,
        sink: ConsoleInputSink,
    ) {
        if (key == TerminalKey.BACKSPACE && pendingAccent != 0 && modifiers.isEmpty) {
            pendingAccent = 0
            return
        }
        pendingAccent = 0
        sink.onKey(key, modifiers)
    }

    private fun handleCombiningAccent(accent: Int, sink: ConsoleInputSink) {
        if (accent == 0) return
        val previous = pendingAccent
        if (previous == 0) {
            pendingAccent = accent
            return
        }
        val combined = KeyCharacterMap.getDeadChar(previous, accent)
        if (combined > 0) {
            pendingAccent = 0
            sink.onText(codePointToString(combined), TerminalModifiers.NONE)
        } else {
            pendingAccent = accent
            sink.onText(codePointToString(deadKeyFallback(previous)), TerminalModifiers.NONE)
        }
    }

    private fun emitUnicode(unicode: Int, modifiers: TerminalModifiers, sink: ConsoleInputSink) {
        // 无 Ctrl/Alt 时 Shift 已体现在字符本身（大写、符号）；带 Ctrl/Alt 时保留 Shift 以支持 Kitty 键盘协议区分 Ctrl+Shift+字母。
        val textModifiers = modifiers.copy(shift = (modifiers.ctrl || modifiers.alt) && modifiers.shift)
        val accent = pendingAccent
        if (accent != 0) {
            pendingAccent = 0
            if (!textModifiers.ctrl && !textModifiers.alt) {
                val combined = KeyCharacterMap.getDeadChar(accent, unicode)
                val output = if (combined > 0) {
                    codePointToString(combined)
                } else {
                    codePointToString(deadKeyFallback(accent)) + codePointToString(unicode)
                }
                sink.onText(output, TerminalModifiers.NONE)
                return
            }
        }
        sink.onText(codePointToString(unicode), textModifiers)
    }

    private fun emitMultipleText(text: String, modifiers: TerminalModifiers, sink: ConsoleInputSink) {
        if (text.codePointCount(0, text.length) == 1) {
            emitUnicode(text.codePointAt(0), modifiers, sink)
            return
        }
        val textModifiers = modifiers.copy(shift = false)
        val accent = pendingAccent
        pendingAccent = 0
        val output = if (accent != 0 && !textModifiers.ctrl && !textModifiers.alt) {
            codePointToString(deadKeyFallback(accent)) + text
        } else {
            text
        }
        sink.onText(output, textModifiers)
    }

    private fun deadKeyFallback(accent: Int): Int =
        KeyCharacterMap.getDeadChar(accent, ' '.code).takeIf { it > 0 } ?: accent

    private fun codePointToString(codePoint: Int): String = String(Character.toChars(codePoint))

    private fun resolveUnicodeChar(event: AndroidKeyEvent): Int {
        // 去掉 Ctrl/Alt 取得基础字符，再由编码器施加修饰，与软键盘修饰键走同一条编码路径。
        val unicode = event.getUnicodeChar(event.metaState and MODIFIER_META_MASK.inv())
        if (unicode != 0) return unicode
        return if (event.keyCode == AndroidKeyEvent.KEYCODE_SPACE) ' '.code else 0
    }

    private fun extractModifiers(metaState: Int): TerminalModifiers = TerminalModifiers(
        ctrl = (metaState and AndroidKeyEvent.META_CTRL_MASK) != 0,
        alt = (metaState and AndroidKeyEvent.META_ALT_MASK) != 0,
        shift = (metaState and AndroidKeyEvent.META_SHIFT_MASK) != 0,
    )
}

/**
 * 从 [from] 向左扫描最多 [maxCodePoints] 个 Unicode 码点。
 * 返回 `(startIndex, countedCodePoints)`；范围内遇到孤立代理字符返回 `null`。
 */
internal fun scanCodePointsBackward(text: CharSequence, from: Int, maxCodePoints: Int): Pair<Int, Int>? {
    if (from < 0 || from > text.length || maxCodePoints < 0) return null
    var index = from
    var counted = 0
    while (counted < maxCodePoints && index > 0) {
        val ch = text[--index]
        if (Character.isLowSurrogate(ch)) {
            if (index == 0 || !Character.isHighSurrogate(text[index - 1])) return null
            index -= 1
        } else if (Character.isHighSurrogate(ch)) {
            return null
        }
        counted += 1
    }
    return index to counted
}

/**
 * 从 [from] 向右扫描最多 [maxCodePoints] 个 Unicode 码点。
 * 返回 `(endIndex, countedCodePoints)`；范围内遇到孤立代理字符返回 `null`。
 */
internal fun scanCodePointsForward(text: CharSequence, from: Int, maxCodePoints: Int): Pair<Int, Int>? {
    if (from < 0 || from > text.length || maxCodePoints < 0) return null
    var index = from
    var counted = 0
    val len = text.length
    while (counted < maxCodePoints && index < len) {
        val ch = text[index++]
        if (Character.isHighSurrogate(ch)) {
            if (index >= len || !Character.isLowSurrogate(text[index])) return null
            index += 1
        } else if (Character.isLowSurrogate(ch)) {
            return null
        }
        counted += 1
    }
    return index to counted
}

@Suppress("DEPRECATION")
private fun isActionMultiple(event: AndroidKeyEvent): Boolean =
    event.action == AndroidKeyEvent.ACTION_MULTIPLE

private const val MODIFIER_META_MASK = AndroidKeyEvent.META_CTRL_MASK or AndroidKeyEvent.META_ALT_MASK

private val TERMINAL_KEYS: Map<Int, TerminalKey> = mapOf(
    AndroidKeyEvent.KEYCODE_ENTER to TerminalKey.ENTER,
    AndroidKeyEvent.KEYCODE_NUMPAD_ENTER to TerminalKey.ENTER,
    AndroidKeyEvent.KEYCODE_TAB to TerminalKey.TAB,
    AndroidKeyEvent.KEYCODE_DEL to TerminalKey.BACKSPACE,
    AndroidKeyEvent.KEYCODE_FORWARD_DEL to TerminalKey.DELETE,
    AndroidKeyEvent.KEYCODE_ESCAPE to TerminalKey.ESCAPE,
    AndroidKeyEvent.KEYCODE_DPAD_UP to TerminalKey.UP,
    AndroidKeyEvent.KEYCODE_DPAD_DOWN to TerminalKey.DOWN,
    AndroidKeyEvent.KEYCODE_DPAD_LEFT to TerminalKey.LEFT,
    AndroidKeyEvent.KEYCODE_DPAD_RIGHT to TerminalKey.RIGHT,
    AndroidKeyEvent.KEYCODE_MOVE_HOME to TerminalKey.HOME,
    AndroidKeyEvent.KEYCODE_MOVE_END to TerminalKey.END,
    AndroidKeyEvent.KEYCODE_PAGE_UP to TerminalKey.PAGE_UP,
    AndroidKeyEvent.KEYCODE_PAGE_DOWN to TerminalKey.PAGE_DOWN,
    AndroidKeyEvent.KEYCODE_INSERT to TerminalKey.INSERT,
    AndroidKeyEvent.KEYCODE_F1 to TerminalKey.F1,
    AndroidKeyEvent.KEYCODE_F2 to TerminalKey.F2,
    AndroidKeyEvent.KEYCODE_F3 to TerminalKey.F3,
    AndroidKeyEvent.KEYCODE_F4 to TerminalKey.F4,
    AndroidKeyEvent.KEYCODE_F5 to TerminalKey.F5,
    AndroidKeyEvent.KEYCODE_F6 to TerminalKey.F6,
    AndroidKeyEvent.KEYCODE_F7 to TerminalKey.F7,
    AndroidKeyEvent.KEYCODE_F8 to TerminalKey.F8,
    AndroidKeyEvent.KEYCODE_F9 to TerminalKey.F9,
    AndroidKeyEvent.KEYCODE_F10 to TerminalKey.F10,
    AndroidKeyEvent.KEYCODE_F11 to TerminalKey.F11,
    AndroidKeyEvent.KEYCODE_F12 to TerminalKey.F12,
)
