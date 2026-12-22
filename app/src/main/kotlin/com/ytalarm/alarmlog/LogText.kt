package com.ytalarm.alarmlog

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The log in plain words, for the "Recent alarms" screen and its Copy. Free of Android calls, so plain unit
 * tests check the words (LogTextTest). A line it doesn't know how to say (a field missing, a newer app's)
 * still shows, as its kind and fields.
 */
object LogText {
    private val TIME = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.US)
    private val DAY = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.US)
    private val DUE = DateTimeFormatter.ofPattern("EEE HH:mm", Locale.US)

    /** One day's lines, newest first. */
    data class Day(val date: LocalDate, val title: String, val lines: List<Line>)

    /** A line as shown: its local time, its words, and the first characters of its ring ID (null for none). */
    data class Line(val time: String, val text: String, val ring: String?)

    /** The [entries] (oldest first, as AlarmLog.recent gives them) grouped by day, newest day and line first. */
    fun days(entries: List<LogEntry>, zone: ZoneId): List<Day> =
        entries.asReversed()
            .groupBy { Instant.ofEpochMilli(it.at).atZone(zone).toLocalDate() }
            .map { (date, day) -> Day(date, DAY.format(date), day.map { line(it, zone) }) }

    fun line(e: LogEntry, zone: ZoneId) = Line(
        TIME.format(Instant.ofEpochMilli(e.at).atZone(zone)),
        words(e, zone),
        e.ring?.take(RING_CHARS),
    )

    /**
     * The whole log as text, for Copy: a heading with the app's [version], then each day and its lines, newest
     * first, each line with its ring ID's start in brackets so one alarm's lines can be picked out.
     */
    fun copy(entries: List<LogEntry>, zone: ZoneId, version: String): String = buildString {
        append("YT Alarm $version: recent alarms (times in ${zone.id})\n")
        for (day in days(entries, zone)) {
            append("\n").append(day.title).append("\n")
            for (l in day.lines) {
                append(l.time).append("  ").append(l.text)
                if (l.ring != null) append("  [").append(l.ring).append("]")
                append("\n")
            }
        }
    }

    /** The entry in words. */
    fun words(e: LogEntry, zone: ZoneId): String {
        val d = e.detail
        fun s(key: String) = d[key] as? String
        fun n(key: String) = (d[key] as? Number)?.toLong()
        val alarm = s("alarm")
        return when (e.kind) {
            LogKind.SET -> when (alarm) {
                "test" -> "Test alarm set" + n("for")?.let { " for ${TIME.format(Instant.ofEpochMilli(it).atZone(zone))}" }.orEmpty()
                "snooze" -> "Snoozed until" + n("for")?.let { " ${DUE.format(Instant.ofEpochMilli(it).atZone(zone))}" }.orEmpty()
                else -> "Alarm set for" + n("for")?.let { " ${DUE.format(Instant.ofEpochMilli(it).atZone(zone))}" }.orEmpty()
            }
            LogKind.FIRED -> "${alarmName(alarm)} went off" + (n("lateMs")?.let(::late) ?: "")
            LogKind.LATE -> "${alarmName(alarm)} missed during a restart: ringing now" + (n("lateMs")?.let(::late) ?: "")
            LogKind.RESUMED -> "Ring cut off by the app ending: ringing again" + (n("sinceMs")?.let { ", it began ${duration(it)} ago" } ?: "")
            LogKind.DROPPED -> when (alarm) {
                "ring" -> "Ring cut off by the app ending: not rung again" + (n("sinceMs")?.let { ", it began ${duration(it)} ago" } ?: "")
                else -> "${alarmName(alarm)} missed during a restart: not rung" + (n("lateMs")?.let { ", ${duration(it)} late" } ?: "")
            }
            LogKind.BANNER -> "Android refused to start the alarm: rang with a banner instead"
            LogKind.RANG -> "Rang: " + when (s("source")) {
                "saved" -> "saved video ${s("video")}"
                "stream" -> "streamed video ${s("video")}"
                "tone" -> "the tone (phone locked since a restart)"
                else -> "video ${s("video")}"
            }
            LogKind.TONE -> if (d["on"] == true) "Tone on: ${s("why") ?: "?"}" + player(d) else "Tone off: the video is playing"
            LogKind.SOUND -> "Tone sound: ${s("sound")}"
            LogKind.VOLUME -> volume(d)
            LogKind.STOPPED -> stopped(d)
            LogKind.BOOT -> when (s("broadcast")) {
                "locked boot" -> "Phone restarted (still locked)"
                "boot" -> "Phone restarted"
                "update" -> "App updated" + (s("version")?.let { " to $it" } ?: "")
                "time zone" -> "Time zone changed"
                "time" -> "Clock changed"
                else -> "Restart: ${s("broadcast")}"
            }
            LogKind.YTDLP -> ytDlp(d)
            LogKind.CRASH -> "The app crashed: " + listOfNotNull(
                s("exception")?.substringAfterLast('.'), s("message"),
            ).joinToString(": ") + (s("where")?.let { " (at $it)" } ?: "")
            LogKind.EXIT -> exit(d, zone)
            LogKind.WARN -> warn(d)
            LogKind.TAP -> tap(d)
        }.ifEmpty { fallback(e) }
    }

    private fun alarmName(alarm: String?) = when (alarm) {
        "daily" -> "Alarm"
        "snooze" -> "Snooze"
        "test" -> "Test alarm"
        "ring" -> "Cut-off ring"
        else -> "An alarm"
    }

    /** ", 3 min late", or nothing when it's on time (under a second late). */
    private fun late(ms: Long) = if (ms < 1000) "" else ", ${duration(ms)} late"

    /** "45 s", "3 min", "1 min 5 s", "2 h 10 min". */
    fun duration(ms: Long): String {
        val s = ms / 1000
        return when {
            s < 60 -> "$s s"
            s < 3600 -> if (s % 60 == 0L) "${s / 60} min" else "${s / 60} min ${s % 60} s"
            else -> if (s / 60 % 60 == 0L) "${s / 3600} h" else "${s / 3600} h ${s / 60 % 60} min"
        }
    }

    /**
     * The saved video's player as the tone came on (VideoPlayer.logDetail): " (player buffering, wants to play, at
     * 0.0 s, buffered 4.1 s, no picture after 20 s, video decoder X in 150 ms, ...)", or nothing without one.
     */
    private fun player(d: Map<String, Any>): String {
        val state = d["player"] ?: return ""
        val parts = mutableListOf("player $state")
        if (d["playWhenReady"] == false) parts += "paused"
        d["suppressed"]?.let { parts += "held back by Android (reason $it)" }
        d["atS"]?.let { parts += "at $it s" }
        d["bufferedS"]?.let { parts += "buffered to $it s" }
        val made = (d["madeMs"] as? Number)?.toLong()
        val frame = (d["firstFrameMs"] as? Number)?.toLong()
        parts += when {
            frame != null -> "first picture after $frame ms"
            made != null -> "no picture after ${duration(made)}"
            else -> "no picture"
        }
        d["videoDecoder"]?.let { parts += "video decoder $it" } ?: run { parts += "no video decoder" }
        d["audioDecoder"]?.let { parts += "audio decoder $it" }
        d["error"]?.let { parts += "error $it" }
        return " (" + parts.joinToString(", ") + ")"
    }

    private fun volume(d: Map<String, Any>): String {
        val what = when (d["action"]) {
            "raise" -> "Volume raised"
            "raise again" -> "Volume raised again (the phone refused it at first)"
            "put back" -> "Volume put back"
            "put back later" -> "Volume put back after a ring cut off"
            else -> "Volume ${d["action"]}"
        }
        val back = d["action"].toString().startsWith("put back")
        val streams = listOf("media", "alarm").mapNotNull { name ->
            val from = d["${name}From"] ?: return@mapNotNull null
            val to = d["${name}To"]
            if (back) "$name $to → $from" else "$name $from → $to"
        }
        val refused = (d["refused"] as? String)?.let { "; the phone refused: $it" }.orEmpty()
        return what + (if (streams.isEmpty()) "" else ": " + streams.joinToString(", ")) + refused
    }

    private fun stopped(d: Map<String, Any>): String {
        val how = when (d["how"]) {
            "stop" -> "Stopped with STOP"
            "snooze" -> "Snoozed"
            "notification" -> "Stopped from the notification"
            "service ended" -> "Stopped: the alarm's service ended"
            "tap" -> "Stopped by touching the paired phone"
            "tap snooze" -> "Snoozed by touching the paired phone"
            else -> "Stopped (${d["how"]})"
        }
        val rang = (d["rangMs"] as? Number)?.let { " after ${duration(it.toLong())}" }.orEmpty()
        val walked = when {
            d["escaped"] == true -> ", unlocked without walking"
            d["steps"] != null -> ", ${d["steps"]} steps walked"
            else -> ""
        }
        return how + rang + walked
    }

    /**
     * A touch with another phone (pair.AlarmTapLogger): how it ended, then which side this phone was and how long it
     * took, and the other phone's ring, so its log's lines can be found.
     */
    private fun tap(d: Map<String, Any>): String {
        val result = when (d["result"]) {
            "tapped" -> (if (d["action"] == "snooze") "Phones touched: snooze both" else "Phones touched: stop both") +
                (if (d["repeat"] == true) ", answered again" else "")
            "paired" -> if (d["got"] == true) "Phones paired: got the other's alarm" else "Phones paired: sent this alarm"
            "not ready" -> "Phones touched: the other wasn't ready"
            "not our app" -> "Touched something that isn't YT Alarm"
            "mismatch" -> "Phones touched: this one was set to ${d["ours"]}, the other to ${d["theirs"]}"
            "other version" -> "Phones touched: the other has another version (${d["theirs"]})"
            "not paired" -> "Phones touched: the other is paired with another phone"
            "bad proof" -> "Phones touched: a proof didn't check out"
            "link lost" -> "Phones touched: lost touch at ${d["step"]}"
            "malformed" -> "Phones touched: a message didn't make sense"
            else -> return ""
        }
        val how = listOfNotNull(
            (d["role"] as? String)?.let { "as $it" },
            (d["ms"] as? Number)?.let { "${it.toLong()} ms" },
        ).joinToString(", ")
        val theirs = (d["theirRing"] as? String)?.let { " (their ring ${it.take(RING_CHARS)})" }.orEmpty()
        return result + (if (how.isEmpty()) "" else " ($how)") + theirs
    }

    private fun ytDlp(d: Map<String, Any>): String {
        val by = when (d["by"]) {
            "weekly" -> " (weekly check)"
            "download" -> " (for a download)"
            else -> ""
        }
        return when (d["result"]) {
            "installed" -> "yt-dlp updated to ${d["version"]}" + (d["before"]?.let { " from $it" } ?: "") + by
            "up to date" -> "yt-dlp ${d["version"]} is up to date$by"
            "problem" -> "yt-dlp check failed$by: ${d["problem"]}"
            "skipped" -> "yt-dlp weekly check: not due, last checked ${d["checkedDaysAgo"]} days ago"
            "bundled" -> "yt-dlp ${d["version"]} from the app update replaced ${d["before"]}"
            else -> ""
        }
    }

    private fun exit(d: Map<String, Any>, zone: ZoneId): String {
        val why = when (val r = d["reason"]) {
            "crash" -> "it crashed"
            "native crash" -> "it crashed (in native code)"
            "anr" -> "it froze (not responding)"
            "low memory" -> "low memory"
            "user requested" -> "force stopped or swiped away"
            "user stopped" -> "stopped by the user"
            "permission change" -> "a permission was changed"
            "excessive resource usage" -> "it used too much battery or CPU"
            "initialization failure" -> "it failed to start"
            "signaled" -> "killed by the system"
            "dependency died" -> "something it depends on ended"
            "freezer" -> "frozen in the background"
            "other" -> "for another reason"
            else -> r.toString()
        }
        val doing = when (d["importance"]) {
            "foreground" -> ", while in front"
            "foreground service" -> ", while ringing or downloading"
            else -> ""
        }
        val at = (d["exitAt"] as? Number)?.let { " at ${TIME.format(Instant.ofEpochMilli(it.toLong()).atZone(zone))}" }.orEmpty()
        val desc = (d["description"] as? String)?.let { " ($it)" }.orEmpty()
        // "by": what did it, where the app knows more than Android's record (BackupMark).
        if (d["by"] == "backup") return "The app was ended$at by Android's backup$doing$desc"
        return "The app was ended$at: $why$doing$desc"
    }

    /** "Couldn't open the ring screen: SecurityException: not allowed" (AlarmLog.warn). */
    private fun warn(d: Map<String, Any>): String {
        val what = when (val w = d["what"]) {
            "notification" -> "Couldn't show the alarm's notification after Android restarted it"
            "saved player" -> "Couldn't play the saved video: streaming it instead"
            "ring screen" -> "Couldn't open the ring screen"
            "service from banner" -> "Couldn't start the alarm from the banner: the banner keeps ringing"
            "video list" -> "The saved video list couldn't be read: titles and videos not yet saved are lost"
            "download foreground" -> "Android wouldn't run a download in the foreground: it may be cut off"
            "strict mode" -> "Debug check (StrictMode)"
            null -> return ""
            else -> "Problem: $w"
        }
        val why = listOfNotNull((d["exception"] as? String)?.substringAfterLast('.'), d["message"] as? String)
        return what + (if (why.isEmpty()) "" else " (" + why.joinToString(": ") + ")") +
            ((d["where"] as? String)?.let { " at $it" } ?: "") +
            ((d["via"] as? String)?.let { ", from $it" } ?: "")
    }

    private fun fallback(e: LogEntry) = e.kind.name + " " + e.detail.entries.joinToString(", ") { "${it.key}=${it.value}" }

    private const val RING_CHARS = 8
}
