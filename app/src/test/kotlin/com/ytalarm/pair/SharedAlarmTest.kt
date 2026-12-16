package com.ytalarm.pair

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek

/** The alarm as "Send my alarm" encodes it. */
class SharedAlarmTest {
    private val weekdays = DayOfWeek.entries.take(5).toSet()
    private val alarm = SharedAlarm(
        enabled = true,
        hour = 6,
        minute = 30,
        days = weekdays,
        wakeVideo = SharedVideo("dQw4w9WgXcQ", 42),
        shuffle = true,
        shuffleList = listOf(SharedVideo("2N0ShfOOEq4", null), SharedVideo("jNQXAC9IVRw", 3 * 3600)),
        snoozeMinutes = 9,
        walkToStop = true,
        walkSteps = 12,
        walkEscape = false,
        walkToSnooze = true,
        walkToTap = true,
    )

    @Test fun roundTrips() {
        assertEquals(alarm, SharedAlarm.decode(alarm.encode()))
        val other = alarm.copy(enabled = false, shuffle = false, shuffleList = emptyList(), walkToStop = false, walkEscape = true, walkToTap = false, days = setOf(DayOfWeek.SUNDAY))
        assertEquals(other, SharedAlarm.decode(other.encode()))
    }

    @Test fun theLargestShuffleListFits() {
        val ids = (0 until SharedAlarm.MAX_SHUFFLE).map { "v%010d".format(it) }
        val big = alarm.copy(shuffleList = ids.map { SharedVideo(it, Int.MAX_VALUE) })
        val bytes = big.encode()
        assertTrue("${bytes.size} bytes", bytes.size <= TapProtocol.MAX_ALARM)
        assertEquals(big, SharedAlarm.decode(bytes))
    }

    @Test fun refusesWhatDoesNotParse() {
        val bytes = alarm.encode()
        assertNull(SharedAlarm.decode(bytes.copyOf(bytes.size - 1)))
        assertNull(SharedAlarm.decode(bytes + 0))
        assertNull(SharedAlarm.decode(ByteArray(0)))
    }

    @Test fun refusesValuesOutOfRange() {
        assertNull(SharedAlarm.decode(alarm.copy(hour = 24).encode()))
        assertNull(SharedAlarm.decode(alarm.copy(minute = 60).encode()))
        assertNull(SharedAlarm.decode(alarm.copy(days = emptySet()).encode()))
        assertNull(SharedAlarm.decode(alarm.copy(snoozeMinutes = 0).encode()))
        assertNull(SharedAlarm.decode(alarm.copy(wakeVideo = SharedVideo("not a video", null)).encode()))
        assertNull(SharedAlarm.decode(alarm.copy(shuffleList = listOf(SharedVideo("dQw4w9WgXcQ", 0))).encode()))
    }
}
