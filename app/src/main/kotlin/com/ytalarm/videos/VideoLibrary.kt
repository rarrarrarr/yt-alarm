package com.ytalarm.videos

import android.content.Context
import com.ytalarm.AppWork
import com.ytalarm.alarmlog.AlarmLog
import com.ytalarm.settings.SettingsIo
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * The saved videos: one entry per video in `videos/library.json`, in device-protected storage next to
 * the videos' own folders (VideoFiles), so the alarm can read it before the first unlock after a restart.
 * Which one wakes you, and the shuffle, are settings (AlarmSettingsRepository); this is only the list.
 * One per app (@Singleton): its lock keeps one change at a time. Every call runs on IO ([locked]), so none reads
 * or writes the disk on the caller's thread, which is often the main one (a tap on a screen).
 *
 * The files on disk have the last word: a video whose `video.mp4` is in its folder counts as saved
 * even if the list says otherwise (copied there by hand, or the app stopped between moving a download
 * into place and recording it), and one whose file has gone is back to [State.SAVING], to fetch again.
 */
@Singleton
class VideoLibrary @Inject constructor(
    @ApplicationContext context: Context,
    private val log: AlarmLog,
    private val appWork: AppWork,
    private val io: SettingsIo,
) {
    private val c = context.applicationContext

    // An unreadable list is read again on every call until something is written over it: one WARN line per process.
    private var warned = false

    private val lock = Any()

    enum class State { SAVING, SAVED, FAILED }

    data class Entry(
        val id: String,
        val title: String? = null,
        val channel: String? = null,
        val lengthSeconds: Int? = null,
        /** File names inside the video's folder; null when there's no such file. */
        val video: String? = null,
        val audio: String? = null,
        val thumb: String? = null,
        /** All of its files together. */
        val bytes: Long = 0,
        /** Epoch millis; 0 until saved. */
        val savedAt: Long = 0,
        /** The height it was saved at, such as 720. */
        val quality: Int? = null,
        val state: State = State.SAVING,
        val error: String? = null,
        /** Where the alarm starts it, in seconds, from the `t=` of the link it was added with; null: from the beginning. */
        val startSeconds: Int? = null,
    )

    private val version = MutableStateFlow(0L)

    /** Goes up each time the list is written (every change goes through [write]), so screens know to read it again. */
    val changes: StateFlow<Long> = version.asStateFlow()

    private fun file() = File(c.createDeviceProtectedStorageContext().filesDir, "videos/$LIST")

    /** Runs [block] on IO, counted in SettingsIo.busy for tests to wait on, holding the lock. */
    private suspend fun <T> locked(block: () -> T): T = io.run { synchronized(lock) { block() } }

    /** Every video in the list, oldest first, checked against the files on disk. */
    suspend fun all(): List<Entry> = locked { list() }

    suspend fun get(id: String) = locked { list().find { it.id == id } }

    /** The ids of the videos that can play now, oldest first. */
    suspend fun savedIds() = locked { list().filter { it.state == State.SAVED }.map { it.id } }

    private fun list(): List<Entry> {
        val listed = read()
        val checked = listed.map { checkFiles(it) }.toMutableList()
        // Folders with a video in them that the list doesn't know.
        val known = checked.map { it.id }.toSet()
        File(c.createDeviceProtectedStorageContext().filesDir, "videos").listFiles()
            ?.filter { it.isDirectory && it.name !in known && VideoRules.parseVideoId(it.name) == it.name }
            ?.sortedBy { it.lastModified() }
            ?.forEach { dir -> VideoFiles.find(c, dir.name)?.let { checked += checkFiles(Entry(dir.name)) } }
        if (checked != listed) write(checked)
        return checked
    }

    /** Adds video [id] to fetch, unless it's already in the list. */
    suspend fun add(id: String) = locked {
        val list = list()
        if (list.none { it.id == id }) write(list + Entry(id))
    }

    /**
     * Video [id] starts at [seconds] (null: from the beginning). Each link pasted sets it, so pasting the same video
     * again with another `t=`, or none, changes where it starts.
     */
    suspend fun setStart(id: String, seconds: Int?) = locked {
        val list = list()
        if (list.any { it.id == id && it.startSeconds != seconds }) {
            write(list.map { if (it.id == id) it.copy(startSeconds = seconds) else it })
        }
    }

    /**
     * Replaces the entry with the same id (for the downloader to record its progress). Its start stays as the list
     * has it: the downloader's copy of the entry can be minutes old, from before a link changed it ([setStart]).
     */
    suspend fun update(entry: Entry) = locked {
        write(list().map { if (it.id == entry.id) entry.copy(startSeconds = it.startSeconds) else it })
    }

    /** Takes video [id] out of the list and deletes its files. Callers check VideoRules.canDelete first. */
    suspend fun remove(id: String): Unit = locked {
        write(read().filter { it.id != id })
        VideoFiles.dir(c, id).deleteRecursively()
    }

    private fun checkFiles(e: Entry): Entry {
        val files = VideoFiles.find(c, e.id)
        return when {
            files != null && e.state != State.SAVED -> {
                val dir = VideoFiles.dir(c, e.id)
                val thumb = File(dir, VideoFiles.THUMB).takeIf { it.length() > 0 }
                e.copy(
                    video = files.video.name,
                    audio = files.audio?.name,
                    thumb = thumb?.name,
                    bytes = listOfNotNull(files.video, files.audio, thumb).sumOf { it.length() },
                    savedAt = if (e.savedAt > 0) e.savedAt else files.video.lastModified(),
                    state = State.SAVED,
                    error = null,
                )
            }
            files == null && e.state == State.SAVED ->
                e.copy(video = null, audio = null, thumb = null, bytes = 0, savedAt = 0, state = State.SAVING)
            else -> e
        }
    }

    private fun read(): List<Entry> {
        val f = file()
        if (!f.exists()) return emptyList()
        return try {
            val a = JSONArray(f.readText())
            (0 until a.length()).map { fromJson(a.getJSONObject(it)) }
        } catch (e: Exception) {
            // Unreadable (shouldn't happen: it's written whole, through a rename). The folders on disk
            // still bring back every saved video; only titles and videos not yet saved are lost.
            if (!warned) {
                warned = true
                appWork.launch { log.warn("video list", e) }
            }
            emptyList()
        }
    }

    // Written to a temporary file and renamed over the old one, so a crash never leaves half a list.
    private fun write(list: List<Entry>) {
        val f = file()
        f.parentFile!!.mkdirs()
        val tmp = File(f.parentFile, "$LIST.tmp")
        tmp.writeText(JSONArray(list.map(::toJson)).toString(1))
        if (!tmp.renameTo(f)) {
            f.delete()
            tmp.renameTo(f)
        }
        version.value++
    }

    private fun toJson(e: Entry) = JSONObject()
        .put("id", e.id)
        .putOpt("title", e.title)
        .putOpt("channel", e.channel)
        .putOpt("length", e.lengthSeconds)
        .putOpt("video", e.video)
        .putOpt("audio", e.audio)
        .putOpt("thumb", e.thumb)
        .put("bytes", e.bytes)
        .put("savedAt", e.savedAt)
        .putOpt("quality", e.quality)
        .put("state", e.state.name.lowercase())
        .putOpt("error", e.error)
        .putOpt("start", e.startSeconds)

    private fun fromJson(o: JSONObject) = Entry(
        id = o.getString("id"),
        title = o.optStringOrNull("title"),
        channel = o.optStringOrNull("channel"),
        lengthSeconds = if (o.has("length")) o.getInt("length") else null,
        video = o.optStringOrNull("video"),
        audio = o.optStringOrNull("audio"),
        thumb = o.optStringOrNull("thumb"),
        bytes = o.optLong("bytes"),
        savedAt = o.optLong("savedAt"),
        quality = if (o.has("quality")) o.getInt("quality") else null,
        state = State.entries.find { it.name.equals(o.optString("state"), ignoreCase = true) } ?: State.SAVING,
        error = o.optStringOrNull("error"),
        startSeconds = if (o.has("start")) o.getInt("start") else null,
    )

    private fun JSONObject.optStringOrNull(key: String) = if (has(key) && !isNull(key)) getString(key) else null

    companion object {
        private const val LIST = "library.json"
    }
}
