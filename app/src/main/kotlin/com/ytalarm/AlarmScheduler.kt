package com.ytalarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.UserManager
import androidx.datastore.core.DataMigration
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.SharedPreferencesMigration
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import java.io.File
import java.time.ZoneId
import kotlin.random.Random

object AlarmScheduler {
    const val DEFAULT_VIDEO = "2N0ShfOOEq4"
    const val DEFAULT_SNOOZE_MINUTES = 8
    const val DEFAULT_WALK_STEPS = 6 // about 12 feet
    const val DEFAULT_QUALITY = 720

    private const val PREFS = "alarm"

    // The keys and their types are the old SharedPreferences file's, which the migration copies as they are.
    private val ENABLED = booleanPreferencesKey("enabled")
    private val HOUR = intPreferencesKey("hour")
    private val MINUTE = intPreferencesKey("minute")
    private val WAKE_VIDEO = stringPreferencesKey("wake_video")
    private val OLD_VIDEO = stringPreferencesKey("video")
    private val SHUFFLE = booleanPreferencesKey("shuffle")
    private val SHUFFLE_EXCLUDED = stringSetPreferencesKey("shuffle_excluded")
    private val SAVE_VIDEOS = booleanPreferencesKey("save_videos")
    private val QUALITY = intPreferencesKey("quality")
    private val WIFI_ONLY = booleanPreferencesKey("wifi_only")
    private val LAST_PLAYED = stringPreferencesKey("last_played")
    private val REPLAY_VIDEO = stringPreferencesKey("replay_video")
    private val SNOOZE_MINUTES = intPreferencesKey("snooze_minutes")
    private val SNOOZE_UNTIL = longPreferencesKey("snooze_until")
    private val SNOOZE_VIDEO = stringPreferencesKey("snooze_video")
    private val WALK_TO_STOP = booleanPreferencesKey("walk_to_stop")
    private val WALK_STEPS = intPreferencesKey("walk_steps")
    private val WALK_ESCAPE = booleanPreferencesKey("walk_escape")
    private val WALK_TO_SNOOZE = booleanPreferencesKey("walk_to_snooze")

    /**
     * The settings' file. It lives in device-protected storage, which Android lets the app read after a
     * reboot before the phone's first unlock: a phone that restarts overnight (an update) must still set and
     * ring the alarm. Normal storage stays locked until then. Its first read in each process runs the
     * migrations, before or after the first unlock (see each). internal: tests set up settings through it.
     */
    internal fun store(c: Context): DataStore<Preferences> = Stores.get(c, PREFS) { app ->
        val device = app.createDeviceProtectedStorageContext()
        PreferenceDataStoreFactory.create(
            // A damaged file reads as a new install's, as SharedPreferences did: the alarm off, the app usable.
            corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
            // In this order: each reads what the one before left.
            migrations = listOf(MoveFromNormalStorage(app, device), SharedPreferencesMigration(device, PREFS), MoveVideoSetting(app)),
            // Not preferencesDataStoreFile(): it puts the file in the application context's folder, in normal
            // storage, whichever context it's called on.
            produceFile = { File(device.filesDir, "datastore/$PREFS.preferences_pb") },
        )
    }

    /**
     * Versions before the move to device-protected storage kept the settings' file in normal storage. It's moved
     * over the first time the app runs unlocked (an app update runs BootReceiver right away, unlocked, so that
     * happens at once). Then SharedPreferencesMigration copies it into the DataStore and deletes it.
     */
    private class MoveFromNormalStorage(private val app: Context, private val device: Context) : DataMigration<Preferences> {
        override suspend fun shouldMigrate(currentData: Preferences) =
            app.getSystemService(UserManager::class.java).isUserUnlocked && File(app.dataDir, "shared_prefs/$PREFS.xml").exists()

        override suspend fun migrate(currentData: Preferences): Preferences {
            device.moveSharedPreferencesFrom(app, PREFS)
            return currentData
        }

        override suspend fun cleanUp() {}
    }

    /**
     * Older versions had one video, the `video` setting: it becomes the first entry in the video list (to be
     * saved) and the wake-up video. A new install starts the same way with the default video.
     */
    private class MoveVideoSetting(private val app: Context) : DataMigration<Preferences> {
        override suspend fun shouldMigrate(currentData: Preferences) = currentData[WAKE_VIDEO] == null

        override suspend fun migrate(currentData: Preferences): Preferences {
            val id = currentData[OLD_VIDEO] ?: DEFAULT_VIDEO
            VideoLibrary.add(app, id) // does nothing if it's there already, should this run again
            return currentData.toMutablePreferences().apply {
                this[WAKE_VIDEO] = id
                remove(OLD_VIDEO)
            }
        }

        override suspend fun cleanUp() {}
    }

    private val version = MutableStateFlow(0L)

    /**
     * Sends each time a setting changes, here or from the alarm (a snooze, the next day's alarm). From a count
     * that every write here raises once it's saved, rather than from the DataStore: that would send it from
     * DataStore's own thread, which Compose's idling in tests doesn't wait for.
     */
    fun changes(@Suppress("UNUSED_PARAMETER") c: Context): Flow<Unit> = version.drop(1).map {}

    // Reads and writes block, as SharedPreferences' did, until the callers can suspend (docs/architecture-plan.md,
    // step 3). edit returns once the file is written, as commit() did: apply() once lost the alarm time when the
    // process ended right after. After the first read DataStore keeps the settings in memory, so reads are quick.
    private fun prefs(c: Context): Preferences = runBlocking { store(c).data.first() }

    private fun save(c: Context, changes: (MutablePreferences) -> Unit) {
        runBlocking { store(c).edit { changes(it) } }
        version.update { it + 1 }
    }

    fun isEnabled(c: Context) = prefs(c)[ENABLED] ?: false
    fun hour(c: Context) = prefs(c)[HOUR] ?: 7
    fun minute(c: Context) = prefs(c)[MINUTE] ?: 0
    /** The chosen wake-up video. With shuffle on it's what streams when no saved video is in the shuffle. */
    fun wakeVideo(c: Context) = prefs(c)[WAKE_VIDEO] ?: DEFAULT_VIDEO
    /** Shuffle: a different saved video each time the alarm rings. */
    fun shuffle(c: Context) = prefs(c)[SHUFFLE] ?: false
    /**
     * The saved videos left out of the shuffle. Exclusions rather than inclusions, so that newly saved
     * videos join it on their own.
     */
    fun shuffleExcluded(c: Context): Set<String> = prefs(c)[SHUFFLE_EXCLUDED] ?: emptySet()
    /**
     * Save videos on the phone (on unless turned off). Off, the alarm streams the wake-up video as before,
     * nothing downloads, and shuffle is off; saved files are kept, not deleted.
     */
    fun saveVideos(c: Context) = prefs(c)[SAVE_VIDEOS] ?: true
    /** The highest video quality to save, as a height such as 720. Applies to new downloads only. */
    fun quality(c: Context) = prefs(c)[QUALITY] ?: DEFAULT_QUALITY
    /** Download videos only on an unmetered network (Wi-Fi). On unless turned off: a video can be tens of MB. */
    fun wifiOnly(c: Context) = prefs(c)[WIFI_ONLY] ?: true
    /** The video the alarm played last (or is playing), or null if it hasn't rung since this setting began. */
    fun lastPlayed(c: Context): String? = prefs(c)[LAST_PLAYED]
    fun snoozeMinutes(c: Context) = prefs(c)[SNOOZE_MINUTES] ?: DEFAULT_SNOOZE_MINUTES
    /** Walk to stop: STOP works only after walking [walkSteps] steps. */
    fun walkToStop(c: Context) = prefs(c)[WALK_TO_STOP] ?: false
    fun walkSteps(c: Context) = prefs(c)[WALK_STEPS] ?: DEFAULT_WALK_STEPS
    /** With walk to stop on: STOP (and Snooze) work anyway after Rules.WALK_ESCAPE_MS of ringing. Off unless chosen. */
    fun walkEscape(c: Context) = prefs(c)[WALK_ESCAPE] ?: false
    /** With walk to stop on: Snooze also works only after walking the steps. */
    fun walkToSnooze(c: Context) = prefs(c)[WALK_TO_SNOOZE] ?: false
    /** When a snoozed alarm rings again (epoch millis), or 0 if none is waiting. */
    fun snoozedUntil(c: Context) = prefs(c)[SNOOZE_UNTIL] ?: 0L

    /** Makes [id] the wake-up video, adding it to the video list if it isn't there. */
    fun setVideo(c: Context, id: String) {
        prefs(c) // the first read may add the default video: before this one, as it always has
        VideoLibrary.add(c, id)
        save(c) { it[WAKE_VIDEO] = id }
    }

    fun setSaveVideos(c: Context, on: Boolean) {
        save(c) { it[SAVE_VIDEOS] = on }
    }

    fun setQuality(c: Context, height: Int) {
        save(c) { it[QUALITY] = height }
    }

    fun setWifiOnly(c: Context, on: Boolean) {
        save(c) { it[WIFI_ONLY] = on }
    }

    fun setShuffle(c: Context, on: Boolean) {
        save(c) { it[SHUFFLE] = on }
    }

    /** Puts saved video [id] in the shuffle or leaves it out; returns false if it's the last one in and can't leave. */
    fun setInShuffle(c: Context, id: String, on: Boolean): Boolean {
        val excluded = shuffleExcluded(c)
        if (!on && !Rules.canLeaveShuffle(id, VideoLibrary.savedIds(c), excluded)) return false
        save(c) { it[SHUFFLE_EXCLUDED] = if (on) excluded - id else excluded + id }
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
        val next = if (wakeVideo(c) == id) {
            val rest = VideoLibrary.all(c)
            (rest.firstOrNull { it.state == VideoLibrary.State.SAVED } ?: rest.first()).id
        } else {
            null
        }
        save(c) {
            it[SHUFFLE_EXCLUDED] = excluded - id
            if (next != null) it[WAKE_VIDEO] = next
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
        val id = prefs(c)[REPLAY_VIDEO]
            ?: if (saveVideos(c)) {
                Rules.pickVideo(VideoLibrary.savedIds(c), wakeVideo(c), shuffle(c), shuffleExcluded(c), lastPlayed(c), random)
            } else {
                null
            }
            ?: wakeVideo(c)
        save(c) {
            it.remove(REPLAY_VIDEO)
            it[LAST_PLAYED] = id
        }
        return id
    }

    fun setSnoozeMinutes(c: Context, minutes: Int) {
        save(c) { it[SNOOZE_MINUTES] = minutes }
    }

    fun setWalkToStop(c: Context, on: Boolean) {
        save(c) { it[WALK_TO_STOP] = on }
    }

    fun setWalkEscape(c: Context, on: Boolean) {
        save(c) { it[WALK_ESCAPE] = on }
    }

    fun setWalkToSnooze(c: Context, on: Boolean) {
        save(c) { it[WALK_TO_SNOOZE] = on }
    }

    fun setWalkSteps(c: Context, steps: Int) {
        save(c) { it[WALK_STEPS] = steps }
    }

    /**
     * Rings again after the snooze length; returns when. The time is saved so that a reboot meanwhile
     * (when Android forgets alarms) sets it again: see [restoreSnooze].
     */
    fun snooze(c: Context, video: String? = null): Long {
        val at = System.currentTimeMillis() + snoozeMinutes(c) * 60_000L
        // The video that was ringing, so the snooze replays it rather than shuffling to another.
        save(c) {
            it[SNOOZE_UNTIL] = at
            if (video != null) it[SNOOZE_VIDEO] = video else it.remove(SNOOZE_VIDEO)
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
        val video = prefs(c)[SNOOZE_VIDEO]
        save(c) {
            it.remove(SNOOZE_UNTIL)
            it.remove(SNOOZE_VIDEO)
            if (video != null) it[REPLAY_VIDEO] = video
        }
    }

    /** Cancels a snoozed alarm that hasn't rung yet. */
    fun cancelSnooze(c: Context) {
        clearSnooze(c)
        alarmManager(c).cancel(firePending(c, SNOOZE))
    }

    private fun clearSnooze(c: Context) {
        save(c) {
            it.remove(SNOOZE_UNTIL)
            it.remove(SNOOZE_VIDEO)
        }
    }

    /** Saves the daily time and schedules its next occurrence; returns when that is. */
    fun enable(c: Context, hour: Int, minute: Int): Long {
        save(c) {
            it[ENABLED] = true
            it[HOUR] = hour
            it[MINUTE] = minute
        }
        return scheduleNext(c)
    }

    fun disable(c: Context) {
        save(c) { it[ENABLED] = false }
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
