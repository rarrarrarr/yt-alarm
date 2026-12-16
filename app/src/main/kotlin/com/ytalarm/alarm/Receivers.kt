package com.ytalarm.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import java.util.UUID
import com.ytalarm.BuildConfig
import com.ytalarm.WallClock
import com.ytalarm.alarmlog.AlarmLog
import com.ytalarm.alarmlog.LogKind
import com.ytalarm.settings.AlarmSettingsRepository
import com.ytalarm.videos.Downloads
import com.ytalarm.AppWork

@AndroidEntryPoint
class AlarmReceiver : BroadcastReceiver() {
    @Inject lateinit var settings: AlarmSettingsRepository
    @Inject lateinit var scheduler: AlarmScheduler
    @Inject lateinit var notifications: RingNotifications
    @Inject lateinit var log: AlarmLog
    @Inject lateinit var clock: WallClock
    @Inject lateinit var appWork: AppWork

    override fun onReceive(c: Context, intent: Intent) {
        // Set by AlarmScheduler. An alarm set by a version before the log has none: it gets an ID now.
        val alarm = intent.getStringExtra(AlarmScheduler.EXTRA_ALARM) ?: "unknown"
        val ring = intent.getStringExtra(AlarmScheduler.EXTRA_RING) ?: UUID.randomUUID().toString()
        val due = intent.getLongExtra(AlarmScheduler.EXTRA_DUE, 0L)
        // First, before anything is read: an exact alarm firing is one of the moments Android lets an app start a
        // foreground service from the background, and only briefly. If it refuses anyway, ring with a banner that
        // has its own sound.
        val started = try {
            c.startForegroundService(AlarmService.startIntent(c, ring, due))
            true
        } catch (_: Exception) {
            notifications.postFallback()
            false
        }
        val now = clock.now()
        appWork.launch(goAsync()) {
            log.add(LogKind.FIRED, ring, "alarm" to alarm, *listOfNotNull(due.takeIf { it > 0 }?.let { "lateMs" to now - it }).toTypedArray())
            if (!started) log.add(LogKind.BANNER, ring)
            scheduler.scheduleNext()
            // A snooze or test alarm due now is the one ringing: the service forgets it before choosing its video.
            // Without the service, this does.
            if (!started) settings.alarmRang()
        }
    }
}

/**
 * Alarms are forgotten on reboot and on app update; set the next one again, a snoozed one and the test alarm. Also on a time zone or
 * clock change: the alarm is a fixed moment, so after travelling it would ring at the old local time. A ring the
 * update or reboot cut off rings again (AlarmScheduler.resumeRing), and an alarm, snooze or test alarm that came due
 * during it rings late (AlarmScheduler.ringMissed, restoreSnooze, restoreTest), up to AlarmRules.LATE_MS late.
 */
@AndroidEntryPoint
class BootReceiver : BroadcastReceiver() {
    @Inject lateinit var scheduler: AlarmScheduler
    @Inject lateinit var downloads: Downloads
    @Inject lateinit var ringing: Ringing
    @Inject lateinit var log: AlarmLog
    @Inject lateinit var appWork: AppWork

    override fun onReceive(c: Context, intent: Intent) {
        // It's exported, so any app can send it an intent naming it directly. These actions only the system can
        // send; anything else is ignored.
        if (intent.action !in ACTIONS) return
        appWork.launch(goAsync()) {
            val broadcast = LOG_NAMES.getValue(intent.action!!)
            if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
                log.add(LogKind.BOOT, null, "broadcast" to broadcast, "version" to BuildConfig.VERSION_NAME)
            } else {
                log.add(LogKind.BOOT, null, "broadcast" to broadcast)
            }
            val ringingNow = ringing.current != null
            // A daily alarm due during a reboot rings late. First: scheduleNext moves its due time on.
            if (!ringingNow) scheduler.ringMissed()
            scheduler.scheduleNext()
            scheduler.restoreSnooze()
            scheduler.restoreTest()
            // An update or reboot while ringing ended the ring: ring again. (A time change while ringing doesn't.)
            if (!ringingNow) scheduler.resumeRing()
            // After an app update: the old video setting has just moved into the list, to be saved.
            downloads.queueAll()
        }
    }

    companion object {
        /** The manifest's intent filter for this receiver. */
        val ACTIONS = setOf(
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_TIME_CHANGED, // "android.intent.action.TIME_SET"
        )

        /** Each action's name in the log's BOOT lines. */
        private val LOG_NAMES = mapOf(
            Intent.ACTION_LOCKED_BOOT_COMPLETED to "locked boot",
            Intent.ACTION_BOOT_COMPLETED to "boot",
            Intent.ACTION_MY_PACKAGE_REPLACED to "update",
            Intent.ACTION_TIMEZONE_CHANGED to "time zone",
            Intent.ACTION_TIME_CHANGED to "time",
        )
    }
}
