package com.ytalarm.alarm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

class AccelStepsTest {
    /** Feeds [seconds] of readings at 50 a second, as the accelerometer gives them; returns the steps counted. */
    private fun count(seconds: Double, reading: (Double) -> Double): Int {
        val steps = AccelSteps()
        var n = 0
        var t = 0.0
        while (t < seconds) {
            if (steps.add((t * 1000).toLong(), reading(t))) n++
            t += 0.02
        }
        return n
    }

    @Test fun walkingCountsEachStep() {
        // Walking with the phone in hand: about 2 steps a second, each a swing of a few m/s².
        val n = count(5.0) { t -> AccelSteps.GRAVITY + 3 * sin(2 * PI * 2 * t) }
        assertTrue("$n steps", n in 9..10)
    }

    @Test fun slowWalkingCounts() {
        val n = count(6.0) { t -> AccelSteps.GRAVITY + 2.5 * sin(2 * PI * 1 * t) }
        assertTrue("$n steps", n in 5..6)
    }

    @Test fun lyingStillCountsNothing() {
        val noise = Random(1)
        assertEquals(0, count(60.0) { AccelSteps.GRAVITY + noise.nextDouble(-0.5, 0.5) })
    }

    @Test fun oneBumpIsAtMostOneStep() {
        // Picking up the phone: one jolt, then still.
        val n = count(3.0) { t -> if (t in 1.0..1.3) AccelSteps.GRAVITY + 4 else AccelSteps.GRAVITY }
        assertTrue("$n steps", n <= 1)
    }

    @Test fun vibrationFasterThanStepsIsLimited() {
        // A 10 Hz shake: at most one step per MIN_STEP_MS.
        val n = count(2.0) { t -> AccelSteps.GRAVITY + 4 * sin(2 * PI * 10 * t) }
        assertTrue("$n steps", n <= (2000 / AccelSteps.MIN_STEP_MS).toInt())
    }
}
