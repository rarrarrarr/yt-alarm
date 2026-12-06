package com.ytalarm

import android.app.Application
import androidx.work.ListenableWorker
import androidx.work.testing.TestWorkerBuilder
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
import java.util.concurrent.Executors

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

    private fun useFakes(newer: Set<YtDlpChannel> = emptySet()) {
        Downloads.makeDownloader = { fake }
        Downloads.makeUpdates = { YtDlpUpdates { ch -> asked += ch; ch in newer } }
    }

    @After fun cleanUp() {
        Downloads.makeDownloader = ::YtDlpDownloader
        Downloads.makeUpdates = { YtDlpUpdater(it) }
        File(app.createDeviceProtectedStorageContext().filesDir, "videos").deleteRecursively()
    }

    private fun run(): ListenableWorker.Result =
        TestWorkerBuilder.from(app, DownloadWorker::class.java, Executors.newSingleThreadExecutor())
            .setInputData(workDataOf(DownloadWorker.ID to id))
            .build()
            .doWork()

    @Test fun savesAtTheChosenQuality() {
        useFakes()
        VideoLibrary.add(app, id)
        AlarmScheduler.setQuality(app, 360)
        assertEquals(ListenableWorker.Result.success(), run())
        assertEquals(State.SAVED, VideoLibrary.get(app, id)!!.state)
        assertEquals(listOf("info", Downloads.videoFormat(360), Downloads.AUDIO_FORMAT), calls)
        assertTrue("no progress left behind", Downloads.progress.isEmpty())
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
