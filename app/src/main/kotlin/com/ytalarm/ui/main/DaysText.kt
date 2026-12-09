package com.ytalarm.ui.main

import java.time.DayOfWeek
import java.time.format.TextStyle
import java.time.temporal.WeekFields
import java.util.Locale
import com.ytalarm.alarm.AlarmRules

/** How the main screen names the ringing days. Plain text logic, no Android, so unit tests can check it. */
object DaysText {
    private val WEEKDAYS = setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)
    private val WEEKENDS = setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)

    /** The week in [locale]'s order: Sunday first in the US, Monday first in most of Europe. */
    fun order(locale: Locale): List<DayOfWeek> {
        val first = WeekFields.of(locale).firstDayOfWeek
        return (0L until 7L).map { first.plus(it) }
    }

    /** Under the day buttons: "Every day", "Weekdays", "Weekends", or the days by short name in week order. */
    fun summary(days: Set<DayOfWeek>, locale: Locale): String = when (days) {
        AlarmRules.EVERY_DAY -> "Every day"
        WEEKDAYS -> "Weekdays"
        WEEKENDS -> "Weekends"
        emptySet<DayOfWeek>() -> "No days picked"
        else -> order(locale).filter { it in days }.joinToString(", ") { it.getDisplayName(TextStyle.SHORT, locale) }
    }

    /** [summary] inside a sentence ("Alarm on: weekdays at 06:30"): the named sets in lower case, day names as they are. */
    fun inSentence(days: Set<DayOfWeek>, locale: Locale): String = when (days) {
        AlarmRules.EVERY_DAY, WEEKDAYS, WEEKENDS -> summary(days, locale).lowercase(locale)
        else -> summary(days, locale)
    }
}
