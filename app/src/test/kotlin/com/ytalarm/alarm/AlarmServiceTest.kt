package com.ytalarm.alarm

import org.robolectric.annotation.Config
import javax.inject.Inject
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.android.testing.HiltAndroidTest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.media.AudioManager
import android.os.Looper
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import com.ytalarm.alarm.AlarmRules.PLAYING
import com.ytalarm.alarm.AlarmRules.SCREEN_GRACE_MS
import com.ytalarm.alarm.AlarmRules.STALL_MS
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.android.controller.ServiceController
import java.time.Duration
import com.ytalarm.settings.AlarmSettingsRepository
import com.ytalarm.ui.ring.RingActivity
import com.ytalarm.hiltFor
import com.ytalarm.awaitAppWork
import com.ytalarm.now
import com.ytalarm.editSaved
import androidx.datastore.preferences.core.longPreferencesKey

/**
 * The ringing alarm, run by Robolectric: the service, its watchdog on the (simulated) clock, the ring
 * screen, volumes and Do Not Disturb. The video itself can't play here; the tests report its position
 * the way the page's script does.
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
class AlarmServiceTest {
    @get:Rule(order = 0) val hilt = hiltFor(this)
    @Inject lateinit var settings: AlarmSettingsRepository
    @Inject lateinit var scheduler: AlarmScheduler
    @Inject lateinit var ringNotifications: RingNotifications
    @Inject lateinit var walk: WalkToStop
    @Inject lateinit var ringing: Ringing
    @Inject lateinit var log: com.ytalarm.alarmlog.AlarmLog
    // Finds the ring screen's Compose buttons, in whichever activity shows them.
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    private val app: Application = RuntimeEnvironment.getApplication()
    private val audio = app.getSystemService(AudioManager::class.java)
    private val notifications = app.getSystemService(NotificationManager::class.java)
    private lateinit var service: ServiceController<AlarmService>
    private var screen: ActivityController<RingActivity>? = null
    private var videoTime = 0.0

    private val sensors = app.getSystemService(android.hardware.SensorManager::class.java)
    private val accel = org.robolectric.shadows.SensorBuilder.newBuilder()
        .setType(android.hardware.Sensor.TYPE_ACCELEROMETER).build()

    // Robolectric's phone has no sensors unless given one; walk to stop needs one to ask for steps.
    @Before fun giveAccelerometer() = shadowOf(sensors).addSensor(accel)

    @Before fun quietPhone() {
        audio.setStreamVolume(AudioManager.STREAM_ALARM, 2, 0)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 3, 0)
    }

    // A ring left over would carry into the next test's.
    @After fun cleanUp() {
        ringing.current?.stopAlarm()
        awaitAppWork() // its write (ringEnded) must end with this test, not hang over into the next
        screen?.let { if (!it.get().isDestroyed) it.pause().stop().destroy() }
    }

    private fun ring(): AlarmService {
        service = Robolectric.buildService(AlarmService::class.java, Intent(app, AlarmService::class.java))
            .create().startCommand(0, 1)
        awaitAppWork()
        return service.get()
    }

    /** Opens the ring screen; [fromBanner]: as the fallback banner does (AlarmService.ringIntent). */
    private fun openScreen(fromBanner: Boolean = false): RingActivity {
        screen = Robolectric.buildActivity(RingActivity::class.java, AlarmService.ringIntent(app, fromBanner)).setup()
        // Lets Compose attach the screen's content, so the test rule can find it.
        shadowOf(Looper.getMainLooper()).idle()
        return screen!!.get()
    }

    /** Lets [seconds] pass on the main thread's clock, with the video playing and reporting each second if [playing]. */
    private fun pass(seconds: Int, playing: Boolean = false, muted: Boolean = false) {
        // The report comes mid-second, as on a phone: never in the same instant as the watchdog's check.
        repeat(seconds) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
            if (playing) ringing.videoPosition(PLAYING, ++videoTime, muted)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
            // Lets the ring screen redraw from what changed (it collects Ringing.state on Compose's clock).
            compose.mainClock.advanceTimeBy(1000)
        }
    }

    private fun plugInHeadphones() = shadowOf(audio).setOutputDevices(listOf(
        org.robolectric.shadows.AudioDeviceInfoBuilder.newBuilder()
            .setType(android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES).build(),
    ))

    private fun volume(stream: Int) = audio.getStreamVolume(stream) to audio.getStreamMaxVolume(stream)

    // --- starting ---

    @Test fun ringingIsForegroundWithFullScreenNotification() {
        val s = ring()
        assertSame(s, ringing.current)
        val n = shadowOf(s).lastForegroundNotification!!
        assertEquals(Notification.CATEGORY_ALARM, n.category)
        assertNotNull(n.fullScreenIntent)
        assertEquals(listOf("Snooze", "Stop"), n.actions.map { it.title })
    }

    @Test fun ringingRaisesVolumesAndStopRestoresThem() {
        val s = ring()
        for (stream in listOf(AudioManager.STREAM_ALARM, AudioManager.STREAM_MUSIC)) {
            val (now, max) = volume(stream)
            assertTrue("stream $stream at $now of $max", now * 5 >= max * 4)
        }
        s.stopAlarm()
        assertEquals(2, audio.getStreamVolume(AudioManager.STREAM_ALARM))
        assertEquals(3, audio.getStreamVolume(AudioManager.STREAM_MUSIC))
    }

    // As OnePlus phones do: the raise as the ring begins is refused, the app not being in front yet.
    @Test fun volumeRefusedAtFirstIsRaisedOnceTheScreenShows() {
        ring()
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 3, 0)
        audio.setStreamVolume(AudioManager.STREAM_ALARM, 2, 0)
        openScreen()
        for (stream in listOf(AudioManager.STREAM_ALARM, AudioManager.STREAM_MUSIC)) {
            val (now, max) = volume(stream)
            assertTrue("stream $stream at $now of $max", now * 5 >= max * 4)
        }
    }

    @Test fun volumeTurnedDownWhileRingingStaysDown() {
        ring()
        val s = openScreen()
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 4, 0) // the user's, with the screen showing
        // Home and back: the screen shows again.
        screen!!.pause().stop()
        screen!!.start().resume()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(4, audio.getStreamVolume(AudioManager.STREAM_MUSIC))
        assertSame(s, screen!!.get())
    }

    @Test fun louderVolumeLeftAlone() {
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_ALARM)
        audio.setStreamVolume(AudioManager.STREAM_ALARM, max, 0)
        ring().stopAlarm()
        assertEquals(max, audio.getStreamVolume(AudioManager.STREAM_ALARM))
    }

    @Test fun raiseVolumeOffLeavesThemAlone() {
        runBlocking { settings.setRaiseVolume(false) }
        ring()
        assertEquals(2, audio.getStreamVolume(AudioManager.STREAM_ALARM))
        assertEquals(3, audio.getStreamVolume(AudioManager.STREAM_MUSIC))
        assertTrue(runBlocking { settings.raisedVolumes() }.isEmpty())
    }

    @Test fun vibratesWhileRinging() {
        val s = ring()
        assertTrue(vibrator().isVibrating)
        s.stopAlarm()
        assertFalse(vibrator().isVibrating)
    }

    @Test fun vibrateOffStaysStill() {
        runBlocking { settings.setVibrate(false) }
        ring()
        assertFalse(vibrator().isVibrating)
    }

    private fun vibrator() = shadowOf(app.getSystemService(android.os.VibratorManager::class.java).defaultVibrator)

    @Test fun raisesToTheChosenMinimum() {
        runBlocking { settings.setVolumeFloor(50) }
        val s = ring()
        val (now, max) = volume(AudioManager.STREAM_ALARM)
        assertEquals(AlarmRules.raisedVolume(2, max, 50), now)
        s.stopAlarm()
        assertEquals(2, audio.getStreamVolume(AudioManager.STREAM_ALARM))
    }

    @Test fun raisedVolumesAreSavedUntilStop() {
        val s = ring()
        val saved = runBlocking { settings.raisedVolumes() }
        assertEquals(setOf(AudioManager.STREAM_ALARM to 2, AudioManager.STREAM_MUSIC to 3), saved.map { it.stream to it.from }.toSet())
        s.stopAlarm()
        awaitAppWork()
        assertTrue(runBlocking { settings.raisedVolumes() }.isEmpty())
    }

    /** A ring the process ending cut off, [ago] ms ago, having raised the alarm volume from 2 to [to]. */
    private fun cutOffRing(ago: Long, to: Int) {
        audio.setStreamVolume(AudioManager.STREAM_ALARM, to, 0)
        settings.editSaved { it[longPreferencesKey("ringing_since")] = System.currentTimeMillis() - ago }
        runBlocking { settings.saveRaisedVolumes(listOf(RaisedVolume(AudioManager.STREAM_ALARM, 2, to))) }
    }

    @Test fun resumedRingPutsBackTheFirstVolume() {
        val (_, max) = volume(AudioManager.STREAM_ALARM)
        cutOffRing(ago = 60_000L, to = max - 1)
        val s = ring() // resumed: the volume is up already, but 2 is still the one to go back to
        s.stopAlarm()
        assertEquals(2, audio.getStreamVolume(AudioManager.STREAM_ALARM))
    }

    @Test fun ringCutOffLongAgoPutsBackItsVolume() {
        val (_, max) = volume(AudioManager.STREAM_ALARM)
        cutOffRing(ago = AlarmRules.LATE_MS, to = max - 1)
        assertFalse(runBlocking { scheduler.resumeRing() })
        assertEquals(2, audio.getStreamVolume(AudioManager.STREAM_ALARM))
        assertTrue(runBlocking { settings.raisedVolumes() }.isEmpty())
    }

    @Test fun ringCutOffLongAgoLeavesAVolumeChangedSince() {
        val (_, max) = volume(AudioManager.STREAM_ALARM)
        cutOffRing(ago = AlarmRules.LATE_MS, to = max - 1)
        audio.setStreamVolume(AudioManager.STREAM_ALARM, 5, 0) // the user's, since
        runBlocking { scheduler.resumeRing() }
        assertEquals(5, audio.getStreamVolume(AudioManager.STREAM_ALARM))
        assertTrue(runBlocking { settings.raisedVolumes() }.isEmpty())
    }

    @Test fun startingRemovesFallbackBanner() {
        ringNotifications.postFallback()
        val banner = shadowOf(notifications).allNotifications.single()
        assertTrue(banner.flags and Notification.FLAG_INSISTENT != 0)
        ring()
        assertTrue(shadowOf(notifications).allNotifications.none { it.flags and Notification.FLAG_INSISTENT != 0 })
    }

    // --- when the tone plays ---

    @Test fun noScreenTonePlaysAfterGracePeriod() {
        val s = ring()
        pass((SCREEN_GRACE_MS / 1000).toInt() - 1)
        assertFalse(s.tonePlaying)
        pass(2)
        assertTrue(s.tonePlaying)
    }

    // Robolectric has no sounds, so every candidate fails to load: the generated beep has to cover it.
    @Test fun noSoundLoadsBeeps() {
        val s = ring()
        pass((SCREEN_GRACE_MS / 1000).toInt() + 1)
        assertTrue(s.beeping)
        s.stopAlarm()
        assertFalse(s.beeping)
    }

    @Test fun beepStopsWhenVideoPlays() {
        val s = ring()
        val ringScreen = openScreen()
        ringing.videoFailed()
        assertTrue(s.beeping)
        ringing.screenOpened {} // a new ring screen: clears the failure
        pass(1, playing = true)
        assertFalse(s.beeping)
    }

    @Test fun videoPlayingNoTone() {
        val s = ring()
        openScreen()
        pass(60, playing = true)
        assertFalse(s.tonePlaying)
    }

    @Test fun videoStallsThenRecovers() {
        val s = ring()
        openScreen()
        pass(5, playing = true)
        pass((STALL_MS / 1000).toInt() + 1)
        assertTrue(s.tonePlaying)
        pass(2, playing = true)
        assertFalse(s.tonePlaying)
    }

    @Test fun videoFailedTone() {
        val s = ring()
        openScreen()
        pass(2, playing = true)
        ringing.videoFailed()
        assertTrue(s.tonePlaying)
    }

    @Test fun mutedVideoTone() {
        val s = ring()
        openScreen()
        pass(3, playing = true, muted = true)
        assertTrue(s.tonePlaying)
    }

    @Test fun leavingScreenTone() {
        val s = ring()
        openScreen()
        pass(5, playing = true)
        screen!!.pause().stop() // Home or the power button
        assertTrue(s.tonePlaying)
        screen!!.start().resume() // back from the notification
        pass(1, playing = true)
        assertFalse(s.tonePlaying)
    }

    // Seen on the emulator: back from Home the video stayed paused, and the tone went quiet
    // until the 20 s stall check. It must keep going until the video moves.
    @Test fun backToPausedVideoKeepsTone() {
        val s = ring()
        openScreen()
        pass(5, playing = true)
        screen!!.pause().stop()
        pass(5)
        assertTrue(s.tonePlaying)
        screen!!.start().resume()
        repeat(15) {
            pass(1)
            assertTrue("second $it back", s.tonePlaying)
        }
        pass(1, playing = true)
        assertFalse(s.tonePlaying)
    }

    @Test fun doNotDisturbBlockingMediaTone() {
        val s = ring()
        openScreen()
        pass(2, playing = true)
        // Priority only, with alarms let through but not media. Changing these takes the DND permission.
        shadowOf(notifications).setNotificationPolicyAccessGranted(true)
        notifications.notificationPolicy =
            NotificationManager.Policy(NotificationManager.Policy.PRIORITY_CATEGORY_ALARMS, 0, 0)
        notifications.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
        pass(1, playing = true)
        assertTrue(s.tonePlaying)
    }

    @Test fun mediaVolumeZeroTone() {
        val s = ring()
        openScreen()
        pass(2, playing = true)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
        pass(1, playing = true)
        assertTrue(s.tonePlaying)
    }

    // Wired headphones: the streamed video's sound goes only to them, so the tone plays (on the speaker too)
    // although the video plays on. The log says why.
    @Test fun headphonesTone() {
        val s = ring()
        openScreen()
        pass(2, playing = true)
        assertFalse(s.tonePlaying)
        plugInHeadphones()
        pass(1, playing = true)
        assertTrue(s.tonePlaying)
        assertEquals("headphones", lines(TONE).single()["why"])
    }

    // --- stopping ---

    @Test fun stopButtonEndsEverything() {
        val s = ring()
        val ringScreen = openScreen()
        ringing.videoFailed()
        assertTrue(s.tonePlaying)
        button("STOP").performClick()
        assertNull(ringing.current)
        assertFalse(s.tonePlaying)
        assertTrue(ringScreen.isFinishing)
        assertTrue(shadowOf(s).isStoppedBySelf)
    }

    @Test fun notificationStopActionEndsEverything() {
        val s = ring()
        val ringScreen = openScreen()
        pass(5)
        val stop = notificationAction(s, "Stop")
        s.onStartCommand(shadowOf(stop).savedIntent, 0, 2)
        assertNull(ringing.current)
        assertFalse(s.tonePlaying)
        assertTrue(ringScreen.isFinishing)
        assertEquals(0L, settings.now().snoozedUntil)
    }

    /** The log's lines of [kind], once the writes under way have ended. */
    private fun lines(kind: com.ytalarm.alarmlog.LogKind): List<Map<String, Any>> {
        awaitAppWork()
        return runBlocking { log.recent() }.filter { it.kind == kind }.map { it.detail }
    }

    private val TONE = com.ytalarm.alarmlog.LogKind.TONE
    private val SOUND = com.ytalarm.alarmlog.LogKind.SOUND
    private val VOLUME = com.ytalarm.alarmlog.LogKind.VOLUME

    // Each change once, never each second's check; the beep, as Robolectric has no sounds.
    @Test fun toneLinesSayWhyAndWhenItStops() {
        val s = ring()
        openScreen()
        pass(5, playing = true)
        pass((STALL_MS / 1000).toInt() + 5)
        pass(3, playing = true)
        s.stopAlarm()
        assertEquals(listOf(mapOf("on" to true, "why" to "stalled"), mapOf<String, Any>("on" to false)), lines(TONE))
        assertEquals(listOf(mapOf<String, Any>("sound" to "beep")), lines(SOUND))
        assertEquals(s.ringId, runBlocking { log.recent() }.first { it.kind == TONE }.ring)
    }

    @Test fun toneReasonsInTheLog() {
        ring()
        pass((SCREEN_GRACE_MS / 1000).toInt() + 1)
        assertEquals("no screen", lines(TONE).single()["why"])
    }

    @Test fun mutedVideoIsTheReason() {
        ring()
        openScreen()
        pass(3, playing = true, muted = true)
        assertEquals("video muted", lines(TONE).single()["why"])
    }

    @Test fun doNotDisturbIsTheReason() {
        ring()
        openScreen()
        pass(2, playing = true)
        shadowOf(notifications).setNotificationPolicyAccessGranted(true)
        notifications.notificationPolicy =
            NotificationManager.Policy(NotificationManager.Policy.PRIORITY_CATEGORY_ALARMS, 0, 0)
        notifications.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
        pass(1, playing = true)
        assertEquals("do not disturb", lines(TONE).single()["why"])
    }

    @Test fun volumeLinesRaiseAndPutBack() {
        val s = ring()
        val (mediaTo, _) = volume(AudioManager.STREAM_MUSIC)
        val (alarmTo, _) = volume(AudioManager.STREAM_ALARM)
        s.stopAlarm()
        assertEquals(
            listOf(
                mapOf("action" to "raise", "mediaFrom" to 3L, "mediaTo" to mediaTo.toLong(), "alarmFrom" to 2L, "alarmTo" to alarmTo.toLong()),
                mapOf("action" to "put back", "mediaFrom" to 3L, "mediaTo" to mediaTo.toLong(), "alarmFrom" to 2L, "alarmTo" to alarmTo.toLong()),
            ),
            lines(VOLUME),
        )
    }

    // As volumeRefusedAtFirstIsRaisedOnceTheScreenShows: the line says which needed raising again.
    @Test fun volumeRaisedAgainIsLogged() {
        ring()
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 3, 0)
        openScreen()
        val again = lines(VOLUME).single { it["action"] == "raise again" }
        assertEquals(3L, again["mediaFrom"])
        assertFalse(again.containsKey("alarmFrom"))
        assertFalse(again.containsKey("refused"))
    }

    /** The detail of the log's STOPPED line, the ring's last. */
    private fun stoppedLine(): Map<String, Any> {
        awaitAppWork()
        return runBlocking { log.recent() }.single { it.kind == com.ytalarm.alarmlog.LogKind.STOPPED }.detail
    }

    @Test fun notificationStopIsLoggedAsSuch() {
        val s = ring()
        openScreen()
        pass(5)
        s.onStartCommand(shadowOf(notificationAction(s, "Stop")).savedIntent, 0, 2)
        val line = stoppedLine()
        assertEquals("notification", line["how"])
        assertTrue("rang ${line["rangMs"]} ms", (line["rangMs"] as Long) >= 5000)
    }

    @Test fun walkToStopLogsTheSteps() {
        runBlocking { settings.setWalkToStop(true) }
        runBlocking { settings.setWalkSteps(2) }
        ring()
        openScreen()
        walk.stepTaken()
        walk.stepTaken()
        ringing.stop()
        assertEquals(2L, stoppedLine()["steps"])
        assertFalse(stoppedLine().containsKey("escaped"))
    }

    @Test fun walkToStopEscapeIsLogged() {
        runBlocking { settings.setWalkToStop(true) }
        runBlocking { settings.setWalkEscape(true) }
        ring()
        openScreen()
        pass((AlarmRules.WALK_ESCAPE_MS / 1000).toInt())
        ringing.stop()
        assertEquals(0L, stoppedLine()["steps"])
        assertEquals(true, stoppedLine()["escaped"])
    }

    // --- snoozing ---

    @Test fun snoozeButtonShowsLengthEndsAlarmAndRingsAgain() {
        runBlocking { settings.setSnoozeMinutes(3) }
        val s = ring()
        val ringScreen = openScreen()
        val before = System.currentTimeMillis()
        button("Snooze 3 min").performClick()
        awaitAppWork() // saving the snooze, then stopping
        val after = System.currentTimeMillis()
        assertNull(ringing.current)
        assertFalse(s.tonePlaying)
        assertTrue(ringScreen.isFinishing)
        val at = app.getSystemService(android.app.AlarmManager::class.java).nextAlarmClock!!.triggerTime
        assertTrue(at in before + 3 * 60_000..after + 3 * 60_000)
        assertEquals(at, settings.now().snoozedUntil)
    }

    @Test fun snoozeLengthDefaultsTo8Minutes() {
        ring()
        openScreen()
        button("Snooze 8 min").assertExists()
    }

    @Test fun notificationSnoozeActionSnoozes() {
        val s = ring()
        val ringScreen = openScreen()
        val snooze = notificationAction(s, "Snooze")
        s.onStartCommand(shadowOf(snooze).savedIntent, 0, 2)
        awaitAppWork() // saving the snooze, then stopping
        assertNull(ringing.current)
        assertTrue(ringScreen.isFinishing)
        assertTrue(settings.now().snoozedUntil > System.currentTimeMillis() + 7 * 60_000)
    }

    // --- walk to stop ---

    @Test fun walkToStopKeepsStopOffUntilStepsWalked() {
        runBlocking { settings.setWalkToStop(true) }
        runBlocking { settings.setWalkSteps(3) }
        val s = ring()
        openScreen()
        pass(1)
        button("Walk 3 more steps").assertIsNotEnabled().performClick()
        assertSame(s, ringing.current)
        // Each step shows at once (Ringing.state), with no time passing.
        walk.stepTaken()
        walk.stepTaken()
        compose.waitForIdle()
        button("Walk 1 more step").assertIsNotEnabled()
        walk.stepTaken()
        compose.waitForIdle()
        button("STOP").assertIsEnabled().performClick()
        assertNull(ringing.current)
    }

    @Test fun walkToStopHasNoStopInNotification() {
        runBlocking { settings.setWalkToStop(true) }
        val s = ring()
        assertEquals(listOf("Snooze"), shadowOf(s).lastForegroundNotification!!.actions.map { it.title })
        // A Stop action from an older notification doesn't skip the walk either.
        s.onStartCommand(Intent(app, AlarmService::class.java).setAction("com.ytalarm.STOP"), 0, 2)
        assertSame(s, ringing.current)
    }

    @Test fun walkToStopStillSnoozes() {
        runBlocking { settings.setWalkToStop(true) }
        val s = ring()
        openScreen()
        button("Snooze 8 min").performClick()
        awaitAppWork() // saving the snooze, then stopping
        assertNull(ringing.current)
        assertFalse(s.tonePlaying)
    }

    @Test fun snoozeNeedingStepsWaitsForThem() {
        runBlocking { settings.setWalkToStop(true) }
        runBlocking { settings.setWalkToSnooze(true) }
        runBlocking { settings.setWalkSteps(2) }
        val s = ring()
        assertTrue(shadowOf(s).lastForegroundNotification!!.actions.isNullOrEmpty())
        openScreen()
        pass(1)
        button("Snooze 8 min").assertIsNotEnabled().performClick()
        s.onStartCommand(Intent(app, AlarmService::class.java).setAction("com.ytalarm.SNOOZE"), 0, 2)
        assertSame(s, ringing.current)
        assertEquals(0L, settings.now().snoozedUntil)
        walk.stepTaken()
        walk.stepTaken()
        pass(1)
        button("Snooze 8 min").assertIsEnabled().performClick()
        awaitAppWork() // saving the snooze, then stopping
        assertNull(ringing.current)
        assertTrue(settings.now().snoozedUntil > 0)
    }

    @Test fun snoozeNeedingStepsIgnoredWithoutWalkToStop() {
        runBlocking { settings.setWalkToSnooze(true) }
        val s = ring()
        assertEquals(listOf("Snooze", "Stop"), shadowOf(s).lastForegroundNotification!!.actions.map { it.title })
        openScreen()
        button("Snooze 8 min").performClick()
        awaitAppWork() // saving the snooze, then stopping
        assertNull(ringing.current)
    }

    @Test fun walkToStopUnlocksAfterTenMinutesIfChosen() {
        runBlocking { settings.setWalkToStop(true) }
        runBlocking { settings.setWalkEscape(true) }
        val s = ring()
        openScreen()
        runBlocking { settings.setWalkToSnooze(true) } // read when the alarm began: still off for this one
        pass((AlarmRules.WALK_ESCAPE_MS / 1000).toInt())
        assertEquals(0, ringing.stepsLeft)
        assertTrue(ringing.snoozeAllowed)
        button("STOP").assertIsEnabled()
    }

    @Test fun walkToStopNeverUnlocksByDefault() {
        runBlocking { settings.setWalkToStop(true) }
        runBlocking { settings.setWalkToSnooze(true) }
        val s = ring()
        openScreen()
        pass(2 * (AlarmRules.WALK_ESCAPE_MS / 1000).toInt())
        assertEquals(settings.now().walkSteps, ringing.stepsLeft)
        assertFalse(ringing.snoozeAllowed)
        button("Walk 6 more steps").assertIsNotEnabled()
    }

    @Test fun walkToStopWithoutAnySensorAsksForNoSteps() {
        shadowOf(sensors).removeSensor(accel)
        runBlocking { settings.setWalkToStop(true) }
        val s = ring()
        assertEquals(0, ringing.stepsLeft)
    }

    @Test fun walkToStopCountsAccelerometerSteps() {
        runBlocking { settings.setWalkToStop(true) }
        val s = ring()
        val needed = ringing.stepsLeft
        // Two seconds of walking, 50 readings a second.
        for (i in 0 until 100) {
            val g = (AccelSteps.GRAVITY + 3 * Math.sin(2 * Math.PI * 2 * i / 50.0)).toFloat()
            val e = org.robolectric.shadows.SensorEventBuilder.newBuilder(accel, floatArrayOf(0f, 0f, g))
                .setTimestamp(i * 20_000_000L).build()
            shadowOf(sensors).sendSensorEventToListeners(e)
        }
        assertTrue("${ringing.stepsLeft} of $needed left", ringing.stepsLeft <= needed - 3)
    }

    private fun notificationAction(s: AlarmService, title: String) =
        shadowOf(s).lastForegroundNotification!!.actions.single { it.title == title }.actionIntent

    @Test fun ringingAgainDoesNotRestart() {
        val s = ring()
        service.startCommand(0, 2)
        awaitAppWork()
        assertSame(s, ringing.current)
    }

    /** Opened from the fallback banner: Android wouldn't start the service, so the screen does. */
    @Test fun screenStartsServiceWhenNotRinging() {
        openScreen(fromBanner = true)
        assertEquals(AlarmService::class.java.name, shadowOf(app).nextStartedService.component!!.className)
    }

    /**
     * Opened from the fallback banner, before anything rings: the screen stays open while the service starts, and
     * closes when that ring ends, as any ring screen does (Ringing.ended).
     */
    @Test fun screenOpenedBeforeTheRingClosesWhenItEnds() {
        val ringScreen = openScreen(fromBanner = true)
        assertFalse(ringScreen.isFinishing)
        val s = ring()
        assertFalse(ringScreen.isFinishing)
        s.onStartCommand(Intent(app, AlarmService::class.java).setAction(RingNotifications.ACTION_STOP), 0, 2)
        assertNull(ringing.current)
        assertTrue(ringScreen.isFinishing)
    }

    /**
     * Seen on the OnePlus: the ring screen opened again just as a ring ended (the app's main screen, behind it,
     * reopens it while a ring is under way). With nothing ringing and not from the banner, it closes, and doesn't
     * start the service: that rang all over again.
     */
    @Test fun screenOpenedWithNothingRingingClosesWithoutRinging() {
        val ringScreen = openScreen()
        assertTrue(ringScreen.isFinishing)
        assertNull(shadowOf(app).nextStartedService)
    }

    // Snooze rings on until the snooze is saved; the screen closing before then let the main screen behind it open
    // the ring screen again while the ring was still under way.
    @Test fun snoozeClosesTheScreenOnlyOnceTheRingHasEnded() {
        ring()
        val ringScreen = openScreen()
        button("Snooze 8 min").performClick()
        if (ringScreen.isFinishing) assertNull("closed while still ringing", ringing.current)
        awaitAppWork()
        assertNull(ringing.current)
        assertTrue(ringScreen.isFinishing)
    }

    @Test fun snoozeTappedTwiceSnoozesOnce() {
        ring()
        ringing.snooze()
        ringing.snooze()
        awaitAppWork()
        assertEquals(1, lines(com.ytalarm.alarmlog.LogKind.SET).count { it["alarm"] == "snooze" })
    }

    /** The ring screen's button showing [text]. */
    private fun button(text: String): SemanticsNodeInteraction = compose.onNode(hasText(text) and hasClickAction())
}
