package io.github.mangi.eta.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SteppedAnimationClockTest {
    @Test
    fun pulseBreathesBetweenBoundsAndBack() {
        assertEquals(0.55f, pulseAlpha(0f, minAlpha = 0.55f), 0.001f)
        assertEquals(1f, pulseAlpha(0.5f, minAlpha = 0.55f), 0.001f)
        assertEquals(pulseAlpha(0.25f, 0.55f), pulseAlpha(0.75f, 0.55f), 0.001f)
        assertTrue(pulseAlpha(0.999f, 0.55f) < 0.56f)
        assertEquals(0.85f, pulseAlpha(0.5f, minAlpha = 0.36f, maxAlpha = 0.85f), 0.001f)
    }

    @Test
    fun phaseStaysInUnitRangeEvenForNegativeTime() {
        assertEquals(0.25f, steppedPhase(400_000_000L, periodMs = 1_600), 0.0001f)
        assertEquals(0.75f, steppedPhase(-400_000_000L, periodMs = 1_600), 0.0001f)
    }
}
