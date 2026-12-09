package com.ytalarm.ui.main

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.DayOfWeek
import java.time.DayOfWeek.FRIDAY
import java.time.DayOfWeek.MONDAY
import java.time.DayOfWeek.SATURDAY
import java.time.DayOfWeek.SUNDAY
import java.time.DayOfWeek.WEDNESDAY
import java.util.Locale
import com.ytalarm.alarm.AlarmRules

class DaysTextTest {
    private val us = Locale.US
    private val uk = Locale.UK
    private val weekdays = DayOfWeek.entries.toSet() - SATURDAY - SUNDAY

    @Test fun weekStartsWhereThePhonesDoes() {
        assertEquals(SUNDAY, DaysText.order(us).first())
        assertEquals(SATURDAY, DaysText.order(us).last())
        assertEquals(MONDAY, DaysText.order(uk).first())
        assertEquals(7, DaysText.order(uk).toSet().size)
    }

    @Test fun namedSets() {
        assertEquals("Every day", DaysText.summary(AlarmRules.EVERY_DAY, us))
        assertEquals("Weekdays", DaysText.summary(weekdays, us))
        assertEquals("Weekends", DaysText.summary(setOf(SATURDAY, SUNDAY), us))
        assertEquals("No days picked", DaysText.summary(emptySet(), us))
    }

    @Test fun otherDaysByShortNameInWeekOrder() {
        assertEquals("Sun, Mon, Wed", DaysText.summary(setOf(WEDNESDAY, MONDAY, SUNDAY), us))
        assertEquals("Mon, Wed, Sun", DaysText.summary(setOf(WEDNESDAY, MONDAY, SUNDAY), uk))
    }

    @Test fun inASentence() {
        assertEquals("every day", DaysText.inSentence(AlarmRules.EVERY_DAY, us))
        assertEquals("weekdays", DaysText.inSentence(weekdays, us))
        assertEquals("Mon, Fri", DaysText.inSentence(setOf(MONDAY, FRIDAY), us))
    }
}
