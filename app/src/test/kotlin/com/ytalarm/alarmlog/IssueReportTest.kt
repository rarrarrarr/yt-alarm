package com.ytalarm.alarmlog

import java.net.URI
import java.net.URLDecoder
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The "Report an issue" link (IssueReport). */
class IssueReportTest {
    private val zone = ZoneId.of("America/Chicago")
    private val device = IssueReport.Device("13", 33, "OnePlus", "IN2015")
    private val start = LocalDateTime.of(2026, 12, 8, 6, 45).atZone(zone).toInstant().toEpochMilli()

    private fun entry(minute: Int, ring: String, kind: LogKind = LogKind.FIRED) =
        LogEntry(start + minute * 60_000L, kind, ring, mapOf("alarm" to "daily"))

    /** The link's title and body, decoded. */
    private fun parts(url: String): Map<String, String> {
        assertTrue(url, url.startsWith(IssueReport.NEW_ISSUE + "?"))
        return URI(url).rawQuery.split("&").associate {
            val (k, v) = it.split("=", limit = 2)
            k to URLDecoder.decode(v, "UTF-8")
        }
    }

    @Test fun bodyHasTheAppPhoneAndLines() {
        val url = IssueReport.url(listOf(entry(0, "aaaaaaaa11")), null, zone, "1.0.91-abc", device)
        val p = parts(url)
        assertEquals("Alarm problem", p["title"])
        val body = p["body"]!!
        assertTrue(body, body.contains("App: 1.0.91-abc\nAndroid: 13 (API 33)\nPhone: OnePlus IN2015\n"))
        assertTrue(body, body.contains("Tue 8 Dec 2026\n06:45:00  Alarm went off  [aaaaaaaa]\n"))
        assertFalse(body, body.contains("left out"))
        // Spaces as %20: some browsers keep a + in the text.
        assertFalse(url, url.contains("+"))
    }

    @Test fun aChosenRingTakesOnlyItsLines() {
        val entries = listOf(entry(0, "aaaaaaaa11"), entry(1, "bbbbbbbb22"), entry(2, "aaaaaaaa11", LogKind.STOPPED))
        val p = parts(IssueReport.url(entries, "aaaaaaaa", zone, "1", device))
        assertEquals("Alarm problem: ring aaaaaaaa", p["title"])
        assertEquals(2, Regex("""\[aaaaaaaa]""").findAll(p["body"]!!).count())
        assertFalse(p["body"]!!.contains("bbbbbbbb"))
    }

    /** A full log doesn't fit in a link: the newest lines do, and the body says how many were left out. */
    @Test fun aFullLogIsCutToFit() {
        val entries = (0 until AlarmLog.KEEP).map { entry(it, "r%08d".format(it)) }
        val url = IssueReport.url(entries, null, zone, "1.0.91-abc", device)
        assertTrue("${url.length}", url.length <= IssueReport.MAX_URL)
        val body = parts(url)["body"]!!
        val shown = Regex("""\[r\d+""").findAll(body).count()
        assertTrue("$shown lines", shown > 20)
        assertTrue(body, body.contains(", ${AlarmLog.KEEP - shown} older lines left out to fit:"))
        // The newest is in it: 499 minutes after 06:45.
        assertTrue(body, body.contains("15:04:00  Alarm went off"))
    }

    @Test fun emptyLogStillMakesALink() {
        val body = parts(IssueReport.url(emptyList(), null, zone, "1", device))["body"]!!
        assertTrue(body, body.endsWith("```\n```\n"))
    }
}
