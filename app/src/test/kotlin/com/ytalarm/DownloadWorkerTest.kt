package com.ytalarm

import android.app.Application
import android.content.Context
import androidx.work.Data
import androidx.work.ListenableWorker
import androidx.work.ProgressUpdater
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import com.ytalarm.VideoLibrary.State
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import com.google.common.util.concurrent.Futures
import kotlinx.coroutines.runBlocking

/**
 * DownloadWorker as WorkManager runs it, with a fake downloader and updater: what it does for each state
 * of the video, the quality it asks for, and that the updater's channels are tried in order.
 * DownloadsTest covers the saving itself.
 */
@RunWith(RobolectricTestRunner::class)
class DownloadWorkerTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val id = "aaaaaaaaaaa"
    private val calls = mutableListOf<String>()
    private val asked = mutableListOf<YtDlpChannel>()
    private var failing = 0
    // What the job sent with setProgress.
    private val sent = mutableListOf<Data>()

    private val fake = object : Downloader {
        override fun info(id: String) = Downloader.Info("Title", "Channel", 60).also { calls += "info" }
        override fun download(id: String, format: String, out: File, progress: (Float) -> Unit) {
            calls += format
            if (failing > 0) {
                failing--
                throw Exception("ERROR: HTTP Error 403: Forbidden")
            }
            out.writeBytes(ByteArray(10))
        }
        override fun thumbnail(id: String, out: File) = out.writeBytes(ByteArray(1))
        override fun cancel(id: String) {}
    }

    // The channels the fake updater has something newer in.
    private var newer = emptySet<YtDlpChannel>()

    private val updates = object : YtDlpUpdates {
        override suspend fun update(channel: YtDlpChannel) = (channel in newer).also { asked += channel }
    }

    private fun useFakes(newer: Set<YtDlpChannel> = emptySet()) {
        this.newer = newer
    }

    @After fun cleanUp() {
        File(app.createDeviceProtectedStorageContext().filesDir, "videos").deleteRecursively()
    }

    private fun run(): ListenableWorker.Result = runBlocking {
        TestListenableWorkerBuilder<DownloadWorker>(app)
            // As Hilt makes it (HiltWorkerFactory), with the fakes in place of what it injects.
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(c: Context, name: String, params: WorkerParameters) =
                    DownloadWorker(c, params, fake, updates)
            })
            .setInputData(workDataOf(DownloadWorker.ID to id))
            .setProgressUpdater(ProgressUpdater { _, _, data -> sent += data; Futures.immediateFuture(null) })
            .build()
            .doWork()
    }

    @Test fun savesAtTheChosenQuality() {
        useFakes()
        VideoLibrary.add(app, id)
        runBlocking { AlarmScheduler.setQuality(app, 360) }
        assertEquals(ListenableWorker.Result.success(), run())
        assertEquals(State.SAVED, VideoLibrary.get(app, id)!!.state)
        assertEquals(listOf("info", Downloads.videoFormat(360), Downloads.AUDIO_FORMAT), calls)
        // Sent for the screens (Downloads.progress), with the video's id; the last one may be dropped for
        // a newer value, but none goes backwards.
        assertTrue("progress sent", sent.isNotEmpty())
        assertTrue(sent.all { it.getString(DownloadWorker.ID) == id })
        val percents = sent.map { it.getInt(DownloadWorker.PERCENT, -1) }
        assertEquals(percents.sorted(), percents)
        assertTrue(percents.all { it in 0..100 })
    }

    @Test fun alreadySavedDoesNothing() {
        useFakes()
        VideoLibrary.add(app, id)
        VideoFiles.dir(app, id).mkdirs()
        File(VideoFiles.dir(app, id), VideoFiles.VIDEO).writeBytes(ByteArray(5))
        assertEquals(ListenableWorker.Result.success(), run())
        assertEquals(emptyList<String>(), calls)
    }

    @Test fun deletedDoesNothing() {
        useFakes()
        assertEquals(ListenableWorker.Result.success(), run())
        assertEquals(emptyList<String>(), calls)
    }

    @Test fun failureUpdatesStableThenNightly() {
        useFakes(newer = setOf(YtDlpChannel.STABLE, YtDlpChannel.NIGHTLY))
        failing = 2
        VideoLibrary.add(app, id)
        assertEquals(ListenableWorker.Result.success(), run())
        assertEquals(listOf(YtDlpChannel.STABLE, YtDlpChannel.NIGHTLY), asked)
        assertEquals(State.SAVED, VideoLibrary.get(app, id)!!.state)
    }

    @Test fun failingEverywhereMarksItFailed() {
        useFakes(newer = setOf(YtDlpChannel.STABLE, YtDlpChannel.NIGHTLY))
        failing = 3
        VideoLibrary.add(app, id)
        // The job succeeds: it's done, and the video waits for Try again rather than WorkManager's retries.
        assertEquals(ListenableWorker.Result.success(), run())
        val e = VideoLibrary.get(app, id)!!
        assertEquals(State.FAILED, e.state)
        assertEquals("HTTP Error 403: Forbidden", e.error)
    }
}
