package com.ytalarm.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random
import com.ytalarm.WallClock
import com.ytalarm.ui.main.MainActivity
import com.ytalarm.settings.AlarmSettingsRepository
import com.ytalarm.videos.VideoLibrary
import com.ytalarm.videos.VideoRules

/**
 * Sets the alarm with Android's AlarmManager, from the settings (AlarmSettingsRepository): the daily alarm,
 * a snooze and the test alarm. An alarm fires once, so the next one is set each time ([scheduleNext]).
 */
@Singleton
class AlarmScheduler @Inject constructor(
    @ApplicationContext context: Context,
    private val clock: WallClock,
    private val settings: AlarmSettingsRepository,
    private val library: VideoLibrary,
    private val volumes: Volumes,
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
    suspend fun snooze(video: String? = null): Long {
        val at = clock.now() + settings.current().snoozeMinutes * 60_000L
        // The video that was ringing, so the snooze replays it rather than shuffling to another.
        settings.saveSnooze(at, video)
        setAt(at, SNOOZE)
        return at
    }

    /**
     * After a reboot or clock change: sets a snooze that hasn't rung yet again. One that came due while Android
     * had forgotten it rings now, if that was less than AlarmRules.LATE_MS ago, as a missed daily alarm does
     * ([ringMissed]); it replays its video, as on time (AlarmSettingsRepository.snoozeRang). Older, it's forgotten.
     *
     * With [ringLate] false (opening the app, after a force stop), only a snooze still to come is set again: a past
     * one is left alone, neither rung nor forgotten. It may be ringing this moment, or just stopped, and someone
     * opening the app is awake anyway.
     */
    suspend fun restoreSnooze(ringLate: Boolean = true) {
        val at = settings.current().snoozedUntil
        if (at == 0L) return
        val now = clock.now()
        when {
            at > now -> setAt(at, SNOOZE)
            !ringLate -> {}
            AlarmRules.ringsLate(at, now) -> setAt(now, LATE)
            else -> settings.clearSnooze()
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
        if (!AlarmRules.ringsLate(settings.dailyDue(), now)) return false
        setAt(now, LATE)
        return true
    }

    /**
     * After the process ended while ringing (an app update, low memory, a reboot): if the ring was cut off
     * recently, sets an alarm for now. It rings as any alarm does, through AlarmReceiver, which Android lets
     * start the ring from the background, and replays the same video (AlarmSettingsRepository.startRing).
     * Otherwise puts back the volumes it raised, where they're still as it left them (Volumes.putBackLater).
     */
    suspend fun resumeRing(): Boolean {
        val raised = settings.raisedVolumes() // before interruptedRing forgets them with a ring too old
        if (!settings.interruptedRing()) {
            if (raised.isNotEmpty()) {
                volumes.putBackLater(raised)
                settings.ringEnded()
            }
            return false
        }
        setAt(clock.now(), LATE)
        return true
    }

    /** Cancels a snoozed alarm that hasn't rung yet. */
    suspend fun cancelSnooze() {
        settings.clearSnooze()
        alarmManager().cancel(firePending(SNOOZE))
    }

    /** Saves the daily time and schedules its next occurrence; returns when that is. */
    suspend fun enable(hour: Int, minute: Int): Long {
        settings.saveAlarm(hour, minute)
        return scheduleNext()
    }

    suspend fun disable() {
        settings.saveAlarmOff()
        alarmManager().cancel(firePending(DAILY))
        // Turning the alarm off also cancels a snoozed one, and one about to ring late.
        cancelSnooze()
        alarmManager().cancel(firePending(LATE))
    }

    /** Called at enable, after each ring and after a reboot: an alarm fires once, so the next day is set each time. */
    suspend fun scheduleNext(): Long {
        val s = settings.current()
        if (!s.enabled) return -1
        val next = AlarmRules.nextRing(s.hour, s.minute, clock.now(), ZoneId.systemDefault())
        setAt(next, DAILY)
        settings.saveDailyDue(next)
        return next
    }

    fun testIn(seconds: Int) = setAt(clock.now() + seconds * 1000L, TEST)

    // Before Android 12 exact alarms needed no permission (and this call doesn't exist).
    fun canScheduleExact() = Build.VERSION.SDK_INT < 31 || alarmManager().canScheduleExactAlarms()

    // setAlarmClock, not setExact: it survives Doze and shows the alarm icon in the status bar like a real alarm.
    private fun setAt(time: Long, requestCode: Int) {
        val show = PendingIntent.getActivity(
            c, 1, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        alarmManager().setAlarmClock(AlarmManager.AlarmClockInfo(time, show), firePending(requestCode))
    }

    private fun firePending(requestCode: Int) = PendingIntent.getBroadcast(
        c, requestCode, Intent(c, AlarmReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun alarmManager() = c.getSystemService(AlarmManager::class.java)

    private companion object {
        const val DAILY = 0
        const val SNOOZE = 8
        const val TEST = 9
        // Every alarm set for now, to ring late: a ring resumed, a missed daily alarm or snooze. One code, so
        // that if a reboot leaves more than one, each replaces the last and the alarm rings once.
        const val LATE = 10
    }
}
