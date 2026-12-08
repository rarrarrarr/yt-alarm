package com.ytalarm.videos

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ClippingMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import java.io.File

/** What AlarmService needs from a saved video's player; tests give it a fake. */
interface VideoPlayback {
    val isPlaying: Boolean

    /** The position in seconds, in the whole video. It goes back to where the video starts each time it loops. */
    val position: Double

    /** The player for the ring screen to show the picture of; null if there's no picture. */
    val view: Player?

    fun release()
}

/**
 * Makes a saved video's player (AlarmService), starting at [startSeconds] (and back there each loop), calling
 * [onError] if it fails while playing.
 */
fun interface PlayerMaker {
    fun make(c: Context, files: VideoFiles.Files, startSeconds: Int, onError: () -> Unit): VideoPlayback
}

/**
 * Plays a saved video, looping, from the moment the alarm begins. With a [startSeconds] it plays from there, and
 * loops back to there rather than to the beginning: both files are clipped to start there, not just seeked. It lives in AlarmService, so its sound
 * keeps going whatever happens to the ring screen, which only shows its picture.
 *
 * The sound plays as an alarm (USAGE_ALARM), not as media: at the alarm volume the service raises, through
 * the speaker even with headphones connected, and when Do Not Disturb lets alarms through.
 */
@OptIn(UnstableApi::class)
class VideoPlayer(c: Context, files: VideoFiles.Files, private val startSeconds: Int, onError: () -> Unit) : VideoPlayback {
    private val exo: ExoPlayer = ExoPlayer.Builder(c)
        // The service already holds audio focus as an alarm; the player asking for its own would take it back.
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_ALARM).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
            false,
        )
        // Keeps the CPU awake with the screen off, so the sound doesn't stop.
        .setWakeMode(C.WAKE_MODE_LOCAL)
        .build()

    init {
        val factory = ProgressiveMediaSource.Factory(DefaultDataSource.Factory(c))
        fun source(f: File): MediaSource {
            val whole = factory.createMediaSource(MediaItem.fromUri(Uri.fromFile(f)))
            return if (startSeconds > 0) ClippingMediaSource.Builder(whole).setStartPositionMs(startSeconds * 1000L).build() else whole
        }
        val video = source(files.video)
        exo.setMediaSource(files.audio?.let { MergingMediaSource(video, source(it)) } ?: video)
        exo.repeatMode = Player.REPEAT_MODE_ONE
        exo.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) = onError()
        })
        exo.playWhenReady = true
        exo.prepare()
    }

    override val isPlaying get() = exo.isPlaying
    override val position get() = startSeconds + exo.currentPosition / 1000.0
    override val view: Player get() = exo

    /** Can take a moment, and if it takes too long ExoPlayer reports it as an error (onError). */
    override fun release() = exo.release()
}
