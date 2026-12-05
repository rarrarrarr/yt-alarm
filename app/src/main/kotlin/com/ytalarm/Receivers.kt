package com.ytalarm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.provider.Settings

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        AlarmScheduler.scheduleNext(c)

        // Since Android 10 an app in the background can't just start an activity; a full-screen
        // notification is the sanctioned way for alarms. Locked/screen off: the ring screen opens.
        // Phone in use: Android shows it only as a banner, so the banner itself rings (insistent:
        // the sound loops until it's tapped or the ring screen opens and cancels it).
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.deleteNotificationChannel(OLD_SILENT_CHANNEL) // a channel's sound can't be changed once created
        val alarmSound = RingtoneManager.getActualDefaultRingtoneUri(c, RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Alarm", NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(alarmSound, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
            },
        )
        val ringIntent = Intent(c, RingActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val ring = PendingIntent.getActivity(
            c, 2, ringIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = Notification.Builder(c, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("WAKE UP")
            .setContentText("Tap to open")
            .setCategory(Notification.CATEGORY_ALARM)
            .setFullScreenIntent(ring, true)
            .setContentIntent(ring)
            .setOngoing(true)
            .build()
        n.flags = n.flags or Notification.FLAG_INSISTENT
        nm.notify(NOTIFICATION_ID, n)

        // With "Display over other apps" granted, Android lets us open the ring screen from the
        // background even while the phone is unlocked and in use, so it takes over from the video.
        if (Settings.canDrawOverlays(c)) {
            try {
                c.startActivity(ringIntent)
            } catch (_: Exception) {
                // The ringing banner above is still there.
            }
        }
    }

    companion object {
        const val CHANNEL = "alarm_ring"
        private const val OLD_SILENT_CHANNEL = "alarm"
        const val NOTIFICATION_ID = 1
    }
}

/**
 * Alarms are forgotten on reboot and on app update; set the next one again. Also on a time zone or
 * clock change: the alarm is a fixed moment, so after travelling it would ring at the old local time.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        AlarmScheduler.scheduleNext(c)
    }
}
