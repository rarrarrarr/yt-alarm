package com.ytalarm.alarm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResumeRingTest {
    private val now = 1_000_000_000L

    @Test fun justCutOffResumes() = assertTrue(AlarmRules.ringsLate(now - 1_000, now))
    @Test fun atOnceResumes() = assertTrue(AlarmRules.ringsLate(now, now))
    @Test fun justUnderAnHourResumes() = assertTrue(AlarmRules.ringsLate(now - AlarmRules.LATE_MS + 1, now))
    @Test fun anHourOldDoesNot() = assertFalse(AlarmRules.ringsLate(now - AlarmRules.LATE_MS, now))
    @Test fun noRingDoesNot() = assertFalse(AlarmRules.ringsLate(0, now))
    // The clock was put back since: when it began can't be trusted.
    @Test fun startInTheFutureDoesNot() = assertFalse(AlarmRules.ringsLate(now + 60_000, now))
}
