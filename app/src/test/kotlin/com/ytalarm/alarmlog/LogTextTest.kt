package com.ytalarm.alarmlog

import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

/** The log in plain words (LogText), in a fixed time zone. */
class LogTextTest {
    private val zone = ZoneId.of("America/Chicago")

    /** Epoch millis of a local time on 8 Dec 2026, in [zone]. */
    private fun at(hour: Int, minute: Int, second: Int = 0, day: Int = 8) =
        LocalDateTime.of(2026, 12, day, hour, minute, second).atZone(zone).toInstant().toEpochMilli()

    private fun say(kind: LogKind, vararg detail: Pair<String, Any>) = LogText.words(LogEntry(at(6, 45), kind, "r", detail.toMap()), zone)

    @Test fun setAndFired() {
        assertEquals("Alarm set for Tue 06:45", say(LogKind.SET, "alarm" to "daily", "for" to at(6, 45)))
        assertEquals("Snoozed until Tue 06:53", say(LogKind.SET, "alarm" to "snooze", "for" to at(6, 53)))
        assertEquals("Test alarm set for 06:45:10", say(LogKind.SET, "alarm" to "test", "for" to at(6, 45, 10)))
        assertEquals("Alarm went off", say(LogKind.FIRED, "alarm" to "daily", "lateMs" to 39L))
        assertEquals("Snooze went off, 1 min 5 s late", say(LogKind.FIRED, "alarm" to "snooze", "lateMs" to 65_000L))
        assertEquals("An alarm went off", say(LogKind.FIRED, "alarm" to "unknown"))
    }

    @Test fun lateResumedDropped() {
        assertEquals("Alarm missed during a restart: ringing now, 10 min late", say(LogKind.LATE, "alarm" to "daily", "lateMs" to 600_000L))
        assertEquals("Ring cut off by the app ending: ringing again, it began 5 min ago", say(LogKind.RESUMED, "sinceMs" to 300_000L))
        assertEquals("Snooze missed during a restart: not rung, 1 h late", say(LogKind.DROPPED, "alarm" to "snooze", "lateMs" to 3_600_000L))
        assertEquals("Ring cut off by the app ending: not rung again, it began 2 h 10 min ago", say(LogKind.DROPPED, "alarm" to "ring", "sinceMs" to 7_800_000L))
    }

    @Test fun theRing() {
        assertEquals("Rang: saved video 2N0ShfOOEq4", say(LogKind.RANG, "video" to "2N0ShfOOEq4", "source" to "saved"))
        assertEquals("Rang: the tone (phone locked since a restart)", say(LogKind.RANG, "video" to "x", "source" to "tone"))
        assertEquals("Tone on: stalled", say(LogKind.TONE, "on" to true, "why" to "stalled"))
        assertEquals("Tone off: the video is playing", say(LogKind.TONE, "on" to false))
        assertEquals(
            "Tone on: stalled (player buffering, at 57.0 s, buffered to 57.0 s, no picture after 20 s, " +
                "video decoder OMX.qcom.video.decoder.avc in 152 ms)",
            say(
                LogKind.TONE, "on" to true, "why" to "stalled", "player" to "buffering", "playWhenReady" to true,
                "atS" to 57.0, "bufferedS" to 57.0, "madeMs" to 20_400L, "videoDecoder" to "OMX.qcom.video.decoder.avc in 152 ms",
            ),
        )
        assertEquals(
            "Tone on: video failed (player idle, paused, held back by Android (reason 1), at 3.5 s, buffered to 9.0 s, " +
                "first picture after 210 ms, video decoder v in 9 ms, audio decoder a in 4 ms, error ERROR_CODE_DECODING_FAILED: boom)",
            say(
                LogKind.TONE, "on" to true, "why" to "video failed", "player" to "idle", "playWhenReady" to false,
                "suppressed" to 1L, "atS" to 3.5, "bufferedS" to 9.0, "madeMs" to 3_000L, "firstFrameMs" to 210L,
                "videoDecoder" to "v in 9 ms", "audioDecoder" to "a in 4 ms", "error" to "ERROR_CODE_DECODING_FAILED: boom",
            ),
        )
        assertEquals("Tone sound: beep", say(LogKind.SOUND, "sound" to "beep"))
        assertEquals("Android refused to start the alarm: rang with a banner instead", say(LogKind.BANNER))
    }

    @Test fun volumes() {
        assertEquals(
            "Volume raised: media 3 → 24, alarm 3 → 13",
            say(LogKind.VOLUME, "action" to "raise", "mediaFrom" to 3L, "mediaTo" to 24L, "alarmFrom" to 3L, "alarmTo" to 13L),
        )
        // Put back: from the raised level to the one before.
        assertEquals(
            "Volume put back: media 24 → 3; the phone refused: media",
            say(LogKind.VOLUME, "action" to "put back", "mediaFrom" to 3L, "mediaTo" to 24L, "refused" to "media"),
        )
    }

    @Test fun touchingThePairedPhone() {
        assertEquals("Stopped by touching the paired phone after 1 min", say(LogKind.STOPPED, "how" to "tap", "rangMs" to 60_000L))
        assertEquals("Snoozed by touching the paired phone after 1 min", say(LogKind.STOPPED, "how" to "tap snooze", "rangMs" to 60_000L))
        assertEquals(
            "Phones touched: stop both (as card, 84 ms) (their ring 01234567)",
            say(LogKind.TAP, "role" to "card", "ms" to 84L, "result" to "tapped", "action" to "stop", "theirRing" to "0123456789"),
        )
        assertEquals(
            "Phones touched: snooze both, answered again (as reader, 40 ms)",
            say(LogKind.TAP, "role" to "reader", "ms" to 40L, "result" to "tapped", "action" to "snooze", "repeat" to true),
        )
        assertEquals("Phones touched: lost touch at hello (as reader, 190 ms)", say(LogKind.TAP, "role" to "reader", "ms" to 190L, "result" to "link lost", "step" to "hello"))
        assertEquals(
            "Phones touched: this one was set to send, the other to send (as card, 30 ms)",
            say(LogKind.TAP, "role" to "card", "ms" to 30L, "result" to "mismatch", "ours" to "send", "theirs" to "send"),
        )
        assertEquals("Phones paired: got the other's alarm (as reader, 120 ms)", say(LogKind.TAP, "role" to "reader", "ms" to 120L, "result" to "paired", "got" to true))
    }

    @Test fun stopped() {
        assertEquals("Stopped with STOP after 17 s", say(LogKind.STOPPED, "how" to "stop", "rangMs" to 17_045L))
        assertEquals("Snoozed after 2 min", say(LogKind.STOPPED, "how" to "snooze", "rangMs" to 120_000L))
        assertEquals("Stopped with STOP after 3 min, 6 steps walked", say(LogKind.STOPPED, "how" to "stop", "rangMs" to 180_000L, "steps" to 6L))
        assertEquals(
            "Stopped with STOP after 10 min, unlocked without walking",
            say(LogKind.STOPPED, "how" to "stop", "rangMs" to 600_000L, "steps" to 0L, "escaped" to true),
        )
    }

    @Test fun warnings() {
        assertEquals(
            "Couldn't open the ring screen (SecurityException: not allowed) at com.ytalarm.alarm.AlarmService.ready(AlarmService.kt:211)",
            say(
                LogKind.WARN, "what" to "ring screen", "exception" to "java.lang.SecurityException", "message" to "not allowed",
                "where" to "com.ytalarm.alarm.AlarmService.ready(AlarmService.kt:211)",
            ),
        )
        assertEquals(
            "Couldn't play the saved video: streaming it instead (IllegalStateException)",
            say(LogKind.WARN, "what" to "saved player", "exception" to "java.lang.IllegalStateException"),
        )
        assertEquals(
            "Debug check (StrictMode) (DiskReadViolation) at com.ytalarm.videos.VideoLibrary.read(VideoLibrary.kt:146), " +
                "from com.ytalarm.videos.VideoLibrary.all(VideoLibrary.kt:70) ← com.ytalarm.alarm.AlarmService.ready(AlarmService.kt:178)",
            say(
                LogKind.WARN, "what" to "strict mode", "exception" to "android.os.strictmode.DiskReadViolation",
                "where" to "com.ytalarm.videos.VideoLibrary.read(VideoLibrary.kt:146)",
                "via" to "com.ytalarm.videos.VideoLibrary.all(VideoLibrary.kt:70) ← com.ytalarm.alarm.AlarmService.ready(AlarmService.kt:178)",
            ),
        )
        // A name from a newer app still says what failed.
        assertEquals("Problem: cloud sync (IOException: offline)", say(LogKind.WARN, "what" to "cloud sync", "exception" to "java.io.IOException", "message" to "offline"))
        assertEquals("WARN ", say(LogKind.WARN))
    }

    @Test fun bootAndYtDlp() {
        assertEquals("Phone restarted (still locked)", say(LogKind.BOOT, "broadcast" to "locked boot"))
        assertEquals("App updated to 1.0.90-abc", say(LogKind.BOOT, "broadcast" to "update", "version" to "1.0.90-abc"))
        assertEquals(
            "yt-dlp updated to 2026.12.01 from 2026.11.12 (weekly check)",
            say(LogKind.YTDLP, "by" to "weekly", "result" to "installed", "version" to "2026.12.01", "before" to "2026.11.12"),
        )
        assertEquals("yt-dlp weekly check: not due, last checked 2 days ago", say(LogKind.YTDLP, "result" to "skipped", "checkedDaysAgo" to 2L))
        assertEquals("yt-dlp check failed (for a download): offline", say(LogKind.YTDLP, "by" to "download", "result" to "problem", "problem" to "offline"))
    }

    /** A line this version can't put in words still shows what it holds. */
    @Test fun crashesAndExits() {
        assertEquals(
            "The app crashed: IllegalStateException: boom (at com.ytalarm.alarm.Ringing.stop(Ringing.kt:12))",
            say(LogKind.CRASH, "exception" to "java.lang.IllegalStateException", "message" to "boom", "where" to "com.ytalarm.alarm.Ringing.stop(Ringing.kt:12)"),
        )
        assertEquals("The app crashed: NullPointerException", say(LogKind.CRASH, "exception" to "java.lang.NullPointerException"))
        assertEquals(
            "The app was ended at 03:12:00: low memory, while ringing or downloading",
            say(LogKind.EXIT, "reason" to "low memory", "importance" to "foreground service", "exitAt" to at(3, 12)),
        )
        assertEquals(
            "The app was ended at 03:12:00: it froze (not responding), while in front (Input dispatching timed out)",
            say(LogKind.EXIT, "reason" to "anr", "importance" to "foreground", "exitAt" to at(3, 12), "description" to "Input dispatching timed out"),
        )
        assertEquals(
            "The app was ended at 03:12:00: force stopped or swiped away",
            say(LogKind.EXIT, "reason" to "user requested", "importance" to "cached", "exitAt" to at(3, 12)),
        )
        assertEquals(
            "The app was ended at 03:12:00 by Android's backup, while in front",
            say(LogKind.EXIT, "reason" to "signaled", "importance" to "foreground", "exitAt" to at(3, 12), "by" to "backup"),
        )
    }

    @Test fun unknownDetailFallsBack() = assertEquals("YTDLP result=new thing", say(LogKind.YTDLP, "result" to "new thing"))

    @Test fun daysNewestFirst() {
        val entries = listOf(
            LogEntry(at(23, 59, day = 7), LogKind.BOOT, null, mapOf("broadcast" to "boot")),
            LogEntry(at(6, 45), LogKind.FIRED, "0123456789abcdef", mapOf("alarm" to "daily")),
            LogEntry(at(6, 46), LogKind.STOPPED, "0123456789abcdef", mapOf("how" to "stop", "rangMs" to 60_000L)),
        )
        val days = LogText.days(entries, zone)
        assertEquals(listOf("Tue 8 Dec 2026", "Mon 7 Dec 2026"), days.map { it.title })
        assertEquals(
            listOf(LogText.Line("06:46:00", "Stopped with STOP after 1 min", "01234567"), LogText.Line("06:45:00", "Alarm went off", "01234567")),
            days[0].lines,
        )
        assertEquals(
            """
            |YT Alarm 1.0.90: recent alarms (times in America/Chicago)
            |
            |Tue 8 Dec 2026
            |06:46:00  Stopped with STOP after 1 min  [01234567]
            |06:45:00  Alarm went off  [01234567]
            |
            |Mon 7 Dec 2026
            |23:59:00  Phone restarted
            |""".trimMargin(),
            LogText.copy(entries, zone, "1.0.90"),
        )
    }

    @Test fun durations() {
        assertEquals("0 s", LogText.duration(999))
        assertEquals("59 s", LogText.duration(59_999))
        assertEquals("1 min", LogText.duration(60_000))
        assertEquals("1 h", LogText.duration(3_600_000))
        assertEquals("1 h 1 min", LogText.duration(3_660_000))
    }
}
