package com.ytalarm

import android.content.Context
import androidx.hilt.work.HiltWorker
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import android.content.pm.ServiceInfo
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import com.ytalarm.settings.AlarmSettingsRepository
import com.ytalarm.videos.Downloader
import com.ytalarm.videos.YtDlpChannel
import com.ytalarm.videos.YtDlpUpdates
import com.ytalarm.videos.Downloads
import com.ytalarm.videos.VideoLibrary
import com.ytalarm.ytdlp.YtDlpUpdater

/*
 * WorkManager's jobs. They stay in this package: WorkManager stores each job's class name on the phone, and a
 * job queued before an update that renamed its class would fail when it ran.
 */

/**
 * Runs daily but checks GitHub only once a week: a periodic job's own interval would restart from each
 * reschedule (an app update), so the last check time decides.
 */
@HiltWorker
class YtDlpCheckWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val updater: YtDlpUpdater,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if (System.currentTimeMillis() - updater.status.first().checkedAt >= YtDlpUpdater.WEEK_MS) {
            updater.update(YtDlpChannel.STABLE)
        }
        return Result.success()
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
) : CoroutineWorker(context, params) {
    private val id = inputData.getString(ID).orEmpty()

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
            val outcome = withContext(Dispatchers.IO) {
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
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            // Android can refuse a foreground job from the background (Android 12+, when the app isn't
            // exempt from battery optimization). The download still runs, within WorkManager's time limit.
        }
    }

    companion object {
        const val ID = "id"
        /** In the job's progress (with [ID]): how far it has got, 0 to 100. */
        const val PERCENT = "percent"
        private const val NOTIFICATION_BASE = 0x10000
    }
}
