package com.ytalarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.os.UserManager
import java.time.ZoneId

object AlarmScheduler {
    const val DEFAULT_VIDEO = "2N0ShfOOEq4"
    const val DEFAULT_SNOOZE_MINUTES = 8
    const val DEFAULT_WALK_STEPS = 6 // about 12 feet

    private const val PREFS = "alarm"
    internal var movedPrefs = false // internal: tests reset it

    /**
     * The settings live in device-protected storage, which Android lets the app read after a reboot
     * before the phone's first unlock: a phone that restarts overnight (an update) must still set
     * and ring the alarm. Normal storage stays locked until then.
     *
     * Older versions kept them in normal storage; they're moved over the first time the app runs
     * unlocked (an app update runs BootReceiver right away, unlocked, so that happens at once).
     * Checked once per process, before the settings are first read.
     */
    private fun prefs(c: Context): SharedPreferences {
        val deviceStorage = c.createDeviceProtectedStorageContext()
        if (!movedPrefs) {
            movedPrefs = true
            if (c.getSystemService(UserManager::class.java).isUserUnlocked) {
                deviceStorage.moveSharedPreferencesFrom(c, PREFS)
            }
        }
        return deviceStorage.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    fun isEnabled(c: Context) = prefs(c).getBoolean("enabled", false)
    fun hour(c: Context) = prefs(c).getInt("hour", 7)
    fun minute(c: Context) = prefs(c).getInt("minute", 0)
    fun videoId(c: Context) = prefs(c).getString("video", DEFAULT_VIDEO) ?: DEFAULT_VIDEO
    fun snoozeMinutes(c: Context) = prefs(c).getInt("snooze_minutes", DEFAULT_SNOOZE_MINUTES)
    /** Walk to stop: STOP works only after walking [walkSteps] steps. */
    fun walkToStop(c: Context) = prefs(c).getBoolean("walk_to_stop", false)
    fun walkSteps(c: Context) = prefs(c).getInt("walk_steps", DEFAULT_WALK_STEPS)
    /** With walk to stop on: STOP (and Snooze) work anyway after Rules.WALK_ESCAPE_MS of ringing. Off unless chosen. */
    fun walkEscape(c: Context) = prefs(c).getBoolean("walk_escape", false)
    /** With walk to stop on: Snooze also works only after walking the steps. */
    fun walkToSnooze(c: Context) = prefs(c).getBoolean("walk_to_snooze", false)
    /** When a snoozed alarm rings again (epoch millis), or 0 if none is waiting. */
    fun snoozedUntil(c: Context) = prefs(c).getLong("snooze_until", 0L)

    // Settings are saved with commit(), which writes before returning. apply() writes in the
    // background, so a restart right after (or a test's process ending) could lose them.
    fun setVideo(c: Context, id: String) {
        prefs(c).edit().putString("video", id).commit()
    }

    fun setSnoozeMinutes(c: Context, minutes: Int) {
        prefs(c).edit().putInt("snooze_minutes", minutes).commit()
    }

    fun setWalkToStop(c: Context, on: Boolean) {
        prefs(c).edit().putBoolean("walk_to_stop", on).commit()
    }

    fun setWalkEscape(c: Context, on: Boolean) {
        prefs(c).edit().putBoolean("walk_escape", on).commit()
    }

    fun setWalkToSnooze(c: Context, on: Boolean) {
        prefs(c).edit().putBoolean("walk_to_snooze", on).commit()
    }

    fun setWalkSteps(c: Context, steps: Int) {
        prefs(c).edit().putInt("walk_steps", steps).commit()
    }

    /**
     * Rings again after the snooze length; returns when. The time is saved so that a reboot meanwhile
     * (when Android forgets alarms) sets it again: see [restoreSnooze].
     */
    fun snooze(c: Context): Long {
        val at = System.currentTimeMillis() + snoozeMinutes(c) * 60_000L
        prefs(c).edit().putLong("snooze_until", at).commit()
        setAt(c, at, SNOOZE)
        return at
    }

    /** After a reboot or clock change: sets a snooze that hasn't rung yet again, and forgets one whose time has passed. */
    fun restoreSnooze(c: Context) {
        val at = snoozedUntil(c)
        if (at == 0L) return
        if (at > System.currentTimeMillis()) setAt(c, at, SNOOZE) else clearSnooze(c)
    }

    /** An alarm is ringing: a snooze due by now is the one ringing, so forget it. */
    fun snoozeRang(c: Context) {
        val at = snoozedUntil(c)
        if (at != 0L && at <= System.currentTimeMillis() + 1000) clearSnooze(c)
    }

    /** Cancels a snoozed alarm that hasn't rung yet. */
    fun cancelSnooze(c: Context) {
        clearSnooze(c)
        alarmManager(c).cancel(firePending(c, SNOOZE))
    }

    private fun clearSnooze(c: Context) {
        prefs(c).edit().remove("snooze_until").commit()
    }

    /** Saves the daily time and schedules its next occurrence; returns when that is. */
    fun enable(c: Context, hour: Int, minute: Int): Long {
        prefs(c).edit().putBoolean("enabled", true).putInt("hour", hour).putInt("minute", minute).commit()
        return scheduleNext(c)
    }

    fun disable(c: Context) {
        prefs(c).edit().putBoolean("enabled", false).commit()
        alarmManager(c).cancel(firePending(c, DAILY))
        // Turning the alarm off also cancels a snoozed one.
        cancelSnooze(c)
    }

    /** Called at enable, after each ring and after a reboot: an alarm fires once, so the next day is set each time. */
    fun scheduleNext(c: Context): Long {
        if (!isEnabled(c)) return -1
        val next = Rules.nextRing(hour(c), minute(c), System.currentTimeMillis(), ZoneId.systemDefault())
        setAt(c, next, DAILY)
        return next
    }

    fun testIn(c: Context, seconds: Int) = setAt(c, System.currentTimeMillis() + seconds * 1000L, TEST)

    // Before Android 12 exact alarms needed no permission (and this call doesn't exist).
    fun canScheduleExact(c: Context) = Build.VERSION.SDK_INT < 31 || alarmManager(c).canScheduleExactAlarms()

    // setAlarmClock, not setExact: it survives Doze and shows the alarm icon in the status bar like a real alarm.
    private fun setAt(c: Context, time: Long, requestCode: Int) {
        val show = PendingIntent.getActivity(
            c, 1, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        alarmManager(c).setAlarmClock(AlarmManager.AlarmClockInfo(time, show), firePending(c, requestCode))
    }

    private fun firePending(c: Context, requestCode: Int) = PendingIntent.getBroadcast(
        c, requestCode, Intent(c, AlarmReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun alarmManager(c: Context) = c.getSystemService(AlarmManager::class.java)

    private const val DAILY = 0
    private const val SNOOZE = 8
    private const val TEST = 9
}
