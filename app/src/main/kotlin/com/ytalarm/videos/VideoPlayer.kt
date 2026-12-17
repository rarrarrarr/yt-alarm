package com.ytalarm.videos

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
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

    /**
     * What the player is doing, for the log's line when the tone starts (LogText.player): a stall or failure
     * leaves nothing else behind on a release build. Keys as [VideoPlayer] gives them; empty if unknown.
     */
    val logDetail: Map<String, Any> get() = emptyMap()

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

    // For logDetail. Main thread only, as ExoPlayer calls its listeners there.
    private val madeAt = SystemClock.elapsedRealtime()
    private var firstFrameMs: Long? = null
    private var videoDecoder: String? = null
    private var audioDecoder: String? = null
    private var error: String? = null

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
            override fun onPlayerError(error: PlaybackException) {
                this@VideoPlayer.error = "${error.errorCodeName}: ${error.message}".take(ERROR_CHARS)
                onError()
            }

            override fun onRenderedFirstFrame() {
                if (firstFrameMs == null) firstFrameMs = SystemClock.elapsedRealtime() - madeAt
            }
        })
        exo.addAnalyticsListener(object : AnalyticsListener {
            override fun onVideoDecoderInitialized(t: AnalyticsListener.EventTime, name: String, at: Long, ms: Long) {
                videoDecoder = "$name in $ms ms"
            }

            override fun onAudioDecoderInitialized(t: AnalyticsListener.EventTime, name: String, at: Long, ms: Long) {
                audioDecoder = "$name in $ms ms"
            }
        })
        exo.playWhenReady = true
        exo.prepare()
    }

    override val isPlaying get() = exo.isPlaying
    override val position get() = startSeconds + exo.currentPosition / 1000.0
    override val view: Player get() = exo

    override val logDetail: Map<String, Any>
        get() = buildMap {
            put(
                "player",
                when (exo.playbackState) {
                    Player.STATE_IDLE -> "idle"
                    Player.STATE_BUFFERING -> "buffering"
                    Player.STATE_READY -> "ready"
                    else -> "ended"
                },
            )
            put("playWhenReady", exo.playWhenReady)
            exo.playbackSuppressionReason.takeIf { it != Player.PLAYBACK_SUPPRESSION_REASON_NONE }?.let { put("suppressed", it.toLong()) }
            put("atS", tenths(position))
            put("bufferedS", tenths(startSeconds + exo.bufferedPosition / 1000.0))
            put("madeMs", SystemClock.elapsedRealtime() - madeAt)
            firstFrameMs?.let { put("firstFrameMs", it) }
            videoDecoder?.let { put("videoDecoder", it) }
            audioDecoder?.let { put("audioDecoder", it) }
            error?.let { put("error", it) }
        }

    private fun tenths(s: Double) = Math.round(s * 10) / 10.0

    /** Can take a moment, and if it takes too long ExoPlayer reports it as an error (onError). */
    override fun release() = exo.release()

    private companion object {
        const val ERROR_CHARS = 300
    }
}
