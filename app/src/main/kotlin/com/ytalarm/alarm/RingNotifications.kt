package com.ytalarm.alarm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.provider.Settings
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import com.ytalarm.AppWork
import com.ytalarm.alarmlog.AlarmLog
import com.ytalarm.settings.AlarmSettings

/**
 * The ringing alarm's notifications: the one AlarmService runs in the foreground with, and the fallback banner
 * for when Android won't start the service. Making this reads nothing: the channels are created when a
 * notification is first needed, which may be before the phone's first unlock.
 */
@Singleton
class RingNotifications @Inject constructor(
    @ApplicationContext context: Context,
    private val log: AlarmLog,
    private val appWork: AppWork,
) {
    private val c = context.applicationContext
    private val manager get() = c.getSystemService(NotificationManager::class.java)

    /**
     * The foreground service's notification. Silent: the service plays the tone itself, and stops it while the
     * video plays. [settings] are the ring's (AlarmService.ringSettings), null until they're read: until then
     * there are no buttons. With walk to stop, STOP (and Snooze, if it needs walking too) is only on the ring
     * screen, where it shows the steps left.
     */
    fun ringing(settings: AlarmSettings?): Notification {
        createChannels()
        val ring = PendingIntent.getActivity(
            c, 2, AlarmService.ringIntent(c),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            c, 3, Intent(c, AlarmService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val snooze = PendingIntent.getService(
            c, 5, Intent(c, AlarmService::class.java).setAction(ACTION_SNOOZE),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val b = Notification.Builder(c, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("WAKE UP")
            .setContentText(if (settings?.walkToStop == true) "Tap to open, then walk to stop" else "Tap to open")
            .setCategory(Notification.CATEGORY_ALARM)
            .setFullScreenIntent(ring, true)
            .setContentIntent(ring)
            .setOngoing(true)
        val s = settings ?: return b.build()
        if (!s.walkToStop || !s.walkToSnooze) {
            b.addAction(Notification.Action.Builder(null as Icon?, "Snooze", snooze).build())
        }
        if (!s.walkToStop) {
            b.addAction(Notification.Action.Builder(null as Icon?, "Stop", stop).build())
        }
        return b.build()
    }

    /**
     * For when Android won't start the service from the background: a banner whose own sound loops
     * (insistent) until it's tapped. Opening the ring screen starts the service from the foreground,
     * which is allowed, and the service takes over and removes this banner ([cancelFallback]).
     * With "Display over other apps" granted, the ring screen opens at once too.
     */
    fun postFallback() {
        createChannels()
        val ring = PendingIntent.getActivity(
            c, 4, AlarmService.ringIntent(c, fromBanner = true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = Notification.Builder(c, FALLBACK_CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("WAKE UP")
            .setContentText("Tap to open")
            .setCategory(Notification.CATEGORY_ALARM)
            .setFullScreenIntent(ring, true)
            .setContentIntent(ring)
            .setOngoing(true)
            .build()
        n.flags = n.flags or Notification.FLAG_INSISTENT
        manager.notify(FALLBACK_ID, n)
        if (Settings.canDrawOverlays(c)) {
            try {
                c.startActivity(AlarmService.ringIntent(c, fromBanner = true))
            } catch (e: Exception) {
                // The banner still rings, and opens the ring screen when tapped.
                appWork.launch { log.warn("ring screen", e) }
            }
        }
    }

    /** Removes the fallback banner: the service has taken over, or the alarm ended. */
    fun cancelFallback() = manager.cancel(FALLBACK_ID)

    private fun createChannels() {
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Alarm", NotificationManager.IMPORTANCE_HIGH).apply { setSound(null, null) },
        )
        // A channel's sound can't be changed once created, hence a separate one for the banner that rings.
        val alarmSound = RingtoneManager.getActualDefaultRingtoneUri(c, RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
        manager.createNotificationChannel(
            NotificationChannel(FALLBACK_CHANNEL, "Alarm (fallback)", NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(alarmSound, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
            },
        )
    }

    companion object {
        /** The foreground notification's ID (AlarmService.startForeground). */
        const val ID = 1
        private const val FALLBACK_ID = 2
        private const val CHANNEL = "ringing"
        private const val FALLBACK_CHANNEL = "alarm_ring"
        /** The notification's buttons, sent to AlarmService. */
        internal const val ACTION_STOP = "com.ytalarm.STOP"
        internal const val ACTION_SNOOZE = "com.ytalarm.SNOOZE"
    }
}
