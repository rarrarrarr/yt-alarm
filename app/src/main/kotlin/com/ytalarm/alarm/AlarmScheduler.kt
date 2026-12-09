package com.ytalarm.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.DayOfWeek
import java.time.ZoneId
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random
import com.ytalarm.WallClock
import com.ytalarm.alarmlog.AlarmLog
import com.ytalarm.alarmlog.LogKind
import com.ytalarm.ui.main.MainActivity
import com.ytalarm.settings.AlarmSettingsRepository
import com.ytalarm.videos.VideoLibrary
import com.ytalarm.videos.VideoRules

/**
 * Sets the alarm with Android's AlarmManager, from the settings (AlarmSettingsRepository): the daily alarm,
 * a snooze and the test alarm. An alarm fires once, so the next one is set each time ([scheduleNext]).
 *
 * Each alarm gets a ring ID when it's set (AlarmLog's SET line), saved with its due time, so that every log line
 * about it, a late ring after a reboot included, carries the same ID. The alarm's intent carries the ID, which
 * alarm it is and when it was due, for AlarmReceiver's FIRED line.
 */
@Singleton
class AlarmScheduler @Inject constructor(
    @ApplicationContext context: Context,
    private val clock: WallClock,
    private val settings: AlarmSettingsRepository,
    private val library: VideoLibrary,
    private val volumes: Volumes,
    private val log: AlarmLog,
) {
    private val c = context.applicationContext

    /**
     * Whether the next ring plays a saved video (with "Save videos" on, VideoRules.pickVideo has one to pick),
     * rather than streaming the wake-up video, which before the first unlock means the tone.
     */
    suspend fun savedVideoWillPlay(): Boolean {
        val s = settings.current()
        return s.saveVideos &&
            VideoRules.pickVideo(library.savedIds(), s.wakeVideo, s.shuffle, s.shuffleExcluded, s.lastPlayed, Random.Default) != null
    }

    /**
     * Rings again after the snooze length; returns when. The time is saved so that a reboot meanwhile
     * (when Android forgets alarms) sets it again: see [restoreSnooze].
     */
    suspend fun snooze(video: String? = null, after: String? = null): Long {
        val at = clock.now() + settings.current().snoozeMinutes * 60_000L
        val ring = newRing()
        // The video that was ringing, so the snooze replays it rather than shuffling to another.
        settings.saveSnooze(at, video, ring)
        setAt(at, SNOOZE, ALARM_SNOOZE, ring, at)
        // [after]: the ring it snoozed.
        log.add(LogKind.SET, ring, "alarm" to ALARM_SNOOZE, "for" to at, *listOfNotNull(after?.let { "after" to it }).toTypedArray())
        return at
    }

    /**
     * After a reboot or clock change: sets a snooze that hasn't rung yet again. One that came due while Android
     * had forgotten it rings now, if that was less than AlarmRules.LATE_MS ago, as a missed daily alarm does
     * ([ringMissed]); it replays its video, as on time (AlarmSettingsRepository.alarmRang). Older, it's forgotten.
     *
     * With [ringLate] false (opening the app, after a force stop), only a snooze still to come is set again: a past
     * one is left alone, neither rung nor forgotten. It may be ringing this moment, or just stopped, and someone
     * opening the app is awake anyway.
     */
    suspend fun restoreSnooze(ringLate: Boolean = true) {
        // A snooze set by a version before the log has no ID.
        restore(settings.current().snoozedUntil, settings.snoozeRing(), SNOOZE, ALARM_SNOOZE, ringLate) { settings.clearSnooze() }
    }

    /** After a reboot or clock change, or on opening the app: the test alarm, as [restoreSnooze] does a snooze. */
    suspend fun restoreTest(ringLate: Boolean = true) {
        restore(settings.testDue(), settings.testRing(), TEST, ALARM_TEST, ringLate) { settings.clearTest() }
    }

    /** A saved alarm due [at] (0: none), set again, rung late or forgotten ([forget]): see [restoreSnooze]. */
    private suspend fun restore(at: Long, savedRing: String?, requestCode: Int, alarm: String, ringLate: Boolean, forget: suspend () -> Unit) {
        if (at == 0L) return
        val now = clock.now()
        val ring = savedRing ?: newRing()
        when {
            at > now -> setAt(at, requestCode, alarm, ring, at)
            !ringLate -> {}
            AlarmRules.ringsLate(at, now) -> {
                setAt(now, LATE, alarm, ring, at)
                log.add(LogKind.LATE, ring, "alarm" to alarm, "lateMs" to now - at)
            }
            else -> {
                forget()
                log.add(LogKind.DROPPED, ring, "alarm" to alarm, "lateMs" to now - at)
            }
        }
    }

    /**
     * After a reboot: if the daily alarm came due while Android had forgotten it, less than AlarmRules.LATE_MS
     * ago, sets an alarm for now. Call before [scheduleNext], which moves the saved due time on to the next day:
     * so of the two broadcasts a reboot sends (locked, then unlocked), only the first rings.
     */
    suspend fun ringMissed(): Boolean {
        if (!settings.current().enabled) return false
        val now = clock.now()
        val due = settings.dailyDue()
        val ring = settings.dailyRing() ?: newRing()
        if (!AlarmRules.ringsLate(due, now)) {
            // Passed, and too long ago: the alarm is lost. scheduleNext then moves the due time on, so it's logged once.
            if (due > 0 && due <= now) log.add(LogKind.DROPPED, ring, "alarm" to ALARM_DAILY, "lateMs" to now - due)
            return false
        }
        setAt(now, LATE, ALARM_DAILY, ring, due)
        log.add(LogKind.LATE, ring, "alarm" to ALARM_DAILY, "lateMs" to now - due)
        return true
    }

    /**
     * After the process ended while ringing (an app update, low memory, a reboot): if the ring was cut off
     * recently, sets an alarm for now. It rings as any alarm does, through AlarmReceiver, which Android lets
     * start the ring from the background, and replays the same video (AlarmSettingsRepository.startRing).
     * Otherwise puts back the volumes it raised, where they're still as it left them (Volumes.putBackLater).
     */
    suspend fun resumeRing(): Boolean {
        // Before interruptedRing forgets them with a ring too old.
        val raised = settings.raisedVolumes()
        val record = settings.ringRecord()
        val now = clock.now()
        if (!settings.interruptedRing()) {
            if (record != null) log.add(LogKind.DROPPED, record.second, "alarm" to ALARM_RING, "sinceMs" to now - record.first)
            if (raised.isNotEmpty()) {
                volumes.putBackLater(raised)
                log.add(LogKind.VOLUME, record?.second, *Volumes.logDetail("put back later", raised))
                settings.ringEnded()
            }
            return false
        }
        val (since, ring) = record!!
        val id = ring ?: newRing()
        setAt(now, LATE, ALARM_RING, id, since)
        log.add(LogKind.RESUMED, id, "sinceMs" to now - since)
        return true
    }

    /** Cancels a snoozed alarm that hasn't rung yet. */
    suspend fun cancelSnooze() {
        settings.clearSnooze()
        alarmManager().cancel(firePending(SNOOZE))
    }

    /** Saves the alarm's time and days and schedules its next ring; returns when that is. */
    suspend fun enable(hour: Int, minute: Int, days: Set<DayOfWeek> = AlarmRules.EVERY_DAY): Long {
        settings.saveAlarm(hour, minute, days)
        return scheduleNext()
    }

    suspend fun disable() {
        settings.saveAlarmOff()
        alarmManager().cancel(firePending(DAILY))
        // Turning the alarm off also cancels a snoozed one, and one about to ring late.
        cancelSnooze()
        alarmManager().cancel(firePending(LATE))
    }

    /** Called at enable, after each ring and after a reboot: an alarm fires once, so the next ringing day is set each time. */
    suspend fun scheduleNext(): Long {
        val s = settings.current()
        if (!s.enabled) return -1
        val next = AlarmRules.nextRing(s.hour, s.minute, clock.now(), ZoneId.systemDefault(), s.days)
        // The same alarm set again (after a reboot, on opening the app) keeps its ID, and isn't logged again.
        val saved = settings.dailyRing()?.takeIf { settings.dailyDue() == next }
        val ring = saved ?: newRing()
        setAt(next, DAILY, ALARM_DAILY, ring, next)
        settings.saveDailyDue(next, ring)
        if (saved == null) log.add(LogKind.SET, ring, "alarm" to ALARM_DAILY, "for" to next)
        return next
    }

    /**
     * The test alarm, in [seconds]. It's an alarm like the others: saved, so that a reboot meanwhile sets it again
     * or rings it late ([restoreTest]).
     */
    suspend fun testIn(seconds: Int) {
        val at = clock.now() + seconds * 1000L
        val ring = newRing()
        settings.saveTest(at, ring)
        setAt(at, TEST, ALARM_TEST, ring, at)
        log.add(LogKind.SET, ring, "alarm" to ALARM_TEST, "for" to at)
    }

    // Before Android 12 exact alarms needed no permission (and this call doesn't exist).
    fun canScheduleExact() = Build.VERSION.SDK_INT < 31 || alarmManager().canScheduleExactAlarms()

    // setAlarmClock, not setExact: it survives Doze and shows the alarm icon in the status bar like a real alarm.
    // [alarm], [ring] and [due] ride in the intent, for AlarmReceiver's log line (see the class comment).
    private fun setAt(time: Long, requestCode: Int, alarm: String, ring: String, due: Long) {
        val show = PendingIntent.getActivity(
            c, 1, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val fire = Intent(c, AlarmReceiver::class.java)
            .putExtra(EXTRA_ALARM, alarm)
            .putExtra(EXTRA_RING, ring)
            .putExtra(EXTRA_DUE, due)
        alarmManager().setAlarmClock(AlarmManager.AlarmClockInfo(time, show), firePending(requestCode, fire))
    }

    // Cancelling needs no extras: Android matches the request code and the intent without them.
    private fun firePending(requestCode: Int, fire: Intent = Intent(c, AlarmReceiver::class.java)) = PendingIntent.getBroadcast(
        c, requestCode, fire,
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun newRing() = UUID.randomUUID().toString()

    private fun alarmManager() = c.getSystemService(AlarmManager::class.java)

    companion object {
        // The alarm's intent: which alarm it is (one of the ALARM_ names), its ring ID, and when it was due.
        const val EXTRA_ALARM = "alarm"
        const val EXTRA_RING = "ring"
        const val EXTRA_DUE = "due"
        const val ALARM_DAILY = "daily"
        const val ALARM_SNOOZE = "snooze"
        const val ALARM_TEST = "test"
        /** A ring cut off by the process ending, resumed. */
        const val ALARM_RING = "ring"

        private const val DAILY = 0
        private const val SNOOZE = 8
        private const val TEST = 9
        // Every alarm set for now, to ring late: a ring resumed, a missed daily alarm, snooze or test. One code, so
        // that if a reboot leaves more than one, each replaces the last and the alarm rings once.
        private const val LATE = 10
    }
}
