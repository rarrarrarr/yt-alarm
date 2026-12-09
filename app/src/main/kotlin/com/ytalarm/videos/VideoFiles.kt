package com.ytalarm.videos

import android.content.Context
import java.io.File

/**
 * Where a saved video's files live: `videos/<id>/` in device-protected storage, so the alarm can play
 * them before the phone's first unlock after a restart. The video and audio are separate files, as
 * YouTube serves them (docs/decisions.md, "Saved videos and yt-dlp"); a video file with its own sound needs no
 * audio file.
 */
object VideoFiles {
    class Files(val video: File, val audio: File?)

    fun dir(c: Context, id: String) = File(c.createDeviceProtectedStorageContext().filesDir, "videos/$id")

    /** The saved files for video [id], or null if there's no video file. */
    fun find(c: Context, id: String): Files? {
        val d = dir(c, id)
        val video = File(d, VIDEO).takeIf { it.length() > 0 } ?: return null
        return Files(video, File(d, AUDIO).takeIf { it.length() > 0 })
    }

    const val VIDEO = "video.mp4"
    const val AUDIO = "audio.m4a"
    const val THUMB = "thumb.jpg"
}
