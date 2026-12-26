package io.github.mangi.eta.ui.state.composer

/**
 * 跨源统一模糊匹配与评分器（纯 Kotlin，零外部依赖）：
 * - 统一评分标尺：精确(1000) > 前缀(800) > 词首/驼峰/CJK逐字(650) > 连续子串(500) > 顺序子序列(100..450)；
 * - 仅索引主标题与中英文短别名，不扫描冗长说明；
 * - Skill 自动剥离 `skill:` 前缀优先匹配裸名；
 * - 输出供 UI 高亮的闭合字符区间 `List<IntRange>`。
 */
internal data class ComposerMatchResult(
    val score: Int,
    val titleRanges: List<IntRange> = emptyList(),
)

internal object ComposerFuzzyMatcher {

    private const val SCORE_EXACT = 1_000
    private const val SCORE_PREFIX = 800
    private const val SCORE_WORD_BOUNDARY = 650
    private const val SCORE_SUBSTRING = 500
    private const val SCORE_SUBSEQUENCE_BASE = 180
    private const val SCORE_SUBSEQUENCE_CAP = 450

    /**
     * 对单个候选的标题与别名执行匹配（支持空格拆词 AND 过滤）。
     * 未命中返回 `null`。
     */
    fun match(
        query: String,
        title: String,
        aliases: List<String> = emptyList(),
        stripSkillPrefix: Boolean = false,
        penalty: Int = 0,
    ): ComposerMatchResult? {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return ComposerMatchResult(score = 1 - penalty)

        val effectiveQuery = if (stripSkillPrefix && trimmed.startsWith("skill:", ignoreCase = true)) {
            trimmed.substringAfter(':').trim()
        } else {
            trimmed
        }
        if (effectiveQuery.isEmpty()) {
            return ComposerMatchResult(score = SCORE_PREFIX - penalty)
        }

        val terms = effectiveQuery.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (terms.isEmpty()) return ComposerMatchResult(score = 1 - penalty)

        val titleResult = matchMultiTerms(terms, title)
        val bestAliasScore = aliases
            .asSequence()
            .filter { it.isNotBlank() }
            .mapNotNull { alias -> matchMultiTerms(terms, alias)?.score }
            .maxOrNull()

        return when {
            titleResult != null && bestAliasScore != null -> {
                val chosenScore = maxOf(titleResult.score, bestAliasScore - 20)
                ComposerMatchResult(
                    score = (chosenScore - penalty).coerceAtLeast(1),
                    titleRanges = titleResult.titleRanges,
                )
            }
            titleResult != null -> ComposerMatchResult(
                score = (titleResult.score - penalty).coerceAtLeast(1),
                titleRanges = titleResult.titleRanges,
            )
            bestAliasScore != null -> ComposerMatchResult(
                score = (bestAliasScore - 20 - penalty).coerceAtLeast(1),
                titleRanges = emptyList(),
            )
            else -> null
        }
    }

    /** 专用于 Skill：支持用户键入裸名（`creator`）或 `skill:creator`。 */
    fun matchSkill(
        query: String,
        skillId: String,
        skillName: String,
        aliases: List<String> = emptyList(),
    ): ComposerMatchResult? {
        val bareTitle = skillName.ifBlank { skillId }
        val allAliases = buildList {
            if (!skillId.equals(bareTitle, ignoreCase = true)) add(skillId)
            add("skill:$skillId")
            addAll(aliases)
        }
        val bareMatch = match(
            query = query,
            title = bareTitle,
            aliases = allAliases,
            stripSkillPrefix = true,
        )
        if (bareMatch != null) return bareMatch
        return match(
            query = query,
            title = bareTitle,
            aliases = allAliases,
            stripSkillPrefix = false,
        )
    }

    private fun matchMultiTerms(
        terms: List<String>,
        candidate: String,
    ): ComposerMatchResult? {
        if (candidate.isBlank()) return null
        val collectedRanges = mutableListOf<IntRange>()
        var totalScore = 0
        for (term in terms) {
            val single = matchSingleTerm(term, candidate) ?: return null
            totalScore += single.score
            collectedRanges += single.titleRanges
        }
        val avgScore = totalScore / terms.size
        // 较短、更聚焦的标题轻微加分。
        val lengthBonus = (24 - candidate.length).coerceIn(0, 24)
        return ComposerMatchResult(
            score = avgScore + lengthBonus,
            titleRanges = mergeRanges(collectedRanges),
        )
    }

    private fun matchSingleTerm(
        term: String,
        candidate: String,
    ): ComposerMatchResult? {
        val q = term.lowercase()
        val c = candidate.lowercase()

        // 1. 精确匹配（忽略前导 `/` 或 `@`）
        val cStripped = c.trimStart('/', '@')
        val leadingTrim = c.length - cStripped.length
        if (c == q) {
            return ComposerMatchResult(SCORE_EXACT, listOf(0 until candidate.length))
        }
        if (leadingTrim > 0 && cStripped == q) {
            return ComposerMatchResult(SCORE_EXACT - 5, listOf(leadingTrim until candidate.length))
        }

        // 2. 前缀匹配
        if (c.startsWith(q)) {
            return ComposerMatchResult(SCORE_PREFIX, listOf(0 until q.length))
        }
        if (leadingTrim > 0 && cStripped.startsWith(q)) {
            return ComposerMatchResult(SCORE_PREFIX - 5, listOf(leadingTrim until (leadingTrim + q.length)))
        }

        // 3. 词首 / 驼峰边界连续子串匹配
        val boundarySub = findBoundarySubstring(q, candidate, c)
        if (boundarySub != null) {
            return ComposerMatchResult(SCORE_WORD_BOUNDARY, listOf(boundarySub))
        }

        // 4. 任意位置连续子串匹配
        val subIndex = c.indexOf(q)
        if (subIndex >= 0) {
            val positionPenalty = subIndex.coerceAtMost(40)
            return ComposerMatchResult(
                score = SCORE_SUBSTRING - positionPenalty,
                titleRanges = listOf(subIndex until (subIndex + q.length)),
            )
        }

        // 5. 顺序子序列匹配（含词首/驼峰/连续段奖励，支持 CJK 逐字跳字）
        return matchSubsequence(q, candidate, c)
    }

    private fun findBoundarySubstring(
        q: String,
        original: String,
        lower: String,
    ): IntRange? {
        var searchFrom = 0
        while (searchFrom < lower.length) {
            val idx = lower.indexOf(q, startIndex = searchFrom)
            if (idx < 0) return null
            if (isWordBoundary(original, idx)) {
                return idx until (idx + q.length)
            }
            searchFrom = idx + 1
        }
        return null
    }

    private fun matchSubsequence(
        q: String,
        original: String,
        lower: String,
    ): ComposerMatchResult? {
        val indices = IntArray(q.length)
        var qi = 0
        var ci = 0
        while (qi < q.length && ci < lower.length) {
            if (lower[ci] == q[qi]) {
                indices[qi] = ci
                qi++
            }
            ci++
        }
        if (qi < q.length) return null

        // 若全落在词首/驼峰/CJK 字符上，提升至词首分档。
        var boundaryHits = 0
        var consecutiveHits = 0
        for (k in indices.indices) {
            val pos = indices[k]
            if (isWordBoundary(original, pos) || isCjk(original[pos])) {
                boundaryHits++
            }
            if (k > 0 && indices[k] == indices[k - 1] + 1) {
                consecutiveHits++
            }
        }
        val span = (indices.last() - indices.first() + 1).coerceAtLeast(1)
        val densityBonus = ((q.length * 60) / span).coerceIn(0, 60)
        val rawScore = if (boundaryHits == q.length && q.length >= 2) {
            SCORE_WORD_BOUNDARY - (span - q.length).coerceIn(0, 60)
        } else {
            (SCORE_SUBSEQUENCE_BASE + consecutiveHits * 28 + boundaryHits * 22 + densityBonus)
                .coerceAtMost(SCORE_SUBSEQUENCE_CAP)
        }

        val ranges = indices.map { it..it }
        return ComposerMatchResult(
            score = rawScore,
            titleRanges = mergeRanges(ranges),
        )
    }

    private fun isWordBoundary(text: String, index: Int): Boolean {
        if (index <= 0) return true
        val cur = text[index]
        val prev = text[index - 1]
        if (prev == '/' || prev == '\\' || prev == '-' || prev == '_' || prev == '.' || prev == ':' || prev.isWhitespace()) {
            return true
        }
        // 驼峰边界：小写/数字 后接 大写
        if (cur.isUpperCase() && (prev.isLowerCase() || prev.isDigit())) return true
        return false
    }

    private fun isCjk(ch: Char): Boolean {
        val code = ch.code
        return code in 0x4E00..0x9FFF || code in 0x3400..0x4DBF || code in 0xF900..0xFAFF
    }

    private fun mergeRanges(ranges: List<IntRange>): List<IntRange> {
        if (ranges.size <= 1) return ranges
        val sorted = ranges
            .filter { !it.isEmpty() }
            .sortedWith(compareBy<IntRange> { it.first }.thenBy { it.last })
        if (sorted.isEmpty()) return emptyList()
        val merged = mutableListOf(sorted[0])
        for (i in 1 until sorted.size) {
            val next = sorted[i]
            val prev = merged.last()
            if (next.first <= prev.last + 1) {
                merged[merged.lastIndex] = prev.first..maxOf(prev.last, next.last)
            } else {
                merged += next
            }
        }
        return merged
    }
}
