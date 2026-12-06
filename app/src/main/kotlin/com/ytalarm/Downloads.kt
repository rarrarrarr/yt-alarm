package com.ytalarm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.UserManager
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.ytalarm.VideoLibrary.State
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Saving videos in the video list (VideoLibrary) onto the phone: one WorkManager job per video, which
 * survives the app closing and the phone restarting, and waits for a network (Wi-Fi with "Wi-Fi only").
 *
 * WorkManager keeps its own records in normal storage, locked until the phone's first unlock after a
 * restart, so nothing here runs before then; jobs queued earlier carry on once it's unlocked.
 */
object Downloads {
    /** Saving videos' progress (0 to 100), by id, for the main screen. Only this process's downloads. */
    val progress = ConcurrentHashMap<String, Int>()

    /** Makes the downloader and updater for the job; tests swap in fakes. */
    internal var makeDownloader: (Context) -> Downloader = ::YtDlpDownloader
    internal var makeUpdates: (Context) -> YtDlpUpdates = { YtDlpUpdater(it) }

    fun videoFormat(height: Int) =
        "bv*[height<=$height][vcodec^=avc1]/bv*[height<=$height][ext=mp4]/bv*[height<=$height]"

    const val AUDIO_FORMAT = "ba[ext=m4a]/ba"

    private fun unlocked(c: Context) = c.getSystemService(UserManager::class.java).isUserUnlocked

    private fun workName(id: String) = "download-$id"
    private const val TAG = "download"

    /** Queues every video in the list that isn't saved yet and hasn't failed. A video already queued stays as it is. */
    fun queueAll(c: Context) {
        if (!unlocked(c) || !AlarmScheduler.saveVideos(c)) return
        YtDlpUpdater.scheduleWeekly(c)
        VideoLibrary.all(c).filter { it.state == State.SAVING }.forEach { queue(c, it.id, ExistingWorkPolicy.KEEP) }
    }

    /**
     * "Wi-Fi only" changed: queues the videos waiting to be saved again with the new network rule.
     * One that's downloading starts over.
     */
    fun requeue(c: Context) {
        if (!unlocked(c) || !AlarmScheduler.saveVideos(c)) return
        VideoLibrary.all(c).filter { it.state == State.SAVING }.forEach { queue(c, it.id, ExistingWorkPolicy.REPLACE) }
    }

    /** "Save videos on the phone" turned off: stops every download. The videos stay in the list, to save later. */
    fun cancelAll(c: Context) {
        if (unlocked(c)) WorkManager.getInstance(c).cancelAllWorkByTag(TAG)
    }

    /** Try again: a failed video goes back to saving and is queued. */
    fun retry(c: Context, id: String) {
        val e = VideoLibrary.get(c, id) ?: return
        if (e.state == State.FAILED) VideoLibrary.update(c, e.copy(state = State.SAVING, error = null))
        if (unlocked(c) && AlarmScheduler.saveVideos(c)) queue(c, id, ExistingWorkPolicy.REPLACE)
    }

    /** Deletes video [id] (if AlarmScheduler.deleteVideo allows it), stopping its download first. */
    fun delete(c: Context, id: String): Boolean {
        if (!AlarmScheduler.canDelete(c, id)) return false
        if (unlocked(c)) WorkManager.getInstance(c).cancelUniqueWork(workName(id))
        return AlarmScheduler.deleteVideo(c, id)
    }

    private fun queue(c: Context, id: String, policy: ExistingWorkPolicy) {
        val network = if (AlarmScheduler.wifiOnly(c)) NetworkType.UNMETERED else NetworkType.CONNECTED
        val request = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setInputData(workDataOf(DownloadWorker.ID to id))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(network).build())
            .addTag(TAG)
            .build()
        WorkManager.getInstance(c).enqueueUniqueWork(workName(id), policy, request)
    }

    /** How a save ended. GONE: the video was deleted from the list meanwhile. */
    enum class Outcome { SAVED, FAILED, STOPPED, GONE }

    /**
     * Saves video [id]: its details, then the video stream (no higher than [height]), the audio and the
     * thumbnail, into a temporary folder that's moved into place only once all of it is there, so a
     * half-finished download never looks saved. If that fails it updates yt-dlp, stable first, and
     * tries again, then nightly; if it still fails the video is marked failed with yt-dlp's error.
     * [stopped] says WorkManager stopped the job (the network went, say): it's tried again later, so it
     * isn't marked failed. The thumbnail is optional: without it the video still counts as saved.
     */
    fun save(
        c: Context,
        id: String,
        downloader: Downloader,
        updates: YtDlpUpdates,
        height: Int,
        stopped: () -> Boolean = { false },
        onProgress: (Int) -> Unit = {},
    ): Outcome {
        var error: Exception? = null
        var tried = updates.installed()
        for (channel in listOf(null, YtDlpChannel.STABLE, YtDlpChannel.NIGHTLY)) {
            if (VideoLibrary.get(c, id) == null) return Outcome.GONE
            if (channel != null) {
                val updated = try {
                    updates.update(channel)
                } catch (_: Exception) {
                    false
                }
                // Nothing newer to install, but another job (the weekly check, or another video's download) may
                // have installed one since the last try: on a fresh install the first check runs alongside the
                // first download. Skipping it would go on to nightly with a stable that was never tried.
                val now = updates.installed()
                if (!updated && (now == null || now == tried)) continue // the same yt-dlp would fail the same way
                tried = now
            }
            try {
                return attempt(c, id, downloader, height, onProgress)
            } catch (e: Exception) {
                if (stopped()) return Outcome.STOPPED
                error = e
            }
        }
        val e = VideoLibrary.get(c, id) ?: return Outcome.GONE
        VideoLibrary.update(c, e.copy(state = State.FAILED, error = message(error)))
        return Outcome.FAILED
    }

    private fun attempt(c: Context, id: String, d: Downloader, height: Int, onProgress: (Int) -> Unit): Outcome {
        val tmp = File(VideoFiles.dir(c, id).parentFile, ".tmp-$id")
        tmp.deleteRecursively()
        tmp.mkdirs()
        try {
            onProgress(0)
            val info = d.info(id)
            VideoLibrary.get(c, id)?.let {
                VideoLibrary.update(c, it.copy(title = info.title, channel = info.channel, lengthSeconds = info.lengthSeconds))
            }
            val video = File(tmp, VideoFiles.VIDEO)
            val audio = File(tmp, VideoFiles.AUDIO)
            val thumb = File(tmp, VideoFiles.THUMB)
            // The video is usually most of the size.
            d.download(id, videoFormat(height), video) { onProgress((it * 80).toInt()) }
            if (video.length() == 0L) throw IllegalStateException("yt-dlp saved no video")
            d.download(id, AUDIO_FORMAT, audio) { onProgress(80 + (it * 19).toInt()) }
            if (audio.length() == 0L) throw IllegalStateException("yt-dlp saved no audio")
            try {
                d.thumbnail(id, thumb)
            } catch (_: Exception) {
                thumb.delete()
            }
            // Deleted while downloading: keep nothing.
            val entry = VideoLibrary.get(c, id) ?: return Outcome.GONE
            val dest = VideoFiles.dir(c, id)
            dest.deleteRecursively()
            if (!tmp.renameTo(dest)) throw IllegalStateException("couldn't move the files into place")
            val files = listOf(VideoFiles.VIDEO, VideoFiles.AUDIO, VideoFiles.THUMB).map { File(dest, it) }.filter { it.length() > 0 }
            VideoLibrary.update(
                c,
                entry.copy(
                    video = VideoFiles.VIDEO,
                    audio = VideoFiles.AUDIO,
                    thumb = VideoFiles.THUMB.takeIf { File(dest, it).length() > 0 },
                    bytes = files.sumOf { it.length() },
                    savedAt = System.currentTimeMillis(),
                    quality = height,
                    state = State.SAVED,
                    error = null,
                ),
            )
            onProgress(100)
            return Outcome.SAVED
        } finally {
            tmp.deleteRecursively()
        }
    }

    /** yt-dlp's own message, without the Python traceback: its last "ERROR:" line. */
    internal fun message(e: Exception?): String {
        val text = e?.message?.trim().orEmpty()
        val line = text.lines().lastOrNull { it.startsWith("ERROR:") } ?: text.lines().lastOrNull { it.isNotBlank() }
        return line?.removePrefix("ERROR:")?.trim()?.take(300)?.ifEmpty { null } ?: "The download failed"
    }

    internal fun notification(c: Context, title: String, percent: Int): Notification {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Saving videos", NotificationManager.IMPORTANCE_LOW))
        return Notification.Builder(c, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Saving a video for the alarm")
            .setContentText(title)
            .setProgress(100, percent, percent == 0)
            .setOngoing(true)
            .build()
    }

    private const val CHANNEL = "downloads"
}

/**
 * One video's download (Downloads.save), run by WorkManager as a foreground job so it can take as
 * long as the video needs.
 */
class DownloadWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    private val downloader = Downloads.makeDownloader(context)
    private val id = inputData.getString(ID).orEmpty()

    override fun doWork(): Result {
        val c = applicationContext
        val entry = VideoLibrary.get(c, id) ?: return Result.success()
        if (entry.state == VideoLibrary.State.SAVED) return Result.success()
        val title = entry.title ?: id
        showProgress(title, 0)
        var shown = 0
        try {
            val outcome = Downloads.save(
                c, id, downloader, Downloads.makeUpdates(c), AlarmScheduler.quality(c), ::isStopped,
            ) { percent ->
                Downloads.progress[id] = percent
                // Updating the notification for every yt-dlp line would be too often.
                if (percent >= shown + 5) {
                    shown = percent
                    showProgress(VideoLibrary.get(c, id)?.title ?: title, percent)
                }
            }
            return if (outcome == Downloads.Outcome.STOPPED) Result.retry() else Result.success()
        } finally {
            Downloads.progress.remove(id)
        }
    }

    private fun showProgress(title: String, percent: Int) {
        try {
            setForegroundAsync(
                ForegroundInfo(
                    NOTIFICATION_BASE + (id.hashCode() and 0xffff),
                    Downloads.notification(applicationContext, title, percent),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                ),
            ).get()
        } catch (_: Exception) {
            // Android can refuse a foreground job from the background (Android 12+, when the app isn't
            // exempt from battery optimization). The download still runs, within WorkManager's time limit.
        }
    }

    override fun onStopped() {
        downloader.cancel(id)
    }

    companion object {
        const val ID = "id"
        private const val NOTIFICATION_BASE = 0x10000
    }
}
