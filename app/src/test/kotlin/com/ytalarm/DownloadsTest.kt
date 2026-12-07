package com.ytalarm

import android.app.Application
import com.ytalarm.Downloads.Outcome
import com.ytalarm.VideoLibrary.State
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

/** Saving a video (Downloads.save) with a fake downloader: the order, the retries and what's left on disk. */
@RunWith(RobolectricTestRunner::class)
class DownloadsTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val id = "aaaaaaaaaaa"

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
        runBlocking { Downloads.save(app, id, d, u, 720, onProgress = { progress += it }) }

    private fun entry() = VideoLibrary.get(app, id)!!

    private fun leftovers() = VideoFiles.dir(app, id).parentFile!!.list()!!.filter { it.startsWith(".tmp") }

    @Test fun savesVideoAudioAndThumbnail() {
        VideoLibrary.add(app, id)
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
        assertEquals(listOf(id), VideoLibrary.savedIds(app))
        assertEquals(listOf(0, 40, 80, 89, 99, 100), progress)
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test fun formatCapsTheHeight() {
        assertTrue(Downloads.videoFormat(360).startsWith("bv*[height<=360][vcodec^=avc1]/"))
    }

    @Test fun missingThumbnailStillSaves() {
        VideoLibrary.add(app, id)
        assertEquals(Outcome.SAVED, save(FakeDownloader(thumbnail = false)))
        assertNull(entry().thumb)
    }

    @Test fun halfFinishedDownloadNeverLooksSaved() {
        VideoLibrary.add(app, id)
        val d = FakeDownloader()
        // The audio fails after the video was saved.
        var calls = 0
        d.onDownload = { if (++calls == 2) d.failures = 1 }
        assertEquals(Outcome.FAILED, save(d))
        assertEquals(emptyList<String>(), VideoLibrary.savedIds(app))
        assertFalse(VideoFiles.dir(app, id).exists())
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test fun failureUpdatesStableAndTriesAgain() {
        VideoLibrary.add(app, id)
        val u = FakeUpdates(YtDlpChannel.STABLE)
        assertEquals(Outcome.SAVED, save(FakeDownloader(failures = 1), u))
        assertEquals(listOf(YtDlpChannel.STABLE), u.asked)
    }

    @Test fun thenNightly() {
        VideoLibrary.add(app, id)
        val u = FakeUpdates(YtDlpChannel.STABLE, YtDlpChannel.NIGHTLY)
        assertEquals(Outcome.SAVED, save(FakeDownloader(failures = 2), u))
        assertEquals(listOf(YtDlpChannel.STABLE, YtDlpChannel.NIGHTLY), u.asked)
    }

    @Test fun noNewerStableGoesStraightToNightly() {
        VideoLibrary.add(app, id)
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
        VideoLibrary.add(app, id)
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
        VideoLibrary.add(app, id)
        val u = FakeUpdates(YtDlpChannel.STABLE, YtDlpChannel.NIGHTLY)
        assertEquals(Outcome.FAILED, save(FakeDownloader(failures = 3), u))
        assertEquals(State.FAILED, entry().state)
        assertEquals("[youtube] $id: Sign in to confirm you're not a bot", entry().error)
    }

    @Test fun updaterErrorsCountAsNoUpdate() {
        VideoLibrary.add(app, id)
        val u = object : YtDlpUpdates {
            override suspend fun update(channel: YtDlpChannel): Boolean = throw Exception("offline")
        }
        assertEquals(Outcome.FAILED, save(FakeDownloader(failures = 1), u))
        assertEquals(State.FAILED, entry().state)
    }

    @Test fun stoppedIsntFailed() {
        VideoLibrary.add(app, id)
        val outcome = runBlocking { Downloads.save(app, id, FakeDownloader(failures = 1), FakeUpdates(), 720, stopped = { true }) }
        assertEquals(Outcome.STOPPED, outcome)
        assertEquals(State.SAVING, entry().state)
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test fun deletedWhileDownloadingKeepsNothing() {
        VideoLibrary.add(app, "bbbbbbbbbbb") // so the list isn't left empty
        VideoLibrary.add(app, id)
        val d = FakeDownloader()
        d.onDownload = { VideoLibrary.remove(app, id) }
        assertEquals(Outcome.GONE, save(d))
        assertNull(VideoLibrary.get(app, id))
        assertFalse(VideoFiles.dir(app, id).exists())
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test fun retryPutsAFailedVideoBackToSaving() {
        VideoLibrary.add(app, id)
        VideoLibrary.update(app, entry().copy(state = State.FAILED, error = "x"))
        runBlocking { Downloads.retry(app, id) }
        assertEquals(State.SAVING, entry().state)
        assertNull(entry().error)
    }

    @Test fun errorMessage() {
        assertEquals("The download failed", Downloads.message(null))
        assertEquals("plain", Downloads.message(Exception("plain")))
        assertEquals("last", Downloads.message(Exception("ERROR: first\nERROR: last\n")))
    }
}
