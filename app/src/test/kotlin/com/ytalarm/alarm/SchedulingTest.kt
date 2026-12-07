package com.ytalarm.alarm

import org.robolectric.annotation.Config
import org.junit.Rule
import javax.inject.Inject
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.android.testing.HiltAndroidTest
import android.app.AlarmManager
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.time.ZoneId
import java.util.TimeZone
import com.ytalarm.AlarmService
import com.ytalarm.MainActivity
import com.ytalarm.AlarmReceiver
import com.ytalarm.BootReceiver
import com.ytalarm.RingActivity
import com.ytalarm.settings.AlarmSettings
import com.ytalarm.settings.AlarmSettingsRepository
import com.ytalarm.videos.VideoLibrary
import com.ytalarm.hiltFor
import com.ytalarm.editSaved
import com.ytalarm.saved
import com.ytalarm.oldAlarmFile
import com.ytalarm.awaitAppWork
import com.ytalarm.now

/** Scheduling against Robolectric's AlarmManager, and the receivers that keep the alarm set. */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
class SchedulingTest {
    @get:Rule(order = 0) val hilt = hiltFor(this)
    @Inject lateinit var settings: AlarmSettingsRepository
    @Inject lateinit var scheduler: AlarmScheduler
    @Inject lateinit var library: VideoLibrary
    private val app: Application = RuntimeEnvironment.getApplication()
    private val am = app.getSystemService(AlarmManager::class.java)
    private val zone = TimeZone.getDefault()

    // BootReceiver and opening the app queue downloads (Downloads.queueAll), which needs WorkManager. Without it
    // that work fails after the test has ended, and the failure turns up in a later test.
    @Before fun startWorkManager() = WorkManagerTestInitHelper.initializeTestWorkManager(app)

    @After fun restoreZone() = TimeZone.setDefault(zone)

    private fun expected(hour: Int, minute: Int) =
        AlarmRules.nextRing(hour, minute, System.currentTimeMillis(), ZoneId.systemDefault())

    /** The receiver the scheduled alarm will fire. */
    @Suppress("DEPRECATION") // the operation field has no getter replacement in Robolectric 4.18
    private fun firedReceiver() =
        shadowOf(shadowOf(am).peekNextScheduledAlarm()!!.operation).savedIntent.component!!.className

    @Test fun enableSetsAlarmClock() {
        val next = runBlocking { scheduler.enable(6, 45) }
        assertEquals(expected(6, 45), next)
        // setAlarmClock (not setExact): it shows as the phone's next alarm and survives Doze.
        assertEquals(next, am.nextAlarmClock!!.triggerTime)
        assertEquals(AlarmReceiver::class.java.name, firedReceiver())
        assertTrue(settings.now().enabled)
    }

    @Test fun disableCancels() {
        runBlocking { scheduler.enable(6, 45) }
        runBlocking { scheduler.disable() }
        assertNull(shadowOf(am).peekNextScheduledAlarm())
        assertNull(am.nextAlarmClock)
    }

    @Test fun scheduleNextWhenDisabledDoesNothing() {
        assertEquals(-1, runBlocking { scheduler.scheduleNext() })
        assertNull(shadowOf(am).peekNextScheduledAlarm())
    }

    @Test fun testAlarmDoesNotReplaceDaily() {
        val daily = runBlocking { scheduler.enable(6, 45) }
        val before = System.currentTimeMillis() // the wall clock keeps running in Robolectric
        scheduler.testIn(10)
        val after = System.currentTimeMillis()
        val times = shadowOf(am).scheduledAlarms.map { it.triggerAtMs }
        assertEquals(2, times.size)
        assertTrue(daily in times)
        assertTrue(times.any { it in before + 10_000..after + 10_000 })
    }

    @Test fun ringSchedulesTomorrowAndStartsService() {
        runBlocking { scheduler.enable(6, 45) }
        shadowOf(am).scheduledAlarms.clear() // it has fired
        AlarmReceiver().onReceive(app, Intent())
        awaitAppWork()
        assertNotNull(shadowOf(am).peekNextScheduledAlarm())
        assertEquals(AlarmService::class.java.name, shadowOf(app).nextStartedService.component!!.className)
    }

    /** After a reboot the setting is still saved but Android has forgotten the alarm. */
    @Test fun bootReschedules() {
        settings.editSaved {
            it[booleanPreferencesKey("enabled")] = true
            it[intPreferencesKey("hour")] = 5
            it[intPreferencesKey("minute")] = 30
        }
        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        awaitAppWork()
        assertEquals(expected(5, 30), am.nextAlarmClock!!.triggerTime)
    }

    /** Opens the main screen, as tapping the app's icon does. */
    private fun openApp() {
        Robolectric.buildActivity(MainActivity::class.java).setup()
        awaitAppWork()
    }

    // As after a reinstall with the settings restored, or a force stop: on in the settings, nothing scheduled.
    @Test fun openingTheAppSetsTheAlarmAgain() {
        settings.editSaved {
            it[booleanPreferencesKey("enabled")] = true
            it[intPreferencesKey("hour")] = 5
            it[intPreferencesKey("minute")] = 30
        }
        assertNull(am.nextAlarmClock)
        openApp()
        assertEquals(expected(5, 30), am.nextAlarmClock!!.triggerTime)
        assertEquals(AlarmReceiver::class.java.name, firedReceiver())
    }

    @Test fun openingTheAppWithTheAlarmOffSetsNothing() {
        openApp()
        assertNull(am.nextAlarmClock)
    }

    /** It's exported: an intent another app sends it, with no action or another one, must do nothing. */
    @Test fun bootReceiverIgnoresOtherActions() {
        settings.editSaved {
            it[booleanPreferencesKey("enabled")] = true
            it[intPreferencesKey("hour")] = 5
            it[intPreferencesKey("minute")] = 30
        }
        BootReceiver().onReceive(app, Intent())
        awaitAppWork()
        BootReceiver().onReceive(app, Intent("com.example.SPOOF"))
        awaitAppWork()
        assertNull(am.nextAlarmClock)
    }

    @Test fun bootWhenDisabledSchedulesNothing() {
        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        awaitAppWork()
        assertNull(shadowOf(am).peekNextScheduledAlarm())
    }

    @Test fun timeZoneChangeMovesAlarmToLocalTime() {
        TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))
        val inNewYork = runBlocking { scheduler.enable(7, 0) }
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"))
        BootReceiver().onReceive(app, Intent(Intent.ACTION_TIMEZONE_CHANGED))
        awaitAppWork()
        val inTokyo = am.nextAlarmClock!!.triggerTime
        assertEquals(expected(7, 0), inTokyo)
        assertTrue(inTokyo != inNewYork)
    }

    /** The manifest must keep sending these to BootReceiver, or the alarm is silently lost. */
    @Test fun bootReceiverIsRegistered() {
        for (action in BootReceiver.ACTIONS) {
            val found = app.packageManager.queryBroadcastReceivers(Intent(action).setPackage(app.packageName), 0)
            assertEquals(action, listOf(BootReceiver::class.java.name), found.map { it.activityInfo.name })
        }
    }

    /** Before the first unlock after a reboot, only these can run; the alarm needs all of them. */
    @Suppress("DEPRECATION") // Robolectric doesn't support the ComponentInfoFlags versions yet
    @Test fun ringingRunsBeforeFirstUnlock() {
        val pm = app.packageManager
        assertTrue(pm.getReceiverInfo(ComponentName(app, BootReceiver::class.java), 0).directBootAware)
        assertTrue(pm.getReceiverInfo(ComponentName(app, AlarmReceiver::class.java), 0).directBootAware)
        assertTrue(pm.getServiceInfo(ComponentName(app, AlarmService::class.java), 0).directBootAware)
        assertTrue(pm.getActivityInfo(ComponentName(app, RingActivity::class.java), 0).directBootAware)
    }

    /** Settings saved by an older version, in normal storage, are moved where they can be read before unlock. */
    @Test fun oldSettingsMoved() {
        app.getSharedPreferences("alarm", Context.MODE_PRIVATE).edit()
            .putBoolean("enabled", true).putInt("hour", 5).putInt("minute", 15).putString("video", "abcdefghijk")
            .commit()
        assertTrue(settings.now().enabled)
        assertEquals(5, settings.now().hour)
        assertEquals(15, settings.now().minute)
        assertEquals("abcdefghijk", settings.now().wakeVideo)
        assertFalse("gone from normal storage", File(app.dataDir, "shared_prefs/alarm.xml").exists())
        assertTrue(deviceStorageFile().exists())
    }

    private fun deviceStorageFile() =
        File(app.createDeviceProtectedStorageContext().filesDir, "datastore/alarm.preferences_pb")

    /**
     * An update from the version before DataStore: every setting it kept in its SharedPreferences file is
     * there, and the file goes.
     */
    @Test fun settingsMoveFromSharedPreferences() {
        oldAlarmFile(app).edit()
            .putBoolean("enabled", true).putInt("hour", 6).putInt("minute", 45)
            .putString("wake_video", "bbbbbbbbbbb").putBoolean("shuffle", true)
            .putStringSet("shuffle_excluded", setOf("ccccccccccc", "ddddddddddd"))
            .putBoolean("save_videos", false).putInt("quality", 1080).putBoolean("wifi_only", false)
            .putString("last_played", "eeeeeeeeeee").putInt("snooze_minutes", 12)
            .putLong("snooze_until", 1234L).putString("snooze_video", "fffffffffff")
            .putBoolean("walk_to_stop", true).putInt("walk_steps", 20).putBoolean("walk_escape", true)
            .putBoolean("walk_to_snooze", true)
            .commit()
        assertTrue(settings.now().enabled)
        assertEquals(6, settings.now().hour)
        assertEquals(45, settings.now().minute)
        assertEquals("bbbbbbbbbbb", settings.now().wakeVideo)
        assertTrue(settings.now().shuffle)
        assertEquals(setOf("ccccccccccc", "ddddddddddd"), settings.now().shuffleExcluded)
        assertFalse(settings.now().saveVideos)
        assertEquals(1080, settings.now().quality)
        assertFalse(settings.now().wifiOnly)
        assertEquals("eeeeeeeeeee", settings.now().lastPlayed)
        assertEquals(12, settings.now().snoozeMinutes)
        assertEquals(1234L, settings.now().snoozedUntil)
        assertTrue(settings.now().walkToStop)
        assertEquals(20, settings.now().walkSteps)
        assertTrue(settings.now().walkEscape)
        assertTrue(settings.now().walkToSnooze)
        assertEquals("fffffffffff", settings.saved()[stringPreferencesKey("snooze_video")])
        assertTrue("it had a wake-up video already: no default added", library.all().isEmpty())
        assertFalse("the old file goes", File(app.createDeviceProtectedStorageContext().dataDir, "shared_prefs/alarm.xml").exists())
        assertTrue(deviceStorageFile().exists())
    }

    /** The settings must be readable before the first unlock: in device-protected storage, never normal storage. */
    @Test fun settingsAreInDeviceStorage() {
        runBlocking { scheduler.enable(6, 45) }
        assertTrue(deviceStorageFile().exists())
        assertFalse(File(app.filesDir, "datastore/alarm.preferences_pb").exists())
    }

    // --- snooze ---

    @Test fun snoozeUsesSettingAndDefaultsTo8() {
        assertEquals(8, settings.now().snoozeMinutes)
        runBlocking { settings.setSnoozeMinutes(12) }
        assertEquals(12, settings.now().snoozeMinutes)
        val before = System.currentTimeMillis()
        val at = runBlocking { scheduler.snooze() }
        assertTrue(at in before + 12 * 60_000..System.currentTimeMillis() + 12 * 60_000)
        assertEquals(at, am.nextAlarmClock!!.triggerTime)
        assertEquals(AlarmReceiver::class.java.name, firedReceiver())
    }

    @Test fun snoozeDoesNotReplaceDaily() {
        val daily = runBlocking { scheduler.enable(6, 45) }
        val snoozed = runBlocking { scheduler.snooze() }
        val times = shadowOf(am).scheduledAlarms.map { it.triggerAtMs }
        assertEquals(setOf(daily, snoozed), times.toSet())
    }

    @Test fun bootRestoresSnooze() {
        val at = runBlocking { scheduler.snooze() }
        shadowOf(am).scheduledAlarms.clear() // the reboot forgot it
        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        awaitAppWork()
        assertEquals(at, am.nextAlarmClock!!.triggerTime)
    }

    @Test fun bootForgetsSnoozeWhoseTimePassed() {
        settings.editSaved { it[longPreferencesKey("snooze_until")] = System.currentTimeMillis() - 60_000 }
        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        awaitAppWork()
        assertNull(shadowOf(am).peekNextScheduledAlarm())
        assertEquals(0L, settings.now().snoozedUntil)
    }

    /** Rings as the alarm firing does: AlarmReceiver starts the service (which Robolectric only records). */
    private fun ring() {
        Robolectric.buildService(AlarmService::class.java, Intent(app, AlarmService::class.java)).create().startCommand(0, 1)
        awaitAppWork()
    }

    @After fun stopRinging() {
        AlarmService.instance?.stopAlarm()
        awaitAppWork() // its write (ringEnded) must end with this test, not hang over into the next
    }

    /** The service forgets the snooze that's ringing as it starts, before it chooses the video. */
    @Test fun snoozeRingingForgetsIt() {
        settings.editSaved { it[longPreferencesKey("snooze_until")] = System.currentTimeMillis() }
        ring()
        assertEquals(0L, settings.now().snoozedUntil)
    }

    @Test fun dailyRingingKeepsLaterSnooze() {
        val at = runBlocking { scheduler.snooze() }
        AlarmReceiver().onReceive(app, Intent())
        awaitAppWork()
        ring()
        assertEquals(at, settings.now().snoozedUntil)
    }

    @Test fun turnOffCancelsSnooze() {
        runBlocking { scheduler.enable(6, 45) }
        runBlocking { scheduler.snooze() }
        runBlocking { scheduler.disable() }
        assertNull(shadowOf(am).peekNextScheduledAlarm())
        assertEquals(0L, settings.now().snoozedUntil)
    }

    // --- a ring cut off by the process ending (an app update, low memory, a reboot) ---

    private val ringingSince = longPreferencesKey("ringing_since")
    private val ringingVideo = stringPreferencesKey("ringing_video")

    /**
     * As the process ending while ringing leaves it: the ring's record, never cleared by STOP or Snooze.
     * Returns when it began.
     */
    private fun cutOffRing(ago: Long, video: String = "cccccccccc1"): Long {
        val since = System.currentTimeMillis() - ago
        settings.editSaved {
            it[ringingSince] = since
            it[ringingVideo] = video
        }
        return since
    }

    /** [time] is now, give or take the few milliseconds Robolectric's clock moves during a test. */
    private fun assertNow(time: Long?) =
        assertTrue("$time isn't now", time != null && Math.abs(System.currentTimeMillis() - time) < 2_000)

    @Test fun ringingRecordsItAndStopForgetsIt() {
        ring()
        assertNow(settings.saved()[ringingSince])
        AlarmService.instance!!.stopAlarm()
        awaitAppWork()
        assertNull(settings.saved()[ringingSince])
        assertNull(settings.saved()[ringingVideo])
    }

    @Test fun snoozeForgetsTheRing() {
        ring()
        AlarmService.snooze(app, scheduler)
        awaitAppWork()
        assertNull(settings.saved()[ringingSince])
    }

    @Test fun updateWhileRingingRingsAgainWithTheSameVideo() {
        val since = cutOffRing(ago = 5 * 60_000L)
        BootReceiver().onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        awaitAppWork()
        // An alarm for now, through AlarmReceiver as any alarm.
        assertNow(am.nextAlarmClock!!.triggerTime)
        assertEquals(AlarmReceiver::class.java.name, firedReceiver())
        ring()
        assertEquals("cccccccccc1", AlarmService.instance!!.ringingVideo)
        // It keeps the first start time: the hour's limit counts from when it first rang.
        assertEquals(since, settings.saved()[ringingSince])
    }

    @Test fun rebootWhileRingingRingsAgain() {
        cutOffRing(ago = 60_000L)
        BootReceiver().onReceive(app, Intent(Intent.ACTION_LOCKED_BOOT_COMPLETED))
        awaitAppWork()
        assertNow(am.nextAlarmClock!!.triggerTime)
    }

    @Test fun ringCutOffLongAgoIsForgotten() {
        cutOffRing(ago = AlarmRules.RESUME_MS)
        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        awaitAppWork()
        assertNull(shadowOf(am).peekNextScheduledAlarm())
        assertNull(settings.saved()[ringingSince])
    }

    @Test fun timeChangeWhileRingingDoesNotRingAgain() {
        ring()
        BootReceiver().onReceive(app, Intent(Intent.ACTION_TIME_CHANGED))
        awaitAppWork()
        assertNull(shadowOf(am).peekNextScheduledAlarm())
    }

    @Test fun serviceRestartedAfterLowMemoryRingsAgain() {
        cutOffRing(ago = 60_000L)
        val controller = Robolectric.buildService(AlarmService::class.java).create()
        // What Android sends a START_STICKY service it starts again: no intent.
        controller.get().onStartCommand(null, 0, 1)
        awaitAppWork()
        assertNow(am.nextAlarmClock!!.triggerTime)
        assertNull(AlarmService.instance) // it rings through the alarm, not from this start
        assertTrue(shadowOf(controller.get()).isStoppedBySelf)
    }

    @Test fun ringingAsksToBeStartedAgain() {
        val s = Robolectric.buildService(AlarmService::class.java, Intent(app, AlarmService::class.java)).create().get()
        assertEquals(android.app.Service.START_STICKY, s.onStartCommand(Intent(app, AlarmService::class.java), 0, 1))
        awaitAppWork()
        s.stopAlarm()
        awaitAppWork()
    }

    @Test fun videoSetting() {
        assertEquals(AlarmSettings.DEFAULT_VIDEO, settings.now().wakeVideo)
        runBlocking { settings.setVideo("abcdefghijk") }
        assertEquals("abcdefghijk", settings.now().wakeVideo)
    }
}
