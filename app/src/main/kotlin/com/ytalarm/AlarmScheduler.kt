package com.ytalarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import java.util.Calendar

object AlarmScheduler {
    const val DEFAULT_VIDEO = "2N0ShfOOEq4"

    private fun prefs(c: Context) = c.getSharedPreferences("alarm", Context.MODE_PRIVATE)

    fun isEnabled(c: Context) = prefs(c).getBoolean("enabled", false)
    fun hour(c: Context) = prefs(c).getInt("hour", 7)
    fun minute(c: Context) = prefs(c).getInt("minute", 0)
    fun videoId(c: Context) = prefs(c).getString("video", DEFAULT_VIDEO) ?: DEFAULT_VIDEO

    fun setVideo(c: Context, id: String) = prefs(c).edit().putString("video", id).apply()

    /** Saves the daily time and schedules its next occurrence; returns when that is. */
    fun enable(c: Context, hour: Int, minute: Int): Long {
        prefs(c).edit().putBoolean("enabled", true).putInt("hour", hour).putInt("minute", minute).apply()
        return scheduleNext(c)
    }

    fun disable(c: Context) {
        prefs(c).edit().putBoolean("enabled", false).apply()
        alarmManager(c).cancel(firePending(c, DAILY))
    }

    /** Called at enable, after each ring and after a reboot: an alarm fires once, so the next day is set each time. */
    fun scheduleNext(c: Context): Long {
        if (!isEnabled(c)) return -1
        val next = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour(c))
            set(Calendar.MINUTE, minute(c))
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= System.currentTimeMillis() + 1000) add(Calendar.DAY_OF_YEAR, 1)
        }.timeInMillis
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

    /** Accepts a full YouTube link, a youtu.be link or a bare 11-character id. */
    fun parseVideoId(input: String): String? {
        val s = input.trim()
        Regex("""^[\w-]{11}$""").find(s)?.let { return it.value }
        Regex("""(?:v=|youtu\.be/|/shorts/|/embed/|/live/)([\w-]{11})""").find(s)?.let { return it.groupValues[1] }
        return null
    }
}
