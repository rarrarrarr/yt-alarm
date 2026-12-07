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
import java.io.File
import java.time.ZoneId
import kotlin.random.Random

/** The alarm settings, read in one go (AlarmScheduler.settings). */
data class AlarmSettings(
    val enabled: Boolean,
    val hour: Int,
    val minute: Int,
    /** The chosen wake-up video. With shuffle on it's what streams when no saved video is in the shuffle. */
    val wakeVideo: String,
    /** Shuffle: a different saved video each time the alarm rings. */
    val shuffle: Boolean,
    /** The saved videos left out of the shuffle. Exclusions rather than inclusions, so that newly saved videos join it on their own. */
    val shuffleExcluded: Set<String>,
    /**
     * Save videos on the phone (on unless turned off). Off, the alarm streams the wake-up video as before,
     * nothing downloads, and shuffle is off; saved files are kept, not deleted.
     */
    val saveVideos: Boolean,
    /** The highest video quality to save, as a height such as 720. Applies to new downloads only. */
    val quality: Int,
    /** Download videos only on an unmetered network (Wi-Fi). On unless turned off: a video can be tens of MB. */
    val wifiOnly: Boolean,
    /** The video the alarm played last (or is playing), or null if it hasn't rung since this setting began. */
    val lastPlayed: String?,
    val snoozeMinutes: Int,
    /** When a snoozed alarm rings again (epoch millis), or 0 if none is waiting. */
    val snoozedUntil: Long,
    /** Walk to stop: STOP works only after walking [walkSteps] steps. */
    val walkToStop: Boolean,
    val walkSteps: Int,
    /** With walk to stop on: STOP (and Snooze) work anyway after Rules.WALK_ESCAPE_MS of ringing. Off unless chosen. */
    val walkEscape: Boolean,
    /** With walk to stop on: Snooze also works only after walking the steps. */
    val walkToSnooze: Boolean,
)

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

    // On IO, whoever calls: DataStore runs part of a read in the caller's coroutine, and from the main thread
    // its next step would wait for the main thread. The screens' first read blocks the main thread
    // (ScreenViewModel), so that would wait for good. Seen in tests: MainActivity.onResume's AppWork against
    // the main screen's first read. Counted in Stores.busy, which tests wait on.
    private suspend fun read(c: Context): Preferences = Stores.onIo(c) { store(c).data.first() }

    /** Saves [changes]: edit returns once the file is written, as commit() did. apply() once lost the alarm time when the process ended right after. */
    private suspend fun write(c: Context, changes: (MutablePreferences) -> Unit) {
        Stores.onIo(c) { store(c).edit { changes(it) } }
        version.update { it + 1 }
    }

    /** All the settings, read once. After the first read DataStore keeps them in memory, so it's quick. */
    suspend fun settings(c: Context): AlarmSettings = read(c).toSettings()

    private fun Preferences.toSettings() = AlarmSettings(
        enabled = this[ENABLED] ?: false,
        hour = this[HOUR] ?: 7,
        minute = this[MINUTE] ?: 0,
        wakeVideo = this[WAKE_VIDEO] ?: DEFAULT_VIDEO,
        shuffle = this[SHUFFLE] ?: false,
        shuffleExcluded = this[SHUFFLE_EXCLUDED] ?: emptySet(),
        saveVideos = this[SAVE_VIDEOS] ?: true,
        quality = this[QUALITY] ?: DEFAULT_QUALITY,
        wifiOnly = this[WIFI_ONLY] ?: true,
        lastPlayed = this[LAST_PLAYED],
        snoozeMinutes = this[SNOOZE_MINUTES] ?: DEFAULT_SNOOZE_MINUTES,
        snoozedUntil = this[SNOOZE_UNTIL] ?: 0L,
        walkToStop = this[WALK_TO_STOP] ?: false,
        walkSteps = this[WALK_STEPS] ?: DEFAULT_WALK_STEPS,
        walkEscape = this[WALK_ESCAPE] ?: false,
        walkToSnooze = this[WALK_TO_SNOOZE] ?: false,
    )

    /** Makes [id] the wake-up video, adding it to the video list if it isn't there. */
    suspend fun setVideo(c: Context, id: String) {
        read(c) // the first read may add the default video: before this one, as it always has
        VideoLibrary.add(c, id)
        write(c) { it[WAKE_VIDEO] = id }
    }

    suspend fun setSaveVideos(c: Context, on: Boolean) = write(c) { it[SAVE_VIDEOS] = on }
    suspend fun setQuality(c: Context, height: Int) = write(c) { it[QUALITY] = height }
    suspend fun setWifiOnly(c: Context, on: Boolean) = write(c) { it[WIFI_ONLY] = on }
    suspend fun setShuffle(c: Context, on: Boolean) = write(c) { it[SHUFFLE] = on }
    suspend fun setSnoozeMinutes(c: Context, minutes: Int) = write(c) { it[SNOOZE_MINUTES] = minutes }
    suspend fun setWalkToStop(c: Context, on: Boolean) = write(c) { it[WALK_TO_STOP] = on }
    suspend fun setWalkEscape(c: Context, on: Boolean) = write(c) { it[WALK_ESCAPE] = on }
    suspend fun setWalkToSnooze(c: Context, on: Boolean) = write(c) { it[WALK_TO_SNOOZE] = on }
    suspend fun setWalkSteps(c: Context, steps: Int) = write(c) { it[WALK_STEPS] = steps }

    /** Puts saved video [id] in the shuffle or leaves it out; returns false if it's the last one in and can't leave. */
    suspend fun setInShuffle(c: Context, id: String, on: Boolean): Boolean {
        val excluded = settings(c).shuffleExcluded
        if (!on && !Rules.canLeaveShuffle(id, VideoLibrary.savedIds(c), excluded)) return false
        write(c) { it[SHUFFLE_EXCLUDED] = if (on) excluded - id else excluded + id }
        return true
    }

    /** Whether video [id] can be deleted now: see Rules.canDelete. */
    suspend fun canDelete(c: Context, id: String): Boolean {
        val s = settings(c)
        val all = VideoLibrary.all(c)
        return Rules.canDelete(
            id, all.map { it.id }, all.filter { it.state == VideoLibrary.State.SAVED }.map { it.id },
            s.wakeVideo, s.shuffle, s.shuffleExcluded,
        )
    }

    /**
     * Deletes video [id] and its files, if [canDelete] allows it; returns whether it did. Deleting the
     * wake-up video (allowed only with shuffle on) makes the first saved video the wake-up video.
     */
    suspend fun deleteVideo(c: Context, id: String): Boolean {
        if (!canDelete(c, id)) return false
        VideoLibrary.remove(c, id)
        val s = settings(c)
        val next = if (s.wakeVideo == id) {
            val rest = VideoLibrary.all(c)
            (rest.firstOrNull { it.state == VideoLibrary.State.SAVED } ?: rest.first()).id
        } else {
            null
        }
        write(c) {
            it[SHUFFLE_EXCLUDED] = s.shuffleExcluded - id
            if (next != null) it[WAKE_VIDEO] = next
        }
        return true
    }

    /**
     * Whether the next ring plays a saved video (with "Save videos" on, Rules.pickVideo has one to pick),
     * rather than streaming the wake-up video, which before the first unlock means the tone.
     */
    suspend fun savedVideoWillPlay(c: Context): Boolean {
        val s = settings(c)
        return s.saveVideos &&
            Rules.pickVideo(VideoLibrary.savedIds(c), s.wakeVideo, s.shuffle, s.shuffleExcluded, s.lastPlayed, Random.Default) != null
    }

    /**
     * The alarm is starting to ring: chooses its video and records it as [lastPlayed]. A snooze ringing
     * replays the video that was snoozed; otherwise Rules.pickVideo chooses, and with no saved video to
     * pick the wake-up video streams.
     */
    suspend fun startRing(c: Context, random: Random = Random.Default): String {
        val p = read(c)
        val s = p.toSettings()
        val id = p[REPLAY_VIDEO]
            ?: if (s.saveVideos) {
                Rules.pickVideo(VideoLibrary.savedIds(c), s.wakeVideo, s.shuffle, s.shuffleExcluded, s.lastPlayed, random)
            } else {
                null
            }
            ?: s.wakeVideo
        write(c) {
            it.remove(REPLAY_VIDEO)
            it[LAST_PLAYED] = id
        }
        return id
    }

    /**
     * Rings again after the snooze length; returns when. The time is saved so that a reboot meanwhile
     * (when Android forgets alarms) sets it again: see [restoreSnooze].
     */
    suspend fun snooze(c: Context, video: String? = null): Long {
        val at = System.currentTimeMillis() + settings(c).snoozeMinutes * 60_000L
        // The video that was ringing, so the snooze replays it rather than shuffling to another.
        write(c) {
            it[SNOOZE_UNTIL] = at
            if (video != null) it[SNOOZE_VIDEO] = video else it.remove(SNOOZE_VIDEO)
        }
        setAt(c, at, SNOOZE)
        return at
    }

    /** After a reboot or clock change: sets a snooze that hasn't rung yet again, and forgets one whose time has passed. */
    suspend fun restoreSnooze(c: Context) {
        val at = settings(c).snoozedUntil
        if (at == 0L) return
        if (at > System.currentTimeMillis()) setAt(c, at, SNOOZE) else write(c, ::clearSnooze)
    }

    /**
     * An alarm is ringing: a snooze due by now is the one ringing, so forget it, and have [startRing]
     * replay the snoozed video.
     */
    suspend fun snoozeRang(c: Context) {
        val p = read(c)
        val at = p[SNOOZE_UNTIL] ?: 0L
        if (at == 0L || at > System.currentTimeMillis() + 1000) return
        val video = p[SNOOZE_VIDEO]
        write(c) {
            clearSnooze(it)
            if (video != null) it[REPLAY_VIDEO] = video
        }
    }

    /** Cancels a snoozed alarm that hasn't rung yet. */
    suspend fun cancelSnooze(c: Context) {
        write(c, ::clearSnooze)
        alarmManager(c).cancel(firePending(c, SNOOZE))
    }

    private fun clearSnooze(p: MutablePreferences) {
        p.remove(SNOOZE_UNTIL)
        p.remove(SNOOZE_VIDEO)
    }

    /** Saves the daily time and schedules its next occurrence; returns when that is. */
    suspend fun enable(c: Context, hour: Int, minute: Int): Long {
        write(c) {
            it[ENABLED] = true
            it[HOUR] = hour
            it[MINUTE] = minute
        }
        return scheduleNext(c)
    }

    suspend fun disable(c: Context) {
        write(c) { it[ENABLED] = false }
        alarmManager(c).cancel(firePending(c, DAILY))
        // Turning the alarm off also cancels a snoozed one.
        cancelSnooze(c)
    }

    /** Called at enable, after each ring and after a reboot: an alarm fires once, so the next day is set each time. */
    suspend fun scheduleNext(c: Context): Long {
        val s = settings(c)
        if (!s.enabled) return -1
        val next = Rules.nextRing(s.hour, s.minute, System.currentTimeMillis(), ZoneId.systemDefault())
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
