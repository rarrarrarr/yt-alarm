package com.ytalarm.alarm

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import com.ytalarm.now

class NextRingTest {
    private val ny = ZoneId.of("America/New_York") // 2026: clocks go forward Mar 8 at 2:00, back Nov 1 at 2:00

    private fun millis(local: String, zone: ZoneId = ny) = LocalDateTime.parse(local).atZone(zone).toInstant().toEpochMilli()

    /** The ring time as wall-clock time in [zone], with the UTC offset so a clock change shows. */
    private fun ring(hour: Int, minute: Int, now: Long, zone: ZoneId = ny): String =
        ZonedDateTime.ofInstant(Instant.ofEpochMilli(AlarmRules.nextRing(hour, minute, now, zone)), zone).toOffsetDateTime().toString()

    @Test fun laterToday() = assertEquals("2026-06-10T07:00-04:00", ring(7, 0, millis("2026-06-10T06:00")))

    @Test fun alreadyPassedToday() = assertEquals("2026-06-11T07:00-04:00", ring(7, 0, millis("2026-06-10T08:00")))

    @Test fun exactlyNowIsTomorrow() = assertEquals("2026-06-11T07:00-04:00", ring(7, 0, millis("2026-06-10T07:00")))

    // Rescheduling right after a ring that fired a moment early must not ring again today.
    @Test fun withinOneSecondIsTomorrow() =
        assertEquals("2026-06-11T07:00-04:00", ring(7, 0, millis("2026-06-10T07:00") - 500))

    @Test fun justOverOneSecondIsToday() =
        assertEquals("2026-06-10T07:00-04:00", ring(7, 0, millis("2026-06-10T07:00") - 1500))

    @Test fun midnight() = assertEquals("2026-06-11T00:00-04:00", ring(0, 0, millis("2026-06-10T23:59")))

    @Test fun endOfYear() = assertEquals("2027-01-01T07:00-05:00", ring(7, 0, millis("2026-12-31T08:00")))

    @Test fun leapDay() = assertEquals("2028-02-29T07:00-05:00", ring(7, 0, millis("2028-02-28T08:00")))

    // --- clocks going forward (Mar 8, 2:00 → 3:00) ---

    @Test fun usualTimeAcrossSpringForward() = assertEquals("2026-03-08T07:00-04:00", ring(7, 0, millis("2026-03-07T08:00")))

    @Test fun skippedTimeRingsAfterTheGap() = assertEquals("2026-03-08T03:30-04:00", ring(2, 30, millis("2026-03-08T01:00")))

    // The bug the old Calendar code had: it moved today's skipped 2:30 to 3:30, then added a day to that.
    @Test fun dayAfterSkippedTimeIsBackToNormal() =
        assertEquals("2026-03-09T02:30-04:00", ring(2, 30, millis("2026-03-08T04:00")))

    // --- clocks going back (Nov 1, 2:00 → 1:00) ---

    @Test fun usualTimeAcrossFallBack() = assertEquals("2026-11-01T07:00-05:00", ring(7, 0, millis("2026-10-31T08:00")))

    @Test fun repeatedTimeRingsTheFirstTime() = assertEquals("2026-11-01T01:30-04:00", ring(1, 30, millis("2026-11-01T00:30")))

    // After ringing at the first 1:30, the reschedule must skip the second 1:30 an hour later.
    @Test fun repeatedTimeRingsOnlyOnce() {
        val firstRing = ZonedDateTime.of(2026, 11, 1, 1, 30, 0, 0, ny).withEarlierOffsetAtOverlap().toInstant().toEpochMilli()
        assertEquals("2026-11-02T01:30-05:00", ring(1, 30, firstRing + 2000))
    }

    // --- time zones ---

    @Test fun usesTheGivenZone() {
        val now = millis("2026-06-10T05:00", ZoneOffset.UTC) // 1:00 in New York, 14:00 in Tokyo
        assertEquals("2026-06-10T07:00-04:00", ring(7, 0, now, ny))
        assertEquals("2026-06-11T07:00+09:00", ring(7, 0, now, ZoneId.of("Asia/Tokyo")))
    }
}
