package com.ytalarm

import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import com.ytalarm.alarm.AlarmRules
import com.ytalarm.settings.AlarmSettings
import com.ytalarm.videos.VideoFiles

/**
 * A saved video ringing with no network: the test makes a short clip of changing colours with the
 * phone's own encoder, puts it in the video list as the wake-up video, turns on airplane mode, rings,
 * and checks by its frames (screenshots) that it plays. Not by `dumpsys` audio, which shows a paused
 * player as started; and the clip has no sound anyway.
 *
 * Doesn't use the ring screen's STOP text: UiAutomator can't read the screen while a video plays
 * (it waits for the screen to go idle, which it never does), so this stops the alarm directly.
 * Puts back airplane mode, the wake-up video and shuffle, and removes the clip.
 */
@RunWith(AndroidJUnit4::class)
class SavedVideoDeviceTest : DeviceTest() {
    private val id = "ytalarmtest" // 11 characters, like a YouTube id
    private var wake = AlarmSettings.DEFAULT_VIDEO
    private var shuffle = false

    @Before fun saveClip() {
        wake = settings.now().wakeVideo
        shuffle = settings.now().shuffle
        makeClip(File(VideoFiles.dir(context, id).apply { mkdirs() }, VideoFiles.VIDEO))
        runBlocking { settings.setSaveVideos(true) }
        runBlocking { settings.setShuffle(false) }
        runBlocking { settings.setVideo(id) }
        shell("cmd connectivity airplane-mode enable")
    }

    // Runs before DeviceTest's @After, which puts "Save videos" back.
    @After fun removeClip() {
        shell("cmd connectivity airplane-mode disable")
        stopAlarm()
        runBlocking { settings.setVideo(wake) }
        runBlocking { settings.setShuffle(shuffle) }
        runBlocking { library.remove(id) }
    }

    /** Fires the test alarm and waits for it to ring and the ring screen to show the video. */
    private fun ringSaved() {
        runBlocking { scheduler.testIn(2) }
        waitUntil("alarm ringing", 25_000) { ringing }
        Thread.sleep(3_000)
    }

    private val playerPosition get() = onMain { alarmRing.current?.videoPlayer?.currentPosition ?: -1L }

    /** The colour in the middle of the screen, where the clip shows. */
    private fun middleColour(): Int {
        val shot: Bitmap = instrumentation.uiAutomation.takeScreenshot()!!
        return shot.getPixel(shot.width / 2, shot.height / 2).also { shot.recycle() }
    }

    @Test fun savedVideoPlaysOffline() {
        ringSaved()
        assertNotNull("not playing the saved file", onMain { alarmRing.current?.videoPlayer })
        // The clip changes colour every half second: some of six screenshots 0.3 s apart must differ.
        val colours = (1..6).map { middleColour().also { Thread.sleep(300) } }.toSet()
        assertTrue("the picture doesn't change: $colours", colours.size > 1)
        assertFalse("the tone is playing", tonePlaying)
    }

    // The clip is 6 s; starting at 0:03, the player sees the 3 s from there, and loops within them.
    @Test fun savedVideoStartsAtItsStart() {
        runBlocking { library.setStart(id, 3) }
        ringSaved()
        val length = onMain { alarmRing.current?.videoPlayer?.duration ?: -1L }
        assertTrue("the player has $length ms, not the last 3 s", length in 2_500L..3_500L)
        // Sampled across more than one loop: it keeps moving, always within those 3 s.
        val positions = (1..12).map { playerPosition.also { Thread.sleep(500) } }
        assertTrue("not playing: $positions", positions.toSet().size > 3)
        assertTrue("past the clip: $positions", positions.all { it in 0L..3_500L })
        assertFalse("the tone is playing", tonePlaying)
    }

    @Test fun savedVideoKeepsPlayingAfterHome() {
        ringSaved()
        device.pressHome()
        // Past the time the ring screen gets before the tone would take over a streamed video.
        Thread.sleep(AlarmRules.SCREEN_GRACE_MS + 2_000)
        val before = playerPosition
        Thread.sleep(2_000)
        assertTrue("the saved video stopped after Home", playerPosition != before)
        assertFalse("the tone is playing", tonePlaying)
    }

    /**
     * Encodes a 6-second, 320×240 H.264 clip that changes colour every half second, with no sound
     * (a saved video needs no audio file).
     */
    private fun makeClip(out: File) {
        val w = 320
        val h = 240
        val fps = 10
        val frames = fps * 6
        // Red, green, blue, white, in Y, U, V.
        val colours = listOf(intArrayOf(76, 84, 255), intArrayOf(150, 44, 21), intArrayOf(29, 255, 107), intArrayOf(255, 128, 128))
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, 500_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        val muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val info = MediaCodec.BufferInfo()
        var track = -1
        var frame = 0
        var inputDone = false
        while (true) {
            if (!inputDone) {
                val i = codec.dequeueInputBuffer(10_000)
                if (i >= 0) {
                    val time = frame * 1_000_000L / fps
                    if (frame == frames) {
                        codec.queueInputBuffer(i, 0, 0, time, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        val yuv = colours[frame / (fps / 2) % colours.size]
                        val image = codec.getInputImage(i)!!
                        image.planes.forEachIndexed { p, plane ->
                            val (cols, rows) = if (p == 0) w to h else w / 2 to h / 2
                            fill(plane.buffer, plane.rowStride, plane.pixelStride, cols, rows, yuv[p])
                        }
                        codec.queueInputBuffer(i, 0, w * h * 3 / 2, time, 0)
                        frame++
                    }
                }
            }
            val o = codec.dequeueOutputBuffer(info, 10_000)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                track = muxer.addTrack(codec.outputFormat)
                muxer.start()
            } else if (o >= 0) {
                if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                if (info.size > 0) muxer.writeSampleData(track, codec.getOutputBuffer(o)!!, info)
                codec.releaseOutputBuffer(o, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
        }
        codec.stop()
        codec.release()
        muxer.stop()
        muxer.release()
    }

    private fun fill(buf: ByteBuffer, rowStride: Int, pixelStride: Int, cols: Int, rows: Int, value: Int) {
        for (r in 0 until rows) for (c in 0 until cols) buf.put(r * rowStride + c * pixelStride, value.toByte())
    }
}
