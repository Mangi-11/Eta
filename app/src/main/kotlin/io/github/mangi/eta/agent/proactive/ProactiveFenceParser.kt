package io.github.mangi.eta.agent.proactive

import io.github.mangi.eta.data.model.FeedBriefCard
import io.github.mangi.eta.data.model.GoalCreatedCard
import io.github.mangi.eta.data.model.GoalUpdateCard
import io.github.mangi.eta.data.model.ProactiveMessageMeta
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.serialization.json.Json

/** 从原生卡片围栏提取可校验的数据，正文显示时使用同一套边界。 */
internal object ProactiveFenceParser {
    private val json = Json { ignoreUnknownKeys = true }
    private val opening = Regex("^ {0,3}(`{3,})[ \\t]*([^ \\t`]*)[^\\r\\n]*$")
    private val closing = Regex("^ {0,3}(`{3,})[ \\t]*$")
    private val tags = setOf("goal-update", "goal", "feed")
    private val feedTypes = setOf("brief", "reminder", "idea", "goal", "memory", "note")
    private const val MAX_BLOCK_CHARS = 16_000

    private val heartbeatAck = Regex("""(?i)(?<![\p{L}\p{N}_])HEARTBEAT_OK(?![\p{L}\p{N}_])""")
    private val quietPrefix = Regex("""^(?:>\s*)*(?:([*_`]+)\[quiet\]\1|\[quiet\])""", RegexOption.IGNORE_CASE)

    fun splitQuiet(text: String): Pair<Boolean, String> {
        val trimmed = text.trimStart()
        val normalized = trimmed.trim(::isDecoration)
        if (normalized.equals("quiet", ignoreCase = true) &&
            trimmed.contains("[quiet]", ignoreCase = true)
        ) return true to ""
        quietPrefix.find(trimmed)?.let { ack ->
            return true to trimmed.substring(ack.range.last + 1).trimStart { it.isWhitespace() || it in ":,-—" }
        }
        val candidate = trimmed.trimEnd()
        val ack = heartbeatAck.find(candidate) ?: return false to text
        val prefix = candidate.substring(0, ack.range.first)
        val suffix = candidate.substring(ack.range.last + 1)
        val prefixIsDecoration = prefix.all(::isDecoration)
        val suffixIsDecoration = suffix.all(::isDecoration)
        return when {
            prefixIsDecoration && suffixIsDecoration -> true to ""
            prefixIsDecoration -> false to suffix.trimStart { it.isWhitespace() || it in ":,-—" }
            suffixIsDecoration -> false to prefix.trimEnd()
            else -> false to text
        }
    }

    private fun isDecoration(char: Char): Boolean = char.isWhitespace() || char in "<>`" || when (char.category) {
        CharCategory.CONNECTOR_PUNCTUATION, CharCategory.DASH_PUNCTUATION,
        CharCategory.START_PUNCTUATION, CharCategory.END_PUNCTUATION,
        CharCategory.INITIAL_QUOTE_PUNCTUATION, CharCategory.FINAL_QUOTE_PUNCTUATION,
        CharCategory.OTHER_PUNCTUATION -> true
        else -> false
    }

    fun stripFences(text: String): String = scan(text) { _, _ -> }

    fun parse(text: String): ProactiveMessageMeta {
        val updates = mutableListOf<GoalUpdateCard>()
        val goals = mutableListOf<GoalCreatedCard>()
        val feed = mutableListOf<FeedBriefCard>()
        scan(text) { tag, content ->
            if (content.length > MAX_BLOCK_CHARS) return@scan
            runCatching {
                when (tag) {
                    "goal-update" -> if (updates.size < 10) {
                        val card = json.decodeFromString<GoalUpdateCard>(content)
                        require(card.goalId.isNotBlank() && card.goalId.length <= 160 && card.progress in 0..100)
                        require(card.status in setOf("on_track", "attention", "done"))
                        updates.add(card.copy(note = card.note.take(2000),
                            completedSteps = card.completedSteps.filter { it > 0 }.distinct().take(50)))
                    }
                    "goal" -> if (goals.size < 10) {
                        val card = json.decodeFromString<GoalCreatedCard>(content)
                        require(card.title.isNotBlank() && card.checkEveryHours >= 0)
                        parseTime(card.checkTime)
                        card.due?.takeIf(String::isNotBlank)?.let { require(LocalDate.parse(it).toString() == it) }
                        goals.add(card.copy(title = card.title.trim().take(160), why = card.why.take(2000),
                            category = card.category.take(80), due = card.due?.takeIf(String::isNotBlank),
                            steps = card.steps.map { it.trim().take(240) }.filter(String::isNotBlank).take(30),
                            goalId = null))
                    }
                    "feed" -> if (feed.size < 3) {
                        val card = json.decodeFromString<FeedBriefCard>(content)
                        require(card.title.isNotBlank() && card.body.isNotBlank() && card.type in feedTypes)
                        feed.add(card.copy(emoji = card.emoji.take(20), title = card.title.trim().take(160),
                            body = card.body.trim().take(3000), source = card.source.take(8).map { it.take(500) }))
                    }
                }
                Unit
            }
        }
        return ProactiveMessageMeta(updates, goals, feed)
    }

    fun parseTime(value: String): LocalTime {
        val parts = value.trim().split(':')
        require(parts.size == 2)
        return LocalTime.of(parts[0].toInt(), parts[1].toInt())
    }

    fun firstCheck(value: String?, zone: ZoneId): Long? {
        val text = value?.trim()?.takeIf(String::isNotEmpty) ?: return null
        return runCatching { Instant.parse(text).toEpochMilli() }.getOrNull()
            ?: runCatching { LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching { LocalDate.parse(text).atStartOfDay(zone).toInstant().toEpochMilli() }.getOrNull()
    }

    private fun scan(text: String, onFence: (String, String) -> Unit): String {
        val output = StringBuilder()
        var activeFenceLength = 0
        var activeTag: String? = null
        var removed = false
        val pending = StringBuilder()
        val lines = text.lineSequence().iterator()
        while (lines.hasNext()) {
            val line = lines.next()
            val separator = if (lines.hasNext()) "\n" else ""
            if (activeFenceLength == 0) {
                val match = opening.matchEntire(line)
                if (match != null) {
                    val language = match.groupValues[2].lowercase()
                    activeTag = when {
                        language.startsWith("eta-") -> language.removePrefix("eta-").takeIf { it in tags }
                        language.startsWith("nanomuse-") -> language.removePrefix("nanomuse-").takeIf { it in tags }
                        else -> null
                    }
                    activeFenceLength = match.groupValues[1].length
                    if (activeTag != null) removed = true
                    if (!lines.hasNext() && activeTag == null && language.length >= 4 &&
                        tags.any { "eta-$it".startsWith(language) || "nanomuse-$it".startsWith(language) }) {
                        removed = true
                        continue
                    }
                }
                if (activeTag == null) output.append(line).append(separator)
                continue
            }
            val end = closing.matchEntire(line)
            if (end != null && end.groupValues[1].length >= activeFenceLength) {
                val tag = activeTag
                if (tag == null) output.append(line).append(separator)
                else if (pending.length <= MAX_BLOCK_CHARS) onFence(tag, pending.toString())
                pending.clear()
                activeFenceLength = 0
                activeTag = null
            } else if (activeTag == null) {
                output.append(line).append(separator)
            } else if (pending.length <= MAX_BLOCK_CHARS) {
                pending.append(line.take(MAX_BLOCK_CHARS + 1 - pending.length)).append(separator)
            }
        }
        return if (removed) output.toString().trim() else text
    }
}
