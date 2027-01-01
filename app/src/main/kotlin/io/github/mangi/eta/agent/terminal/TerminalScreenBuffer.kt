package io.github.mangi.eta.agent.terminal

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.util.Base64

/**
 * 控制台屏幕缓冲区：把 PTY 字节流解析成行列网格 + 滚动历史。
 *
 * 只实现 TUI 实际使用的 VT 子集：SGR、光标移动与形态、行/屏擦除、滚动区、插入/删除行与字符、
 * REP、备用屏幕、主屏 Resize 自动重排、DEC 线框字符集、OSC 8 超链接、OSC 52 剪贴板写入，
 * 以及光标键、自动换行、括号粘贴、同步输出与鼠标追踪模式。
 * 参数按 ECMA-48 分为参数字节、中间字节与结束字节，未实现的序列整体丢弃，不会把残余参数当正文显示。
 *
 * PTY 输出可能在任意字节处分块：未完结的 UTF-8 字节、转义序列与 OSC/DCS 字符串跨块续接。
 * 终端查询（DSR/CPR、DA、DECRQM、窗口尺寸、OSC 10/11 默认颜色）的应答由 [drainResponses] 取出，调用方回写 stdin；
 * 不应答的程序会在启动时等待超时，部分 CLI 直接因读不到光标位置而退出。
 */
internal class TerminalScreenBuffer(
    cols: Int,
    rows: Int,
    private val maxScrollback: Int = 500,
) {
    init {
        require(cols > 0 && rows > 0) { "cols/rows 必须为正" }
    }

    /** 鼠标事件回报级别，对应 DECSET ?1000 / ?1002 / ?1003。 */
    enum class MouseTrackingMode {
        NONE,
        NORMAL,
        BUTTON_MOTION,
        ANY_MOTION,
    }

    /** DECSCUSR 光标形态，对应 `CSI Ps SP q`。 */
    enum class CursorStyle {
        BLOCK,
        UNDERLINE,
        BAR,
    }

    var cols: Int = cols
        private set
    var rows: Int = rows
        private set

    data class Cell(
        val text: String = " ",
        val style: SgrStyle = SgrStyle.PLAIN,
        /** 宽字符的第二个占位格。 */
        val continuation: Boolean = false,
        /** OSC 8 显式超链接地址；未处于超链接内时为 null。 */
        val hyperlink: String? = null,
    )

    /**
     * 渲染用的整行快照：创建后不再变化，相等性只比较 id 与 version。
     * 界面不能直接持有 [Line]：原地改写的行对象身份不变，组合层会把它当作未变化而跳过重绘，
     * 程序整屏重画后旧内容仍留在屏幕上；绘制线程读取可变单元格也会与 PTY 线程的写入交错。
     */
    class RenderLine internal constructor(
        val id: Long,
        val version: Long,
        val cells: List<Cell>,
        /** true 表示本行由自动折行延续至下一行，而非显式换行结束。 */
        val wrapped: Boolean = false,
    ) {
        override fun equals(other: Any?): Boolean =
            other is RenderLine && other.id == id && other.version == version

        override fun hashCode(): Int = 31 * id.hashCode() + version.hashCode()
    }

    /** 一行网格；对象身份稳定，向界面发布时转换为 [RenderLine]。 */
    class Line internal constructor(val id: Long, width: Int, wrapped: Boolean = false) {
        internal var cells = Array(width) { Cell() }
        var wrapped: Boolean = wrapped
            internal set(value) {
                if (field != value) {
                    field = value
                    version++
                }
            }
        var version = 0L
            internal set

        internal fun set(index: Int, cell: Cell) {
            cells[index] = cell
            version++
        }

        internal fun fill(cell: Cell) {
            cells.fill(cell)
            wrapped = false
            version++
        }

        internal fun resize(width: Int) {
            if (width == cells.size) return
            val previous = cells
            cells = Array(width) { index -> previous.getOrNull(index) ?: Cell() }
            // 截断点落在宽字符中间时，首格失去占位格，只能清成空白。
            if (width < previous.size && previous[width].continuation) cells[width - 1] = Cell()
            wrapped = false
            version++
        }

        internal fun isBlank(): Boolean = cells.all { (it.text == " " || it.text.isEmpty()) && it.style.bg == null }

        fun snapshot(): List<Cell> = cells.toList()

        private var rendered: RenderLine? = null

        /** 版本未变时复用上一次的快照，每帧只为真正改动过的行复制单元格。 */
        internal fun render(): RenderLine =
            rendered?.takeIf { it.version == version }
                ?: RenderLine(id, version, cells.toList(), wrapped).also { rendered = it }
    }

    private var nextLineId = 0L
    private var screen = Array(rows) { Line(nextLineId++, cols) }
    private val scrollback = ArrayDeque<Line>()

    /** 每次 process 产生变化时递增；渲染层据此拉取新快照。 */
    var version = 0L
        private set

    var cursorRow = 0
        private set
    var cursorCol = 0
        private set
    var cursorVisible = true
        private set
    var cursorStyle: CursorStyle = CursorStyle.BLOCK
        private set

    /** DECCKM：开启后方向键发送 SS3（ESC O A）而不是 CSI（ESC [ A）。 */
    var applicationCursorKeys = false
        private set

    /** 开启后粘贴内容需包裹在 ESC [200~ / ESC [201~ 之间，程序据此区分粘贴与逐键输入。 */
    var bracketedPaste = false
        private set

    /** ?2026：程序声明一帧尚未画完，渲染层应暂缓发布，避免看到半帧画面。 */
    var synchronizedOutput = false
        private set

    /** ?1000 / ?1002 / ?1003 鼠标追踪级别。 */
    var mouseTrackingMode: MouseTrackingMode = MouseTrackingMode.NONE
        private set

    /** ?1006：开启后鼠标事件采用 SGR 扩展坐标编码，突破 X10 的 223 列上限。 */
    var sgrMouseMode = false
        private set

    /** 是否处于备用屏幕（?47 / ?1047 / ?1049）。 */
    var alternateScreenActive = false
        private set

    /** ?1007：备用屏下将滚轮映射为方向键上下。 */
    var alternateScrollMode = false
        private set

    private var autoWrap = true
    private var style = SgrStyle.PLAIN
    private var currentHyperlink: String? = null
    private var scrollTop = 0
    private var scrollBottom = rows - 1
    private var wrapPending = false
    private var g0Graphics = false
    private var g1Graphics = false
    private var shiftOut = false
    private var lastPrinted: String? = null
    private var lastPrintedWidth = 1
    private var saved = SavedCursor()
    private var mainSaved = SavedCursor()
    private var mainScreen: Array<Line>? = null
    private var mainCols = cols
    private var mainRows = rows
    private var mainCursorRow = 0
    private var mainCursorCol = 0
    private var mainWrapPending = false

    private val decoder = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPLACE)
        .onUnmappableCharacter(CodingErrorAction.REPLACE)
    private var undecoded = EMPTY_BYTES

    /** 未完结的转义序列或被拆开的代理对，等待下一块输出补齐。 */
    private var pendingInput = ""

    /** 位于 OSC/DCS/APC/PM/SOS 字符串内，直到 BEL 或 ST 结束；内容不渲染。 */
    private var inControlString = false
    private var controlStringKind = ' '
    private val controlString = StringBuilder()
    private var controlStringOverflow = false

    /**
     * 界面的默认前景/背景色（0xAARRGGBB）。TUI 经 OSC 10/11 查询它判断深浅主题；
     * 不应答时多数程序假定深色背景，浅色主题下会用浅灰、浅黄等难以辨认的配色。
     */
    var defaultForeground: Long = 0xFF000000
    var defaultBackground: Long = 0xFFFFFFFF
    private val responses = StringBuilder()
    private val clipboardWrites = ArrayDeque<String>()

    private data class SavedCursor(
        val row: Int = 0,
        val col: Int = 0,
        val wrapPending: Boolean = false,
        val style: SgrStyle = SgrStyle.PLAIN,
        val g0Graphics: Boolean = false,
        val g1Graphics: Boolean = false,
        val shiftOut: Boolean = false,
    )

    /** 滚动历史 + 当前屏幕；Line 身份跨快照稳定。 */
    fun lines(): List<Line> = scrollback.toList() + screen.toList()

    /** 发布给界面的不可变画面；调用方需与 [process]/[resize] 持同一把锁。 */
    fun renderLines(): List<RenderLine> {
        val out = ArrayList<RenderLine>(scrollback.size + screen.size)
        scrollback.forEach { out += it.render() }
        screen.forEach { out += it.render() }
        return out
    }

    /** 测试与诊断用：当前屏幕的纯文本行（尾随空格裁剪）。 */
    fun dump(): List<String> = screen.map { line ->
        line.cells.joinToString("") { it.text }.trimEnd()
    }

    /** 当前屏幕第 [row] 行（不含滚动历史）。 */
    fun screenLine(row: Int): Line = screen[row]

    /** 取出待回写给程序的查询应答；没有时返回 null。 */
    fun drainResponses(): String? {
        if (responses.isEmpty()) return null
        return responses.toString().also { responses.setLength(0) }
    }

    /** 取出程序通过 OSC 52 请求写入剪贴板的文本列表；没有时返回空列表。 */
    fun drainClipboardWrites(): List<String> {
        if (clipboardWrites.isEmpty()) return emptyList()
        return clipboardWrites.toList().also { clipboardWrites.clear() }
    }

    /** 喂入原始 PTY 字节；被分块截断的 UTF-8 多字节序列保留到下一次续接。 */
    fun feed(bytes: ByteArray, length: Int = bytes.size) {
        val source = if (undecoded.isEmpty()) bytes else undecoded + bytes.copyOfRange(0, length)
        val size = if (undecoded.isEmpty()) length else source.size
        val input = ByteBuffer.wrap(source, 0, size)
        val output = CharBuffer.allocate(size + 1)
        decoder.decode(input, output, false)
        undecoded = if (input.hasRemaining()) source.copyOfRange(input.position(), size) else EMPTY_BYTES
        output.flip()
        if (output.hasRemaining()) process(output.toString())
    }

    fun process(chunk: String) {
        val text = if (pendingInput.isEmpty()) chunk else pendingInput + chunk
        pendingInput = ""
        var i = 0
        while (i < text.length) {
            if (inControlString) {
                i = skipControlString(text, i)
                continue
            }
            val c = text[i]
            when {
                c.code == 0x1B -> {
                    val next = consumeEscape(text, i)
                    if (next == INCOMPLETE) {
                        // 超长仍未结束的序列视为损坏，丢弃而不是无限缓存。
                        pendingInput = text.substring(i).takeIf { it.length <= MAX_PENDING_INPUT }.orEmpty()
                        break
                    }
                    i = next
                }
                c == '\n' || c.code == 0x0B || c.code == 0x0C -> {
                    screen[cursorRow].wrapped = false
                    linefeed()
                    wrapPending = false
                    i++
                }
                c == '\r' -> {
                    cursorCol = 0
                    wrapPending = false
                    i++
                }
                c == '\b' -> {
                    if (cursorCol > 0) cursorCol--
                    wrapPending = false
                    i++
                }
                c == '\t' -> {
                    tabForward(1)
                    i++
                }
                c.code == 0x0E -> {
                    shiftOut = true
                    i++
                }
                c.code == 0x0F -> {
                    shiftOut = false
                    i++
                }
                c.code < 0x20 || c.code in 0x7F..0x9F -> i++
                c.isHighSurrogate() && i + 1 >= text.length -> {
                    pendingInput = c.toString()
                    break
                }
                else -> {
                    val cp = if (c.isHighSurrogate() && text[i + 1].isLowSurrogate()) {
                        Character.toCodePoint(c, text[i + 1])
                    } else {
                        c.code
                    }
                    printCodePoint(cp)
                    i += Character.charCount(cp)
                }
            }
        }
        version++
    }

    /**
     * 调整网格尺寸。
     * 主屏在列宽变化时按软换行标记重新拼接逻辑行并按新列宽重排（保留样式、超链接、宽字符与光标映射）；
     * 备用屏原地调整尺寸不做重排，主屏备份保持原尺寸，退出备用屏后再按当前列宽重排。
     * 行数缩小时优先丢弃光标下方的空行，不够再把顶部行推入滚动历史；放大时从滚动历史取回。
     */
    fun resize(newCols: Int, newRows: Int) {
        require(newCols > 0 && newRows > 0) { "cols/rows 必须为正" }
        if (newCols == cols && newRows == rows) return
        if (alternateScreenActive) {
            val (lines, row) = resizeScreenInPlace(screen, cursorRow, newCols, newRows, retainHistory = false)
            screen = lines
            cursorRow = row
            cols = newCols
            rows = newRows
            cursorCol = cursorCol.coerceAtMost(cols - 1)
            saved = saved.copy(row = saved.row.coerceAtMost(rows - 1), col = saved.col.coerceAtMost(cols - 1))
            wrapPending = false
        } else if (newCols == cols) {
            val (lines, row) = resizeScreenInPlace(screen, cursorRow, newCols, newRows, retainHistory = true)
            screen = lines
            cursorRow = row
            rows = newRows
            saved = saved.copy(row = saved.row.coerceAtMost(rows - 1), col = saved.col.coerceAtMost(cols - 1))
        } else {
            reflowMainScreen(newCols, newRows)
        }
        scrollTop = 0
        scrollBottom = rows - 1
        version++
    }

    private fun resizeScreenInPlace(
        lines: Array<Line>,
        cursor: Int,
        newCols: Int,
        newRows: Int,
        retainHistory: Boolean,
    ): Pair<Array<Line>, Int> {
        val current = ArrayDeque(lines.asList())
        var row = cursor
        current.forEach { it.resize(newCols) }
        while (current.size > newRows) {
            val belowCursor = current.size - 1 > row
            if (belowCursor && (current.last().isBlank() || row == 0)) {
                current.removeLast()
            } else {
                val top = current.removeFirst()
                row--
                if (retainHistory) pushScrollback(top)
            }
        }
        while (current.size < newRows) {
            val restored = if (retainHistory) scrollback.removeLastOrNull() else null
            if (restored != null) {
                restored.resize(newCols)
                current.addFirst(restored)
                row++
            } else {
                current.addLast(Line(nextLineId++, newCols))
            }
        }
        return current.toTypedArray() to row.coerceIn(0, newRows - 1)
    }

    /**
     * 主屏按软换行标记（`Line.wrapped`）重排滚动历史与当前屏幕。
     * 连续 `wrapped == true` 的物理行先还原为逻辑行，再按 [newCols] 重新切行，并精确重算光标与保存光标坐标。
     */
    private fun reflowMainScreen(newCols: Int, newRows: Int) {
        val historyCount = scrollback.size
        val allLines = ArrayList<Line>(historyCount + screen.size)
        allLines.addAll(scrollback)
        allLines.addAll(screen)

        val cursorGlobalRow = historyCount + cursorRow
        val savedGlobalRow = historyCount + saved.row.coerceIn(0, screen.lastIndex)

        val reflowed = ArrayList<Line>(allLines.size)
        var newScreenStart = 0
        var newCursorGlobalRow = 0
        var newCursorCol = 0
        var newWrapPending = false
        var newSavedGlobalRow = 0
        var newSavedCol = 0
        var newSavedWrapPending = false

        var startIdx = 0
        while (startIdx < allLines.size) {
            var endIdx = startIdx
            while (endIdx < allLines.lastIndex && allLines[endIdx].wrapped) {
                endIdx++
            }

            val logicalCells = ArrayList<Cell>()
            var cursorLogicalOffset = -1
            var savedLogicalOffset = -1
            var screenStartLogicalOffset = -1

            for (idx in startIdx..endIdx) {
                val line = allLines[idx]
                val baseOffset = logicalCells.size
                if (idx == historyCount) screenStartLogicalOffset = baseOffset

                val cellCount = if (idx < endIdx) {
                    // 宽字符在行尾提前换行留下的空占位格不参与重排拼接。
                    val last = line.cells.lastOrNull()
                    if (last != null && isWideWrapSpacer(last)) line.cells.size - 1 else line.cells.size
                } else {
                    trimmedContentLength(line.cells)
                }
                for (c in 0 until cellCount) {
                    logicalCells.add(line.cells[c])
                }

                if (idx == cursorGlobalRow) {
                    val colOffset = if (wrapPending) {
                        line.cells.size
                    } else if (idx < endIdx && cursorCol >= cellCount) {
                        cellCount
                    } else {
                        cursorCol
                    }
                    cursorLogicalOffset = baseOffset + colOffset
                }
                if (idx == savedGlobalRow) {
                    val colOffset = if (saved.wrapPending) {
                        line.cells.size
                    } else if (idx < endIdx && saved.col >= cellCount) {
                        cellCount
                    } else {
                        saved.col
                    }
                    savedLogicalOffset = baseOffset + colOffset
                }
            }

            val groupStartOut = reflowed.size
            val packed = packLogicalLine(
                cells = logicalCells,
                newCols = newCols,
                outLines = reflowed,
                cursorOffset = cursorLogicalOffset,
                savedOffset = savedLogicalOffset,
                screenStartOffset = screenStartLogicalOffset,
            )

            if (historyCount in startIdx..endIdx) {
                newScreenStart = if (startIdx == historyCount) groupStartOut else packed.screenStartRow
            }
            if (cursorGlobalRow in startIdx..endIdx) {
                newCursorGlobalRow = packed.cursorRow
                newCursorCol = packed.cursorCol
                newWrapPending = packed.cursorWrapPending
            }
            if (savedGlobalRow in startIdx..endIdx) {
                newSavedGlobalRow = packed.savedRow
                newSavedCol = packed.savedCol
                newSavedWrapPending = packed.savedWrapPending
            }

            startIdx = endIdx + 1
        }

        val newHistory = ArrayDeque<Line>(newScreenStart)
        for (i in 0 until newScreenStart) newHistory.addLast(reflowed[i])
        val newScreen = ArrayDeque<Line>(reflowed.size - newScreenStart)
        for (i in newScreenStart until reflowed.size) newScreen.addLast(reflowed[i])

        var row = (newCursorGlobalRow - newScreenStart).coerceAtLeast(0)
        var savedRowOffset = newSavedGlobalRow - newScreenStart

        while (newScreen.size > newRows) {
            val belowCursor = newScreen.size - 1 > row
            if (belowCursor && (newScreen.last().isBlank() || row == 0)) {
                newScreen.removeLast()
            } else {
                val top = newScreen.removeFirst()
                row--
                savedRowOffset--
                newHistory.addLast(top)
            }
        }
        while (newScreen.size < newRows) {
            val restored = newHistory.removeLastOrNull()
            if (restored != null) {
                newScreen.addFirst(restored)
                row++
                savedRowOffset++
            } else {
                newScreen.addLast(Line(nextLineId++, newCols))
            }
        }
        while (newHistory.size > maxScrollback) {
            newHistory.removeFirst()
        }

        scrollback.clear()
        scrollback.addAll(newHistory)
        screen = newScreen.toTypedArray()
        cols = newCols
        rows = newRows
        cursorRow = row.coerceIn(0, newRows - 1)
        cursorCol = newCursorCol.coerceIn(0, newCols - 1)
        wrapPending = newWrapPending
        saved = saved.copy(
            row = savedRowOffset.coerceIn(0, newRows - 1),
            col = newSavedCol.coerceIn(0, newCols - 1),
            wrapPending = newSavedWrapPending,
        )
    }

    private data class PackedCursorResult(
        val cursorRow: Int,
        val cursorCol: Int,
        val cursorWrapPending: Boolean,
        val savedRow: Int,
        val savedCol: Int,
        val savedWrapPending: Boolean,
        val screenStartRow: Int,
    )

    private fun packLogicalLine(
        cells: List<Cell>,
        newCols: Int,
        outLines: MutableList<Line>,
        cursorOffset: Int,
        savedOffset: Int,
        screenStartOffset: Int,
    ): PackedCursorResult {
        var current = Line(nextLineId++, newCols)
        var col = 0

        var mappedCursorRow = -1
        var mappedCursorCol = 0
        var mappedCursorWrapPending = false
        var mappedSavedRow = -1
        var mappedSavedCol = 0
        var mappedSavedWrapPending = false
        var mappedScreenStartRow = -1

        var i = 0
        while (i < cells.size) {
            val cell = cells[i]
            if (cell.continuation) {
                if (cursorOffset == i && mappedCursorRow == -1) {
                    mappedCursorRow = outLines.size
                    mappedCursorCol = col.coerceAtMost(newCols - 1)
                }
                if (savedOffset == i && mappedSavedRow == -1) {
                    mappedSavedRow = outLines.size
                    mappedSavedCol = col.coerceAtMost(newCols - 1)
                }
                if (screenStartOffset == i && mappedScreenStartRow == -1) {
                    mappedScreenStartRow = outLines.size
                }
                i++
                continue
            }

            val hasContinuation = i + 1 < cells.size && cells[i + 1].continuation
            val srcLen = if (hasContinuation) 2 else 1
            val isWide = hasContinuation ||
                (cell.text.isNotEmpty() && terminalCharWidth(cell.text.codePointAt(0)) == 2)
            val unitWidth = if (isWide && newCols >= 2) 2 else 1

            if (col + unitWidth > newCols) {
                if (unitWidth == 2 && col == newCols - 1) {
                    current.set(col, Cell("", SgrStyle.PLAIN))
                }
                current.wrapped = true
                outLines.add(current)
                current = Line(nextLineId++, newCols)
                col = 0
            }

            val lineIndex = outLines.size
            if (cursorOffset == i) {
                mappedCursorRow = lineIndex
                mappedCursorCol = col
                mappedCursorWrapPending = false
            }
            if (savedOffset == i) {
                mappedSavedRow = lineIndex
                mappedSavedCol = col
            }
            if (screenStartOffset == i) {
                mappedScreenStartRow = lineIndex
            }

            current.set(col, cell)
            if (unitWidth == 2) {
                val contCell = if (hasContinuation) {
                    cells[i + 1]
                } else {
                    Cell("", cell.style, continuation = true, hyperlink = cell.hyperlink)
                }
                current.set(col + 1, contCell)
                if (hasContinuation) {
                    if (cursorOffset == i + 1) {
                        mappedCursorRow = lineIndex
                        mappedCursorCol = col + 1
                        mappedCursorWrapPending = false
                    }
                    if (savedOffset == i + 1) {
                        mappedSavedRow = lineIndex
                        mappedSavedCol = col + 1
                    }
                    if (screenStartOffset == i + 1) {
                        mappedScreenStartRow = lineIndex
                    }
                }
            } else if (hasContinuation) {
                if (cursorOffset == i + 1) {
                    mappedCursorRow = lineIndex
                    mappedCursorCol = col
                    mappedCursorWrapPending = false
                }
                if (savedOffset == i + 1) {
                    mappedSavedRow = lineIndex
                    mappedSavedCol = col
                }
                if (screenStartOffset == i + 1) {
                    mappedScreenStartRow = lineIndex
                }
            }

            col += unitWidth
            i += srcLen
        }

        val lastLineIndex = outLines.size
        outLines.add(current)

        if (cursorOffset >= 0 && mappedCursorRow == -1) {
            val extra = (cursorOffset - cells.size).coerceAtLeast(0)
            val target = col + extra
            mappedCursorRow = lastLineIndex
            if (target < newCols) {
                mappedCursorCol = target
                mappedCursorWrapPending = false
            } else {
                mappedCursorCol = newCols - 1
                mappedCursorWrapPending = (col == newCols && extra == 0)
            }
        }
        if (savedOffset >= 0 && mappedSavedRow == -1) {
            val extra = (savedOffset - cells.size).coerceAtLeast(0)
            val target = col + extra
            mappedSavedRow = lastLineIndex
            if (target < newCols) {
                mappedSavedCol = target
                mappedSavedWrapPending = false
            } else {
                mappedSavedCol = newCols - 1
                mappedSavedWrapPending = (col == newCols && extra == 0)
            }
        }
        if (screenStartOffset >= 0 && mappedScreenStartRow == -1) {
            mappedScreenStartRow = lastLineIndex
        }

        return PackedCursorResult(
            cursorRow = mappedCursorRow,
            cursorCol = mappedCursorCol,
            cursorWrapPending = mappedCursorWrapPending,
            savedRow = mappedSavedRow,
            savedCol = mappedSavedCol,
            savedWrapPending = mappedSavedWrapPending,
            screenStartRow = mappedScreenStartRow,
        )
    }

    private fun isWideWrapSpacer(cell: Cell): Boolean =
        cell.text.isEmpty() && !cell.continuation

    private fun trimmedContentLength(cells: Array<Cell>): Int {
        var end = cells.size
        while (end > 0 && isDefaultBlank(cells[end - 1])) end--
        return end
    }

    private fun isDefaultBlank(cell: Cell): Boolean =
        (cell.text == " " || cell.text.isEmpty()) &&
            !cell.continuation &&
            cell.hyperlink == null &&
            cell.style.bg == null &&
            !cell.style.inverse &&
            !cell.style.underline &&
            !cell.style.strikethrough

    private fun printCodePoint(cp: Int) {
        val graphics = if (shiftOut) g1Graphics else g0Graphics
        val mapped = if (graphics && cp < 0x80) decSpecialGraphic(cp.toChar()) else null
        val value = mapped?.toString() ?: String(Character.toChars(cp))
        val width = if (mapped != null) 1 else terminalCharWidth(cp)
        if (width == 0) {
            appendToPreviousCell(value)
            return
        }
        putChar(value, width)
        lastPrinted = value
        lastPrintedWidth = width
    }

    /** 组合附加符与零宽连接符并入前一个字形所在的单元格。 */
    private fun appendToPreviousCell(value: String) {
        var col = if (wrapPending) cursorCol else cursorCol - 1
        if (col < 0) return
        val line = screen[cursorRow]
        if (line.cells[col].continuation && col > 0) col--
        val cell = line.cells[col]
        line.set(col, cell.copy(text = cell.text + value))
    }

    private fun putChar(value: String, requestedWidth: Int) {
        val width = if (cols < 2) 1 else requestedWidth
        if (wrapPending && autoWrap) {
            screen[cursorRow].wrapped = true
            cursorCol = 0
            linefeed()
        }
        wrapPending = false
        if (width == 2 && cursorCol == cols - 1) {
            // 宽字符不压右边界：自动换行时留空占位格并标记软换行，否则退一格写在行尾。
            if (autoWrap) {
                val currentLine = screen[cursorRow]
                clearWideCharAt(currentLine, cols - 1)
                currentLine.set(cols - 1, eraseCell().copy(text = ""))
                currentLine.wrapped = true
                cursorCol = 0
                linefeed()
            } else {
                cursorCol = cols - 2
            }
        }
        val line = screen[cursorRow]
        clearWideCharAt(line, cursorCol)
        if (width == 2) clearWideCharAt(line, cursorCol + 1)
        line.set(cursorCol, Cell(value, style, hyperlink = currentHyperlink))
        if (width == 2) {
            line.set(cursorCol + 1, Cell("", style, continuation = true, hyperlink = currentHyperlink))
        }
        if (cursorCol + width >= cols) {
            cursorCol = cols - 1
            wrapPending = true
        } else {
            cursorCol += width
        }
    }

    /** 覆盖宽字符的任意一半时清掉另一半，避免残留半个字形。 */
    private fun clearWideCharAt(line: Line, col: Int) {
        val cell = line.cells[col]
        if (cell.continuation && col > 0) {
            line.set(col - 1, Cell(" ", cell.style))
        } else if (!cell.continuation && col + 1 < line.cells.size && line.cells[col + 1].continuation) {
            line.set(col + 1, Cell(" ", cell.style))
        }
    }

    private fun linefeed() {
        if (cursorRow == scrollBottom) {
            scrollUp(1)
        } else if (cursorRow < rows - 1) {
            cursorRow++
        }
    }

    private fun tabForward(count: Int) {
        repeat(count) {
            cursorCol = (((cursorCol / 8) + 1) * 8).coerceAtMost(cols - 1)
        }
        wrapPending = false
    }

    private fun tabBackward(count: Int) {
        repeat(count) {
            cursorCol = if (cursorCol == 0) 0 else ((cursorCol - 1) / 8) * 8
        }
        wrapPending = false
    }

    private fun pushScrollback(line: Line) {
        scrollback.addLast(line)
        while (scrollback.size > maxScrollback) scrollback.removeFirst()
    }

    private fun scrollUp(count: Int) {
        repeat(count) {
            val regionHeight = scrollBottom - scrollTop + 1
            if (regionHeight <= 0) return
            val top = screen[scrollTop]
            for (row in scrollTop until scrollBottom) {
                screen[row] = screen[row + 1]
            }
            screen[scrollBottom] = top
            if (scrollTop == 0 && !alternateScreenActive) {
                pushScrollback(top)
                screen[scrollBottom] = Line(nextLineId++, cols)
            } else {
                top.fill(eraseCell())
            }
        }
    }

    private fun scrollDown(count: Int) {
        repeat(count) {
            val regionHeight = scrollBottom - scrollTop + 1
            if (regionHeight <= 0) return
            val bottom = screen[scrollBottom]
            for (row in scrollBottom downTo scrollTop + 1) {
                screen[row] = screen[row - 1]
            }
            bottom.fill(eraseCell())
            screen[scrollTop] = bottom
        }
    }

    /** 擦除按背景色继承（bce）：擦出的空白保留当前 SGR 背景。 */
    private fun eraseCell(): Cell =
        if (style.bg != null) Cell(" ", SgrStyle(bg = style.bg)) else Cell()

    /** 返回序列之后的下标；序列在本块内没有结束时返回 [INCOMPLETE]。 */
    private fun consumeEscape(text: String, start: Int): Int {
        if (start + 1 >= text.length) return INCOMPLETE
        return when (val kind = text[start + 1]) {
            '[' -> consumeCsi(text, start)
            ']', 'P', '_', '^', 'X' -> {
                inControlString = true
                controlStringKind = kind
                resetControlStringBuffer()
                start + 2
            }
            '(', ')' -> {
                if (start + 2 >= text.length) return INCOMPLETE
                val graphics = text[start + 2] == '0'
                if (kind == '(') g0Graphics = graphics else g1Graphics = graphics
                start + 3
            }
            '*', '+', '-', '.', '/', '#', '%', ' ' ->
                if (start + 2 >= text.length) INCOMPLETE else start + 3
            '7' -> {
                saveCursor()
                start + 2
            }
            '8' -> {
                restoreCursor()
                start + 2
            }
            'D' -> {
                screen[cursorRow].wrapped = false
                linefeed()
                wrapPending = false
                start + 2
            }
            'E' -> {
                screen[cursorRow].wrapped = false
                cursorCol = 0
                linefeed()
                wrapPending = false
                start + 2
            }
            'M' -> {
                if (cursorRow == scrollTop) scrollDown(1) else if (cursorRow > 0) cursorRow--
                wrapPending = false
                start + 2
            }
            'c' -> {
                reset()
                start + 2
            }
            // ESC \ 是字符串终止符 ST，单独出现时无动作；ESC = / ESC > 等键盘模式不影响网格。
            else -> start + 2
        }
    }

    /** 跳过字符串内容：BEL 结束；ESC 交还主循环，ESC \ 作为 ST 吞掉，其它 ESC 视为被新序列中断。 */
    private fun skipControlString(text: String, from: Int): Int {
        var j = from
        while (j < text.length) {
            when (text[j].code) {
                0x07 -> {
                    finishControlString(terminator = "\u0007")
                    return j + 1
                }
                0x18, 0x1A -> {
                    inControlString = false
                    resetControlStringBuffer()
                    return j + 1
                }
                0x1B -> {
                    // ESC 位于块尾时无法判断是否为 ST，留到下一块续接。
                    if (j + 1 >= text.length) {
                        pendingInput = "\u001B"
                        return text.length
                    }
                    if (text[j + 1] == '\\') {
                        finishControlString(terminator = "\u001B\\")
                    } else {
                        resetControlStringBuffer()
                    }
                    inControlString = false
                    return j
                }
            }
            if (controlStringKind == ']' && !controlStringOverflow) {
                val limit = if (isOsc52Prefix()) MAX_OSC52_CONTROL_STRING else MAX_OSC_CONTROL_STRING
                if (controlString.length < limit) {
                    controlString.append(text[j])
                } else {
                    controlStringOverflow = true
                }
            }
            j++
        }
        return j
    }

    private fun isOsc52Prefix(): Boolean =
        controlString.length >= 3 &&
            controlString[0] == '5' &&
            controlString[1] == '2' &&
            controlString[2] == ';'

    private fun resetControlStringBuffer() {
        controlString.setLength(0)
        if (controlString.capacity() > MAX_OSC_CONTROL_STRING) {
            controlString.trimToSize()
        }
        controlStringOverflow = false
    }

    private fun finishControlString(terminator: String) {
        inControlString = false
        val overflowed = controlStringOverflow
        val payload = if (controlStringKind == ']' && !overflowed) controlString.toString() else null
        resetControlStringBuffer()
        if (payload == null) return
        when {
            payload == "10;?" ->
                responses.append("\u001B]10;${xtermColor(defaultForeground)}$terminator")
            payload == "11;?" ->
                responses.append("\u001B]11;${xtermColor(defaultBackground)}$terminator")
            payload.startsWith("8;") -> handleOsc8(payload)
            payload.startsWith("52;") -> handleOsc52(payload)
        }
    }

    /** OSC 8 ; params ; uri：空 uri 清除当前超链接，非空则附着到后续写入的单元格。 */
    private fun handleOsc8(payload: String) {
        val uriSep = payload.indexOf(';', startIndex = 2)
        if (uriSep < 0) return
        val uri = payload.substring(uriSep + 1)
        if (uri.isEmpty()) {
            currentHyperlink = null
            return
        }
        if (uri.any { it.code < 0x20 || it.code == 0x7F }) return
        currentHyperlink = uri
    }

    /** OSC 52 ; Pc ; base64：仅允许安全写入剪贴板，出于安全忽略 `?` 读取查询并限制解码体积。 */
    private fun handleOsc52(payload: String) {
        val dataSep = payload.indexOf(';', startIndex = 3)
        if (dataSep < 0) return
        val rawData = payload.substring(dataSep + 1)
        if (rawData.trim() == "?") return
        val cleaned = if (rawData.any { it == ' ' || it == '\t' || it == '\r' || it == '\n' }) {
            buildString(rawData.length) {
                for (ch in rawData) {
                    if (ch != ' ' && ch != '\t' && ch != '\r' && ch != '\n') append(ch)
                }
            }
        } else {
            rawData
        }
        if (cleaned.length > MAX_OSC52_BASE64_CHARS) return
        val decoded = runCatching { Base64.getDecoder().decode(cleaned) }.getOrNull() ?: return
        if (decoded.size > MAX_CLIPBOARD_WRITE_BYTES) return
        val text = decoded.toString(Charsets.UTF_8)
        if (clipboardWrites.size >= MAX_PENDING_CLIPBOARD_WRITES) {
            clipboardWrites.removeFirst()
        }
        clipboardWrites.addLast(text)
    }

    /** xterm 的 rgb:rrrr/gggg/bbbb 写法，8 位分量复制成 16 位。 */
    private fun xtermColor(argb: Long): String {
        fun channel(shift: Int): String = "%02x".format((argb shr shift) and 0xFF).repeat(2)
        return "rgb:${channel(16)}/${channel(8)}/${channel(0)}"
    }

    private fun consumeCsi(text: String, start: Int): Int {
        var i = start + 2
        val paramsStart = i
        while (i < text.length && text[i] in '0'..'?') i++
        val params = text.substring(paramsStart, i)
        val intermediatesStart = i
        while (i < text.length && text[i] in ' '..'/') i++
        if (i >= text.length) return INCOMPLETE
        val final = text[i]
        // 序列中途出现非法字节：放弃该序列，让这个字节按普通输入重新处理。
        if (final !in '@'..'~') return i
        dispatchCsi(params, text.substring(intermediatesStart, i), final)
        return i + 1
    }

    private fun dispatchCsi(params: String, intermediates: String, final: Char) {
        val prefix = params.firstOrNull()?.takeIf { it in '<'..'?' }
        val body = if (prefix != null) params.substring(1) else params
        val args = body.split(';').map { it.substringBefore(':').toIntOrNull() ?: 0 }
        when {
            intermediates.isNotEmpty() -> dispatchIntermediateCsi(prefix, args, intermediates, final)
            prefix == '?' -> dispatchPrivateCsi(args, final)
            prefix == '>' -> if (final == 'c') responses.append(SECONDARY_DEVICE_ATTRIBUTES)
            prefix != null -> Unit
            final == 'm' -> style = AnsiSgr.apply(body, style)
            else -> dispatchStandardCsi(args, final)
        }
    }

    private fun dispatchIntermediateCsi(prefix: Char?, args: List<Int>, intermediates: String, final: Char) {
        when {
            prefix == '?' && intermediates == "$" && final == 'p' -> {
                val mode = args.first()
                responses.append("\u001B[?$mode;${privateModeState(mode)}\$y")
            }
            prefix == null && intermediates == " " && final == 'q' -> setCursorStyle(args.first())
            prefix == null && intermediates == "!" && final == 'p' -> softReset()
        }
    }

    private fun setCursorStyle(code: Int) {
        cursorStyle = when (code) {
            0, 1, 2 -> CursorStyle.BLOCK
            3, 4 -> CursorStyle.UNDERLINE
            5, 6 -> CursorStyle.BAR
            else -> cursorStyle
        }
    }

    private fun dispatchPrivateCsi(args: List<Int>, final: Char) {
        when (final) {
            'h', 'l' -> args.forEach { setPrivateMode(it, final == 'h') }
            'n' -> if (args.first() == 6) responses.append("\u001B[?${cursorRow + 1};${cursorCol + 1}R")
            'J' -> eraseInDisplay(args.first())
            'K' -> eraseInLine(args.first())
        }
    }

    private fun dispatchStandardCsi(args: List<Int>, final: Char) {
        fun arg(index: Int, default: Int): Int = args.getOrNull(index)?.takeIf { it != 0 } ?: default
        val count = arg(0, 1)
        when (final) {
            'A' -> moveCursorRow(-count)
            'B', 'e' -> moveCursorRow(count)
            'C', 'a' -> moveCursorCol(count)
            'D' -> moveCursorCol(-count)
            'E' -> {
                moveCursorRow(count)
                cursorCol = 0
            }
            'F' -> {
                moveCursorRow(-count)
                cursorCol = 0
            }
            'G', '`' -> setCursor(cursorRow, count - 1)
            'd' -> setCursor(count - 1, cursorCol)
            'H', 'f' -> setCursor(arg(0, 1) - 1, arg(1, 1) - 1)
            'I' -> tabForward(count)
            'Z' -> tabBackward(count)
            'J' -> eraseInDisplay(args.first())
            'K' -> eraseInLine(args.first())
            'L' -> insertLines(count)
            'M' -> deleteLines(count)
            'P' -> deleteChars(count)
            '@' -> insertChars(count)
            'X' -> eraseChars(count)
            'S' -> scrollUp(count)
            'T' -> scrollDown(count)
            'b' -> repeatLastChar(count)
            'r' -> {
                val top = (arg(0, 1) - 1).coerceIn(0, rows - 1)
                val bottom = (arg(1, rows) - 1).coerceIn(0, rows - 1)
                if (top < bottom) {
                    scrollTop = top
                    scrollBottom = bottom
                }
                setCursor(0, 0)
            }
            's' -> saveCursor()
            'u' -> restoreCursor()
            'n' -> when (args.first()) {
                5 -> responses.append("\u001B[0n")
                6 -> responses.append("\u001B[${cursorRow + 1};${cursorCol + 1}R")
            }
            'c' -> if (args.first() == 0) responses.append(PRIMARY_DEVICE_ATTRIBUTES)
            't' -> if (args.first() == 18) responses.append("\u001B[8;$rows;${cols}t")
        }
    }

    /** 相对移动受滚动区约束，但光标已在滚动区外时只受屏幕边界约束。 */
    private fun moveCursorRow(delta: Int) {
        val top = if (cursorRow >= scrollTop) scrollTop else 0
        val bottom = if (cursorRow <= scrollBottom) scrollBottom else rows - 1
        cursorRow = (cursorRow + delta).coerceIn(top, bottom)
        wrapPending = false
    }

    private fun moveCursorCol(delta: Int) {
        cursorCol = (cursorCol + delta).coerceIn(0, cols - 1)
        wrapPending = false
    }

    private fun setCursor(row: Int, col: Int) {
        cursorRow = row.coerceIn(0, rows - 1)
        cursorCol = col.coerceIn(0, cols - 1)
        wrapPending = false
    }

    private fun repeatLastChar(count: Int) {
        val value = lastPrinted ?: return
        repeat(count.coerceAtMost(cols * rows)) { putChar(value, lastPrintedWidth) }
    }

    private fun setPrivateMode(mode: Int, enabled: Boolean) {
        when (mode) {
            1 -> applicationCursorKeys = enabled
            7 -> autoWrap = enabled
            25 -> cursorVisible = enabled
            47, 1047 -> if (enabled) enterAltScreen() else exitAltScreen()
            1000 -> mouseTrackingMode = if (enabled) {
                MouseTrackingMode.NORMAL
            } else if (mouseTrackingMode == MouseTrackingMode.NORMAL) {
                MouseTrackingMode.NONE
            } else {
                mouseTrackingMode
            }
            1002 -> mouseTrackingMode = if (enabled) {
                MouseTrackingMode.BUTTON_MOTION
            } else if (mouseTrackingMode == MouseTrackingMode.BUTTON_MOTION) {
                MouseTrackingMode.NONE
            } else {
                mouseTrackingMode
            }
            1003 -> mouseTrackingMode = if (enabled) {
                MouseTrackingMode.ANY_MOTION
            } else if (mouseTrackingMode == MouseTrackingMode.ANY_MOTION) {
                MouseTrackingMode.NONE
            } else {
                mouseTrackingMode
            }
            1006 -> sgrMouseMode = enabled
            1007 -> alternateScrollMode = enabled
            1048 -> if (enabled) saveCursor() else restoreCursor()
            1049 -> if (enabled) {
                if (!alternateScreenActive) {
                    saveCursor()
                    enterAltScreen()
                }
            } else {
                if (alternateScreenActive) {
                    exitAltScreen()
                    restoreCursor()
                }
            }
            2004 -> bracketedPaste = enabled
            2026 -> synchronizedOutput = enabled
        }
    }

    /** DECRQM 应答值：1 已设置，2 已重置，0 不识别。 */
    private fun privateModeState(mode: Int): Int {
        val enabled = when (mode) {
            1 -> applicationCursorKeys
            7 -> autoWrap
            25 -> cursorVisible
            47, 1047, 1049 -> alternateScreenActive
            1000 -> mouseTrackingMode == MouseTrackingMode.NORMAL
            1002 -> mouseTrackingMode == MouseTrackingMode.BUTTON_MOTION
            1003 -> mouseTrackingMode == MouseTrackingMode.ANY_MOTION
            1006 -> sgrMouseMode
            1007 -> alternateScrollMode
            2004 -> bracketedPaste
            2026 -> synchronizedOutput
            else -> return 0
        }
        return if (enabled) 1 else 2
    }

    private fun saveCursor() {
        saved = SavedCursor(cursorRow, cursorCol, wrapPending, style, g0Graphics, g1Graphics, shiftOut)
    }

    private fun restoreCursor() {
        cursorRow = saved.row.coerceIn(0, rows - 1)
        cursorCol = saved.col.coerceIn(0, cols - 1)
        wrapPending = saved.wrapPending
        style = saved.style
        g0Graphics = saved.g0Graphics
        g1Graphics = saved.g1Graphics
        shiftOut = saved.shiftOut
    }

    private fun enterAltScreen() {
        if (alternateScreenActive) return
        alternateScreenActive = true
        mainScreen = screen
        mainCols = cols
        mainRows = rows
        mainCursorRow = cursorRow
        mainCursorCol = cursorCol
        mainWrapPending = wrapPending
        mainSaved = saved
        saved = SavedCursor()
        screen = Array(rows) { Line(nextLineId++, cols) }
        cursorRow = 0
        cursorCol = 0
        wrapPending = false
        scrollTop = 0
        scrollBottom = rows - 1
    }

    private fun exitAltScreen() {
        if (!alternateScreenActive) return
        alternateScreenActive = false
        val targetCols = cols
        val targetRows = rows
        mainScreen?.let { screen = it }
        mainScreen = null
        cursorRow = mainCursorRow
        cursorCol = mainCursorCol
        wrapPending = mainWrapPending
        saved = mainSaved
        mouseTrackingMode = MouseTrackingMode.NONE
        sgrMouseMode = false
        alternateScrollMode = false
        if (mainCols != targetCols) {
            reflowMainScreen(targetCols, targetRows)
        } else if (mainRows != targetRows) {
            val (lines, row) = resizeScreenInPlace(screen, cursorRow, targetCols, targetRows, retainHistory = true)
            screen = lines
            cursorRow = row
            saved = saved.copy(row = saved.row.coerceAtMost(targetRows - 1), col = saved.col.coerceAtMost(targetCols - 1))
        }
        cols = targetCols
        rows = targetRows
        scrollTop = 0
        scrollBottom = rows - 1
    }

    private fun eraseInDisplay(mode: Int) {
        when (mode) {
            0 -> {
                eraseInLine(0)
                for (row in cursorRow + 1..rows - 1) screen[row].fill(eraseCell())
            }
            1 -> {
                for (row in 0 until cursorRow) screen[row].fill(eraseCell())
                eraseInLine(1)
            }
            2 -> for (row in 0 until rows) screen[row].fill(eraseCell())
            3 -> scrollback.clear()
        }
    }

    private fun eraseInLine(mode: Int) {
        val line = screen[cursorRow]
        val blank = eraseCell()
        when (mode) {
            0 -> {
                for (col in cursorCol until cols) line.set(col, blank)
                line.wrapped = false
            }
            1 -> for (col in 0..cursorCol) line.set(col, blank)
            2 -> line.fill(blank)
        }
    }

    private fun insertLines(count: Int) {
        if (cursorRow !in scrollTop..scrollBottom) return
        repeat(count.coerceAtMost(scrollBottom - cursorRow + 1)) {
            val bottom = screen[scrollBottom]
            for (row in scrollBottom downTo cursorRow + 1) {
                screen[row] = screen[row - 1]
            }
            bottom.fill(eraseCell())
            screen[cursorRow] = bottom
        }
    }

    private fun deleteLines(count: Int) {
        if (cursorRow !in scrollTop..scrollBottom) return
        repeat(count.coerceAtMost(scrollBottom - cursorRow + 1)) {
            val top = screen[cursorRow]
            for (row in cursorRow until scrollBottom) {
                screen[row] = screen[row + 1]
            }
            top.fill(eraseCell())
            screen[scrollBottom] = top
        }
    }

    private fun insertChars(count: Int) {
        val line = screen[cursorRow]
        val blank = eraseCell()
        repeat(count.coerceAtMost(cols - cursorCol)) {
            for (col in cols - 1 downTo cursorCol + 1) {
                line.set(col, line.cells[col - 1])
            }
            line.set(cursorCol, blank)
        }
        line.wrapped = false
    }

    private fun deleteChars(count: Int) {
        val line = screen[cursorRow]
        val blank = eraseCell()
        repeat(count.coerceAtMost(cols - cursorCol)) {
            for (col in cursorCol until cols - 1) {
                line.set(col, line.cells[col + 1])
            }
            line.set(cols - 1, blank)
        }
        line.wrapped = false
    }

    private fun eraseChars(count: Int) {
        val line = screen[cursorRow]
        val blank = eraseCell()
        val end = (cursorCol + count).coerceAtMost(cols)
        for (col in cursorCol until end) line.set(col, blank)
    }

    /** DECSTR：恢复模式与样式，不清屏也不清滚动历史。 */
    private fun softReset() {
        cursorVisible = true
        cursorStyle = CursorStyle.BLOCK
        style = SgrStyle.PLAIN
        currentHyperlink = null
        scrollTop = 0
        scrollBottom = rows - 1
        autoWrap = true
        applicationCursorKeys = false
        mouseTrackingMode = MouseTrackingMode.NONE
        sgrMouseMode = false
        alternateScrollMode = false
        g0Graphics = false
        g1Graphics = false
        shiftOut = false
        saved = SavedCursor()
        wrapPending = false
    }

    private fun reset() {
        softReset()
        screen = Array(rows) { Line(nextLineId++, cols) }
        scrollback.clear()
        cursorRow = 0
        cursorCol = 0
        bracketedPaste = false
        synchronizedOutput = false
        lastPrinted = null
        alternateScreenActive = false
        mainScreen = null
        mainSaved = SavedCursor()
        mainCols = cols
        mainRows = rows
        mainCursorRow = 0
        mainCursorCol = 0
        mainWrapPending = false
        inControlString = false
        resetControlStringBuffer()
        clipboardWrites.clear()
    }

    private companion object {
        const val INCOMPLETE = -1
        const val MAX_PENDING_INPUT = 256
        const val MAX_OSC_CONTROL_STRING = 4096
        const val MAX_CLIPBOARD_WRITE_BYTES = 256 * 1024
        const val MAX_OSC52_BASE64_CHARS = ((MAX_CLIPBOARD_WRITE_BYTES + 2) / 3) * 4
        const val MAX_OSC52_CONTROL_STRING = MAX_OSC52_BASE64_CHARS + 16 * 1024
        const val MAX_PENDING_CLIPBOARD_WRITES = 16
        val EMPTY_BYTES = ByteArray(0)

        /** VT220 + ANSI 颜色；不声明 sixel 等未实现能力。 */
        const val PRIMARY_DEVICE_ATTRIBUTES = "\u001B[?62;22c"
        const val SECONDARY_DEVICE_ATTRIBUTES = "\u001B[>1;10;0c"
    }
}
