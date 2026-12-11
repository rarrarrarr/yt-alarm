package com.ytalarm.alarm

import com.ytalarm.alarm.AlarmRules.SCREEN_GRACE_MS
import com.ytalarm.alarm.AlarmRules.STALL_MS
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
