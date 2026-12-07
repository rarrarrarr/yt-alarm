package com.ytalarm.videos

import android.content.Context
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import com.ytalarm.ytdlp.YtDlpUpdater

/** Fetches a video's details and streams. Behind an interface so tests can fake it (they can't run yt-dlp). */
interface Downloader {
    class Info(val title: String?, val channel: String?, val lengthSeconds: Int?)

    fun info(id: String): Info

    /** Saves the [format] stream (a yt-dlp format choice) of video [id] as [out]. [progress] gets 0 to 1. */
    fun download(id: String, format: String, out: File, progress: (Float) -> Unit)

    /** Saves the video's thumbnail as a JPEG. */
    fun thumbnail(id: String, out: File)

    /** Ends a download of video [id] running on another thread; it then throws. */
    fun cancel(id: String)
}

/** yt-dlp's two release channels. */
enum class YtDlpChannel { STABLE, NIGHTLY }

/** Installs a newer yt-dlp: YtDlpUpdater, which checks its signature. */
interface YtDlpUpdates {
    /** Installs the newest yt-dlp from [channel] if it's newer than the one installed; returns whether it did. */
    suspend fun update(channel: YtDlpChannel): Boolean

    /** The installed yt-dlp's version, or null if unknown. */
    suspend fun installed(): String? = null
}

/**
 * The real downloader: yt-dlp, run by youtubedl-android with the Python it bundles. The library
 * unpacks Python into normal storage, which is locked until the phone's first unlock after a restart,
 * so it starts up here, when the first download runs (always unlocked), not with the app.
 */
class YtDlpDownloader(context: Context, private val updater: YtDlpUpdater) : Downloader {
    private val c = context.applicationContext

    private fun ytdl(): YoutubeDL {
        synchronized(YtDlpDownloader) {
            if (!started) {
                // Blocking is fine here: this runs once per process, on a download's thread (Downloads.save, on IO).
                runBlocking { updater.dropIfOlderThanBundled() }
                YoutubeDL.getInstance().init(c)
                started = true
            }
        }
        return YoutubeDL.getInstance()
    }

    private fun url(id: String) = "https://www.youtube.com/watch?v=$id"

    override fun info(id: String): Downloader.Info {
        val v = ytdl().getInfo(YoutubeDLRequest(url(id)).addOption("--no-playlist"))
        return Downloader.Info(v.title, v.uploader, v.duration.takeIf { it > 0 })
    }

    override fun download(id: String, format: String, out: File, progress: (Float) -> Unit) {
        val request = YoutubeDLRequest(url(id))
            .addOption("--no-playlist")
            .addOption("--no-mtime")
            .addOption("-f", format)
            .addOption("-o", out.absolutePath)
        ytdl().execute(request, processId(id)) { percent, _, _ -> progress((percent / 100f).coerceIn(0f, 1f)) }
    }

    // The fixed-name JPEG YouTube serves for every video; yt-dlp's own pick is often WebP.
    override fun thumbnail(id: String, out: File) {
        val conn = URL("https://i.ytimg.com/vi/$id/hqdefault.jpg").openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 15_000
        try {
            if (conn.responseCode != 200) throw IllegalStateException("thumbnail: HTTP ${conn.responseCode}")
            conn.inputStream.use { input -> out.outputStream().use { input.copyTo(it) } }
        } finally {
            conn.disconnect()
        }
    }

    override fun cancel(id: String) {
        if (started) YoutubeDL.getInstance().destroyProcessById(processId(id))
    }

    private fun processId(id: String) = "download-$id"

    companion object {
        @Volatile private var started = false
    }
}
