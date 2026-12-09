package com.ytalarm.alarm

import org.robolectric.annotation.Config
import org.junit.Rule
import javax.inject.Inject
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.UninstallModules
import android.app.AlarmManager
import android.app.Application
import android.content.ComponentName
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
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.util.TimeZone
import com.ytalarm.ui.main.MainActivity
import com.ytalarm.ui.ring.RingActivity
import com.ytalarm.settings.AlarmSettings
import com.ytalarm.settings.AlarmSettingsRepository
import com.ytalarm.videos.VideoLibrary
import com.ytalarm.ClockModule
import com.ytalarm.WallClock
import com.ytalarm.hiltFor
import com.ytalarm.editSaved
import com.ytalarm.saved
import com.ytalarm.awaitAppWork
import com.ytalarm.now
import com.ytalarm.BuildConfig
import com.ytalarm.alarmlog.AlarmLog
import com.ytalarm.alarmlog.LogEntry
import com.ytalarm.alarmlog.LogKind

/**
 * Scheduling against Robolectric's AlarmManager, and the receivers that keep the alarm set. The app's clock is
 * [now], which stands still unless a test moves it, so times are checked exactly.
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
@UninstallModules(ClockModule::class)
class SchedulingTest {
    @get:Rule(order = 0) val hilt = hiltFor(this)
    private var now = System.currentTimeMillis()
    @BindValue val clock = WallClock { now }
    @Inject lateinit var settings: AlarmSettingsRepository
    @Inject lateinit var scheduler: AlarmScheduler
    @Inject lateinit var ringing: Ringing
    @Inject lateinit var library: VideoLibrary
    @Inject lateinit var log: AlarmLog
    private val app: Application = RuntimeEnvironment.getApplication()
    private val am = app.getSystemService(AlarmManager::class.java)
    private val zone = TimeZone.getDefault()

    // BootReceiver and opening the app queue downloads (Downloads.queueAll), which needs WorkManager. Without it
    // that work fails after the test has ended, and the failure turns up in a later test.
    @Before fun startWorkManager() = WorkManagerTestInitHelper.initializeTestWorkManager(app)

    @After fun restoreZone() = TimeZone.setDefault(zone)

    private fun expected(hour: Int, minute: Int) =
        AlarmRules.nextRing(hour, minute, now, ZoneId.systemDefault())

    /** The receiver the scheduled alarm will fire. */
    @Suppress("DEPRECATION") // the operation field has no getter replacement in Robolectric 4.18
    private fun firedReceiver() =
        shadowOf(shadowOf(am).peekNextScheduledAlarm()!!.operation).savedIntent.component!!.className

    /**
     * Forgets every alarm, as Android does on a reboot or when one fires. Not scheduledAlarms.clear(): that
     * list is a copy.
     */
    @Suppress("DEPRECATION") // as firedReceiver
    private fun forgetAlarms() = shadowOf(am).scheduledAlarms.forEach { it.operation?.let(am::cancel) }

    @Test fun enableSetsAlarmClock() {
        val next = runBlocking { scheduler.enable(6, 45) }
        assertEquals(expected(6, 45), next)
        // setAlarmClock (not setExact): it shows as the phone's next alarm and survives Doze.
        assertEquals(next, am.nextAlarmClock!!.triggerTime)
        assertEquals(AlarmReceiver::class.java.name, firedReceiver())
        assertTrue(settings.now().enabled)
    }

    @Test fun enableWithDaysSetsTheNextOfThem() {
        val weekdays = DayOfWeek.entries.toSet() - DayOfWeek.SATURDAY - DayOfWeek.SUNDAY
        val next = runBlocking { scheduler.enable(6, 45, weekdays) }
        assertEquals(AlarmRules.nextRing(6, 45, now, ZoneId.systemDefault(), weekdays), next)
        assertEquals(next, am.nextAlarmClock!!.triggerTime)
        assertEquals(weekdays, settings.now().days)
        val day = Instant.ofEpochMilli(next).atZone(ZoneId.systemDefault()).dayOfWeek
        assertTrue(day in weekdays)
    }

    // An alarm set before ringing days came in has no days saved: it keeps ringing every day.
    @Test fun noDaysSavedMeansEveryDay() {
        runBlocking { scheduler.enable(6, 45) }
        settings.editSaved { it.remove(intPreferencesKey("days")) }
        assertEquals(AlarmRules.EVERY_DAY, settings.now().days)
        assertEquals(expected(6, 45), runBlocking { scheduler.scheduleNext() })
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
        runBlocking { scheduler.testIn(10) }
        val times = shadowOf(am).scheduledAlarms.map { it.triggerAtMs }
        assertEquals(setOf(daily, now + 10_000), times.toSet())
    }

    @Test fun ringSchedulesTomorrowAndStartsService() {
        runBlocking { scheduler.enable(6, 45) }
        forgetAlarms() // it has fired
        assertNull(shadowOf(am).peekNextScheduledAlarm())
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

    // A force stop cancels a snooze too, and the main screen would still say "Snoozed until".
    @Test fun openingTheAppSetsASnoozeAgain() {
        val at = runBlocking { scheduler.snooze() }
        forgetAlarms()
        now = at - 5 * 60_000
        openApp()
        assertEquals(at, am.nextAlarmClock!!.triggerTime)
        assertEquals(at, settings.now().snoozedUntil)
    }

    // It may be ringing this moment (late, or on time): opening the app mustn't start a second ring.
    @Test fun openingTheAppLeavesASnoozeJustPast() {
        val at = runBlocking { scheduler.snooze() }
        forgetAlarms()
        now = at + 2 * 60_000
        openApp()
        assertNull(shadowOf(am).peekNextScheduledAlarm())
        assertEquals(at, settings.now().snoozedUntil)
    }

    // Forgetting old ones is the boot receiver's job.
    @Test fun openingTheAppLeavesASnoozeHoursPast() {
        val at = runBlocking { scheduler.snooze() }
        forgetAlarms()
        now = at + 2 * 60 * 60_000
        openApp()
        assertNull(shadowOf(am).peekNextScheduledAlarm())
        assertEquals(at, settings.now().snoozedUntil)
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

    private fun deviceStorageFile() =
        File(app.createDeviceProtectedStorageContext().filesDir, "datastore/alarm.preferences_pb")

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
        val at = runBlocking { scheduler.snooze() }
        assertEquals(now + 12 * 60_000, at)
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
        reboot()
        assertEquals(at, am.nextAlarmClock!!.triggerTime)
    }

    /** A reboot, after which Android has forgotten every alarm. */
    private fun reboot() {
        forgetAlarms()
        assertNull(shadowOf(am).peekNextScheduledAlarm())
        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        awaitAppWork()
    }

    @Test fun bootForgetsSnoozeAnHourPastItsTime() {
        val at = runBlocking { scheduler.snooze() }
        now = at + AlarmRules.LATE_MS
        reboot()
        assertNull(shadowOf(am).peekNextScheduledAlarm())
        assertEquals(0L, settings.now().snoozedUntil)
    }

    @Test fun bootRestoresSnoozeDueInAMillisecond() {
        val at = runBlocking { scheduler.snooze() }
        now = at - 1
        reboot()
        assertEquals(at, am.nextAlarmClock!!.triggerTime)
        assertEquals(at, settings.now().snoozedUntil)
    }

    // --- an alarm or snooze that came due during a reboot rings late ---

    /** When the scheduled alarms ring. */
    private fun alarmTimes() = shadowOf(am).scheduledAlarms.map { it.triggerAtMs }.toSet()

    @Test fun dailyAlarmDueDuringARebootRingsLate() {
        val due = runBlocking { scheduler.enable(6, 45) }
        now = due + 10 * 60_000
        reboot()
        // Now, through AlarmReceiver as any alarm, and tomorrow's as usual.
        assertEquals(setOf(now, expected(6, 45)), alarmTimes())
        assertTrue(shadowOf(am).scheduledAlarms.all {
            @Suppress("DEPRECATION") // as firedReceiver
            shadowOf(it.operation).savedIntent.component!!.className == AlarmReceiver::class.java.name
        })
    }

    @Test fun dailyAlarmJustUnderAnHourLateRings() {
        val due = runBlocking { scheduler.enable(6, 45) }
        now = due + AlarmRules.LATE_MS - 1
        reboot()
        assertEquals(setOf(now, expected(6, 45)), alarmTimes())
    }

    @Test fun dailyAlarmAnHourLateDoesNotRing() {
        val due = runBlocking { scheduler.enable(6, 45) }
        now = due + AlarmRules.LATE_MS
        reboot()
        assertEquals(setOf(expected(6, 45)), alarmTimes())
    }

    // A reboot sends two broadcasts, locked and then unlocked, maybe much later: only the first rings late.
    @Test fun missedAlarmRingsOnceForBothBootBroadcasts() {
        val due = runBlocking { scheduler.enable(6, 45) }
        now = due + 5 * 60_000
        forgetAlarms()
        BootReceiver().onReceive(app, Intent(Intent.ACTION_LOCKED_BOOT_COMPLETED))
        awaitAppWork()
        assertEquals(setOf(now, expected(6, 45)), alarmTimes())
        forgetAlarms() // the late alarm has rung
        now += 60_000
        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        awaitAppWork()
        assertEquals(setOf(expected(6, 45)), alarmTimes())
    }

    @Test fun dailyAlarmThatRangIsNotRungAgainAfterAReboot() {
        val due = runBlocking { scheduler.enable(6, 45) }
        now = due
        forgetAlarms() // it fired
        AlarmReceiver().onReceive(app, Intent())
        awaitAppWork()
        now += 5 * 60_000
        reboot()
        assertEquals(setOf(expected(6, 45)), alarmTimes())
    }

    @Test fun alarmTurnedOffDoesNotRingLate() {
        val due = runBlocking { scheduler.enable(6, 45) }
        runBlocking { scheduler.disable() }
        now = due + 5 * 60_000
        reboot()
        assertNull(shadowOf(am).peekNextScheduledAlarm())
    }

    // Only a reboot loses an alarm: anything else that sets the alarm again rings it on time or not at all.
    @Test fun openingTheAppAfterTheAlarmTimeDoesNotRing() {
        val due = runBlocking { scheduler.enable(6, 45) }
        forgetAlarms() // a force stop, say
        now = due + 5 * 60_000
        openApp()
        assertEquals(setOf(expected(6, 45)), alarmTimes())
    }

    @Test fun snoozeDueDuringARebootRingsLateWithItsVideo() {
        val at = runBlocking { scheduler.snooze("cccccccccc2") }
        now = at + 10 * 60_000
        reboot()
        assertEquals(setOf(now), alarmTimes())
        ring()
        assertEquals("cccccccccc2", ringing.current!!.ringingVideo)
        assertEquals(0L, settings.now().snoozedUntil)
    }

    @Test fun snoozeJustUnderAnHourLateRings() {
        val at = runBlocking { scheduler.snooze() }
        now = at + AlarmRules.LATE_MS - 1
        reboot()
        assertEquals(setOf(now), alarmTimes())
    }

    /** Rings as the alarm firing does: AlarmReceiver starts the service (which Robolectric only records). */
    private fun ring() {
        Robolectric.buildService(AlarmService::class.java, Intent(app, AlarmService::class.java)).create().startCommand(0, 1)
        awaitAppWork()
    }

    @After fun stopRinging() {
        ringing.current?.stopAlarm()
        awaitAppWork() // its write (ringEnded) must end with this test, not hang over into the next
    }

    /** The service forgets the snooze that's ringing as it starts, before it chooses the video. */
    @Test fun snoozeRingingForgetsIt() {
        settings.editSaved { it[longPreferencesKey("snooze_until")] = now }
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

    // --- the test alarm: saved like a snooze, so a reboot doesn't lose it ---

    @Test fun bootRestoresTestAlarm() {
        runBlocking { scheduler.testIn(10) }
        now += 5_000
        reboot()
        assertEquals(setOf(now + 5_000), alarmTimes())
    }

    @Test fun testAlarmDueDuringARebootRingsLate() {
        runBlocking { scheduler.testIn(10) }
        val ring = logged(LogKind.SET).single().ring
        now += 60_000
        reboot()
        assertEquals(setOf(now), alarmTimes())
        assertEquals(LogEntry(now, LogKind.LATE, ring, mapOf("alarm" to "test", "lateMs" to 50_000L)), logged(LogKind.LATE).single())
        val s = fireNext()
        assertEquals(ring, s.ringId)
    }

    @Test fun testAlarmAnHourLateIsDropped() {
        runBlocking { scheduler.testIn(10) }
        now += 10_000 + AlarmRules.LATE_MS
        reboot()
        assertNull(shadowOf(am).peekNextScheduledAlarm())
        assertEquals("test", logged(LogKind.DROPPED).single().detail["alarm"])
        // Forgotten, so the next reboot doesn't log it again.
        reboot()
        assertEquals(1, logged(LogKind.DROPPED).size)
    }

    // Once rung, it's forgotten: a reboot after doesn't ring it again.
    @Test fun testAlarmRingingForgetsIt() {
        runBlocking { scheduler.testIn(10) }
        fireNext()
        ringing.current!!.stopAlarm()
        awaitAppWork()
        reboot()
        assertNull(shadowOf(am).peekNextScheduledAlarm())
    }

    @Test fun openingTheAppSetsTheTestAlarmAgain() {
        runBlocking { scheduler.testIn(10) }
        forgetAlarms() // a force stop, say
        openApp()
        assertEquals(setOf(now + 10_000), alarmTimes())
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
        val since = now - ago
        settings.editSaved {
            it[ringingSince] = since
            it[ringingVideo] = video
        }
        return since
    }

    private fun assertNow(time: Long?) = assertEquals(now, time)

    @Test fun ringingRecordsItAndStopForgetsIt() {
        ring()
        assertNow(settings.saved()[ringingSince])
        ringing.current!!.stopAlarm()
        awaitAppWork()
        assertNull(settings.saved()[ringingSince])
        assertNull(settings.saved()[ringingVideo])
    }

    @Test fun snoozeForgetsTheRing() {
        ring()
        ringing.snooze()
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
        assertEquals("cccccccccc1", ringing.current!!.ringingVideo)
        // It keeps the first start time: the hour's limit counts from when it first rang.
        assertEquals(since, settings.saved()[ringingSince])
    }

    @Test fun rebootWhileRingingRingsAgain() {
        cutOffRing(ago = 60_000L)
        BootReceiver().onReceive(app, Intent(Intent.ACTION_LOCKED_BOOT_COMPLETED))
        awaitAppWork()
        assertNow(am.nextAlarmClock!!.triggerTime)
    }

    /** The process ends while ringing; the app starts again after [later] (an app update). */
    private fun cutOffAndRestartAfter(later: Long) {
        cutOffRing(ago = 0)
        now += later
        BootReceiver().onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        awaitAppWork()
    }

    @Test fun ringCutOffJustUnderAnHourAgoRingsAgain() {
        cutOffAndRestartAfter(AlarmRules.LATE_MS - 1)
        assertNow(am.nextAlarmClock!!.triggerTime)
        ring()
        assertEquals("cccccccccc1", ringing.current!!.ringingVideo)
    }

    @Test fun ringCutOffAnHourAgoIsForgotten() {
        cutOffAndRestartAfter(AlarmRules.LATE_MS)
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
        assertNull(ringing.current) // it rings through the alarm, not from this start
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

    // --- the alarm log (docs/alarm-log-plan.md) ---

    private fun logged(): List<LogEntry> = runBlocking { log.recent() }

    private fun logged(kind: LogKind) = logged().filter { it.kind == kind }

    /**
     * Fires the next alarm as Android does, [late] ms after its time: AlarmReceiver with the alarm's own intent,
     * then the service with the intent the receiver started it with.
     */
    @Suppress("DEPRECATION") // as firedReceiver
    private fun fireNext(late: Long = 0): AlarmService {
        val next = shadowOf(am).peekNextScheduledAlarm()!!
        val fired = shadowOf(next.operation).savedIntent
        forgetAlarms()
        now = next.triggerAtMs + late
        AlarmReceiver().onReceive(app, fired)
        awaitAppWork()
        val started = shadowOf(app).nextStartedService
        val s = Robolectric.buildService(AlarmService::class.java, started).create().startCommand(0, 1).get()
        awaitAppWork()
        return s
    }

    @Test fun settingTheAlarmLogsItOnce() {
        val next = runBlocking { scheduler.enable(6, 45) }
        // Set again with the same time (opening the app, a reboot): the same alarm, not logged again.
        openApp()
        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        awaitAppWork()
        val set = logged(LogKind.SET)
        assertEquals(1, set.size)
        assertEquals(mapOf("alarm" to "daily", "for" to next), set[0].detail)
        assertNotNull(set[0].ring)
    }

    /** Every line about one alarm carries the ID it got when set. */
    @Test fun oneRingIdFromSetToStop() {
        runBlocking { scheduler.enable(6, 45) }
        val ring = logged(LogKind.SET).single().ring
        val s = fireNext(late = 1500)
        val fired = logged(LogKind.FIRED).single()
        assertEquals(LogEntry(now, LogKind.FIRED, ring, mapOf("alarm" to "daily", "lateMs" to 1500L)), fired)
        assertEquals(ring, s.ringId)
        // The default video, never saved here: it streams in the ring screen.
        val rang = logged(LogKind.RANG).single()
        assertEquals(ring, rang.ring)
        assertEquals(mapOf("video" to AlarmSettings.DEFAULT_VIDEO, "source" to "stream"), rang.detail)
        s.stopAlarm()
        awaitAppWork()
        val stopped = logged(LogKind.STOPPED).single()
        assertEquals(ring, stopped.ring)
        assertEquals("stop", stopped.detail["how"])
        // Firing set tomorrow's alarm: a new ring, logged after.
        val tomorrow = logged(LogKind.SET).last()
        assertTrue(tomorrow.ring != ring)
        assertEquals(expected(6, 45), tomorrow.detail["for"])
    }

    @Test fun snoozeIsANewRingThatNamesTheOneItSnoozed() {
        runBlocking { scheduler.enable(6, 45) }
        val first = logged(LogKind.SET).single().ring
        fireNext()
        ringing.snooze()
        awaitAppWork()
        assertEquals("snooze", logged(LogKind.STOPPED).single().detail["how"])
        val snooze = logged(LogKind.SET).single { it.detail["alarm"] == "snooze" }
        assertEquals(first, snooze.detail["after"])
        assertTrue(snooze.ring != first)
        // It rings with its own ID.
        val s = fireNext()
        assertEquals(snooze.ring, s.ringId)
        assertEquals(snooze.ring, logged(LogKind.FIRED).last().ring)
    }

    @Test fun testAlarmIsLoggedAsATest() {
        runBlocking { scheduler.testIn(10) }
        awaitAppWork()
        assertEquals(mapOf("alarm" to "test", "for" to now + 10_000), logged(LogKind.SET).single().detail)
    }

    @Test fun dailyAlarmRingingLateKeepsItsRingId() {
        val due = runBlocking { scheduler.enable(6, 45) }
        val ring = logged(LogKind.SET).single().ring
        now = due + 10 * 60_000
        reboot()
        assertEquals(LogEntry(now, LogKind.LATE, ring, mapOf("alarm" to "daily", "lateMs" to 600_000L)), logged(LogKind.LATE).single())
        // The late alarm fires with the ring's ID, and says how late it is from the alarm's own time.
        fireNext()
        val fired = logged(LogKind.FIRED).single()
        assertEquals(ring, fired.ring)
        assertEquals(600_000L, fired.detail["lateMs"])
    }

    /** The silent failure the log is for: an alarm lost for good leaves a line. */
    @Test fun dailyAlarmTooLateIsLoggedAsDropped() {
        val due = runBlocking { scheduler.enable(6, 45) }
        val ring = logged(LogKind.SET).single().ring
        now = due + AlarmRules.LATE_MS
        reboot()
        assertEquals(LogEntry(now, LogKind.DROPPED, ring, mapOf("alarm" to "daily", "lateMs" to AlarmRules.LATE_MS)), logged(LogKind.DROPPED).single())
        assertTrue(logged(LogKind.LATE).isEmpty())
        // The second boot broadcast doesn't log it again.
        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        awaitAppWork()
        assertEquals(1, logged(LogKind.DROPPED).size)
    }

    @Test fun snoozeLateAndSnoozeDropped() {
        val at = runBlocking { scheduler.snooze() }
        val ring = logged(LogKind.SET).single().ring
        now = at + 2 * 60_000
        reboot()
        assertEquals(LogEntry(now, LogKind.LATE, ring, mapOf("alarm" to "snooze", "lateMs" to 120_000L)), logged(LogKind.LATE).single())

        val later = runBlocking { scheduler.snooze() }
        val second = logged(LogKind.SET).last().ring
        now = later + AlarmRules.LATE_MS
        reboot()
        assertEquals(LogEntry(now, LogKind.DROPPED, second, mapOf("alarm" to "snooze", "lateMs" to AlarmRules.LATE_MS)), logged(LogKind.DROPPED).single())
    }

    @Test fun resumedRingKeepsItsRingId() {
        runBlocking { scheduler.enable(6, 45) }
        val s = fireNext()
        val ring = s.ringId
        // The process ends mid-ring: no STOP, the record stays.
        ringing.ended(s)
        now += 5 * 60_000
        BootReceiver().onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        awaitAppWork()
        val resumed = logged(LogKind.RESUMED).single()
        assertEquals(ring, resumed.ring)
        assertEquals(300_000L, resumed.detail["sinceMs"])
        assertEquals(ring, fireNext().ringId)
    }

    @Test fun ringCutOffTooLongAgoIsLoggedAsDropped() {
        settings.editSaved {
            it[longPreferencesKey("ringing_since")] = now - AlarmRules.LATE_MS
            it[stringPreferencesKey("ringing_video")] = "cccccccccc1"
            it[stringPreferencesKey("ring_id")] = "r-old"
        }
        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        awaitAppWork()
        assertEquals(LogEntry(now, LogKind.DROPPED, "r-old", mapOf("alarm" to "ring", "sinceMs" to AlarmRules.LATE_MS)), logged(LogKind.DROPPED).single())
    }

    @Test fun bootBroadcastsAreLogged() {
        BootReceiver().onReceive(app, Intent(Intent.ACTION_LOCKED_BOOT_COMPLETED))
        awaitAppWork()
        BootReceiver().onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        awaitAppWork()
        BootReceiver().onReceive(app, Intent("com.example.SPOOF"))
        awaitAppWork()
        assertEquals(
            listOf(mapOf("broadcast" to "locked boot"), mapOf("broadcast" to "update", "version" to BuildConfig.VERSION_NAME)),
            logged(LogKind.BOOT).map { it.detail },
        )
    }

    /** An alarm set by a version before the log: its intent has no ID. It still rings, under a new one. */
    @Test fun alarmFromBeforeTheLogGetsAnId() {
        AlarmReceiver().onReceive(app, Intent(app, AlarmReceiver::class.java))
        awaitAppWork()
        val fired = logged(LogKind.FIRED).single()
        assertNotNull(fired.ring)
        assertEquals(mapOf("alarm" to "unknown"), fired.detail)
    }
}
