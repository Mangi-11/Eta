package io.github.mangi.eta.agent.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScrollEvidenceContractTest {
    @Test
    fun `undefined accessibility delta is not movement or mismatch`() {
        val delta = ScrollEvidenceContract.normalizeAccessibilityDelta(-1)

        assertNull(delta)
        assertEquals(
            ScrollEvidence.UNVERIFIED,
            ScrollEvidenceContract.classify(
                direction = ScrollDirection.DOWN,
                delta = delta,
                movementSource = ScrollMovementSource.EVENT,
                atBoundary = false,
            ),
        )
    }

    @Test
    fun `classifies event tree boundary content turnover and mismatch evidence`() {
        assertEquals(
            ScrollEvidence.MOVED_BY_EVENT,
            classify(delta = 20),
        )
        assertEquals(
            ScrollEvidence.MOVED_BY_ANCHOR_MOTION,
            classify(delta = 20, source = ScrollMovementSource.ANCHOR_MOTION),
        )
        assertEquals(
            ScrollEvidence.MOVED_BY_CONTENT_CHANGE,
            ScrollEvidenceContract.classify(
                direction = ScrollDirection.DOWN,
                delta = null,
                movementSource = null,
                atBoundary = false,
                contentChanged = true,
            ),
        )
        assertEquals(
            ScrollEvidence.AT_BOUNDARY,
            classify(delta = null, boundary = true),
        )
        assertEquals(
            ScrollEvidence.DIRECTION_MISMATCH,
            classify(delta = -20),
        )
    }

    @Test
    fun `substantial forward anchor motion overrides minor opposite event jitter`() {
        val (delta, source) = ScrollEvidenceContract.resolveMovement(
            direction = ScrollDirection.UP,
            eventDelta = 8,
            anchorDelta = -620,
        )

        assertEquals(-620, delta)
        assertEquals(ScrollMovementSource.ANCHOR_MOTION, source)
    }

    @Test
    fun `substantial content turnover detects full page feed replacement`() {
        val before = listOf(
            "|TextView||旧帖子一|",
            "|TextView||旧帖子二|",
            "|TextView||公共顶栏|",
        )
        val afterReplaced = listOf(
            "|TextView||新帖子三|",
            "|TextView||新帖子四|",
            "|TextView||公共顶栏|",
        )
        val afterSame = listOf(
            "|TextView||旧帖子一|",
            "|TextView||旧帖子二|",
            "|TextView||公共顶栏|",
        )

        assertTrue(ScrollEvidenceContract.hasSubstantialContentTurnover(before, afterReplaced))
        assertFalse(ScrollEvidenceContract.hasSubstantialContentTurnover(before, afterSame))
    }

    private fun classify(
        delta: Int?,
        source: ScrollMovementSource = ScrollMovementSource.EVENT,
        boundary: Boolean = false,
    ): ScrollEvidence = ScrollEvidenceContract.classify(
        direction = ScrollDirection.DOWN,
        delta = delta,
        movementSource = source,
        atBoundary = boundary,
    )
}
