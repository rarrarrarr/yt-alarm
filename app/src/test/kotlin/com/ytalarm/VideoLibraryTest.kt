package com.ytalarm

import android.app.Application
import android.content.Context
import android.content.Intent
import com.ytalarm.VideoLibrary.State
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import kotlin.random.Random

/** The video list on disk, moving the old setting over, and the settings that choose from it. */
@RunWith(RobolectricTestRunner::class)
class VideoLibraryTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val deviceFiles get() = app.createDeviceProtectedStorageContext().filesDir

    @After fun cleanUp() {
        AlarmService.instance?.stopAlarm()
        AlarmService.makePlayer = ::VideoPlayer
        File(deviceFiles, "videos").deleteRecursively()
    }

    /** Puts video files in place, as a finished download (or a hand copy) would. */
    private fun saveFiles(id: String, audio: Boolean = true, thumb: Boolean = false) {
        val dir = VideoFiles.dir(app, id).apply { mkdirs() }
        File(dir, VideoFiles.VIDEO).writeBytes(ByteArray(100))
        if (audio) File(dir, VideoFiles.AUDIO).writeBytes(ByteArray(20))
        if (thumb) File(dir, VideoFiles.THUMB).writeBytes(ByteArray(3))
    }

    private fun ids() = VideoLibrary.all(app).map { it.id }

    // --- the list ---

    @Test fun entriesSurviveARoundTrip() {
        VideoLibrary.add(app, "aaaaaaaaaaa")
        val e = VideoLibrary.Entry(
            id = "aaaaaaaaaaa", title = "Morning", channel = "Someone", lengthSeconds = 185,
            quality = 720, state = State.FAILED, error = "HTTP Error 403: Forbidden",
        )
        VideoLibrary.update(app, e)
        assertEquals(e, VideoLibrary.get(app, "aaaaaaaaaaa"))
    }

    @Test fun addKeepsOrderAndSkipsDuplicates() {
        VideoLibrary.add(app, "aaaaaaaaaaa")
        VideoLibrary.add(app, "bbbbbbbbbbb")
        VideoLibrary.add(app, "aaaaaaaaaaa")
        assertEquals(listOf("aaaaaaaaaaa", "bbbbbbbbbbb"), ids())
        assertEquals(State.SAVING, VideoLibrary.get(app, "bbbbbbbbbbb")!!.state)
    }

    @Test fun filesInPlaceCountAsSaved() {
        VideoLibrary.add(app, "aaaaaaaaaaa")
        saveFiles("aaaaaaaaaaa", thumb = true)
        val e = VideoLibrary.get(app, "aaaaaaaaaaa")!!
        assertEquals(State.SAVED, e.state)
        assertEquals(VideoFiles.VIDEO, e.video)
        assertEquals(VideoFiles.AUDIO, e.audio)
        assertEquals(VideoFiles.THUMB, e.thumb)
        assertEquals(123L, e.bytes)
        assertTrue(e.savedAt > 0)
    }

    @Test fun folderCopiedByHandJoinsTheList() {
        saveFiles("ccccccccccc", audio = false)
        File(deviceFiles, "videos/not-a-video").mkdirs()
        assertEquals(listOf("ccccccccccc"), VideoLibrary.savedIds(app))
        assertNull(VideoLibrary.get(app, "ccccccccccc")!!.audio)
    }

    @Test fun savedVideoWhoseFilesWentIsFetchedAgain() {
        saveFiles("aaaaaaaaaaa")
        assertEquals(listOf("aaaaaaaaaaa"), VideoLibrary.savedIds(app))
        VideoFiles.dir(app, "aaaaaaaaaaa").deleteRecursively()
        assertEquals(State.SAVING, VideoLibrary.get(app, "aaaaaaaaaaa")!!.state)
        assertEquals(emptyList<String>(), VideoLibrary.savedIds(app))
    }

    @Test fun unreadableListStillFindsSavedVideos() {
        saveFiles("aaaaaaaaaaa")
        VideoLibrary.all(app)
        File(deviceFiles, "videos/library.json").writeText("{ not json")
        assertEquals(listOf("aaaaaaaaaaa"), VideoLibrary.savedIds(app))
    }

    // --- moving the old setting over ---

    @Test fun newInstallStartsWithTheDefaultVideo() {
        assertEquals(AlarmScheduler.DEFAULT_VIDEO, AlarmScheduler.wakeVideo(app))
        assertEquals(listOf(AlarmScheduler.DEFAULT_VIDEO), ids())
    }

    @Test fun oldVideoSettingBecomesTheFirstEntry() {
        val prefs = app.createDeviceProtectedStorageContext().getSharedPreferences("alarm", Context.MODE_PRIVATE)
        prefs.edit().putString("video", "abcdefghijk").commit()
        assertEquals("abcdefghijk", AlarmScheduler.wakeVideo(app))
        assertEquals(listOf("abcdefghijk"), ids())
        assertEquals(State.SAVING, VideoLibrary.get(app, "abcdefghijk")!!.state)
        assertFalse(prefs.contains("video"))
    }

    @Test fun choosingAVideoAddsIt() {
        AlarmScheduler.setVideo(app, "bbbbbbbbbbb")
        assertEquals("bbbbbbbbbbb", AlarmScheduler.wakeVideo(app))
        assertEquals(listOf(AlarmScheduler.DEFAULT_VIDEO, "bbbbbbbbbbb"), ids())
    }

    // --- choosing and deleting ---

    private fun threeSaved() {
        listOf("aaaaaaaaaaa", "bbbbbbbbbbb", "ccccccccccc").forEach { saveFiles(it); AlarmScheduler.setVideo(app, it) }
        AlarmScheduler.setVideo(app, "aaaaaaaaaaa")
        AlarmScheduler.deleteVideo(app, AlarmScheduler.DEFAULT_VIDEO)
    }

    @Test fun ringPlaysTheWakeUpVideo() {
        threeSaved()
        repeat(3) { assertEquals("aaaaaaaaaaa", AlarmScheduler.startRing(app)) }
        assertEquals("aaaaaaaaaaa", AlarmScheduler.lastPlayed(app))
    }

    @Test fun ringStreamsTheWakeUpVideoUntilItsSaved() {
        AlarmScheduler.setVideo(app, "zzzzzzzzzzz")
        assertEquals("zzzzzzzzzzz", AlarmScheduler.startRing(app))
    }

    @Test fun shuffleDoesntRepeatYesterday() {
        threeSaved()
        AlarmScheduler.setShuffle(app, true)
        val random = Random(1)
        var last = AlarmScheduler.startRing(app, random)
        repeat(30) {
            val next = AlarmScheduler.startRing(app, random)
            assertNotEquals(last, next)
            last = next
        }
    }

    @Test fun uncheckedVideosLeaveTheShuffle() {
        threeSaved()
        AlarmScheduler.setShuffle(app, true)
        assertTrue(AlarmScheduler.setInShuffle(app, "aaaaaaaaaaa", false))
        assertTrue(AlarmScheduler.setInShuffle(app, "bbbbbbbbbbb", false))
        assertFalse("the last one stays in", AlarmScheduler.setInShuffle(app, "ccccccccccc", false))
        repeat(5) { assertEquals("ccccccccccc", AlarmScheduler.startRing(app)) }
        // A newly saved video joins on its own.
        saveFiles("ddddddddddd")
        AlarmScheduler.setVideo(app, "ddddddddddd")
        assertEquals("ddddddddddd", AlarmScheduler.startRing(app))
    }

    @Test fun snoozeReplaysTheSameVideo() {
        threeSaved()
        AlarmScheduler.setShuffle(app, true)
        // Robolectric can't decode video: a player that does nothing.
        AlarmService.makePlayer = { _, _, _ ->
            object : VideoPlayback {
                override val isPlaying = true
                override val position = 0.0
                override val view = null
                override fun release() {}
            }
        }
        val s = Robolectric.buildService(AlarmService::class.java, Intent(app, AlarmService::class.java))
            .create().startCommand(0, 1).get()
        val ringing = s.ringingVideo!!
        // Snoozing, then the snooze ringing.
        AlarmService.snooze(app)
        app.createDeviceProtectedStorageContext().getSharedPreferences("alarm", Context.MODE_PRIVATE).edit()
            .putLong("snooze_until", System.currentTimeMillis()).commit()
        AlarmReceiver().onReceive(app, Intent())
        assertEquals(ringing, AlarmScheduler.startRing(app))
        // The next ring shuffles again.
        assertNotEquals(ringing, AlarmScheduler.startRing(app))
    }

    @Test fun cancelledSnoozeDoesntReplay() {
        threeSaved()
        AlarmScheduler.setShuffle(app, true)
        AlarmScheduler.startRing(app)
        AlarmScheduler.snooze(app, "aaaaaaaaaaa")
        AlarmScheduler.cancelSnooze(app)
        AlarmScheduler.startRing(app) // whatever it picks, it's a fresh pick
        val prefs = app.createDeviceProtectedStorageContext().getSharedPreferences("alarm", Context.MODE_PRIVATE)
        assertFalse(prefs.contains("snooze_video"))
        assertFalse(prefs.contains("replay_video"))
    }

    @Test fun shuffleOffWakeUpVideoCantBeDeleted() {
        threeSaved()
        assertFalse(AlarmScheduler.deleteVideo(app, "aaaaaaaaaaa"))
        assertTrue(AlarmScheduler.deleteVideo(app, "bbbbbbbbbbb"))
        assertEquals(listOf("aaaaaaaaaaa", "ccccccccccc"), ids())
        assertFalse("its files go too", VideoFiles.dir(app, "bbbbbbbbbbb").exists())
    }

    @Test fun shuffleOnDeletingTheWakeUpVideoChoosesAnother() {
        threeSaved()
        AlarmScheduler.setShuffle(app, true)
        AlarmScheduler.setInShuffle(app, "bbbbbbbbbbb", false)
        assertTrue(AlarmScheduler.deleteVideo(app, "aaaaaaaaaaa"))
        assertEquals("bbbbbbbbbbb", AlarmScheduler.wakeVideo(app))
        assertFalse("the last one in the shuffle", AlarmScheduler.deleteVideo(app, "ccccccccccc"))
        assertTrue(AlarmScheduler.deleteVideo(app, "bbbbbbbbbbb"))
        assertEquals("ccccccccccc", AlarmScheduler.wakeVideo(app))
        assertEquals(emptySet<String>(), AlarmScheduler.shuffleExcluded(app))
    }

    @Test fun savingOffStreamsTheWakeUpVideoAndIgnoresShuffle() {
        threeSaved()
        AlarmScheduler.setShuffle(app, true)
        AlarmScheduler.setVideo(app, "bbbbbbbbbbb")
        AlarmScheduler.setSaveVideos(app, false)
        repeat(5) { assertEquals("bbbbbbbbbbb", AlarmScheduler.startRing(app)) }
        assertTrue("the files stay", VideoFiles.dir(app, "aaaaaaaaaaa").exists())
    }

    @Test fun savingOffPlaysNoSavedFile() {
        threeSaved()
        AlarmScheduler.setSaveVideos(app, false)
        var made = 0
        AlarmService.makePlayer = { _, _, _ ->
            made++
            object : VideoPlayback {
                override val isPlaying = true
                override val position = 0.0
                override val view = null
                override fun release() {}
            }
        }
        val s = Robolectric.buildService(AlarmService::class.java, Intent(app, AlarmService::class.java))
            .create().startCommand(0, 1).get()
        assertEquals("aaaaaaaaaaa", s.ringingVideo)
        assertNull("it streams in the ring screen", s.videoPlayer)
        assertEquals(0, made)
    }
}
