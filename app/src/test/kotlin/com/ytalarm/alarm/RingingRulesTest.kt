package com.ytalarm.alarm

import android.app.NotificationManager.INTERRUPTION_FILTER_ALARMS
import android.app.NotificationManager.INTERRUPTION_FILTER_ALL
import android.app.NotificationManager.INTERRUPTION_FILTER_NONE
import android.app.NotificationManager.INTERRUPTION_FILTER_PRIORITY
import android.app.NotificationManager.Policy.PRIORITY_CATEGORY_ALARMS
import android.app.NotificationManager.Policy.PRIORITY_CATEGORY_MEDIA
import com.ytalarm.alarm.AlarmRules.PLAYING
import com.ytalarm.alarm.AlarmRules.SCREEN_GRACE_MS
import com.ytalarm.alarm.AlarmRules.STALL_MS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.ytalarm.now

class ToneNeededTest {
    private val start = 1_000_000L

    /** Defaults describe an alarm going well: screen up, video playing and audible, just now. */
    private fun tone(
        now: Long = start + 10_000,
        lastProgressAt: Long = now - 1_000,
        screenVisible: Boolean = true,
        videoFailed: Boolean = false,
        silenced: Boolean = false,
        toneSince: Long? = null,
    ) = AlarmRules.toneNeeded(now, start, lastProgressAt, screenVisible, videoFailed, silenced, toneSince)

    @Test fun videoPlayingNoTone() = assertFalse(tone())

    @Test fun screenGetsGracePeriodToAppear() =
        assertFalse(tone(now = start + SCREEN_GRACE_MS, screenVisible = false, lastProgressAt = start))

    @Test fun screenNotShownAfterGracePeriod() =
        assertTrue(tone(now = start + SCREEN_GRACE_MS + 1, screenVisible = false, lastProgressAt = start))

    @Test fun screenLeftLater() = assertTrue(tone(screenVisible = false))

    // --- why, for the log's TONE line ---

    private fun why(
        lastProgressAt: Long = start + 9_000,
        screenVisible: Boolean = true,
        videoFailed: Boolean = false,
        silenced: String? = null,
        toneSince: Long? = null,
    ) = AlarmRules.toneReason(start + 10_000, start, lastProgressAt, screenVisible, videoFailed, silenced, toneSince)

    @Test fun reasons() {
        assertNull(why())
        assertEquals("no screen", why(screenVisible = false))
        assertEquals("video failed", why(videoFailed = true))
        assertEquals("stalled", why(lastProgressAt = start + 10_000 - STALL_MS - 1))
        assertEquals("headphones", why(silenced = "headphones"))
        assertEquals("not back yet", why(toneSince = start + 9_500))
    }

    // The first that applies: leaving the screen explains a stall that follows it.
    @Test fun firstReasonWins() = assertEquals("no screen", why(screenVisible = false, lastProgressAt = start, silenced = "headphones"))

    @Test fun videoFailed() = assertTrue(tone(videoFailed = true))

    @Test fun silenced() = assertTrue(tone(silenced = true))

    @Test fun stalledAtLimitNoTone() = assertFalse(tone(now = start + 60_000, lastProgressAt = start + 60_000 - STALL_MS))

    @Test fun stalledPastLimit() = assertTrue(tone(now = start + 60_000, lastProgressAt = start + 60_000 - STALL_MS - 1))

    // Back from Home to a paused video: the screen is up and the stall limit isn't reached, but the
    // tone that started when the screen was left stays on until the video moves again.
    @Test fun toneStaysUntilVideoMovesAgain() {
        val now = start + 30_000
        assertTrue(tone(now = now, lastProgressAt = now - 8_000, toneSince = now - 6_000))
        assertFalse(tone(now = now, lastProgressAt = now - 500, toneSince = now - 6_000))
    }

    @Test fun progressAtSameMomentAsToneDoesNotCount() =
        assertTrue(tone(now = start + 30_000, lastProgressAt = start + 25_000, toneSince = start + 25_000))

    // The service sets lastProgressAt = startedAt, so a video that never starts rings the tone after STALL_MS.
    @Test fun videoNeverStarts() {
        assertFalse(tone(now = start + STALL_MS, lastProgressAt = start))
        assertTrue(tone(now = start + STALL_MS + 1, lastProgressAt = start))
    }
}

class VideoProgressTest {
    @Test fun playingAndMoved() = assertTrue(AlarmRules.isProgress(PLAYING, 12.5, 11.5))
    @Test fun playingButStuck() = assertFalse(AlarmRules.isProgress(PLAYING, 12.5, 12.5))
    @Test fun firstReport() = assertTrue(AlarmRules.isProgress(PLAYING, 0.0, -1.0))
    @Test fun pausedButMoved() = assertFalse(AlarmRules.isProgress(2, 12.5, 11.5)) // YT.PlayerState.PAUSED
    @Test fun buffering() = assertFalse(AlarmRules.isProgress(3, 12.5, 11.5)) // YT.PlayerState.BUFFERING
}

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

class DoNotDisturbTest {
    private val all = PRIORITY_CATEGORY_ALARMS or PRIORITY_CATEGORY_MEDIA

    @Test fun offAllowsMedia() = assertFalse(DoNotDisturb.blocksMedia(INTERRUPTION_FILTER_ALL, 0))
    @Test fun totalSilenceBlocksMedia() = assertTrue(DoNotDisturb.blocksMedia(INTERRUPTION_FILTER_NONE, all))
    @Test fun alarmsOnlyAllowsMedia() = assertFalse(DoNotDisturb.blocksMedia(INTERRUPTION_FILTER_ALARMS, 0))
    @Test fun priorityWithMedia() = assertFalse(DoNotDisturb.blocksMedia(INTERRUPTION_FILTER_PRIORITY, all))
    @Test fun priorityWithoutMedia() =
        assertTrue(DoNotDisturb.blocksMedia(INTERRUPTION_FILTER_PRIORITY, PRIORITY_CATEGORY_ALARMS))

    @Test fun priorityPolicyUnknownBlocksMedia() = assertTrue(DoNotDisturb.blocksMedia(INTERRUPTION_FILTER_PRIORITY, null))
    @Test fun offPolicyUnknownAllowsMedia() = assertFalse(DoNotDisturb.blocksMedia(INTERRUPTION_FILTER_ALL, null))

    @Test fun alarmsAllowed() = assertFalse(DoNotDisturb.blocksAlarms(INTERRUPTION_FILTER_ALL, all))
    @Test fun alarmsNotInPriorityList() = assertTrue(DoNotDisturb.blocksAlarms(INTERRUPTION_FILTER_ALL, PRIORITY_CATEGORY_MEDIA))
    @Test fun alarmsPolicyUnknownNoWarning() = assertFalse(DoNotDisturb.blocksAlarms(INTERRUPTION_FILTER_ALL, null))
    @Test fun totalSilenceBlocksAlarms() = assertTrue(DoNotDisturb.blocksAlarms(INTERRUPTION_FILTER_NONE, all))
}

class StepsLeftTest {
    @Test fun offNeedsNone() = assertEquals(0, AlarmRules.stepsLeft(0, 0, 0, false))
    @Test fun countsDown() = assertEquals(4, AlarmRules.stepsLeft(6, 2, 60_000, false))
    @Test fun doneAtNeeded() = assertEquals(0, AlarmRules.stepsLeft(6, 6, 60_000, false))
    @Test fun extraStepsAreZeroNotNegative() = assertEquals(0, AlarmRules.stepsLeft(6, 9, 60_000, false))
    @Test fun escapeAfterTenMinutes() = assertEquals(0, AlarmRules.stepsLeft(6, 0, AlarmRules.WALK_ESCAPE_MS, true))
    @Test fun noEscapeJustBefore() = assertEquals(6, AlarmRules.stepsLeft(6, 0, AlarmRules.WALK_ESCAPE_MS - 1, true))
    @Test fun noEscapeWhenOff() = assertEquals(6, AlarmRules.stepsLeft(6, 0, 10 * AlarmRules.WALK_ESCAPE_MS, false))
}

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
