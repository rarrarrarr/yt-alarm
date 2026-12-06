package com.ytalarm

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * The saved videos: one entry per video in `videos/library.json`, in device-protected storage next to
 * the videos' own folders (VideoFiles), so the alarm can read it before the first unlock after a restart.
 * Which one wakes you, and the shuffle, are settings (AlarmScheduler); this is only the list.
 *
 * The files on disk have the last word: a video whose `video.mp4` is in its folder counts as saved
 * even if the list says otherwise (copied there by hand, or the app stopped between moving a download
 * into place and recording it), and one whose file has gone is back to [State.SAVING], to fetch again.
 */
object VideoLibrary {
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
    )

    private val version = MutableStateFlow(0L)

    /** Goes up each time the list is written (every change goes through [write]), so screens know to read it again. */
    val changes: StateFlow<Long> = version.asStateFlow()

    private fun file(c: Context) = File(c.createDeviceProtectedStorageContext().filesDir, "videos/$LIST")

    /** Every video in the list, oldest first, checked against the files on disk. */
    @Synchronized
    fun all(c: Context): List<Entry> {
        val listed = read(c)
        val checked = listed.map { checkFiles(c, it) }.toMutableList()
        // Folders with a video in them that the list doesn't know.
        val known = checked.map { it.id }.toSet()
        File(c.createDeviceProtectedStorageContext().filesDir, "videos").listFiles()
            ?.filter { it.isDirectory && it.name !in known && Rules.parseVideoId(it.name) == it.name }
            ?.sortedBy { it.lastModified() }
            ?.forEach { dir -> VideoFiles.find(c, dir.name)?.let { checked += checkFiles(c, Entry(dir.name)) } }
        if (checked != listed) write(c, checked)
        return checked
    }

    fun get(c: Context, id: String) = all(c).find { it.id == id }

    /** The ids of the videos that can play now, oldest first. */
    fun savedIds(c: Context) = all(c).filter { it.state == State.SAVED }.map { it.id }

    /** Adds video [id] to fetch, unless it's already in the list. */
    @Synchronized
    fun add(c: Context, id: String) {
        val list = all(c)
        if (list.any { it.id == id }) return
        write(c, list + Entry(id))
    }

    /** Replaces the entry with the same id (for the downloader to record its progress). */
    @Synchronized
    fun update(c: Context, entry: Entry) {
        write(c, all(c).map { if (it.id == entry.id) entry else it })
    }

    /** Takes video [id] out of the list and deletes its files. Callers check Rules.canDelete first. */
    @Synchronized
    fun remove(c: Context, id: String) {
        write(c, read(c).filter { it.id != id })
        VideoFiles.dir(c, id).deleteRecursively()
    }

    private fun checkFiles(c: Context, e: Entry): Entry {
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

    private fun read(c: Context): List<Entry> {
        val f = file(c)
        if (!f.exists()) return emptyList()
        return try {
            val a = JSONArray(f.readText())
            (0 until a.length()).map { fromJson(a.getJSONObject(it)) }
        } catch (_: Exception) {
            // Unreadable (shouldn't happen: it's written whole, through a rename). The folders on disk
            // still bring back every saved video; only titles and videos not yet saved are lost.
            emptyList()
        }
    }

    // Written to a temporary file and renamed over the old one, so a crash never leaves half a list.
    private fun write(c: Context, list: List<Entry>) {
        val f = file(c)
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
    )

    private fun JSONObject.optStringOrNull(key: String) = if (has(key) && !isNull(key)) getString(key) else null

    private const val LIST = "library.json"
}
