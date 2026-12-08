package com.ytalarm.alarm

import com.ytalarm.alarm.Tone.Companion.CHECK_AFTER_MS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.ytalarm.now

class ToneTest {
    /** A sound that can be made to fail each way a real one can. */
    private class Fake(
        val name: String,
        val log: MutableList<String>,
        var heard: Boolean = true,
        val failsToPlay: Boolean = false,
    ) : Sound {
        var on = false
        override fun play() {
            if (failsToPlay) throw IllegalStateException("$name can't play")
            on = true
            log += "play $name"
        }
        override fun stop() {
            on = false
            log += "stop $name"
        }
        override val isPlaying get() = on && heard
    }

    private val log = mutableListOf<String>()
    private val alarm = Fake("alarm", log)
    private val ringtone = Fake("ringtone", log)
    private val beep = Fake("beep", log)
    private var now = 1_000_000L

    private fun tone(vararg sounds: () -> Sound?) = Tone(sounds.toList()) { beep }

    /** Calls keepPlaying once a second for [seconds], like the watchdog. */
    private fun Tone.run(seconds: Int) = repeat(seconds) {
        keepPlaying(now)
        now += 1000
    }

    @Test fun playsFirstSound() {
        val t = tone({ alarm }, { ringtone })
        t.run(10)
        assertEquals(listOf("play alarm"), log)
        assertFalse(t.beeping)
    }

    @Test fun skipsSoundThatDoesNotLoad() {
        tone({ null }, { ringtone }).run(10)
        assertEquals(listOf("play ringtone"), log)
    }

    @Test fun skipsSoundThatThrowsWhenLoaded() {
        tone({ throw SecurityException("no access") }, { ringtone }).run(10)
        assertEquals(listOf("play ringtone"), log)
    }

    @Test fun skipsSoundThatThrowsWhenPlayed() {
        tone({ Fake("bad", log, failsToPlay = true) }, { ringtone }).run(10)
        assertEquals(listOf("stop bad", "play ringtone"), log)
    }

    @Test fun silentSoundGetsTimeToStart() {
        alarm.heard = false
        val t = tone({ alarm }, { ringtone })
        t.keepPlaying(now)
        t.keepPlaying(now + CHECK_AFTER_MS - 1)
        assertEquals(listOf("play alarm"), log)
    }

    @Test fun silentSoundReplaced() {
        alarm.heard = false
        val t = tone({ alarm }, { ringtone })
        t.keepPlaying(now)
        t.keepPlaying(now + CHECK_AFTER_MS)
        assertEquals(listOf("play alarm", "stop alarm", "play ringtone"), log)
    }

    @Test fun soundThatStopsLaterReplaced() {
        val t = tone({ alarm }, { ringtone })
        t.run(30)
        alarm.heard = false
        t.run(1)
        assertEquals(listOf("play alarm", "stop alarm", "play ringtone"), log)
    }

    @Test fun nothingHeardBeeps() {
        alarm.heard = false
        val t = tone({ null }, { alarm })
        t.run(5)
        assertTrue(t.beeping)
        assertEquals(listOf("play alarm", "stop alarm", "play beep"), log)
    }

    @Test fun noSoundsBeeps() {
        val t = tone()
        t.run(1)
        assertTrue(t.beeping)
    }

    // The beep's isPlaying can't be trusted to mean anything, so it's never dropped.
    @Test fun beepIsNotChecked() {
        beep.heard = false
        val t = tone({ null })
        t.run(30)
        assertEquals(listOf("play beep"), log)
    }

    @Test fun beepThatFailsIsRetried() {
        var tries = 0
        val t = Tone(listOf()) { if (++tries < 3) throw RuntimeException("no audio") else beep }
        t.run(1)
        assertFalse(t.beeping)
        t.run(2)
        assertTrue(t.beeping)
        assertEquals(3, tries)
    }

    @Test fun stopAndRestartReplaysWorkingSound() {
        val t = tone({ alarm }, { ringtone })
        t.run(5)
        t.stop()
        t.run(5)
        assertEquals(listOf("play alarm", "stop alarm", "play alarm"), log)
    }

    @Test fun droppedSoundStaysDropped() {
        alarm.heard = false
        val t = tone({ alarm }, { ringtone })
        t.run(5)
        t.stop()
        t.run(5)
        assertEquals(listOf("play alarm", "stop alarm", "play ringtone", "stop ringtone", "play ringtone"), log)
    }

    @Test fun stopEndsBeep() {
        val t = tone()
        t.run(1)
        t.stop()
        assertFalse(t.beeping)
        assertEquals(listOf("play beep", "stop beep"), log)
    }

    @Test fun stopWhenNothingPlayingIsHarmless() {
        tone({ alarm }).stop()
        assertEquals(listOf<String>(), log)
    }

    // A fresh sound is loaded each time, so a sound object isn't reused after stop.
    @Test fun eachStartLoadsSoundAgain() {
        var loads = 0
        val t = tone({ loads++; Fake("alarm", log) })
        t.run(1)
        t.stop()
        t.run(1)
        assertEquals(2, loads)
    }

    /** Which sound plays, for the log's SOUND line. */
    @Test fun playingSaysWhichSound() {
        val t = tone({ null }, { ringtone })
        assertEquals(Tone.NONE, t.playing)
        t.run(1)
        assertEquals(1, t.playing)
        t.stop()
        assertEquals(Tone.NONE, t.playing)
        val none = tone({ null })
        none.run(1)
        assertEquals(Tone.BEEP, none.playing)
    }
}
