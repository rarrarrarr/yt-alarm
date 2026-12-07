package com.ytalarm

import android.app.Application
import android.content.Intent
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.ytalarm.VideoLibrary.State
import kotlinx.coroutines.runBlocking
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
        assertEquals(AlarmScheduler.DEFAULT_VIDEO, settingsNow(app).wakeVideo)
        assertEquals(listOf(AlarmScheduler.DEFAULT_VIDEO), ids())
    }

    @Test fun oldVideoSettingBecomesTheFirstEntry() {
        oldAlarmFile(app).edit().putString("video", "abcdefghijk").commit()
        assertEquals("abcdefghijk", settingsNow(app).wakeVideo)
        assertEquals(listOf("abcdefghijk"), ids())
        assertEquals(State.SAVING, VideoLibrary.get(app, "abcdefghijk")!!.state)
        assertNull(alarmSettings(app)[stringPreferencesKey("video")])
    }

    @Test fun choosingAVideoAddsIt() {
        runBlocking { AlarmScheduler.setVideo(app, "bbbbbbbbbbb") }
        assertEquals("bbbbbbbbbbb", settingsNow(app).wakeVideo)
        assertEquals(listOf(AlarmScheduler.DEFAULT_VIDEO, "bbbbbbbbbbb"), ids())
    }

    // --- choosing and deleting ---

    private fun threeSaved() {
        listOf("aaaaaaaaaaa", "bbbbbbbbbbb", "ccccccccccc").forEach { saveFiles(it); runBlocking { AlarmScheduler.setVideo(app, it) } }
        runBlocking { AlarmScheduler.setVideo(app, "aaaaaaaaaaa") }
        runBlocking { AlarmScheduler.deleteVideo(app, AlarmScheduler.DEFAULT_VIDEO) }
    }

    @Test fun ringPlaysTheWakeUpVideo() {
        threeSaved()
        repeat(3) { assertEquals("aaaaaaaaaaa", startRingNow(app)) }
        assertEquals("aaaaaaaaaaa", settingsNow(app).lastPlayed)
    }

    @Test fun ringStreamsTheWakeUpVideoUntilItsSaved() {
        runBlocking { AlarmScheduler.setVideo(app, "zzzzzzzzzzz") }
        assertEquals("zzzzzzzzzzz", startRingNow(app))
    }

    @Test fun shuffleDoesntRepeatYesterday() {
        threeSaved()
        runBlocking { AlarmScheduler.setShuffle(app, true) }
        val random = Random(1)
        var last = startRingNow(app, random)
        repeat(30) {
            val next = startRingNow(app, random)
            assertNotEquals(last, next)
            last = next
        }
    }

    @Test fun uncheckedVideosLeaveTheShuffle() {
        threeSaved()
        runBlocking { AlarmScheduler.setShuffle(app, true) }
        assertTrue(runBlocking { AlarmScheduler.setInShuffle(app, "aaaaaaaaaaa", false) })
        assertTrue(runBlocking { AlarmScheduler.setInShuffle(app, "bbbbbbbbbbb", false) })
        assertFalse("the last one stays in", runBlocking { AlarmScheduler.setInShuffle(app, "ccccccccccc", false) })
        repeat(5) { assertEquals("ccccccccccc", startRingNow(app)) }
        // A newly saved video joins on its own.
        saveFiles("ddddddddddd")
        runBlocking { AlarmScheduler.setVideo(app, "ddddddddddd") }
        assertEquals("ddddddddddd", startRingNow(app))
    }

    @Test fun snoozeReplaysTheSameVideo() {
        threeSaved()
        runBlocking { AlarmScheduler.setShuffle(app, true) }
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
        awaitAppWork()
        val ringing = s.ringingVideo!!
        // Snoozing, then the snooze ringing.
        AlarmService.snooze(app)
        awaitAppWork()
        editAlarmSettings(app) { it[longPreferencesKey("snooze_until")] = System.currentTimeMillis() }
        val again = Robolectric.buildService(AlarmService::class.java, Intent(app, AlarmService::class.java))
            .create().startCommand(0, 1).get()
        awaitAppWork()
        assertEquals(ringing, again.ringingVideo)
        again.stopAlarm()
        // The next ring shuffles again.
        assertNotEquals(ringing, startRingNow(app))
    }

    @Test fun cancelledSnoozeDoesntReplay() {
        threeSaved()
        runBlocking { AlarmScheduler.setShuffle(app, true) }
        startRingNow(app)
        runBlocking { AlarmScheduler.snooze(app, "aaaaaaaaaaa") }
        runBlocking { AlarmScheduler.cancelSnooze(app) }
        startRingNow(app) // whatever it picks, it's a fresh pick
        val saved = alarmSettings(app)
        assertNull(saved[stringPreferencesKey("snooze_video")])
        assertNull(saved[stringPreferencesKey("replay_video")])
    }

    @Test fun shuffleOffWakeUpVideoCantBeDeleted() {
        threeSaved()
        assertFalse(runBlocking { AlarmScheduler.deleteVideo(app, "aaaaaaaaaaa") })
        assertTrue(runBlocking { AlarmScheduler.deleteVideo(app, "bbbbbbbbbbb") })
        assertEquals(listOf("aaaaaaaaaaa", "ccccccccccc"), ids())
        assertFalse("its files go too", VideoFiles.dir(app, "bbbbbbbbbbb").exists())
    }

    @Test fun shuffleOnDeletingTheWakeUpVideoChoosesAnother() {
        threeSaved()
        runBlocking { AlarmScheduler.setShuffle(app, true) }
        runBlocking { AlarmScheduler.setInShuffle(app, "bbbbbbbbbbb", false) }
        assertTrue(runBlocking { AlarmScheduler.deleteVideo(app, "aaaaaaaaaaa") })
        assertEquals("bbbbbbbbbbb", settingsNow(app).wakeVideo)
        assertFalse("the last one in the shuffle", runBlocking { AlarmScheduler.deleteVideo(app, "ccccccccccc") })
        assertTrue(runBlocking { AlarmScheduler.deleteVideo(app, "bbbbbbbbbbb") })
        assertEquals("ccccccccccc", settingsNow(app).wakeVideo)
        assertEquals(emptySet<String>(), settingsNow(app).shuffleExcluded)
    }

    @Test fun savingOffStreamsTheWakeUpVideoAndIgnoresShuffle() {
        threeSaved()
        runBlocking { AlarmScheduler.setShuffle(app, true) }
        runBlocking { AlarmScheduler.setVideo(app, "bbbbbbbbbbb") }
        runBlocking { AlarmScheduler.setSaveVideos(app, false) }
        repeat(5) { assertEquals("bbbbbbbbbbb", startRingNow(app)) }
        assertTrue("the files stay", VideoFiles.dir(app, "aaaaaaaaaaa").exists())
    }

    @Test fun savingOffPlaysNoSavedFile() {
        threeSaved()
        runBlocking { AlarmScheduler.setSaveVideos(app, false) }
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
        awaitAppWork()
        assertEquals("aaaaaaaaaaa", s.ringingVideo)
        assertNull("it streams in the ring screen", s.videoPlayer)
        assertEquals(0, made)
    }
}
