package com.ytalarm

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.Player
import com.ytalarm.Rules.STALL_MS
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.time.Duration

/**
 * A saved video (VideoFiles) playing in AlarmService. Robolectric can't decode video, so a fake player
 * stands in for ExoPlayer: the tests decide whether it plays, stalls or fails.
 */
@RunWith(RobolectricTestRunner::class)
class SavedVideoTest {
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

        override fun release() {
            released = true
            // As ExoPlayer does when releasing takes too long.
            if (failOnRelease) onError()
        }
    }

    private fun save(videoBytes: Int = 100): File {
        val dir = VideoFiles.dir(app, settingsNow(app).wakeVideo).apply { mkdirs() }
        return File(dir, VideoFiles.VIDEO).apply { writeBytes(ByteArray(videoBytes)) }
    }

    private fun useFakePlayer() {
        AlarmService.makePlayer = { _: Context, _: VideoFiles.Files, onError: () -> Unit ->
            FakePlayback(onError).also { fakes += it }
        }
    }

    @After fun cleanUp() {
        AlarmService.instance?.stopAlarm()
        AlarmService.makePlayer = ::VideoPlayer
        VideoFiles.dir(app, settingsNow(app).wakeVideo).deleteRecursively()
    }

    private fun ring(): AlarmService =
        Robolectric.buildService(AlarmService::class.java, Intent(app, AlarmService::class.java))
            .create().startCommand(0, 1).get()
            .also { awaitAppWork() }

    private fun pass(seconds: Int) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds.toLong()))

    @Test fun findsSavedFilesOnly() {
        assertNull(VideoFiles.find(app, settingsNow(app).wakeVideo))
        save(videoBytes = 0)
        assertNull("an empty file isn't a video", VideoFiles.find(app, settingsNow(app).wakeVideo))
        save()
        val files = VideoFiles.find(app, settingsNow(app).wakeVideo)!!
        assertNull("no separate audio file", files.audio)
        File(files.video.parentFile, VideoFiles.AUDIO).writeBytes(ByteArray(10))
        assertNotNull(VideoFiles.find(app, settingsNow(app).wakeVideo)!!.audio)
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
        AlarmService.makePlayer = { _: Context, _: VideoFiles.Files, _: () -> Unit -> throw IllegalStateException() }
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
        runBlocking { AlarmScheduler.setSaveVideos(app, false) }
        val s = ring()
        assertEquals(0, fakes.size)
        assertNull(s.videoPlayer)
    }
}
