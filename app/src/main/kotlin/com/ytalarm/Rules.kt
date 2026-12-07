package com.ytalarm

import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.random.Random

/**
 * The app's decisions, kept free of Android calls so plain JVM unit tests can check them
 * (app/src/test). The Android code gathers the inputs and acts on the answers.
 */
object Rules {
    const val STALL_MS = 20_000L
    // How long the ring screen gets to appear before the tone plays.
    const val SCREEN_GRACE_MS = 3_000L
    const val PLAYING = 1 // YT.PlayerState.PLAYING
    // Walk to stop, with "Unlock without walking" on: after this long ringing STOP works anyway.
    const val WALK_ESCAPE_MS = 10 * 60_000L
    // A ring cut off by the app's process ending (an update, low memory, a reboot) starts again if it began
    // less than this long ago. Older, it was most likely ended on purpose (the phone switched off), and ringing
    // hours later would be the surprise.
    const val RESUME_MS = 60 * 60_000L

    /** Whether a ring that began at [since] (epoch millis; 0 for none) and was cut off rings again at [now]. */
    fun resumeRing(since: Long, now: Long) = since > 0 && now - since in 0 until RESUME_MS

    /**
     * When the daily alarm rings next, in epoch millis: today at hour:minute if that's still more than
     * a second away, otherwise tomorrow. Each day's time is worked out separately from its own date, so
     * a clock change on one day doesn't shift the next. A time skipped when clocks go forward rings
     * that much later (2:30 becomes 3:30); a time that happens twice when they go back rings the first time.
     */
    fun nextRing(hour: Int, minute: Int, nowMillis: Long, zone: ZoneId): Long {
        val time = LocalTime.of(hour, minute)
        val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
        val todayAt = ZonedDateTime.of(today, time, zone).toInstant().toEpochMilli()
        if (todayAt > nowMillis + 1000) return todayAt
        return ZonedDateTime.of(today.plusDays(1), time, zone).toInstant().toEpochMilli()
    }

    /** Accepts a full YouTube link, a youtu.be link or a bare 11-character id. */
    fun parseVideoId(input: String): String? {
        val s = input.trim()
        Regex("""^[\w-]{11}$""").find(s)?.let { return it.value }
        Regex("""(?:v=|youtu\.be/|/shorts/|/embed/|/live/)([\w-]{11})""").find(s)?.let { return it.groupValues[1] }
        return null
    }

    /**
     * Whether the alarm tone has to play because the video isn't doing the job; see AlarmService's
     * watchdog for the reasons. Times are SystemClock.elapsedRealtime() millis. [toneSince] is when the
     * tone started, or null if it's off: once on, it stays on until the video has moved since then,
     * so coming back to a paused video (after Home, say) doesn't leave a silent gap until the stall check.
     */
    fun toneNeeded(
        now: Long,
        startedAt: Long,
        lastProgressAt: Long,
        screenVisible: Boolean,
        videoFailed: Boolean,
        silenced: Boolean,
        toneSince: Long? = null,
    ): Boolean {
        val noScreen = !screenVisible && now - startedAt > SCREEN_GRACE_MS
        val stalled = now - lastProgressAt > STALL_MS
        val notBackYet = toneSince != null && lastProgressAt <= toneSince
        return noScreen || videoFailed || stalled || silenced || notBackYet
    }

    /** Counts as progress only when the player says it's playing and the position has actually moved. */
    fun isProgress(state: Int, time: Double, lastTime: Double) = state == PLAYING && time != lastTime

    /**
     * Steps still to walk before STOP works: 0 once [taken] reaches [needed], or, if [escape] is on,
     * after ringing [WALK_ESCAPE_MS].
     */
    fun stepsLeft(needed: Int, taken: Int, ringingMs: Long, escape: Boolean): Int =
        if (escape && ringingMs >= WALK_ESCAPE_MS) 0 else maxOf(0, needed - taken)

    /**
     * Which saved video to wake to, from [saved] (the ids that can play now). Null when none of them
     * should: the alarm then streams [selected] instead.
     * - Shuffle off: [selected], if it's saved.
     * - Shuffle on: any saved video not in [excluded], at random, but not [lastPlayed] again unless
     *   it's the only one. With every saved video excluded, [selected] if it's saved.
     */
    fun pickVideo(
        saved: List<String>,
        selected: String,
        shuffle: Boolean,
        excluded: Set<String>,
        lastPlayed: String?,
        random: Random,
    ): String? {
        val fallback = selected.takeIf { it in saved }
        if (!shuffle) return fallback
        val pool = shufflePool(saved, excluded)
        if (pool.isEmpty()) return fallback
        val fresh = pool.filter { it != lastPlayed }
        return (fresh.ifEmpty { pool }).random(random)
    }

    /** The saved videos shuffle picks from. */
    fun shufflePool(saved: List<String>, excluded: Set<String>) = saved.filter { it !in excluded }

    /**
     * Whether video [id] can be deleted from the list ([all]: every id in it, [saved]: those that can
     * play). The last one never can. With shuffle off the wake-up video ([selected]) can't be; with it
     * on, any can, as long as one saved video stays in the shuffle.
     */
    fun canDelete(
        id: String,
        all: List<String>,
        saved: List<String>,
        selected: String,
        shuffle: Boolean,
        excluded: Set<String>,
    ): Boolean {
        if (all.none { it != id }) return false
        if (!shuffle) return id != selected
        val pool = shufflePool(saved, excluded)
        return id !in pool || pool.size > 1
    }

    /** Whether video [id] can be unchecked in the shuffle: one saved video has to stay in it. */
    fun canLeaveShuffle(id: String, saved: List<String>, excluded: Set<String>) =
        shufflePool(saved, excluded).any { it != id }

    /**
     * A yt-dlp release name as numbers: `2026.12.06` (stable, sometimes with a fourth part for a fix) or
     * `2026.12.06.003813` (nightly). Null if it isn't one.
     */
    fun ytDlpVersion(name: String): List<Long>? {
        if (!Regex("""^\d{4}\.\d{1,2}\.\d{1,2}(\.\d+)?$""").matches(name)) return null
        return name.split('.').map { it.toLong() }
    }

    /**
     * Whether release [candidate] is newer than [installed]: by date, then the fourth part, where none
     * counts as older. So a nightly from the same day as a stable release is newer, and a stable release
     * replaces an installed nightly only when it's from a later day. Not newer if either isn't a version.
     */
    fun isNewerYtDlp(candidate: String, installed: String): Boolean {
        val a = ytDlpVersion(candidate) ?: return false
        val b = ytDlpVersion(installed) ?: return false
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { -1 }
            val y = b.getOrElse(i) { -1 }
            if (x != y) return x > y
        }
        return false
    }

    /** The SHA-256 a `SHA2-256SUMS` file lists for [file] (lines of `<hash>  <name>`), lower case, or null. */
    fun checksumOf(sums: String, file: String): String? = sums.lines().firstNotNullOfOrNull { line ->
        Regex("""^([0-9a-fA-F]{64}) [ *](.+)$""").find(line.trimEnd())
            ?.takeIf { it.groupValues[2] == file }?.groupValues?.get(1)?.lowercase()
    }

    /** A video's length as the player shows it: 3:42, or 1:02:03. */
    fun duration(seconds: Int): String {
        val h = seconds / 3600
        val m = seconds / 60 % 60
        val s = seconds % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    /** A size in whole megabytes (1 MB = 1,000,000 bytes, as Android's storage settings count): "48 MB", "1.2 GB". */
    fun size(bytes: Long): String = when {
        bytes >= 1_000_000_000 -> "%.1f GB".format(bytes / 1e9)
        else -> "${maxOf(1, Math.round(bytes / 1e6))} MB"
    }

    /** The volume to raise a stream to so it's at least 80% of max, or null if it already is. */
    fun raisedVolume(current: Int, max: Int): Int? {
        val target = (max * 4 + 4) / 5 // 80% rounded up: 6 of 7, 12 of 15
        return if (current < target) target else null
    }
}
