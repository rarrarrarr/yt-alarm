package com.ytalarm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        AlarmScheduler.scheduleNext(c)

        // Since Android 10 an app in the background can't just start an activity; a full-screen
        // notification is the sanctioned way for alarms. Locked/screen off: the ring screen opens.
        // Phone in use: it shows as a banner you tap.
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Alarm", NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null) // the ring screen makes the noise
            },
        )
        val ring = PendingIntent.getActivity(
            c, 2,
            Intent(c, RingActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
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
        nm.notify(NOTIFICATION_ID, n)
    }

    companion object {
        const val CHANNEL = "alarm"
        const val NOTIFICATION_ID = 1
    }
}

/** Alarms are forgotten on reboot and on app update; set the next one again. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        AlarmScheduler.scheduleNext(c)
    }
}
