package com.ytalarm.alarm

/** A sound the alarm tone can play: a ringtone, or the generated beep. */
interface Sound {
    fun play()
    fun stop()
    val isPlaying: Boolean
}

/**
 * The alarm tone. Plays the first of [sounds] that loads and is heard, and the [beep] if none is.
 * A sound can fail to load (its file was deleted), throw when played, or load and play nothing
 * (a file on a cloud drive that can't be reached), so each one is checked while it plays: one that
 * isn't playing [CHECK_AFTER_MS] after it started, or stops later on, is dropped for the next.
 * A dropped sound stays dropped until the alarm ends. The beep can't be checked, so it's trusted.
 *
 * Free of Android calls, so plain unit tests can drive it with fake sounds (ToneTest).
 */
class Tone(private val sounds: List<() -> Sound?>, private val beep: () -> Sound?) {
    private var current: Sound? = null
    private var index = 0 // the sound to play; ones before it have failed
    private var startedAt = 0L

    /** Whether the tone is the beep, because none of the sounds could be heard. */
    var beeping = false
        private set

    /** Which sound is playing: its place in the sounds, [BEEP], or [NONE]. */
    val playing: Int get() = when {
        current == null -> NONE
        beeping -> BEEP
        else -> index
    }

    /**
     * Starts the tone, or checks the sound that's playing and moves on if it's silent. Called whenever
     * the tone is needed: once a second while it is. [now] is SystemClock.elapsedRealtime().
     */
    fun keepPlaying(now: Long) {
        current?.let {
            if (beeping || now - startedAt < CHECK_AFTER_MS || playing(it)) return
            silence(it)
            current = null
            index++
        }
        while (index < sounds.size) {
            val sound = try {
                sounds[index]()
            } catch (_: Exception) {
                null
            }
            if (sound != null && start(sound, now)) return
            index++
        }
        // Nothing could be heard: the beep. If even it fails, it's tried again on the next call.
        val b = try {
            beep()
        } catch (_: Exception) {
            null
        }
        if (b != null && start(b, now)) beeping = true
    }

    /** Stops the tone. The next [keepPlaying] starts again from the sound that last worked. */
    fun stop() {
        current?.let { silence(it) }
        current = null
        beeping = false
    }

    private fun start(sound: Sound, now: Long): Boolean = try {
        sound.play()
        current = sound
        startedAt = now
        true
    } catch (_: Exception) {
        silence(sound)
        false
    }

    private fun playing(sound: Sound) = try {
        sound.isPlaying
    } catch (_: Exception) {
        false
    }

    private fun silence(sound: Sound) {
        try {
            sound.stop()
        } catch (_: Exception) {
        }
    }

    companion object {
        // Starting can take a moment (the sound is prepared first), so a sound gets this long to be playing.
        const val CHECK_AFTER_MS = 2_000L
        const val NONE = -1
        const val BEEP = -2
    }
}
