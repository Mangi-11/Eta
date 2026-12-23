package io.github.mangi.eta.agent.voice.ui

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.github.mangi.eta.ui.model.AgentChatMessageUi
import io.github.mangi.eta.ui.model.AgentMessageUi
import kotlinx.coroutines.delay

/**
 * 浮窗流式呈现的从容节拍策略。
 *
 * 与主聊天逐字显现不同，全局浮窗空间紧凑且底部锚定：若按 50ms 分片逐行推进，外框和滚动位置
 * 会持续微抖、文字始终处于移动状态难以阅读。这里按“开篇成块显现 → 段落/句界分拍提交 → 拍间静止”
 * 的节奏收敛，既保留实时反馈，又让每次长高与滚屏都干净利落，同时大幅降低 GPU 活跃帧率与功耗。
 */
internal object CalmStreamPolicy {
    /** 开篇未凑够完整字数/段落时的最长等待，防止慢速模型让用户误以为卡住。 */
    const val INITIAL_MAX_WAIT_MS = 420L

    /** 开篇直接显现的舒适字数阈值，使卡片首次浮出即具备可读高度，避免 1 行窄条再拉扯。 */
    const val INITIAL_MIN_CHARS = 68

    /** 遇到首个段落换行（`\n\n`）时即可显现的最低正文字数。 */
    const val INITIAL_MIN_CHARS_ON_PARAGRAPH = 18

    /** 相邻两次段落/结构提交之间的最小静止阅读间隔。 */
    const val MIN_PARAGRAPH_BEAT_MS = 460L

    /** 单段长文无换段时的句界推进节拍。 */
    const val LONG_PARAGRAPH_BEAT_MS = 720L
}

internal data class CalmStreamDecision(
    val commitLength: Int,
    val retryDelayMs: Long,
)

/**
 * 计算当前时刻应当提交到浮窗界面的字符长度。
 *
 * - 非流式或已结束：立即提交全文（`retryDelayMs = 0`）；
 * - 开篇阶段：优先等到首个段落/足够字数或到达 [CalmStreamPolicy.INITIAL_MAX_WAIT_MS]；
 * - 后续阶段：在静止间隔之后优先按段落/列表项边界提交，长段无换行时在句末标点平稳切分，
 *   并避开未闭合的行内加粗/代码标记，避免短暂暴露残缺 Markdown 语法。
 */
internal fun decideCalmStreamCommit(
    committedLength: Int,
    fullText: String,
    isStreaming: Boolean,
    elapsedSinceLastCommitMs: Long,
): CalmStreamDecision {
    val total = fullText.length
    if (!isStreaming) {
        return CalmStreamDecision(commitLength = total, retryDelayMs = 0L)
    }
    val safeCommitted = committedLength.coerceIn(0, total)
    if (total == safeCommitted) {
        return CalmStreamDecision(commitLength = safeCommitted, retryDelayMs = 0L)
    }
    val elapsed = elapsedSinceLastCommitMs.coerceAtLeast(0L)

    if (safeCommitted == 0) {
        val trimmed = fullText.trimStart()
        if (trimmed.isEmpty()) {
            return CalmStreamDecision(commitLength = 0, retryDelayMs = 0L)
        }
        val paragraphEnd = findParagraphBoundaryAfter(fullText, startIndex = 0, minNonBlankChars = CalmStreamPolicy.INITIAL_MIN_CHARS_ON_PARAGRAPH)
        if (paragraphEnd != null && (paragraphEnd >= CalmStreamPolicy.INITIAL_MIN_CHARS || elapsed >= CalmStreamPolicy.INITIAL_MAX_WAIT_MS / 2)) {
            return CalmStreamDecision(commitLength = paragraphEnd, retryDelayMs = 0L)
        }
        if (trimmed.length >= CalmStreamPolicy.INITIAL_MIN_CHARS) {
            val cleanEnd = findCleanSentenceBoundary(fullText, startIndex = 0, minChars = CalmStreamPolicy.INITIAL_MIN_CHARS_ON_PARAGRAPH)
            if (cleanEnd != null) {
                return CalmStreamDecision(commitLength = cleanEnd, retryDelayMs = 0L)
            }
            if (elapsed >= CalmStreamPolicy.INITIAL_MAX_WAIT_MS) {
                return CalmStreamDecision(commitLength = avoidTrailingMarkdownFragment(fullText, total), retryDelayMs = 0L)
            }
        }
        if (elapsed >= CalmStreamPolicy.INITIAL_MAX_WAIT_MS) {
            val cleanEnd = avoidTrailingMarkdownFragment(fullText, total).takeIf { it > 0 } ?: total
            return CalmStreamDecision(commitLength = cleanEnd, retryDelayMs = 0L)
        }
        return CalmStreamDecision(
            commitLength = 0,
            retryDelayMs = (CalmStreamPolicy.INITIAL_MAX_WAIT_MS - elapsed).coerceAtLeast(16L),
        )
    }

    if (elapsed < CalmStreamPolicy.MIN_PARAGRAPH_BEAT_MS) {
        return CalmStreamDecision(
            commitLength = safeCommitted,
            retryDelayMs = (CalmStreamPolicy.MIN_PARAGRAPH_BEAT_MS - elapsed).coerceAtLeast(16L),
        )
    }

    val paragraphEnd = findLastBlockBoundary(fullText, safeCommitted)
    if (paragraphEnd != null && hasNonBlankContent(fullText, safeCommitted, paragraphEnd)) {
        return CalmStreamDecision(commitLength = paragraphEnd, retryDelayMs = 0L)
    }

    if (elapsed < CalmStreamPolicy.LONG_PARAGRAPH_BEAT_MS) {
        return CalmStreamDecision(
            commitLength = safeCommitted,
            retryDelayMs = (CalmStreamPolicy.LONG_PARAGRAPH_BEAT_MS - elapsed).coerceAtLeast(16L),
        )
    }

    val sentenceEnd = findCleanSentenceBoundary(fullText, startIndex = safeCommitted, minChars = 1)
    if (sentenceEnd != null && sentenceEnd > safeCommitted) {
        return CalmStreamDecision(commitLength = sentenceEnd, retryDelayMs = 0L)
    }
    val safeEnd = avoidTrailingMarkdownFragment(fullText, total)
    val chosen = if (safeEnd > safeCommitted) safeEnd else total
    return CalmStreamDecision(commitLength = chosen, retryDelayMs = 0L)
}

/**
 * 将正在流式输出的末尾回复按 [CalmStreamPolicy] 投影为从容分拍的展示消息列表。
 */
@Composable
internal fun rememberCalmDisplayMessages(
    messages: List<AgentChatMessageUi>,
    isStreaming: Boolean,
): List<AgentChatMessageUi> {
    val activeStreaming = remember(messages, isStreaming) {
        if (!isStreaming) null
        else messages.lastOrNull { it is AgentMessageUi && it.isStreaming } as? AgentMessageUi
    }
    val activeId = activeStreaming?.id
    val activeContent = activeStreaming?.content.orEmpty()

    var committedLength by remember(activeId) { mutableIntStateOf(0) }
    var firstSeenUptimeMs by remember(activeId) { mutableLongStateOf(0L) }
    var lastCommitUptimeMs by remember(activeId) { mutableLongStateOf(0L) }

    LaunchedEffect(activeId, activeContent, isStreaming) {
        if (activeId == null) return@LaunchedEffect
        if (activeContent.isEmpty()) {
            committedLength = 0
            firstSeenUptimeMs = 0L
            lastCommitUptimeMs = 0L
            return@LaunchedEffect
        }
        val now = SystemClock.uptimeMillis()
        if (firstSeenUptimeMs == 0L) {
            firstSeenUptimeMs = now
        }
        if (committedLength > activeContent.length) {
            committedLength = activeContent.length
        }

        while (true) {
            val currentNow = SystemClock.uptimeMillis()
            val baseline = if (committedLength == 0) firstSeenUptimeMs else lastCommitUptimeMs
            val decision = decideCalmStreamCommit(
                committedLength = committedLength,
                fullText = activeContent,
                isStreaming = isStreaming,
                elapsedSinceLastCommitMs = currentNow - baseline,
            )
            if (decision.commitLength > committedLength) {
                committedLength = decision.commitLength
                lastCommitUptimeMs = currentNow
                if (committedLength >= activeContent.length) break
                continue
            }
            if (decision.retryDelayMs <= 0L) break
            delay(decision.retryDelayMs)
        }
    }

    return remember(messages, activeId, committedLength, isStreaming) {
        if (activeId == null || !isStreaming) {
            messages
        } else {
            messages.map { message ->
                if (message is AgentMessageUi && message.id == activeId) {
                    val safeLen = committedLength.coerceIn(0, message.content.length)
                    if (safeLen == message.content.length) {
                        message
                    } else {
                        message.copy(content = message.content.substring(0, safeLen))
                    }
                } else {
                    message
                }
            }
        }
    }
}

private fun findParagraphBoundaryAfter(
    text: String,
    startIndex: Int,
    minNonBlankChars: Int,
): Int? {
    var nonBlank = 0
    var i = startIndex
    while (i < text.length) {
        if (!text[i].isWhitespace()) nonBlank++
        if (nonBlank >= minNonBlankChars && text[i] == '\n') {
            if (i + 1 < text.length && text[i + 1] == '\n') {
                return i + 2
            }
            if (startsStructuredLine(text, i + 1)) {
                return i + 1
            }
        }
        i++
    }
    return null
}

private fun findLastBlockBoundary(text: String, startIndex: Int): Int? {
    var lastBoundary: Int? = null
    var i = startIndex
    while (i < text.length) {
        if (text[i] == '\n') {
            if (i + 1 < text.length && text[i + 1] == '\n') {
                lastBoundary = i + 2
                i += 2
                continue
            }
            if (startsStructuredLine(text, i + 1)) {
                lastBoundary = i + 1
            }
        }
        i++
    }
    return lastBoundary
}

private fun startsStructuredLine(text: String, lineStart: Int): Boolean {
    if (lineStart >= text.length) return false
    var i = lineStart
    while (i < text.length && (text[i] == ' ' || text[i] == '\t')) i++
    if (i >= text.length) return false
    val c = text[i]
    if (c == '#' || c == '>' || c == '`') return true
    if ((c == '-' || c == '*' || c == '+' || c == '•') && i + 1 < text.length && text[i + 1] == ' ') {
        return true
    }
    if (c.isDigit()) {
        var j = i
        while (j < text.length && text[j].isDigit()) j++
        if (j + 1 < text.length && text[j] == '.' && text[j + 1] == ' ') return true
    }
    return false
}

private fun findCleanSentenceBoundary(text: String, startIndex: Int, minChars: Int): Int? {
    var lastMajor: Int? = null
    var lastMinor: Int? = null
    val floorIndex = (startIndex + minChars - 1).coerceAtLeast(startIndex)
    for (i in floorIndex until text.length) {
        val c = text[i]
        when (c) {
            '。', '！', '？', '!', '?', '\n' -> {
                val end = i + 1
                if (end == text.length || !isMidInlineMarkdown(text, end)) {
                    lastMajor = end
                }
            }
            '；', ';', '，', ',' -> {
                val end = i + 1
                if (!isMidInlineMarkdown(text, end)) {
                    lastMinor = end
                }
            }
        }
    }
    return lastMajor ?: lastMinor
}

private fun hasNonBlankContent(text: String, start: Int, end: Int): Boolean {
    for (i in start until end.coerceAtMost(text.length)) {
        if (!text[i].isWhitespace()) return true
    }
    return false
}

private fun isMidInlineMarkdown(text: String, endIndex: Int): Boolean {
    val lineStart = text.lastIndexOf('\n', (endIndex - 1).coerceAtLeast(0)) + 1
    var boldToggle = 0
    var codeToggle = 0
    var i = lineStart
    while (i < endIndex) {
        if (text[i] == '`') {
            codeToggle++
        } else if (codeToggle % 2 == 0 && i + 1 < endIndex && text[i] == '*' && text[i + 1] == '*') {
            boldToggle++
            i += 2
            continue
        }
        i++
    }
    return boldToggle % 2 != 0 || codeToggle % 2 != 0
}

private fun avoidTrailingMarkdownFragment(text: String, proposedEnd: Int): Int {
    var end = proposedEnd.coerceIn(0, text.length)
    while (end > 0 && (text[end - 1] == '*' || text[end - 1] == '`' || text[end - 1] == '#')) {
        end--
    }
    return end
}
