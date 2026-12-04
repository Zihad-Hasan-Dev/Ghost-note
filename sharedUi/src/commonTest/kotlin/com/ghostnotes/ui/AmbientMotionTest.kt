package com.ghostnotes.ui

import com.ghostnotes.ui.designsystem.ambientPhase
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Phase 10: the background glow drifts 0 → 1 → 0 over 48 s and moves invisibly little between two of its steps. */
class AmbientMotionTest {
    @Test
    fun driftGoesThereAndBackWithoutJumps() {
        assertEquals(0f, ambientPhase(0))
        assertEquals(1f, ambientPhase(24_000))
        assertEquals(0f, ambientPhase(48_000))
        assertEquals(0.5f, ambientPhase(36_000))
        var t = 0L
        while (t < 96_000) {
            val step = abs(ambientPhase(t + com.ghostnotes.shared.core.MotionPolicy.AMBIENT_FRAME_MS) - ambientPhase(t))
            assertTrue(step < 0.006f, "step at $t ms is $step")
            assertTrue(ambientPhase(t) in 0f..1f)
            t += 1_000
        }
    }
}
