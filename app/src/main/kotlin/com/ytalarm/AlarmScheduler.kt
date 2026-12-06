package com.ytalarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.os.UserManager
import java.time.ZoneId
import kotlin.random.Random

object AlarmScheduler {
    const val DEFAULT_VIDEO = "2N0ShfOOEq4"
    const val DEFAULT_SNOOZE_MINUTES = 8
    const val DEFAULT_WALK_STEPS = 6 // about 12 feet
    const val DEFAULT_QUALITY = 720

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
    /** Sends each time a setting changes, here or from the alarm (a snooze, the next day's alarm). */
    fun changes(c: Context) = prefs(c).changes()

    private fun prefs(c: Context): SharedPreferences {
        val deviceStorage = c.createDeviceProtectedStorageContext()
        if (!movedPrefs) {
            movedPrefs = true
            if (c.getSystemService(UserManager::class.java).isUserUnlocked) {
                deviceStorage.moveSharedPreferencesFrom(c, PREFS)
            }
        }
        val prefs = deviceStorage.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.contains("wake_video")) moveVideoSetting(c, prefs)
        return prefs
    }

    /**
     * Older versions had one video, the `video` setting: it becomes the first entry in the video list
     * (to be saved) and the wake-up video. A new install starts the same way with the default video.
     */
    private fun moveVideoSetting(c: Context, prefs: SharedPreferences) {
        val id = prefs.getString("video", null) ?: DEFAULT_VIDEO
        VideoLibrary.add(c, id)
        prefs.save {
            putString("wake_video", id)
            remove("video")
        }
    }

    fun isEnabled(c: Context) = prefs(c).getBoolean("enabled", false)
    fun hour(c: Context) = prefs(c).getInt("hour", 7)
    fun minute(c: Context) = prefs(c).getInt("minute", 0)
    /** The chosen wake-up video. With shuffle on it's what streams when no saved video is in the shuffle. */
    fun wakeVideo(c: Context) = prefs(c).getString("wake_video", DEFAULT_VIDEO) ?: DEFAULT_VIDEO
    /** Shuffle: a different saved video each time the alarm rings. */
    fun shuffle(c: Context) = prefs(c).getBoolean("shuffle", false)
    /**
     * The saved videos left out of the shuffle. Exclusions rather than inclusions, so that newly saved
     * videos join it on their own.
     */
    fun shuffleExcluded(c: Context): Set<String> = prefs(c).getStringSet("shuffle_excluded", null)?.toSet() ?: emptySet()
    /**
     * Save videos on the phone (on unless turned off). Off, the alarm streams the wake-up video as before,
     * nothing downloads, and shuffle is off; saved files are kept, not deleted.
     */
    fun saveVideos(c: Context) = prefs(c).getBoolean("save_videos", true)
    /** The highest video quality to save, as a height such as 720. Applies to new downloads only. */
    fun quality(c: Context) = prefs(c).getInt("quality", DEFAULT_QUALITY)
    /** Download videos only on an unmetered network (Wi-Fi). On unless turned off: a video can be tens of MB. */
    fun wifiOnly(c: Context) = prefs(c).getBoolean("wifi_only", true)
    /** The video the alarm played last (or is playing), or null if it hasn't rung since this setting began. */
    fun lastPlayed(c: Context): String? = prefs(c).getString("last_played", null)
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
    /** Makes [id] the wake-up video, adding it to the video list if it isn't there. */
    fun setVideo(c: Context, id: String) {
        val p = prefs(c)
        VideoLibrary.add(c, id)
        p.save { putString("wake_video", id) }
    }

    fun setSaveVideos(c: Context, on: Boolean) {
        prefs(c).save { putBoolean("save_videos", on) }
    }

    fun setQuality(c: Context, height: Int) {
        prefs(c).save { putInt("quality", height) }
    }

    fun setWifiOnly(c: Context, on: Boolean) {
        prefs(c).save { putBoolean("wifi_only", on) }
    }

    fun setShuffle(c: Context, on: Boolean) {
        prefs(c).save { putBoolean("shuffle", on) }
    }

    /** Puts saved video [id] in the shuffle or leaves it out; returns false if it's the last one in and can't leave. */
    fun setInShuffle(c: Context, id: String, on: Boolean): Boolean {
        val excluded = shuffleExcluded(c)
        if (!on && !Rules.canLeaveShuffle(id, VideoLibrary.savedIds(c), excluded)) return false
        prefs(c).save { putStringSet("shuffle_excluded", if (on) excluded - id else excluded + id) }
        return true
    }

    /** Whether video [id] can be deleted now: see Rules.canDelete. */
    fun canDelete(c: Context, id: String): Boolean {
        val all = VideoLibrary.all(c)
        return Rules.canDelete(
            id, all.map { it.id }, all.filter { it.state == VideoLibrary.State.SAVED }.map { it.id },
            wakeVideo(c), shuffle(c), shuffleExcluded(c),
        )
    }

    /**
     * Deletes video [id] and its files, if [canDelete] allows it; returns whether it did. Deleting the
     * wake-up video (allowed only with shuffle on) makes the first saved video the wake-up video.
     */
    fun deleteVideo(c: Context, id: String): Boolean {
        if (!canDelete(c, id)) return false
        VideoLibrary.remove(c, id)
        val excluded = shuffleExcluded(c)
        val wake = wakeVideo(c)
        prefs(c).save {
            putStringSet("shuffle_excluded", excluded - id)
            if (wake == id) {
                val rest = VideoLibrary.all(c)
                val next = rest.firstOrNull { it.state == VideoLibrary.State.SAVED } ?: rest.first()
                putString("wake_video", next.id)
            }
        }
        return true
    }

    /**
     * Whether the next ring plays a saved video (with "Save videos" on, Rules.pickVideo has one to pick),
     * rather than streaming the wake-up video, which before the first unlock means the tone.
     */
    fun savedVideoWillPlay(c: Context): Boolean = saveVideos(c) &&
        Rules.pickVideo(VideoLibrary.savedIds(c), wakeVideo(c), shuffle(c), shuffleExcluded(c), lastPlayed(c), Random.Default) != null

    /**
     * The alarm is starting to ring: chooses its video and records it as [lastPlayed]. A snooze ringing
     * replays the video that was snoozed; otherwise Rules.pickVideo chooses, and with no saved video to
     * pick the wake-up video streams.
     */
    fun startRing(c: Context, random: Random = Random.Default): String {
        val p = prefs(c)
        val id = p.getString("replay_video", null)
            ?: if (saveVideos(c)) {
                Rules.pickVideo(VideoLibrary.savedIds(c), wakeVideo(c), shuffle(c), shuffleExcluded(c), lastPlayed(c), random)
            } else {
                null
            }
            ?: wakeVideo(c)
        p.save {
            remove("replay_video")
            putString("last_played", id)
        }
        return id
    }

    fun setSnoozeMinutes(c: Context, minutes: Int) {
        prefs(c).save { putInt("snooze_minutes", minutes) }
    }

    fun setWalkToStop(c: Context, on: Boolean) {
        prefs(c).save { putBoolean("walk_to_stop", on) }
    }

    fun setWalkEscape(c: Context, on: Boolean) {
        prefs(c).save { putBoolean("walk_escape", on) }
    }

    fun setWalkToSnooze(c: Context, on: Boolean) {
        prefs(c).save { putBoolean("walk_to_snooze", on) }
    }

    fun setWalkSteps(c: Context, steps: Int) {
        prefs(c).save { putInt("walk_steps", steps) }
    }

    /**
     * Rings again after the snooze length; returns when. The time is saved so that a reboot meanwhile
     * (when Android forgets alarms) sets it again: see [restoreSnooze].
     */
    fun snooze(c: Context, video: String? = null): Long {
        val at = System.currentTimeMillis() + snoozeMinutes(c) * 60_000L
        // The video that was ringing, so the snooze replays it rather than shuffling to another.
        prefs(c).save {
            putLong("snooze_until", at)
            if (video != null) putString("snooze_video", video) else remove("snooze_video")
        }
        setAt(c, at, SNOOZE)
        return at
    }

    /** After a reboot or clock change: sets a snooze that hasn't rung yet again, and forgets one whose time has passed. */
    fun restoreSnooze(c: Context) {
        val at = snoozedUntil(c)
        if (at == 0L) return
        if (at > System.currentTimeMillis()) setAt(c, at, SNOOZE) else clearSnooze(c)
    }

    /**
     * An alarm is ringing: a snooze due by now is the one ringing, so forget it, and have [startRing]
     * replay the snoozed video.
     */
    fun snoozeRang(c: Context) {
        val at = snoozedUntil(c)
        if (at == 0L || at > System.currentTimeMillis() + 1000) return
        val p = prefs(c)
        val video = p.getString("snooze_video", null)
        p.save {
            remove("snooze_until")
            remove("snooze_video")
            if (video != null) putString("replay_video", video)
        }
    }

    /** Cancels a snoozed alarm that hasn't rung yet. */
    fun cancelSnooze(c: Context) {
        clearSnooze(c)
        alarmManager(c).cancel(firePending(c, SNOOZE))
    }

    private fun clearSnooze(c: Context) {
        prefs(c).save {
            remove("snooze_until")
            remove("snooze_video")
        }
    }

    /** Saves the daily time and schedules its next occurrence; returns when that is. */
    fun enable(c: Context, hour: Int, minute: Int): Long {
        prefs(c).save {
            putBoolean("enabled", true)
            putInt("hour", hour)
            putInt("minute", minute)
        }
        return scheduleNext(c)
    }

    fun disable(c: Context) {
        prefs(c).save { putBoolean("enabled", false) }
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
