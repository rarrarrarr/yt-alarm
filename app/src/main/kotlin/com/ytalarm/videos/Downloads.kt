package com.ytalarm.videos

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import android.os.UserManager
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.ytalarm.videos.VideoLibrary.State
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import java.io.File
import com.ytalarm.IoDispatcher
import com.ytalarm.WallClock
import com.ytalarm.alarmlog.AlarmLog
import com.ytalarm.settings.AlarmSettingsRepository
import com.ytalarm.ytdlp.YtDlpUpdater
import androidx.hilt.work.HiltWorker
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import android.content.pm.ServiceInfo
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext

/**
 * Saving videos in the video list (VideoLibrary) onto the phone: one WorkManager job per video, which
 * survives the app closing and the phone restarting, and waits for a network (Wi-Fi with "Wi-Fi only").
 *
 * WorkManager keeps its own records in normal storage, locked until the phone's first unlock after a
 * restart, so nothing here runs before then; jobs queued earlier carry on once it's unlocked.
 */
@Singleton
class Downloads @Inject constructor(
    @ApplicationContext context: Context,
    private val clock: WallClock,
    private val library: VideoLibrary,
    private val settings: AlarmSettingsRepository,
    private val ytDlp: YtDlpUpdater,
) {
    private val c = context.applicationContext

    /**
     * Saving videos' progress (0 to 100), by id, for the screens: what the running jobs last reported
     * (DownloadWorker's setProgress), sent again whenever it changes. A video waiting to start isn't in it.
     */
    val progress: Flow<Map<String, Int>> get() {
        // WorkManager can't be opened before the first unlock; nothing downloads then anyway.
        if (!unlocked()) return flowOf(emptyMap())
        return WorkManager.getInstance(c).getWorkInfosByTagFlow(TAG).map { jobs ->
            jobs.filter { it.state == WorkInfo.State.RUNNING }.mapNotNull { job ->
                val id = job.progress.getString(DownloadWorker.ID) ?: return@mapNotNull null
                val percent = job.progress.getInt(DownloadWorker.PERCENT, -1)
                if (percent < 0) null else id to percent
            }.toMap()
        }.distinctUntilChanged()
    }

    private fun unlocked() = c.getSystemService(UserManager::class.java).isUserUnlocked

    /** Queues every video in the list that isn't saved yet and hasn't failed. A video already queued stays as it is. */
    suspend fun queueAll() {
        if (!unlocked()) return
        val s = settings.current()
        if (!s.saveVideos) return
        ytDlp.scheduleWeekly()
        library.all().filter { it.state == State.SAVING }.forEach { queue(it.id, s.wifiOnly, ExistingWorkPolicy.KEEP) }
    }

    /**
     * "Wi-Fi only" changed: queues the videos waiting to be saved again with the new network rule.
     * One that's downloading starts over.
     */
    suspend fun requeue() {
        if (!unlocked()) return
        val s = settings.current()
        if (!s.saveVideos) return
        library.all().filter { it.state == State.SAVING }.forEach { queue(it.id, s.wifiOnly, ExistingWorkPolicy.REPLACE) }
    }

    /** "Save videos on the phone" turned off: stops every download. The videos stay in the list, to save later. */
    fun cancelAll() {
        if (unlocked()) WorkManager.getInstance(c).cancelAllWorkByTag(TAG)
    }

    /** Try again: a failed video goes back to saving and is queued. */
    suspend fun retry(id: String) {
        val e = library.get(id) ?: return
        if (e.state == State.FAILED) library.update(e.copy(state = State.SAVING, error = null))
        if (!unlocked()) return
        val s = settings.current()
        if (s.saveVideos) queue(id, s.wifiOnly, ExistingWorkPolicy.REPLACE)
    }

    /** Deletes video [id] (if AlarmSettingsRepository.deleteVideo allows it), stopping its download first. */
    suspend fun delete(id: String): Boolean {
        if (!settings.canDelete(id)) return false
        if (unlocked()) WorkManager.getInstance(c).cancelUniqueWork(workName(id))
        return settings.deleteVideo(id)
    }

    private fun queue(id: String, wifiOnly: Boolean, policy: ExistingWorkPolicy) {
        val network = if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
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
    suspend fun save(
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
            if (library.get(id) == null) return Outcome.GONE
            if (channel != null) {
                val updated = try {
                    updates.update(channel)
                } catch (e: CancellationException) {
                    throw e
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
                return attempt(id, downloader, height, onProgress)
            } catch (e: Exception) {
                // yt-dlp's blocking download doesn't see a cancellation: the worker stops it (downloader.cancel),
                // and whatever that throws, WorkManager's isStopped says it was a stop, not a failure.
                if (stopped()) return Outcome.STOPPED
                error = e
            }
        }
        val e = library.get(id) ?: return Outcome.GONE
        library.update(e.copy(state = State.FAILED, error = message(error)))
        return Outcome.FAILED
    }

    private suspend fun attempt(id: String, d: Downloader, height: Int, onProgress: (Int) -> Unit): Outcome {
        val tmp = File(VideoFiles.dir(c, id).parentFile, ".tmp-$id")
        tmp.deleteRecursively()
        tmp.mkdirs()
        try {
            onProgress(0)
            val info = d.info(id)
            library.get(id)?.let {
                library.update(it.copy(title = info.title, channel = info.channel, lengthSeconds = info.lengthSeconds))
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
            val entry = library.get(id) ?: return Outcome.GONE
            val dest = VideoFiles.dir(c, id)
            dest.deleteRecursively()
            if (!tmp.renameTo(dest)) throw IllegalStateException("couldn't move the files into place")
            val files = listOf(VideoFiles.VIDEO, VideoFiles.AUDIO, VideoFiles.THUMB).map { File(dest, it) }.filter { it.length() > 0 }
            library.update(
                entry.copy(
                    video = VideoFiles.VIDEO,
                    audio = VideoFiles.AUDIO,
                    thumb = VideoFiles.THUMB.takeIf { File(dest, it).length() > 0 },
                    bytes = files.sumOf { it.length() },
                    savedAt = clock.now(),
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

    companion object {
        fun videoFormat(height: Int) =
            "bv*[height<=$height][vcodec^=avc1]/bv*[height<=$height][ext=mp4]/bv*[height<=$height]"

        const val AUDIO_FORMAT = "ba[ext=m4a]/ba"

        private fun workName(id: String) = "download-$id"
        private const val TAG = "download"
        private const val CHANNEL = "downloads"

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
    }
}

/**
 * One video's download (Downloads.save), run by WorkManager as a foreground job so it can take as
 * long as the video needs. Its progress goes to WorkManager (setProgress), where the screens watch it
 * (Downloads.progress), and to the notification.
 */
@HiltWorker
class DownloadWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val downloader: Downloader,
    private val updates: YtDlpUpdates,
    private val downloads: Downloads,
    private val library: VideoLibrary,
    private val settings: AlarmSettingsRepository,
    private val log: AlarmLog,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) : CoroutineWorker(context, params) {
    private val id = inputData.getString(ID).orEmpty()

    // The notification is shown again every 5%: one WARN line per download if Android refuses it.
    private var warned = false

    override suspend fun doWork(): Result {
        val c = applicationContext
        val entry = library.get(id) ?: return Result.success()
        if (entry.state == VideoLibrary.State.SAVED) return Result.success()
        val title = entry.title ?: id
        showProgress(title, 0)
        // yt-dlp reports from its own thread, far more often than is worth sending on: this keeps only the
        // latest, and the coroutine below sends each new value once the last one has gone.
        val percent = MutableStateFlow(-1)
        return coroutineScope {
            val reporter = launch {
                var shown = 0
                try {
                    percent.collect { p ->
                        if (p < 0) return@collect
                        setProgress(workDataOf(ID to id, PERCENT to p))
                        // Updating the notification for every percent would be too often.
                        if (p >= shown + 5) {
                            shown = p
                            showProgress(library.get(id)?.title ?: title, p)
                        }
                    }
                } finally {
                    // WorkManager stopped the job (the network went, say), cancelling this: stop yt-dlp too, or
                    // the download below would carry on to the end. (CoroutineWorker's onStopped can't be overridden.)
                    if (isStopped) downloader.cancel(id)
                }
            }
            val quality = settings.current().quality
            val outcome = withContext(io) {
                downloads.save(id, downloader, updates, quality, ::isStopped) {
                    percent.value = it
                }
            }
            reporter.cancel()
            if (outcome == Downloads.Outcome.STOPPED) Result.retry() else Result.success()
        }
    }

    private suspend fun showProgress(title: String, percent: Int) {
        try {
            setForeground(
                ForegroundInfo(
                    NOTIFICATION_BASE + (id.hashCode() and 0xffff),
                    Downloads.notification(applicationContext, title, percent),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Android can refuse a foreground job from the background (Android 12+, when the app isn't
            // exempt from battery optimization). The download still runs, within WorkManager's time limit.
            if (!warned) {
                warned = true
                log.warn("download foreground", e)
            }
        }
    }

    companion object {
        const val ID = "id"
        /** In the job's progress (with [ID]): how far it has got, 0 to 100. */
        const val PERCENT = "percent"
        private const val NOTIFICATION_BASE = 0x10000
    }
}
