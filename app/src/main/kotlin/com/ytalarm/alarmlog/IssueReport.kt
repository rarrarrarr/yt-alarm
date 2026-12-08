package com.ytalarm.alarmlog

import java.net.URLEncoder
import java.time.ZoneId

/**
 * "Report an issue": a link to GitHub's new-issue page with the title and body filled in, for the log screen to
 * open in the browser. The app sends nothing: you read the issue on GitHub, change it as you like, and submit it
 * yourself, signed in to your own account. The repository is public, so what's submitted is too: the body holds
 * the app and Android versions, the phone's model and the log's lines (times, video IDs), nothing else.
 *
 * A link carries only a few kilobytes, so the body takes as many of the newest lines as fit in [MAX_URL]; with
 * a ring chosen, that ring's lines instead. Free of Android calls (the device is passed in), so plain unit tests
 * check it (IssueReportTest).
 */
object IssueReport {
    const val NEW_ISSUE = "https://github.com/rarrarrarr/yt-alarm/issues/new"

    /** Under the 8 KB GitHub accepts, with room to spare: past it the page fails to open. */
    const val MAX_URL = 7_000

    /** The phone, for the report: its Android version and model. */
    data class Device(val android: String, val sdk: Int, val maker: String, val model: String)

    /**
     * The new-issue link for [entries] (oldest first, as AlarmLog.recent gives them). [ring]: the start of a ring
     * ID (LogText.Line.ring) to report only that alarm's lines; null for the newest lines.
     */
    fun url(entries: List<LogEntry>, ring: String?, zone: ZoneId, version: String, device: Device): String {
        val chosen = if (ring == null) entries else entries.filter { it.ring?.startsWith(ring) == true }
        val title = if (ring == null) "Alarm problem" else "Alarm problem: ring $ring"
        // The newest lines that fit: fewer each time until the link is short enough.
        var count = chosen.size
        while (true) {
            val shown = chosen.takeLast(count)
            val link = link(title, body(shown, chosen.size - count, zone, version, device))
            if (link.length <= MAX_URL || count == 0) return link
            count = if (count > 40) count * 9 / 10 else count - 1
        }
    }

    fun body(entries: List<LogEntry>, leftOut: Int, zone: ZoneId, version: String, device: Device): String = buildString {
        append("What happened, and what did you expect?\n\n\n\n")
        append("---\n")
        append("App: $version\n")
        append("Android: ${device.android} (API ${device.sdk})\n")
        append("Phone: ${device.maker} ${device.model}\n\n")
        append("Recent alarms, newest first (times in ${zone.id})")
        if (leftOut > 0) append(", $leftOut older lines left out to fit")
        append(":\n```\n")
        for (day in LogText.days(entries, zone)) {
            append(day.title).append("\n")
            for (l in day.lines) {
                append(l.time).append("  ").append(l.text)
                if (l.ring != null) append("  [").append(l.ring).append("]")
                append("\n")
            }
        }
        append("```\n")
    }

    private fun link(title: String, body: String) = "$NEW_ISSUE?title=${encode(title)}&body=${encode(body)}"

    private fun encode(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}
