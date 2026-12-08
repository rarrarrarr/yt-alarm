package com.ytalarm.alarm

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.net.Uri
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The alarm tone, for the ring in progress: plays when AlarmService's watchdog says the video isn't doing the
 * job, and stops when it is. Which sound it plays, and moving on from one that isn't heard, is [Tone]'s; the
 * sounds come from [SoundSource]. One ring at a time: [reset] sets it up afresh for each. Main thread only.
 */
@Singleton
class AlarmTone @Inject constructor(private val sounds: SoundSource) {
    private var tone: Tone? = null
    // Whether the watchdog wants the tone, even if nothing could be played (Tone retries each second).
    private var wanted = false

    /** When the tone last started (elapsedRealtime), while it's on; null while it's off. */
    var since: Long? = null
        private set

    /** Whether the tone is wanted: the watchdog has it on. */
    val isOn get() = wanted

    /** Whether the tone is the generated beep, because none of the sounds could be heard. */
    val beeping get() = tone?.beeping == true

    /** A new ring: the sounds set at this moment, tried from the first again. */
    fun reset() {
        stop()
        tone = Tone(sounds.candidates(), sounds::beep)
    }

    /** Plays the tone, or checks it's still heard and moves to the next sound if not (see Tone). [now]: elapsedRealtime. */
    fun keepPlaying(now: Long) {
        if (!wanted) since = now
        wanted = true
        tone?.keepPlaying(now)
    }

    fun stop() {
        wanted = false
        since = null
        tone?.stop()
    }
}

/** The sounds the tone can play, in the order to try them, and the beep when none is heard. */
interface SoundSource {
    fun candidates(): List<() -> Sound?>
    fun beep(): Sound?
}

/**
 * The phone's own sounds, in order: your alarm sound; the "default alarm" link, which Android resolves itself and
 * may replace with a built-in sound; your ringtone; your notification sound. Then a generated beep.
 */
class RingtoneSounds @Inject constructor(@ApplicationContext context: Context) : SoundSource {
    private val c = context.applicationContext

    /** The sounds' addresses, in the order they're tried, without repeats. */
    internal fun uris(): List<Uri> = listOfNotNull(
        RingtoneManager.getActualDefaultRingtoneUri(c, RingtoneManager.TYPE_ALARM),
        RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
        RingtoneManager.getActualDefaultRingtoneUri(c, RingtoneManager.TYPE_RINGTONE),
        RingtoneManager.getActualDefaultRingtoneUri(c, RingtoneManager.TYPE_NOTIFICATION),
    ).distinct()

    override fun candidates(): List<() -> Sound?> = uris().map { uri -> { ringtone(uri) } }

    /** A ringtone, looping, played as an alarm at the alarm volume; null if it can't be loaded. */
    private fun ringtone(uri: Uri): Sound? {
        val r = RingtoneManager.getRingtone(c, uri) ?: return null
        r.audioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
        r.isLooping = true
        return object : Sound {
            override fun play() = r.play()
            override fun stop() = r.stop()
            override val isPlaying get() = r.isPlaying
        }
    }

    /** The last resort: a generated beep on the alarm volume, which needs no sound file. Plays until stopped. */
    override fun beep(): Sound {
        val g = ToneGenerator(AudioManager.STREAM_ALARM, ToneGenerator.MAX_VOLUME)
        return object : Sound {
            override fun play() {
                g.startTone(ToneGenerator.TONE_CDMA_EMERGENCY_RINGBACK)
            }
            override fun stop() {
                g.stopTone()
                g.release()
            }
            override val isPlaying get() = true // can't be asked; trusted
        }
    }
}

/**
 * The tone's sounds. A module of its own so that tests can replace just this (@UninstallModules, @BindValue):
 * Robolectric has no real alarm sound to play.
 */
@Module
@InstallIn(SingletonComponent::class)
object SoundModule {
    @Provides
    fun sounds(real: RingtoneSounds): SoundSource = real
}
