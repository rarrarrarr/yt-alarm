package com.ytalarm.alarm

import androidx.media3.common.Player
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import javax.inject.Inject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import com.ytalarm.hiltFor
import com.ytalarm.settings.AlarmSettings

/**
 * Ringing on its own, with a fake ring in place of AlarmService: the ring screen's tokens, and the one place
 * that decides whether STOP and Snooze work.
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
class RingingTest {
    @get:Rule(order = 0) val hilt = hiltFor(this)
    @Inject lateinit var ringing: Ringing

    private class FakeRing(override var ready: Boolean = true) : RingControl {
        override val ringingVideo: String? = null
        override val ringSettings: AlarmSettings? = null
        override val videoPlayer: Player? = null
        override var tonePlaying = false
        var checks = 0
        var shown = 0
        var stops = 0
        override fun stopAlarm(how: String) { stops++ }
        override fun check() { checks++ }
        override fun screenShown() { shown++ }
    }

    // --- the screen's token ---

    @Test fun aReportWithAnOldTokenIsIgnored() {
        val ring = FakeRing()
        ringing.began(ring, 0)
        val old = ringing.screenOpened {}
        ringing.screenOpened {}
        ringing.screenVisible(old, true)
        assertFalse(ringing.screenVisible)
        assertEquals(0, ring.shown)
    }

    // The old screen's onDestroy can come after the new one's onCreate (a screen reopened from the notification).
    @Test fun anOldScreenClosingLeavesTheNewOne() {
        ringing.began(FakeRing(), 0)
        val old = ringing.screenOpened {}
        val new = ringing.screenOpened {}
        ringing.screenVisible(new, true)
        ringing.screenClosed(old)
        assertTrue(ringing.screenVisible)
    }

    @Test fun theScreenShowingRaisesVolumesAgainAndAsksTheWatchdog() {
        val ring = FakeRing()
        ringing.began(ring, 0)
        val token = ringing.screenOpened {}
        ringing.screenVisible(token, true)
        assertEquals(1, ring.shown)
        assertEquals(1, ring.checks)
    }

    @Test fun aNewScreenClearsTheOldOnesVideoFailure() {
        ringing.began(FakeRing(), 0)
        ringing.screenOpened {}
        ringing.videoFailed()
        assertTrue(ringing.videoFailed)
        ringing.screenOpened {}
        assertFalse(ringing.videoFailed)
    }

    // --- closing the screen ---

    @Test fun theRingEndingClosesTheScreen() {
        val ring = FakeRing()
        ringing.began(ring, 0)
        var closed = 0
        ringing.screenOpened { closed++ }
        ringing.ended(ring)
        assertNull(ringing.current)
        assertEquals(1, closed)
    }

    @Test fun aClosedScreenIsntClosedAgain() {
        val ring = FakeRing()
        ringing.began(ring, 0)
        var closed = 0
        val token = ringing.screenOpened { closed++ }
        ringing.screenClosed(token)
        ringing.ended(ring)
        assertEquals(0, closed)
    }

    // An extra start of the service that ends (an old notification's button) isn't the ring.
    @Test fun anotherRingEndingLeavesTheCurrentOne() {
        val ring = FakeRing()
        ringing.began(ring, 0)
        ringing.ended(FakeRing())
        assertSame(ring, ringing.current)
    }

    @Test fun stopEndsTheRingAndClosesTheScreen() {
        val ring = FakeRing()
        ringing.began(ring, 0)
        var closed = 0
        ringing.screenOpened { closed++ }
        ringing.stop()
        assertEquals(1, ring.stops)
        assertEquals(1, closed)
    }

    // --- STOP and Snooze ---

    @Test fun nothingRingingStopAndSnoozeWork() {
        assertTrue(ringing.stopAllowed)
        assertTrue(ringing.snoozeAllowed)
    }

    @Test fun notReadyStopAndSnoozeWait() {
        ringing.began(FakeRing(ready = false), 0)
        assertFalse(ringing.stopAllowed)
        assertFalse(ringing.snoozeAllowed)
    }

    @Test fun readyWithoutWalkingStopAndSnoozeWork() {
        ringing.began(FakeRing(), 0)
        assertTrue(ringing.stopAllowed)
        assertTrue(ringing.snoozeAllowed)
    }

    // --- what the screen shows ---

    @Test fun theStateFollowsTheRing() {
        assertEquals(RingState(), ringing.state.value)
        val ring = FakeRing(ready = false)
        ringing.began(ring, 0)
        assertFalse(ringing.state.value.ready)
        ring.ready = true
        ringing.publish()
        assertTrue(ringing.state.value.ready)
        ringing.ended(ring)
        assertEquals(RingState(), ringing.state.value)
    }

    // The tone playing before the video ever started: the screen says why.
    @Test fun toneBeforeTheVideoStartedShowsTheMessage() {
        val ring = FakeRing()
        ringing.began(ring, 0)
        ringing.screenOpened {}
        ring.tonePlaying = true
        ringing.publish()
        assertTrue(ringing.state.value.videoNotPlaying)
        ringing.videoPosition(AlarmRules.PLAYING, 1.0, false)
        ringing.videoPosition(AlarmRules.PLAYING, 2.0, false)
        assertFalse(ringing.state.value.videoNotPlaying)
    }
}
