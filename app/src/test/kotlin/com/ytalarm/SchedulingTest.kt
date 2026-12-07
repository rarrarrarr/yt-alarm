package com.ytalarm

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

/** Scheduling against Robolectric's AlarmManager, and the receivers that keep the alarm set. */
@RunWith(RobolectricTestRunner::class)
class SchedulingTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val am = app.getSystemService(AlarmManager::class.java)
    private val zone = TimeZone.getDefault()

    @After fun restoreZone() = TimeZone.setDefault(zone)

    private fun expected(hour: Int, minute: Int) =
        Rules.nextRing(hour, minute, System.currentTimeMillis(), ZoneId.systemDefault())

    /** The receiver the scheduled alarm will fire. */
    @Suppress("DEPRECATION") // the operation field has no getter replacement in Robolectric 4.18
    private fun firedReceiver() =
        shadowOf(shadowOf(am).peekNextScheduledAlarm()!!.operation).savedIntent.component!!.className

    @Test fun enableSetsAlarmClock() {
        val next = runBlocking { AlarmScheduler.enable(app, 6, 45) }
        assertEquals(expected(6, 45), next)
        // setAlarmClock (not setExact): it shows as the phone's next alarm and survives Doze.
        assertEquals(next, am.nextAlarmClock!!.triggerTime)
        assertEquals(AlarmReceiver::class.java.name, firedReceiver())
        assertTrue(settingsNow(app).enabled)
    }

    @Test fun disableCancels() {
        runBlocking { AlarmScheduler.enable(app, 6, 45) }
        runBlocking { AlarmScheduler.disable(app) }
        assertNull(shadowOf(am).peekNextScheduledAlarm())
        assertNull(am.nextAlarmClock)
    }

    @Test fun scheduleNextWhenDisabledDoesNothing() {
        assertEquals(-1, runBlocking { AlarmScheduler.scheduleNext(app) })
        assertNull(shadowOf(am).peekNextScheduledAlarm())
    }

    @Test fun testAlarmDoesNotReplaceDaily() {
        val daily = runBlocking { AlarmScheduler.enable(app, 6, 45) }
        val before = System.currentTimeMillis() // the wall clock keeps running in Robolectric
        AlarmScheduler.testIn(app, 10)
        val after = System.currentTimeMillis()
        val times = shadowOf(am).scheduledAlarms.map { it.triggerAtMs }
        assertEquals(2, times.size)
        assertTrue(daily in times)
        assertTrue(times.any { it in before + 10_000..after + 10_000 })
    }

    @Test fun ringSchedulesTomorrowAndStartsService() {
        runBlocking { AlarmScheduler.enable(app, 6, 45) }
        shadowOf(am).scheduledAlarms.clear() // it has fired
        AlarmReceiver().onReceive(app, Intent())
        awaitAppWork()
        assertNotNull(shadowOf(am).peekNextScheduledAlarm())
        assertEquals(AlarmService::class.java.name, shadowOf(app).nextStartedService.component!!.className)
    }

    /** After a reboot the setting is still saved but Android has forgotten the alarm. */
    @Test fun bootReschedules() {
        editAlarmSettings(app) {
            it[booleanPreferencesKey("enabled")] = true
            it[intPreferencesKey("hour")] = 5
            it[intPreferencesKey("minute")] = 30
        }
        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        awaitAppWork()
        assertEquals(expected(5, 30), am.nextAlarmClock!!.triggerTime)
    }

    /** Opens the main screen, as tapping the app's icon does; it queues downloads, so WorkManager is needed. */
    private fun openApp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        Robolectric.buildActivity(MainActivity::class.java).setup()
        awaitAppWork()
    }

    // As after a reinstall with the settings restored, or a force stop: on in the settings, nothing scheduled.
    @Test fun openingTheAppSetsTheAlarmAgain() {
        editAlarmSettings(app) {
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
        editAlarmSettings(app) {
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
        val inNewYork = runBlocking { AlarmScheduler.enable(app, 7, 0) }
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
        assertTrue(settingsNow(app).enabled)
        assertEquals(5, settingsNow(app).hour)
        assertEquals(15, settingsNow(app).minute)
        assertEquals("abcdefghijk", settingsNow(app).wakeVideo)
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
        assertTrue(settingsNow(app).enabled)
        assertEquals(6, settingsNow(app).hour)
        assertEquals(45, settingsNow(app).minute)
        assertEquals("bbbbbbbbbbb", settingsNow(app).wakeVideo)
        assertTrue(settingsNow(app).shuffle)
        assertEquals(setOf("ccccccccccc", "ddddddddddd"), settingsNow(app).shuffleExcluded)
        assertFalse(settingsNow(app).saveVideos)
        assertEquals(1080, settingsNow(app).quality)
        assertFalse(settingsNow(app).wifiOnly)
        assertEquals("eeeeeeeeeee", settingsNow(app).lastPlayed)
        assertEquals(12, settingsNow(app).snoozeMinutes)
        assertEquals(1234L, settingsNow(app).snoozedUntil)
        assertTrue(settingsNow(app).walkToStop)
        assertEquals(20, settingsNow(app).walkSteps)
        assertTrue(settingsNow(app).walkEscape)
        assertTrue(settingsNow(app).walkToSnooze)
        assertEquals("fffffffffff", alarmSettings(app)[stringPreferencesKey("snooze_video")])
        assertTrue("it had a wake-up video already: no default added", VideoLibrary.all(app).isEmpty())
        assertFalse("the old file goes", File(app.createDeviceProtectedStorageContext().dataDir, "shared_prefs/alarm.xml").exists())
        assertTrue(deviceStorageFile().exists())
    }

    /** The settings must be readable before the first unlock: in device-protected storage, never normal storage. */
    @Test fun settingsAreInDeviceStorage() {
        runBlocking { AlarmScheduler.enable(app, 6, 45) }
        assertTrue(deviceStorageFile().exists())
        assertFalse(File(app.filesDir, "datastore/alarm.preferences_pb").exists())
    }

    // --- snooze ---

    @Test fun snoozeUsesSettingAndDefaultsTo8() {
        assertEquals(8, settingsNow(app).snoozeMinutes)
        runBlocking { AlarmScheduler.setSnoozeMinutes(app, 12) }
        assertEquals(12, settingsNow(app).snoozeMinutes)
        val before = System.currentTimeMillis()
        val at = runBlocking { AlarmScheduler.snooze(app) }
        assertTrue(at in before + 12 * 60_000..System.currentTimeMillis() + 12 * 60_000)
        assertEquals(at, am.nextAlarmClock!!.triggerTime)
        assertEquals(AlarmReceiver::class.java.name, firedReceiver())
    }

    @Test fun snoozeDoesNotReplaceDaily() {
        val daily = runBlocking { AlarmScheduler.enable(app, 6, 45) }
        val snoozed = runBlocking { AlarmScheduler.snooze(app) }
        val times = shadowOf(am).scheduledAlarms.map { it.triggerAtMs }
        assertEquals(setOf(daily, snoozed), times.toSet())
    }

    @Test fun bootRestoresSnooze() {
        val at = runBlocking { AlarmScheduler.snooze(app) }
        shadowOf(am).scheduledAlarms.clear() // the reboot forgot it
        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        awaitAppWork()
        assertEquals(at, am.nextAlarmClock!!.triggerTime)
    }

    @Test fun bootForgetsSnoozeWhoseTimePassed() {
        editAlarmSettings(app) { it[longPreferencesKey("snooze_until")] = System.currentTimeMillis() - 60_000 }
        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        awaitAppWork()
        assertNull(shadowOf(am).peekNextScheduledAlarm())
        assertEquals(0L, settingsNow(app).snoozedUntil)
    }

    /** Rings as the alarm firing does: AlarmReceiver starts the service (which Robolectric only records). */
    private fun ring() {
        Robolectric.buildService(AlarmService::class.java, Intent(app, AlarmService::class.java)).create().startCommand(0, 1)
        awaitAppWork()
    }

    @After fun stopRinging() {
        AlarmService.instance?.stopAlarm()
    }

    /** The service forgets the snooze that's ringing as it starts, before it chooses the video. */
    @Test fun snoozeRingingForgetsIt() {
        editAlarmSettings(app) { it[longPreferencesKey("snooze_until")] = System.currentTimeMillis() }
        ring()
        assertEquals(0L, settingsNow(app).snoozedUntil)
    }

    @Test fun dailyRingingKeepsLaterSnooze() {
        val at = runBlocking { AlarmScheduler.snooze(app) }
        AlarmReceiver().onReceive(app, Intent())
        awaitAppWork()
        ring()
        assertEquals(at, settingsNow(app).snoozedUntil)
    }

    @Test fun turnOffCancelsSnooze() {
        runBlocking { AlarmScheduler.enable(app, 6, 45) }
        runBlocking { AlarmScheduler.snooze(app) }
        runBlocking { AlarmScheduler.disable(app) }
        assertNull(shadowOf(am).peekNextScheduledAlarm())
        assertEquals(0L, settingsNow(app).snoozedUntil)
    }

    @Test fun videoSetting() {
        assertEquals(AlarmScheduler.DEFAULT_VIDEO, settingsNow(app).wakeVideo)
        runBlocking { AlarmScheduler.setVideo(app, "abcdefghijk") }
        assertEquals("abcdefghijk", settingsNow(app).wakeVideo)
    }
}
