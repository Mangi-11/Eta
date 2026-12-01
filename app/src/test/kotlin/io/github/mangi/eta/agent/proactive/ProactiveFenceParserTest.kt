package io.github.mangi.eta.agent.proactive

import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProactiveFenceParserTest {
    private fun fence(tag: String, json: String) = "```$tag\n$json\n```"

    @Test
    fun parsesBothTagFamiliesAndValidatesStructuredFields() {
        val text = listOf(
            "今日进度",
            fence("nanomuse-goal-update", """{"goal_id":"abc","progress":42,"status":"on_track","note":"done 1","completed_steps":[1,0,1,2]}"""),
            fence("eta-goal-update", """{"goal_id":"bad","progress":101,"status":"done"}"""),
            fence("eta-goal", """{"title":"Read books","due":"2027-01-15","check_time":"8:35","steps":[" first ",""],"first_check":"baseline"}"""),
            fence("nanomuse-goal", """{"title":"bad","check_time":"25:00"}"""),
            fence("eta-feed", """{"emoji":"📅","title":"Today","type":"brief","body":"Appointment","source":["calendar"]}"""),
        ).joinToString("\r\n")
        val cards = ProactiveFenceParser.parse(text)
        assertEquals(listOf(1, 2), cards.goalUpdates.single().completedSteps)
        assertEquals(42, cards.goalUpdates.single().progress)
        assertEquals(listOf("first"), cards.goalsCreated.single().steps)
        assertEquals("baseline", cards.goalsCreated.single().firstCheck)
        assertEquals(listOf("calendar"), cards.feed.single().source)
        assertEquals("今日进度", ProactiveFenceParser.stripFences(text))
    }

    @Test
    fun stripsTrailingPartialFenceAndKeepsOrdinaryCode() {
        val ordinary = fence("kotlin", "val answer = 42")
        val text = "Text\n$ordinary\n```eta-feed\n{\"title\":"
        assertEquals("Text\n$ordinary", ProactiveFenceParser.stripFences(text))
        assertTrue(ProactiveFenceParser.parse(text).isEmpty)
        val fencedExample = "````markdown\n${fence("eta-feed", "{}")}\n````"
        assertEquals(fencedExample, ProactiveFenceParser.stripFences(fencedExample))
    }

    @Test
    fun capsValidFeedPostsAndRecognizesOnlyLeadingQuiet() {
        val text = (1..5).joinToString("\n") {
            fence(if (it % 2 == 0) "eta-feed" else "nanomuse-feed",
                """{"title":"$it","type":"brief","body":"post"}""")
        }
        assertEquals(listOf("1", "2", "3"), ProactiveFenceParser.parse(text).feed.map { it.title })
        assertEquals(true to "still fine", ProactiveFenceParser.splitQuiet("\n [QuIeT] :—, still fine"))
        assertEquals(false to "x [quiet]", ProactiveFenceParser.splitQuiet("x [quiet]"))
        assertFalse(ProactiveFenceParser.splitQuiet("[ quieter ]").first)
        assertEquals(Instant.parse("2027-01-15T08:35:00Z").toEpochMilli(),
            ProactiveFenceParser.firstCheck("2027-01-15T08:35", ZoneOffset.UTC))
    }
}
