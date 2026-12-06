package com.ytalarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        AlarmScheduler.scheduleNext(c)
        AlarmScheduler.snoozeRang(c)
        // An exact alarm firing is one of the moments Android lets an app start a foreground service
        // from the background. If it refuses anyway, ring with a banner that has its own sound.
        try {
            c.startForegroundService(Intent(c, AlarmService::class.java))
        } catch (_: Exception) {
            AlarmService.postFallbackNotification(c)
        }
    }
}

/**
 * Alarms are forgotten on reboot and on app update; set the next one again, and a snoozed one. Also on a time zone or
 * clock change: the alarm is a fixed moment, so after travelling it would ring at the old local time.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        AlarmScheduler.scheduleNext(c)
        AlarmScheduler.restoreSnooze(c)
        // After an app update: the old video setting has just moved into the list, to be saved.
        Downloads.queueAll(c)
    }
}
