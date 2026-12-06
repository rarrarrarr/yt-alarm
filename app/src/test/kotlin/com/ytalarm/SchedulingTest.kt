package com.ytalarm

import android.app.AlarmManager
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.work.testing.WorkManagerTestInitHelper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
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
        val next = AlarmScheduler.enable(app, 6, 45)
        assertEquals(expected(6, 45), next)
        // setAlarmClock (not setExact): it shows as the phone's next alarm and survives Doze.
        assertEquals(next, am.nextAlarmClock!!.triggerTime)
        assertEquals(AlarmReceiver::class.java.name, firedReceiver())
        assertTrue(AlarmScheduler.isEnabled(app))
    }

    @Test fun disableCancels() {
        AlarmScheduler.enable(app, 6, 45)
        AlarmScheduler.disable(app)
        assertNull(shadowOf(am).peekNextScheduledAlarm())
        assertNull(am.nextAlarmClock)
    }

    @Test fun scheduleNextWhenDisabledDoesNothing() {
        assertEquals(-1, AlarmScheduler.scheduleNext(app))
        assertNull(shadowOf(am).peekNextScheduledAlarm())
    }

    @Test fun testAlarmDoesNotReplaceDaily() {
        val daily = AlarmScheduler.enable(app, 6, 45)
        val before = System.currentTimeMillis() // the wall clock keeps running in Robolectric
        AlarmScheduler.testIn(app, 10)
        val after = System.currentTimeMillis()
        val times = shadowOf(am).scheduledAlarms.map { it.triggerAtMs }
        assertEquals(2, times.size)
        assertTrue(daily in times)
        assertTrue(times.any { it in before + 10_000..after + 10_000 })
    }

    @Test fun ringSchedulesTomorrowAndStartsService() {
        AlarmScheduler.enable(app, 6, 45)
        shadowOf(am).scheduledAlarms.clear() // it has fired
        AlarmReceiver().onReceive(app, Intent())
        assertNotNull(shadowOf(am).peekNextScheduledAlarm())
        assertEquals(AlarmService::class.java.name, shadowOf(app).nextStartedService.component!!.className)
    }

    /** After a reboot the setting is still saved but Android has forgotten the alarm. */
    @Test fun bootReschedules() {
        app.createDeviceProtectedStorageContext().getSharedPreferences("alarm", Context.MODE_PRIVATE).edit()
            .putBoolean("enabled", true).putInt("hour", 5).putInt("minute", 30).commit()
        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertEquals(expected(5, 30), am.nextAlarmClock!!.triggerTime)
    }

    /** Opens the main screen, as tapping the app's icon does; it queues downloads, so WorkManager is needed. */
    private fun openApp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        Robolectric.buildActivity(MainActivity::class.java).setup()
    }

    // As after a reinstall with the settings restored, or a force stop: on in the settings, nothing scheduled.
    @Test fun openingTheAppSetsTheAlarmAgain() {
        app.createDeviceProtectedStorageContext().getSharedPreferences("alarm", Context.MODE_PRIVATE).edit()
            .putBoolean("enabled", true).putInt("hour", 5).putInt("minute", 30).commit()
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
        app.createDeviceProtectedStorageContext().getSharedPreferences("alarm", Context.MODE_PRIVATE).edit()
            .putBoolean("enabled", true).putInt("hour", 5).putInt("minute", 30).commit()
        BootReceiver().onReceive(app, Intent())
        BootReceiver().onReceive(app, Intent("com.example.SPOOF"))
        assertNull(am.nextAlarmClock)
    }

    @Test fun bootWhenDisabledSchedulesNothing() {
        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertNull(shadowOf(am).peekNextScheduledAlarm())
    }

    @Test fun timeZoneChangeMovesAlarmToLocalTime() {
        TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))
        val inNewYork = AlarmScheduler.enable(app, 7, 0)
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"))
        BootReceiver().onReceive(app, Intent(Intent.ACTION_TIMEZONE_CHANGED))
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
        AlarmScheduler.movedPrefs = false
        assertTrue(AlarmScheduler.isEnabled(app))
        assertEquals(5, AlarmScheduler.hour(app))
        assertEquals(15, AlarmScheduler.minute(app))
        assertEquals("abcdefghijk", AlarmScheduler.wakeVideo(app))
        val stored = app.createDeviceProtectedStorageContext().getSharedPreferences("alarm", Context.MODE_PRIVATE)
        assertEquals(5, stored.getInt("hour", -1))
    }

    // --- snooze ---

    @Test fun snoozeUsesSettingAndDefaultsTo8() {
        assertEquals(8, AlarmScheduler.snoozeMinutes(app))
        AlarmScheduler.setSnoozeMinutes(app, 12)
        assertEquals(12, AlarmScheduler.snoozeMinutes(app))
        val before = System.currentTimeMillis()
        val at = AlarmScheduler.snooze(app)
        assertTrue(at in before + 12 * 60_000..System.currentTimeMillis() + 12 * 60_000)
        assertEquals(at, am.nextAlarmClock!!.triggerTime)
        assertEquals(AlarmReceiver::class.java.name, firedReceiver())
    }

    @Test fun snoozeDoesNotReplaceDaily() {
        val daily = AlarmScheduler.enable(app, 6, 45)
        val snoozed = AlarmScheduler.snooze(app)
        val times = shadowOf(am).scheduledAlarms.map { it.triggerAtMs }
        assertEquals(setOf(daily, snoozed), times.toSet())
    }

    @Test fun bootRestoresSnooze() {
        val at = AlarmScheduler.snooze(app)
        shadowOf(am).scheduledAlarms.clear() // the reboot forgot it
        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertEquals(at, am.nextAlarmClock!!.triggerTime)
    }

    @Test fun bootForgetsSnoozeWhoseTimePassed() {
        app.createDeviceProtectedStorageContext().getSharedPreferences("alarm", Context.MODE_PRIVATE).edit()
            .putLong("snooze_until", System.currentTimeMillis() - 60_000).commit()
        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertNull(shadowOf(am).peekNextScheduledAlarm())
        assertEquals(0L, AlarmScheduler.snoozedUntil(app))
    }

    @Test fun snoozeRingingForgetsIt() {
        app.createDeviceProtectedStorageContext().getSharedPreferences("alarm", Context.MODE_PRIVATE).edit()
            .putLong("snooze_until", System.currentTimeMillis()).commit()
        AlarmReceiver().onReceive(app, Intent())
        assertEquals(0L, AlarmScheduler.snoozedUntil(app))
    }

    @Test fun dailyRingingKeepsLaterSnooze() {
        val at = AlarmScheduler.snooze(app)
        AlarmReceiver().onReceive(app, Intent())
        assertEquals(at, AlarmScheduler.snoozedUntil(app))
    }

    @Test fun turnOffCancelsSnooze() {
        AlarmScheduler.enable(app, 6, 45)
        AlarmScheduler.snooze(app)
        AlarmScheduler.disable(app)
        assertNull(shadowOf(am).peekNextScheduledAlarm())
        assertEquals(0L, AlarmScheduler.snoozedUntil(app))
    }

    @Test fun videoSetting() {
        assertEquals(AlarmScheduler.DEFAULT_VIDEO, AlarmScheduler.wakeVideo(app))
        AlarmScheduler.setVideo(app, "abcdefghijk")
        assertEquals("abcdefghijk", AlarmScheduler.wakeVideo(app))
    }
}
