package com.ytalarm.alarm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RaisedVolumeTest {
    @Test fun lowIsRaisedTo80Percent() = assertEquals(12, AlarmRules.raisedVolume(1, 15, 80))
    @Test fun atTargetLeftAlone() = assertNull(AlarmRules.raisedVolume(12, 15, 80))
    @Test fun louderLeftAlone() = assertNull(AlarmRules.raisedVolume(15, 15, 80))
    @Test fun zeroIsRaised() = assertEquals(12, AlarmRules.raisedVolume(0, 15, 80))

    // 80% of 7 is 5.6: rounding down gave 5 (71%), so it rounds up to 6.
    @Test fun roundsUp() = assertEquals(6, AlarmRules.raisedVolume(5, 7, 80))

    @Test fun otherMinimum() = assertEquals(8, AlarmRules.raisedVolume(3, 15, 50))
    @Test fun fullMeansMax() = assertEquals(15, AlarmRules.raisedVolume(14, 15, 100))

    // A minimum: louder than it is never turned down.
    @Test fun lowMinimumNeverLowers() = assertNull(AlarmRules.raisedVolume(5, 15, 10))

    @Test fun neverBelowThePercentage() {
        for (percent in 10..100 step 10) for (max in 1..100) {
            val target = AlarmRules.raisedVolume(0, max, percent)!!
            assertTrue("$percent% of $max → $target", target * 100 >= max * percent && target <= max)
        }
    }

    @Test fun savedAndRead() {
        val v = RaisedVolume(4, 2, 12)
        assertEquals(v, RaisedVolume.decode(v.encode()))
    }

    @Test fun damagedIsIgnored() {
        assertNull(RaisedVolume.decode("4:2"))
        assertNull(RaisedVolume.decode("4:x:12"))
        assertNull(RaisedVolume.decode(""))
    }

    @Test fun putBackLaterIfStillAsLeft() = assertTrue(AlarmRules.restoreLater(RaisedVolume(4, 2, 12), 12))
    @Test fun changedSinceIsTheUsers() = assertFalse(AlarmRules.restoreLater(RaisedVolume(4, 2, 12), 9))
}
