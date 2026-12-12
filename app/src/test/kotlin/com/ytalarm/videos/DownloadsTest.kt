package com.ytalarm.videos

import androidx.work.testing.WorkManagerTestInitHelper
import org.junit.Before
import org.robolectric.annotation.Config
import org.junit.Rule
import javax.inject.Inject
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.android.testing.HiltAndroidTest
import android.app.Application
import com.ytalarm.videos.Downloads.Outcome
import com.ytalarm.videos.VideoLibrary.State
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import com.ytalarm.hiltFor

/** Saving a video (Downloads.save) with a fake downloader: the order, the retries and what's left on disk. */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
class DownloadsTest {
    @get:Rule(order = 0) val hilt = hiltFor(this)
    @Inject lateinit var library: VideoLibrary
    @Inject lateinit var downloads: Downloads
    private val app: Application = RuntimeEnvironment.getApplication()
    private val id = "aaaaaaaaaaa"

    // Try again queues a download. HiltTestApplication doesn't start WorkManager on demand as App does.
    @Before fun startWorkManager() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
    }

    @After fun cleanUp() {
        File(app.createDeviceProtectedStorageContext().filesDir, "videos").deleteRecursively()
    }

    /** Fails the first [failures] downloads with yt-dlp-style output, then works. */
    private class FakeDownloader(var failures: Int = 0, val thumbnail: Boolean = true) : Downloader {
        val formats = mutableListOf<String>()
        var onDownload: () -> Unit = {}

        override fun info(id: String) = Downloader.Info("Wake up", "Someone", 200)

        override fun download(id: String, format: String, out: File, progress: (Float) -> Unit) {
            formats += format
            onDownload()
            if (failures > 0) {
                failures--
                out.writeBytes(ByteArray(10)) // a partial file
                throw Exception("[youtube] $id: Downloading webpage\nERROR: [youtube] $id: Sign in to confirm you're not a bot\n")
            }
            progress(0.5f)
            out.writeBytes(ByteArray(1000))
            progress(1f)
        }

        override fun thumbnail(id: String, out: File) {
            if (!thumbnail) throw Exception("HTTP 404")
            out.writeBytes(ByteArray(7))
        }

        override fun cancel(id: String) {}
    }

    /** Records which channels were asked for; installs a newer yt-dlp from those in [newer]. */
    private class FakeUpdates(vararg val newer: YtDlpChannel) : YtDlpUpdates {
        val asked = mutableListOf<YtDlpChannel>()
        override suspend fun update(channel: YtDlpChannel) = channel in newer.also { asked += channel }
    }

    private fun save(d: Downloader, u: YtDlpUpdates = FakeUpdates(), progress: MutableList<Int> = mutableListOf()) =
        runBlocking { downloads.save(id, d, u, 720, onProgress = { progress += it }) }

    private fun entry() = runBlocking { library.get(id) }!!

    private fun leftovers() = VideoFiles.dir(app, id).parentFile!!.list()!!.filter { it.startsWith(".tmp") }

    @Test fun savesVideoAudioAndThumbnail() {
        runBlocking { library.add(id) }
        val d = FakeDownloader()
        val progress = mutableListOf<Int>()
        assertEquals(Outcome.SAVED, save(d, progress = progress))
        val e = entry()
        assertEquals(State.SAVED, e.state)
        assertEquals("Wake up", e.title)
        assertEquals("Someone", e.channel)
        assertEquals(200, e.lengthSeconds)
        assertEquals(720, e.quality)
        assertEquals(VideoFiles.THUMB, e.thumb)
        assertEquals(2007L, e.bytes)
        assertEquals(listOf(Downloads.videoFormat(720), Downloads.AUDIO_FORMAT), d.formats)
        assertEquals(listOf(id), runBlocking { library.savedIds() })
        assertEquals(listOf(0, 40, 80, 89, 99, 100), progress)
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test fun formatCapsTheHeight() {
        assertTrue(Downloads.videoFormat(360).startsWith("bv*[height<=360][vcodec^=avc1]/"))
    }

    @Test fun missingThumbnailStillSaves() {
        runBlocking { library.add(id) }
        assertEquals(Outcome.SAVED, save(FakeDownloader(thumbnail = false)))
        assertNull(entry().thumb)
    }

    @Test fun halfFinishedDownloadNeverLooksSaved() {
        runBlocking { library.add(id) }
        val d = FakeDownloader()
        // The audio fails after the video was saved.
        var calls = 0
        d.onDownload = { if (++calls == 2) d.failures = 1 }
        assertEquals(Outcome.FAILED, save(d))
        assertEquals(emptyList<String>(), runBlocking { library.savedIds() })
        assertFalse(VideoFiles.dir(app, id).exists())
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test fun failureUpdatesStableAndTriesAgain() {
        runBlocking { library.add(id) }
        val u = FakeUpdates(YtDlpChannel.STABLE)
        assertEquals(Outcome.SAVED, save(FakeDownloader(failures = 1), u))
        assertEquals(listOf(YtDlpChannel.STABLE), u.asked)
    }

    @Test fun thenNightly() {
        runBlocking { library.add(id) }
        val u = FakeUpdates(YtDlpChannel.STABLE, YtDlpChannel.NIGHTLY)
        assertEquals(Outcome.SAVED, save(FakeDownloader(failures = 2), u))
        assertEquals(listOf(YtDlpChannel.STABLE, YtDlpChannel.NIGHTLY), u.asked)
    }

    @Test fun noNewerStableGoesStraightToNightly() {
        runBlocking { library.add(id) }
        val d = FakeDownloader(failures = 1)
        val u = FakeUpdates(YtDlpChannel.NIGHTLY)
        assertEquals(Outcome.SAVED, save(d, u))
        assertEquals(listOf(YtDlpChannel.STABLE, YtDlpChannel.NIGHTLY), u.asked)
        // Tried once before updating, once after: the same yt-dlp isn't tried twice.
        assertEquals(3, d.formats.size)
    }

    /**
     * On a fresh install the weekly check runs alongside the first download: it installs the newest stable while
     * the bundled yt-dlp fails. The download's own update then finds nothing newer, and must still try that
     * stable before going on to nightly.
     */
    @Test fun stableInstalledMeanwhileIsTriedBeforeNightly() {
        runBlocking { library.add(id) }
        val u = object : YtDlpUpdates {
            var version = "2025.11.12" // the bundled one, which fails
            val asked = mutableListOf<YtDlpChannel>()
            override suspend fun installed() = version
            override suspend fun update(channel: YtDlpChannel): Boolean {
                asked += channel
                return channel == YtDlpChannel.NIGHTLY
            }
        }
        val d = object : Downloader by FakeDownloader() {
            override fun info(id: String): Downloader.Info {
                if (u.version == "2025.11.12") {
                    u.version = "2026.12.06" // the weekly check installs stable while this one fails
                    throw Exception("HTTP Error 403: Forbidden")
                }
                return Downloader.Info("A title", "A channel", 60)
            }
        }
        assertEquals(Outcome.SAVED, save(d, u))
        assertEquals(listOf(YtDlpChannel.STABLE), u.asked) // never got as far as nightly
    }

    @Test fun stillFailingMarksFailedWithYtDlpsError() {
        runBlocking { library.add(id) }
        val u = FakeUpdates(YtDlpChannel.STABLE, YtDlpChannel.NIGHTLY)
        assertEquals(Outcome.FAILED, save(FakeDownloader(failures = 3), u))
        assertEquals(State.FAILED, entry().state)
        assertEquals("[youtube] $id: Sign in to confirm you're not a bot", entry().error)
    }

    @Test fun updaterErrorsCountAsNoUpdate() {
        runBlocking { library.add(id) }
        val u = object : YtDlpUpdates {
            override suspend fun update(channel: YtDlpChannel): Boolean = throw Exception("offline")
        }
        assertEquals(Outcome.FAILED, save(FakeDownloader(failures = 1), u))
        assertEquals(State.FAILED, entry().state)
    }

    @Test fun stoppedIsntFailed() {
        runBlocking { library.add(id) }
        val outcome = runBlocking { downloads.save(id, FakeDownloader(failures = 1), FakeUpdates(), 720, stopped = { true }) }
        assertEquals(Outcome.STOPPED, outcome)
        assertEquals(State.SAVING, entry().state)
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test fun deletedWhileDownloadingKeepsNothing() {
        runBlocking { library.add("bbbbbbbbbbb") } // so the list isn't left empty
        runBlocking { library.add(id) }
        val d = FakeDownloader()
        d.onDownload = { runBlocking { library.remove(id) } }
        assertEquals(Outcome.GONE, save(d))
        assertNull(runBlocking { library.get(id) })
        assertFalse(VideoFiles.dir(app, id).exists())
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test fun retryPutsAFailedVideoBackToSaving() {
        runBlocking { library.add(id) }
        runBlocking { library.update(entry().copy(state = State.FAILED, error = "x")) }
        runBlocking { downloads.retry(id) }
        assertEquals(State.SAVING, entry().state)
        assertNull(entry().error)
    }

    @Test fun errorMessage() {
        assertEquals("The download failed", Downloads.message(null))
        assertEquals("plain", Downloads.message(Exception("plain")))
        assertEquals("last", Downloads.message(Exception("ERROR: first\nERROR: last\n")))
    }
}
