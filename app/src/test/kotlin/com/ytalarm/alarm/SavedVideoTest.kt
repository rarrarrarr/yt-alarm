package com.ytalarm.alarm

import dagger.hilt.android.testing.UninstallModules
import dagger.hilt.android.testing.BindValue
import org.robolectric.annotation.Config
import org.junit.Rule
import javax.inject.Inject
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.android.testing.HiltAndroidTest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.ytalarm.alarm.AlarmRules.STALL_MS
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.time.Duration
import com.ytalarm.settings.AlarmSettingsRepository
import com.ytalarm.videos.VideoFiles
import com.ytalarm.videos.VideoLibrary
import com.ytalarm.alarmlog.AlarmLog
import com.ytalarm.alarmlog.LogKind
import com.ytalarm.videos.VideoPlayback
import com.ytalarm.videos.VideoPlayer
import com.ytalarm.videos.PlayerMaker
import com.ytalarm.PlayerModule
import com.ytalarm.ui.ring.RingActivity
import com.ytalarm.hiltFor
import com.ytalarm.saved
import com.ytalarm.awaitAppWork
import com.ytalarm.now

/**
 * A saved video (VideoFiles) playing in AlarmService. Robolectric can't decode video, so a fake player
 * stands in for ExoPlayer: the tests decide whether it plays, stalls or fails.
 */
@HiltAndroidTest
@UninstallModules(PlayerModule::class)
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
class SavedVideoTest {
    @get:Rule(order = 0) val hilt = hiltFor(this)
    // Makes the saved video's player, through AlarmService's PlayerMaker: the real one, unless a test sets a fake
    // (Robolectric can't decode video).
    private var makePlayer: (Context, VideoFiles.Files, Int, () -> Unit) -> VideoPlayback = ::VideoPlayer
    @BindValue val players = PlayerMaker { c, files, start, onError -> makePlayer(c, files, start, onError) }
    @Inject lateinit var settings: AlarmSettingsRepository
    @Inject lateinit var ringing: Ringing
    @Inject lateinit var library: VideoLibrary
    @Inject lateinit var log: AlarmLog
    private val app: Application = RuntimeEnvironment.getApplication()
    private val fakes = mutableListOf<FakePlayback>()

    private class FakePlayback(val onError: () -> Unit) : VideoPlayback {
        var playing = true // false: stalled where it is
        var failOnRelease = false
        var released = false
        private var pos = 0.0
        private var since = SystemClock.elapsedRealtime()

        override val isPlaying get() = playing && !released
        override val position: Double
            get() {
                if (isPlaying) pos += (SystemClock.elapsedRealtime() - since) / 1000.0
                since = SystemClock.elapsedRealtime()
                return pos
            }
        override val view: Player? = null
        override val logDetail get() = mapOf<String, Any>("player" to if (playing) "ready" else "buffering")

        override fun release() {
            released = true
            // As ExoPlayer does when releasing takes too long.
            if (failOnRelease) onError()
        }
    }

    private fun save(videoBytes: Int = 100): File {
        val dir = VideoFiles.dir(app, settings.now().wakeVideo).apply { mkdirs() }
        return File(dir, VideoFiles.VIDEO).apply { writeBytes(ByteArray(videoBytes)) }
    }

    // Where the last player made was told to start.
    private var madeStart: Int? = null

    private fun useFakePlayer() {
        makePlayer = { _: Context, _: VideoFiles.Files, start: Int, onError: () -> Unit ->
            madeStart = start
            FakePlayback(onError).also { fakes += it }
        }
    }

    @After fun cleanUp() {
        ringing.current?.stopAlarm()
        awaitAppWork() // its write (ringEnded) must end with this test, not hang over into the next
        VideoFiles.dir(app, settings.now().wakeVideo).deleteRecursively()
    }

    private fun ring(): AlarmService =
        Robolectric.buildService(AlarmService::class.java, Intent(app, AlarmService::class.java))
            .create().startCommand(0, 1).get()
            .also { awaitAppWork() }

    private fun pass(seconds: Int) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds.toLong()))

    @Test fun findsSavedFilesOnly() {
        assertNull(VideoFiles.find(app, settings.now().wakeVideo))
        save(videoBytes = 0)
        assertNull("an empty file isn't a video", VideoFiles.find(app, settings.now().wakeVideo))
        save()
        val files = VideoFiles.find(app, settings.now().wakeVideo)!!
        assertNull("no separate audio file", files.audio)
        File(files.video.parentFile, VideoFiles.AUDIO).writeBytes(ByteArray(10))
        assertNotNull(VideoFiles.find(app, settings.now().wakeVideo)!!.audio)
    }

    @Test fun noSavedVideoNoPlayer() {
        useFakePlayer()
        ring()
        assertTrue(fakes.isEmpty())
    }

    @Test fun savedVideoPlaysWithoutTheScreen() {
        save()
        useFakePlayer()
        val s = ring()
        assertEquals(1, fakes.size)
        // The ring screen never opens (or was left): the sound plays in the service, so no tone.
        pass(60)
        assertFalse(s.tonePlaying)
    }

    // A saved video plays as an alarm, which Android sends to the speaker even with headphones in: no tone.
    @Test fun savedVideoWithHeadphonesNoTone() {
        shadowOf(app.getSystemService(android.media.AudioManager::class.java)).setOutputDevices(listOf(
            org.robolectric.shadows.AudioDeviceInfoBuilder.newBuilder()
                .setType(android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES).build(),
        ))
        save()
        useFakePlayer()
        val s = ring()
        pass(60)
        assertFalse(s.tonePlaying)
    }

    @Test fun savedVideoStartsAtItsStart() {
        save()
        runBlocking { library.setStart(settings.now().wakeVideo, 57) }
        useFakePlayer()
        ring()
        assertEquals(57, madeStart)
    }

    @Test fun savedVideoWithoutStartStartsAtTheBeginning() {
        save()
        useFakePlayer()
        ring()
        assertEquals(0, madeStart)
    }

    @Test fun savedVideoStallsThenRecovers() {
        save()
        useFakePlayer()
        val s = ring()
        pass(5)
        fakes.single().playing = false
        pass((STALL_MS / 1000).toInt() + 2)
        assertTrue(s.tonePlaying)
        fakes.single().playing = true
        pass(2)
        assertFalse(s.tonePlaying)
    }

    // What the player was doing goes on the tone's log line: a release build keeps nothing else of it.
    @Test fun stallLogsThePlayersState() {
        save()
        useFakePlayer()
        ring()
        pass(5)
        fakes.single().playing = false
        pass((STALL_MS / 1000).toInt() + 2)
        val on = runBlocking { log.recent() }.single { it.kind == LogKind.TONE && it.detail["on"] == true }
        assertEquals("stalled", on.detail["why"])
        assertEquals("buffering", on.detail["player"])
    }

    @Test fun savedVideoErrorTone() {
        save()
        useFakePlayer()
        val s = ring()
        pass(2)
        fakes.single().onError()
        assertTrue(s.tonePlaying)
    }

    @Test fun playerThatCantBeMadeLeavesTheWebView() {
        save()
        makePlayer = { _: Context, _: VideoFiles.Files, _: Int, _: () -> Unit -> throw IllegalStateException() }
        val s = ring()
        assertNull(s.videoPlayer)
    }

    @Test fun stopReleasesThePlayer() {
        save()
        useFakePlayer()
        val s = ring()
        s.stopAlarm()
        assertTrue(fakes.single().released)
    }

    // Seen on the emulator: releasing took over a second, ExoPlayer reported that as an error, and the
    // error started the tone after STOP, with no service left to stop it.
    @Test fun errorWhileStoppingDoesNotStartTheTone() {
        save()
        useFakePlayer()
        val s = ring()
        pass(2)
        fakes.single().failOnRelease = true
        s.stopAlarm()
        assertFalse(s.tonePlaying)
        pass(5)
        assertFalse(s.tonePlaying)
    }

    /**
     * The ring screen shows the saved video's picture in a PlayerView without Media3's controls: they'd never show,
     * and making them reads a file on the main thread (StrictMode, on OxygenOS). An ExoPlayer with nothing to play
     * stands in for the video.
     */
    @Test fun ringScreenShowsTheSavedVideoWithoutControls() {
        save()
        val exo = ExoPlayer.Builder(app).build()
        makePlayer = { _: Context, _: VideoFiles.Files, _: Int, onError: () -> Unit ->
            object : VideoPlayback by FakePlayback(onError) { override val view: Player = exo }
        }
        ring()
        val screen = Robolectric.buildActivity(RingActivity::class.java).setup()
        try {
            pass(1)
            val view = playerViewIn(screen.get().window.decorView)
            assertNotNull("the saved video's picture", view)
            assertSame(exo, view!!.player)
            assertNull("no controls", view.findViewById<View>(androidx.media3.ui.R.id.exo_controller))
        } finally {
            screen.pause().stop().destroy()
            exo.release()
        }
    }

    private fun playerViewIn(v: View): PlayerView? = when (v) {
        is PlayerView -> v
        is ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { playerViewIn(v.getChildAt(it)) }
        else -> null
    }

    // --- before the first unlock after a restart ---

    private fun lockedSinceRestart() =
        shadowOf(app.getSystemService(android.os.UserManager::class.java)).setUserUnlocked(false)

    /** The ring screen, opened as the alarm opens it; destroyed at the end of [block]. */
    private fun withScreen(block: () -> Unit) {
        val screen = Robolectric.buildActivity(RingActivity::class.java).setup()
        try {
            block()
        } finally {
            screen.pause().stop().destroy()
        }
    }

    @Test fun savedVideoPlaysBeforeFirstUnlock() {
        save()
        useFakePlayer()
        lockedSinceRestart()
        val s = ring()
        withScreen {
            pass(30)
            assertEquals(1, fakes.size)
            assertFalse("the tone took over from the saved video", s.tonePlaying)
        }
    }

    @Test fun streamedVideoBeforeFirstUnlockRingsTheTone() {
        useFakePlayer()
        lockedSinceRestart()
        val s = ring()
        withScreen {
            pass(1)
            assertEquals("nothing saved to play", 0, fakes.size)
            // The WebView can't run before the first unlock, so the ring screen gives up at once.
            assertTrue(s.tonePlaying)
        }
    }

    @Test fun savingOffStreamsEvenWithAFile() {
        save()
        useFakePlayer()
        runBlocking { settings.setSaveVideos(false) }
        val s = ring()
        assertEquals(0, fakes.size)
        assertNull(s.videoPlayer)
    }
}
