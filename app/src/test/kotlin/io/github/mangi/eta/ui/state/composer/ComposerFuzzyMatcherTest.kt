package io.github.mangi.eta.ui.state.composer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposerFuzzyMatcherTest {

    @Test
    fun ordersExactPrefixBoundarySubstringSubsequenceStrictly() {
        val exact = ComposerFuzzyMatcher.match("compact", "/compact")!!
        val prefix = ComposerFuzzyMatcher.match("comp", "/compact")!!
        val camel = ComposerFuzzyMatcher.match("acib", "AgentChatInputBar.kt")!!
        val sub = ComposerFuzzyMatcher.match("Input", "AgentChatInputBar.kt")!!
        val subseq = ComposerFuzzyMatcher.match("agtr", "AgentChatInputBar.kt")!!

        assertTrue(exact.score > prefix.score)
        assertTrue(prefix.score > camel.score)
        assertTrue(camel.score > subseq.score)
        assertTrue(sub.score > subseq.score)
    }

    @Test
    fun returnsMergedHighlightRangesForTitleMatches() {
        val prefix = ComposerFuzzyMatcher.match("comp", "/compact")!!
        assertEquals(listOf(1..4), prefix.titleRanges)

        val multiTerm = ComposerFuzzyMatcher.match("chat bar", "AgentChatInputBar.kt")!!
        assertEquals(listOf(5..8, 14..16), multiTerm.titleRanges)
    }

    @Test
    fun matchesChineseAliasesWithoutPollutionOfTitleRanges() {
        val hit = ComposerFuzzyMatcher.match(
            query = "压缩",
            title = "/compact",
            aliases = listOf("压缩", "总结", "compact"),
        )
        assertNotNull(hit)
        assertTrue(hit!!.titleRanges.isEmpty())
    }

    @Test
    fun stripsSkillPrefixAndPrefersBareName() {
        val bare = ComposerFuzzyMatcher.matchSkill(
            query = "creator",
            skillId = "skill-creator",
            skillName = "skill-creator",
        )
        val prefixed = ComposerFuzzyMatcher.matchSkill(
            query = "skill:creator",
            skillId = "skill-creator",
            skillName = "skill-creator",
        )
        assertNotNull(bare)
        assertNotNull(prefixed)
        assertEquals(bare!!.score, prefixed!!.score)
        assertNull(ComposerFuzzyMatcher.matchSkill("nonexistent", "skill-creator", "skill-creator"))
    }
}
