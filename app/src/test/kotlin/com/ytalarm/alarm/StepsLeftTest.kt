package com.ytalarm.alarm

import org.junit.Assert.assertEquals
import org.junit.Test

class StepsLeftTest {
    @Test fun offNeedsNone() = assertEquals(0, AlarmRules.stepsLeft(0, 0, 0, false))
    @Test fun countsDown() = assertEquals(4, AlarmRules.stepsLeft(6, 2, 60_000, false))
    @Test fun doneAtNeeded() = assertEquals(0, AlarmRules.stepsLeft(6, 6, 60_000, false))
    @Test fun extraStepsAreZeroNotNegative() = assertEquals(0, AlarmRules.stepsLeft(6, 9, 60_000, false))
    @Test fun escapeAfterTenMinutes() = assertEquals(0, AlarmRules.stepsLeft(6, 0, AlarmRules.WALK_ESCAPE_MS, true))
    @Test fun noEscapeJustBefore() = assertEquals(6, AlarmRules.stepsLeft(6, 0, AlarmRules.WALK_ESCAPE_MS - 1, true))
    @Test fun noEscapeWhenOff() = assertEquals(6, AlarmRules.stepsLeft(6, 0, 10 * AlarmRules.WALK_ESCAPE_MS, false))
}
