package com.ytalarm.alarm

import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * The alarm's decisions: when it rings, when the tone plays, the walk to stop and the volume.
 * Kept free of Android calls so plain JVM unit tests can check them (app/src/test). The Android
 * code gathers the inputs and acts on the answers.
 */
object AlarmRules {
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

    /** The volume to raise a stream to so it's at least 80% of max, or null if it already is. */
    fun raisedVolume(current: Int, max: Int): Int? {
        val target = (max * 4 + 4) / 5 // 80% rounded up: 6 of 7, 12 of 15
        return if (current < target) target else null
    }
}
