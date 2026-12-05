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

    // Settings are saved with commit(), which writes before returning. apply() writes in the
    // background, so a restart right after (or a test's process ending) could lose them.
    fun setVideo(c: Context, id: String) {
        prefs(c).edit().putString("video", id).commit()
    }

    /** Saves the daily time and schedules its next occurrence; returns when that is. */
    fun enable(c: Context, hour: Int, minute: Int): Long {
        prefs(c).edit().putBoolean("enabled", true).putInt("hour", hour).putInt("minute", minute).commit()
        return scheduleNext(c)
    }

    fun disable(c: Context) {
        prefs(c).edit().putBoolean("enabled", false).commit()
        alarmManager(c).cancel(firePending(c, DAILY))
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
    private const val TEST = 9
}
