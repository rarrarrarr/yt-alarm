package com.ytalarm.alarm

import android.app.Application
import android.media.RingtoneManager
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * The order the tone tries the phone's sounds in (RingtoneSounds): the one that plays when your alarm sound can't
 * be read, before the first unlock after a reboot, say. Never heard on a phone yet, so its order is pinned here.
 */
@RunWith(RobolectricTestRunner::class)
class RingtoneSoundsTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val sounds = RingtoneSounds(app)
    private val defaultAlarm = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)

    private fun set(type: Int, uri: String) = RingtoneManager.setActualDefaultRingtoneUri(app, type, Uri.parse(uri))

    @Test fun alarmThenDefaultAlarmThenRingtoneThenNotification() {
        set(RingtoneManager.TYPE_ALARM, "content://media/alarm/1")
        set(RingtoneManager.TYPE_RINGTONE, "content://media/ringtone/2")
        set(RingtoneManager.TYPE_NOTIFICATION, "content://media/notification/3")
        assertEquals(
            listOf("content://media/alarm/1", defaultAlarm.toString(), "content://media/ringtone/2", "content://media/notification/3"),
            sounds.uris().map { it.toString() },
        )
    }

    // A phone with no sounds chosen still has the default-alarm link, which Android resolves to a built-in sound.
    @Test fun nothingChosenLeavesTheDefaultAlarm() {
        assertEquals(listOf(defaultAlarm), sounds.uris())
    }

    // Each sound is tried once: the same file as alarm and ringtone isn't tried again after it failed.
    @Test fun aSoundChosenTwiceIsTriedOnce() {
        set(RingtoneManager.TYPE_ALARM, "content://media/alarm/1")
        set(RingtoneManager.TYPE_RINGTONE, "content://media/alarm/1")
        assertEquals(listOf("content://media/alarm/1", defaultAlarm.toString()), sounds.uris().map { it.toString() })
    }

    @Test fun oneCandidatePerSound() {
        set(RingtoneManager.TYPE_ALARM, "content://media/alarm/1")
        assertEquals(sounds.uris().size, sounds.candidates().size)
    }

    /** The log names the sound that plays: the names must line up with the sounds. */
    @Test fun namesLineUpWithTheSounds() {
        set(RingtoneManager.TYPE_ALARM, "content://media/alarm/1")
        set(RingtoneManager.TYPE_RINGTONE, "content://media/alarm/1")
        set(RingtoneManager.TYPE_NOTIFICATION, "content://media/notification/3")
        assertEquals(listOf("alarm sound", "default alarm", "notification sound"), sounds.names())
        assertEquals(sounds.uris().size, sounds.names().size)
    }
}
