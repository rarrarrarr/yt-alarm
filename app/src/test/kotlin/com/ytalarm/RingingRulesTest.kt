package com.ytalarm

import android.app.NotificationManager.INTERRUPTION_FILTER_ALARMS
import android.app.NotificationManager.INTERRUPTION_FILTER_ALL
import android.app.NotificationManager.INTERRUPTION_FILTER_NONE
import android.app.NotificationManager.INTERRUPTION_FILTER_PRIORITY
import android.app.NotificationManager.Policy.PRIORITY_CATEGORY_ALARMS
import android.app.NotificationManager.Policy.PRIORITY_CATEGORY_MEDIA
import com.ytalarm.Rules.PLAYING
import com.ytalarm.Rules.SCREEN_GRACE_MS
import com.ytalarm.Rules.STALL_MS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
    ) = Rules.toneNeeded(now, start, lastProgressAt, screenVisible, videoFailed, silenced, toneSince)

    @Test fun videoPlayingNoTone() = assertFalse(tone())

    @Test fun screenGetsGracePeriodToAppear() =
        assertFalse(tone(now = start + SCREEN_GRACE_MS, screenVisible = false, lastProgressAt = start))

    @Test fun screenNotShownAfterGracePeriod() =
        assertTrue(tone(now = start + SCREEN_GRACE_MS + 1, screenVisible = false, lastProgressAt = start))

    @Test fun screenLeftLater() = assertTrue(tone(screenVisible = false))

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
    @Test fun playingAndMoved() = assertTrue(Rules.isProgress(PLAYING, 12.5, 11.5))
    @Test fun playingButStuck() = assertFalse(Rules.isProgress(PLAYING, 12.5, 12.5))
    @Test fun firstReport() = assertTrue(Rules.isProgress(PLAYING, 0.0, -1.0))
    @Test fun pausedButMoved() = assertFalse(Rules.isProgress(2, 12.5, 11.5)) // YT.PlayerState.PAUSED
    @Test fun buffering() = assertFalse(Rules.isProgress(3, 12.5, 11.5)) // YT.PlayerState.BUFFERING
}

class RaisedVolumeTest {
    @Test fun lowIsRaisedTo80Percent() = assertEquals(12, Rules.raisedVolume(1, 15))
    @Test fun atTargetLeftAlone() = assertNull(Rules.raisedVolume(12, 15))
    @Test fun louderLeftAlone() = assertNull(Rules.raisedVolume(15, 15))
    @Test fun zeroIsRaised() = assertEquals(12, Rules.raisedVolume(0, 15))

    // 80% of 7 is 5.6: rounding down gave 5 (71%), so it rounds up to 6.
    @Test fun roundsUp() = assertEquals(6, Rules.raisedVolume(5, 7))

    @Test fun neverBelow80Percent() {
        for (max in 1..100) {
            val target = Rules.raisedVolume(0, max)!!
            assertTrue("max $max → $target", target * 5 >= max * 4 && target <= max)
        }
    }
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
    @Test fun offNeedsNone() = assertEquals(0, Rules.stepsLeft(0, 0, 0, false))
    @Test fun countsDown() = assertEquals(4, Rules.stepsLeft(6, 2, 60_000, false))
    @Test fun doneAtNeeded() = assertEquals(0, Rules.stepsLeft(6, 6, 60_000, false))
    @Test fun extraStepsAreZeroNotNegative() = assertEquals(0, Rules.stepsLeft(6, 9, 60_000, false))
    @Test fun escapeAfterTenMinutes() = assertEquals(0, Rules.stepsLeft(6, 0, Rules.WALK_ESCAPE_MS, true))
    @Test fun noEscapeJustBefore() = assertEquals(6, Rules.stepsLeft(6, 0, Rules.WALK_ESCAPE_MS - 1, true))
    @Test fun noEscapeWhenOff() = assertEquals(6, Rules.stepsLeft(6, 0, 10 * Rules.WALK_ESCAPE_MS, false))
}

class ResumeRingTest {
    private val now = 1_000_000_000L

    @Test fun justCutOffResumes() = assertTrue(Rules.resumeRing(now - 1_000, now))
    @Test fun atOnceResumes() = assertTrue(Rules.resumeRing(now, now))
    @Test fun justUnderAnHourResumes() = assertTrue(Rules.resumeRing(now - Rules.RESUME_MS + 1, now))
    @Test fun anHourOldDoesNot() = assertFalse(Rules.resumeRing(now - Rules.RESUME_MS, now))
    @Test fun noRingDoesNot() = assertFalse(Rules.resumeRing(0, now))
    // The clock was put back since: when it began can't be trusted.
    @Test fun startInTheFutureDoesNot() = assertFalse(Rules.resumeRing(now + 60_000, now))
}
