package com.ytalarm.videos

import dagger.hilt.android.testing.UninstallModules
import android.content.Context
import dagger.hilt.android.testing.BindValue
import org.robolectric.annotation.Config
import org.junit.Rule
import javax.inject.Inject
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.android.testing.HiltAndroidTest
import android.app.Application
import android.content.Intent
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.ytalarm.videos.VideoLibrary.State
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
import com.ytalarm.alarm.AlarmService
import com.ytalarm.PlayerModule
import com.ytalarm.alarm.AlarmScheduler
import com.ytalarm.settings.AlarmSettings
import com.ytalarm.settings.AlarmSettingsRepository
import com.ytalarm.hiltFor
import com.ytalarm.editSaved
import com.ytalarm.saved
import com.ytalarm.oldAlarmFile
import com.ytalarm.awaitAppWork
import com.ytalarm.startRingNow
import com.ytalarm.now

/** The video list on disk, moving the old setting over, and the settings that choose from it. */
@HiltAndroidTest
@UninstallModules(PlayerModule::class)
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
class VideoLibraryTest {
    @get:Rule(order = 0) val hilt = hiltFor(this)
    // Makes the saved video's player, through AlarmService's PlayerMaker: the real one, unless a test sets a fake
    // (Robolectric can't decode video).
    private var makePlayer: (Context, VideoFiles.Files, () -> Unit) -> VideoPlayback = ::VideoPlayer
    @BindValue val players = PlayerMaker { c, files, onError -> makePlayer(c, files, onError) }
    @Inject lateinit var settings: AlarmSettingsRepository
    @Inject lateinit var scheduler: AlarmScheduler
    @Inject lateinit var library: VideoLibrary
    private val app: Application = RuntimeEnvironment.getApplication()
    private val deviceFiles get() = app.createDeviceProtectedStorageContext().filesDir

    @After fun cleanUp() {
        AlarmService.instance?.stopAlarm()
        awaitAppWork() // its write (ringEnded) must end with this test, not hang over into the next
        File(deviceFiles, "videos").deleteRecursively()
    }

    /** Puts video files in place, as a finished download (or a hand copy) would. */
    private fun saveFiles(id: String, audio: Boolean = true, thumb: Boolean = false) {
        val dir = VideoFiles.dir(app, id).apply { mkdirs() }
        File(dir, VideoFiles.VIDEO).writeBytes(ByteArray(100))
        if (audio) File(dir, VideoFiles.AUDIO).writeBytes(ByteArray(20))
        if (thumb) File(dir, VideoFiles.THUMB).writeBytes(ByteArray(3))
    }

    private fun ids() = library.all().map { it.id }

    // --- the list ---

    @Test fun entriesSurviveARoundTrip() {
        library.add("aaaaaaaaaaa")
        val e = VideoLibrary.Entry(
            id = "aaaaaaaaaaa", title = "Morning", channel = "Someone", lengthSeconds = 185,
            quality = 720, state = State.FAILED, error = "HTTP Error 403: Forbidden",
        )
        library.update(e)
        assertEquals(e, library.get("aaaaaaaaaaa"))
    }

    @Test fun addKeepsOrderAndSkipsDuplicates() {
        library.add("aaaaaaaaaaa")
        library.add("bbbbbbbbbbb")
        library.add("aaaaaaaaaaa")
        assertEquals(listOf("aaaaaaaaaaa", "bbbbbbbbbbb"), ids())
        assertEquals(State.SAVING, library.get("bbbbbbbbbbb")!!.state)
    }

    @Test fun filesInPlaceCountAsSaved() {
        library.add("aaaaaaaaaaa")
        saveFiles("aaaaaaaaaaa", thumb = true)
        val e = library.get("aaaaaaaaaaa")!!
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
        assertEquals(listOf("ccccccccccc"), library.savedIds())
        assertNull(library.get("ccccccccccc")!!.audio)
    }

    @Test fun savedVideoWhoseFilesWentIsFetchedAgain() {
        saveFiles("aaaaaaaaaaa")
        assertEquals(listOf("aaaaaaaaaaa"), library.savedIds())
        VideoFiles.dir(app, "aaaaaaaaaaa").deleteRecursively()
        assertEquals(State.SAVING, library.get("aaaaaaaaaaa")!!.state)
        assertEquals(emptyList<String>(), library.savedIds())
    }

    @Test fun unreadableListStillFindsSavedVideos() {
        saveFiles("aaaaaaaaaaa")
        library.all()
        File(deviceFiles, "videos/library.json").writeText("{ not json")
        assertEquals(listOf("aaaaaaaaaaa"), library.savedIds())
    }

    // --- moving the old setting over ---

    @Test fun newInstallStartsWithTheDefaultVideo() {
        assertEquals(AlarmSettings.DEFAULT_VIDEO, settings.now().wakeVideo)
        assertEquals(listOf(AlarmSettings.DEFAULT_VIDEO), ids())
    }

    @Test fun oldVideoSettingBecomesTheFirstEntry() {
        oldAlarmFile(app).edit().putString("video", "abcdefghijk").commit()
        assertEquals("abcdefghijk", settings.now().wakeVideo)
        assertEquals(listOf("abcdefghijk"), ids())
        assertEquals(State.SAVING, library.get("abcdefghijk")!!.state)
        assertNull(settings.saved()[stringPreferencesKey("video")])
    }

    @Test fun choosingAVideoAddsIt() {
        runBlocking { settings.setVideo("bbbbbbbbbbb") }
        assertEquals("bbbbbbbbbbb", settings.now().wakeVideo)
        assertEquals(listOf(AlarmSettings.DEFAULT_VIDEO, "bbbbbbbbbbb"), ids())
    }

    // --- choosing and deleting ---

    private fun threeSaved() {
        listOf("aaaaaaaaaaa", "bbbbbbbbbbb", "ccccccccccc").forEach { saveFiles(it); runBlocking { settings.setVideo(it) } }
        runBlocking { settings.setVideo("aaaaaaaaaaa") }
        runBlocking { settings.deleteVideo(AlarmSettings.DEFAULT_VIDEO) }
    }

    @Test fun ringPlaysTheWakeUpVideo() {
        threeSaved()
        repeat(3) { assertEquals("aaaaaaaaaaa", settings.startRingNow()) }
        assertEquals("aaaaaaaaaaa", settings.now().lastPlayed)
    }

    @Test fun ringStreamsTheWakeUpVideoUntilItsSaved() {
        runBlocking { settings.setVideo("zzzzzzzzzzz") }
        assertEquals("zzzzzzzzzzz", settings.startRingNow())
    }

    @Test fun shuffleDoesntRepeatYesterday() {
        threeSaved()
        runBlocking { settings.setShuffle(true) }
        val random = Random(1)
        var last = settings.startRingNow(random)
        repeat(30) {
            val next = settings.startRingNow(random)
            assertNotEquals(last, next)
            last = next
        }
    }

    @Test fun uncheckedVideosLeaveTheShuffle() {
        threeSaved()
        runBlocking { settings.setShuffle(true) }
        assertTrue(runBlocking { settings.setInShuffle("aaaaaaaaaaa", false) })
        assertTrue(runBlocking { settings.setInShuffle("bbbbbbbbbbb", false) })
        assertFalse("the last one stays in", runBlocking { settings.setInShuffle("ccccccccccc", false) })
        repeat(5) { assertEquals("ccccccccccc", settings.startRingNow()) }
        // A newly saved video joins on its own.
        saveFiles("ddddddddddd")
        runBlocking { settings.setVideo("ddddddddddd") }
        assertEquals("ddddddddddd", settings.startRingNow())
    }

    @Test fun snoozeReplaysTheSameVideo() {
        threeSaved()
        runBlocking { settings.setShuffle(true) }
        // Robolectric can't decode video: a player that does nothing.
        makePlayer = { _, _, _ ->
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
        AlarmService.snooze(app, scheduler)
        awaitAppWork()
        settings.editSaved { it[longPreferencesKey("snooze_until")] = System.currentTimeMillis() }
        val again = Robolectric.buildService(AlarmService::class.java, Intent(app, AlarmService::class.java))
            .create().startCommand(0, 1).get()
        awaitAppWork()
        assertEquals(ringing, again.ringingVideo)
        again.stopAlarm()
        awaitAppWork() // STOP's ringEnded, or the next ring would be this one resumed
        // The next ring shuffles again.
        assertNotEquals(ringing, settings.startRingNow())
    }

    @Test fun cancelledSnoozeDoesntReplay() {
        threeSaved()
        runBlocking { settings.setShuffle(true) }
        settings.startRingNow()
        runBlocking { scheduler.snooze("aaaaaaaaaaa") }
        runBlocking { scheduler.cancelSnooze() }
        settings.startRingNow() // whatever it picks, it's a fresh pick
        val saved = settings.saved()
        assertNull(saved[stringPreferencesKey("snooze_video")])
        assertNull(saved[stringPreferencesKey("replay_video")])
    }

    @Test fun shuffleOffWakeUpVideoCantBeDeleted() {
        threeSaved()
        assertFalse(runBlocking { settings.deleteVideo("aaaaaaaaaaa") })
        assertTrue(runBlocking { settings.deleteVideo("bbbbbbbbbbb") })
        assertEquals(listOf("aaaaaaaaaaa", "ccccccccccc"), ids())
        assertFalse("its files go too", VideoFiles.dir(app, "bbbbbbbbbbb").exists())
    }

    @Test fun shuffleOnDeletingTheWakeUpVideoChoosesAnother() {
        threeSaved()
        runBlocking { settings.setShuffle(true) }
        runBlocking { settings.setInShuffle("bbbbbbbbbbb", false) }
        assertTrue(runBlocking { settings.deleteVideo("aaaaaaaaaaa") })
        assertEquals("bbbbbbbbbbb", settings.now().wakeVideo)
        assertFalse("the last one in the shuffle", runBlocking { settings.deleteVideo("ccccccccccc") })
        assertTrue(runBlocking { settings.deleteVideo("bbbbbbbbbbb") })
        assertEquals("ccccccccccc", settings.now().wakeVideo)
        assertEquals(emptySet<String>(), settings.now().shuffleExcluded)
    }

    @Test fun savingOffStreamsTheWakeUpVideoAndIgnoresShuffle() {
        threeSaved()
        runBlocking { settings.setShuffle(true) }
        runBlocking { settings.setVideo("bbbbbbbbbbb") }
        runBlocking { settings.setSaveVideos(false) }
        repeat(5) { assertEquals("bbbbbbbbbbb", settings.startRingNow()) }
        assertTrue("the files stay", VideoFiles.dir(app, "aaaaaaaaaaa").exists())
    }

    @Test fun savingOffPlaysNoSavedFile() {
        threeSaved()
        runBlocking { settings.setSaveVideos(false) }
        var made = 0
        makePlayer = { _, _, _ ->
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
