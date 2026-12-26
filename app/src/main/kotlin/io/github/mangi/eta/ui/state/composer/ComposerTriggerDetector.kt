package io.github.mangi.eta.ui.state.composer

import io.github.mangi.eta.ui.model.ComposerDismissedHit
import io.github.mangi.eta.ui.model.ComposerInlineToken
import io.github.mangi.eta.ui.model.ComposerTriggerGuard
import io.github.mangi.eta.ui.model.ComposerTriggerHit
import io.github.mangi.eta.ui.model.ComposerTriggerKind

/**
 * 纯 Kotlin 触发词法检测器（零 Compose/Android 依赖）：
 * - 支持半角 `/`、`@` 及中文输入法全角 `／`、`＠`；
 * - 实施三档守卫（`PLAIN` / `CLAIMED` / `FROZEN`）；
 * - `@` 支持词边界（含中文标点、括号）及未闭合引号路径 `@"path with space`，天然拦截邮箱 `a@b.com`；
 * - `/` 豁免 URL 协议 `https://`、`file:/`、双斜杠 `//` 与路径段 `a/b`；
 * - 遇到已确认内联 Token 边界即停扫，杜绝旧胶囊被二次误触发。
 */
internal object ComposerTriggerDetector {

    private val ALLOWED_PRECEDING_PUNCTUATION = setOf(
        '(', '[', '{', '<', '`', ',', ';', '!', '?', '\'', '"',
        '，', '。', '、', '；', '：', '！', '？', '（', '）',
        '【', '】', '《', '》', '「', '」', '『', '』', '“', '”', '‘', '’',
    )

    fun detect(
        text: String,
        cursor: Int,
        selectionEnd: Int = cursor,
        guard: ComposerTriggerGuard = ComposerTriggerGuard.PLAIN,
        inlineTokens: List<ComposerInlineToken> = emptyList(),
        dismissed: ComposerDismissedHit? = null,
    ): ComposerTriggerHit? {
        if (guard == ComposerTriggerGuard.FROZEN) return null
        if (cursor != selectionEnd) return null
        if (cursor !in 1..text.length) return null

        // 光标落在已确认内联 Token 内部时不触发补全。
        if (inlineTokens.any { cursor > it.start && cursor <= it.end }) return null

        // 计算光标左侧最近的硬边界（不能跨过已有内联 Token 尾部）。
        val leftFloor = inlineTokens
            .filter { it.end <= cursor }
            .maxOfOrNull { it.end } ?: 0

        val hit = detectAt(text, cursor, leftFloor)
            ?: if (guard == ComposerTriggerGuard.PLAIN) detectSlash(text, cursor, leftFloor) else null

        if (hit == null) return null
        if (isDismissed(hit, dismissed)) return null
        return hit
    }

    fun isDismissed(
        hit: ComposerTriggerHit,
        dismissed: ComposerDismissedHit?,
    ): Boolean {
        if (dismissed == null) return false
        return dismissed.kind == hit.kind &&
            dismissed.start == hit.triggerStart &&
            dismissed.end == hit.end &&
            dismissed.query == hit.query &&
            dismissed.quoted == hit.quoted
    }

    fun toDismissedHit(hit: ComposerTriggerHit): ComposerDismissedHit = ComposerDismissedHit(
        kind = hit.kind,
        query = hit.query,
        quoted = hit.quoted,
        start = hit.triggerStart,
        end = hit.end,
    )

    private fun detectAt(
        text: String,
        cursor: Int,
        leftFloor: Int,
    ): ComposerTriggerHit? {
        // 1. 优先尝试检测未闭合引号路径 `@"path with space`（允许空格，不允许换行和提前闭合引号）。
        val quotedHit = detectQuotedAt(text, cursor, leftFloor)
        if (quotedHit != null) return quotedHit

        // 2. 常规无空格 `@query`：向左扫描至空白、换行或左边界。
        var i = cursor - 1
        while (i >= leftFloor) {
            val ch = text[i]
            if (ch == '\n' || ch == '\r' || ch.isWhitespace()) return null
            if (isAtTriggerChar(ch)) {
                if (!isValidAtBoundary(text, i, leftFloor)) return null
                val query = text.substring(i + 1, cursor)
                if (query.startsWith('"')) return null
                return ComposerTriggerHit(
                    kind = ComposerTriggerKind.AT,
                    triggerStart = i,
                    queryStart = i + 1,
                    end = cursor,
                    rawTrigger = ch,
                    query = query,
                    quoted = false,
                    isLeading = isLeadingPosition(text, i),
                )
            }
            // 遇到阻断性标点停止，避免跨越独立短语误触前文的 `@`。
            if (ch in ALLOWED_PRECEDING_PUNCTUATION) return null
            i--
        }
        return null
    }

    private fun detectQuotedAt(
        text: String,
        cursor: Int,
        leftFloor: Int,
    ): ComposerTriggerHit? {
        var i = cursor - 1
        while (i >= leftFloor) {
            val ch = text[i]
            if (ch == '\n' || ch == '\r') return null
            if (ch == '"') {
                // 若引号紧跟在 `@`/`＠` 后，则是当前未闭合路径的起始引号；否则说明已有闭合引号，退出。
                if (i - 1 >= leftFloor && isAtTriggerChar(text[i - 1])) {
                    val triggerIndex = i - 1
                    if (!isValidAtBoundary(text, triggerIndex, leftFloor)) return null
                    val query = text.substring(i + 1, cursor)
                    return ComposerTriggerHit(
                        kind = ComposerTriggerKind.AT,
                        triggerStart = triggerIndex,
                        queryStart = i + 1,
                        end = cursor,
                        rawTrigger = text[triggerIndex],
                        query = query,
                        quoted = true,
                        isLeading = isLeadingPosition(text, triggerIndex),
                    )
                }
                return null
            }
            i--
        }
        return null
    }

    private fun detectSlash(
        text: String,
        cursor: Int,
        leftFloor: Int,
    ): ComposerTriggerHit? {
        // 常规无空格 `/` 命令、MCP 或 Skill。
        var i = cursor - 1
        while (i >= leftFloor) {
            val ch = text[i]
            if (ch == '\n' || ch == '\r' || ch.isWhitespace()) return null
            if (isSlashTriggerChar(ch)) {
                if (!isValidSlashBoundary(text, i, leftFloor)) return null
                val query = text.substring(i + 1, cursor)
                // 豁免双斜杠 `//`（注释或协议相对链接）。
                if (query.startsWith('/') || query.startsWith('／')) return null
                return ComposerTriggerHit(
                    kind = ComposerTriggerKind.SLASH,
                    triggerStart = i,
                    queryStart = i + 1,
                    end = cursor,
                    rawTrigger = ch,
                    query = query,
                    quoted = false,
                    isLeading = isLeadingPosition(text, i),
                )
            }
            i--
        }
        return null
    }

    private fun isAtTriggerChar(ch: Char): Boolean = ch == '@' || ch == '＠'

    private fun isSlashTriggerChar(ch: Char): Boolean = ch == '/' || ch == '／'

    private fun isValidAtBoundary(text: String, index: Int, leftFloor: Int): Boolean {
        if (index == 0 || index == leftFloor) return true
        val prev = text[index - 1]
        return prev.isWhitespace() || prev in ALLOWED_PRECEDING_PUNCTUATION
    }

    private fun isValidSlashBoundary(text: String, index: Int, leftFloor: Int): Boolean {
        if (index == 0 || index == leftFloor) return true
        val prev = text[index - 1]
        // 明确豁免 URL `https:/`、`file:/` 与双斜杠 `//`。
        if (prev == '/' || prev == '／') return false
        if (prev == ':') {
            val beforeColon = if (index >= 2) text[index - 2] else null
            if (beforeColon != null && !beforeColon.isWhitespace()) return false
        }
        return prev.isWhitespace() || prev in ALLOWED_PRECEDING_PUNCTUATION
    }

    private fun isLeadingPosition(text: String, triggerIndex: Int): Boolean {
        for (idx in 0 until triggerIndex) {
            if (!text[idx].isWhitespace()) return false
        }
        return true
    }
}
