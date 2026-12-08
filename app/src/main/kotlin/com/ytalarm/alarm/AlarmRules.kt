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
    // How late the alarm may still ring. Two cases share it: a ring cut off by the app's process ending (an
    // update, low memory, a reboot) starts again, and an alarm or snooze that came due while Android had
    // forgotten it (during a reboot) rings late. Older, the phone was most likely off on purpose, and ringing
    // hours later would be the surprise.
    const val LATE_MS = 60 * 60_000L

    /**
     * Whether something that was due, or began ringing, at [since] (epoch millis; 0 for none) rings at [now]:
     * it's passed, but less than [LATE_MS] ago.
     */
    fun ringsLate(since: Long, now: Long) = since > 0 && now - since in 0 until LATE_MS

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
    ): Boolean = toneReason(now, startedAt, lastProgressAt, screenVisible, videoFailed, "silenced".takeIf { silenced }, toneSince) != null

    /**
     * Why the tone has to play, as [toneNeeded], or null if it doesn't: for the log's TONE line. [silenced] is
     * why the video can't be heard (headphones, Do Not Disturb, muted), or null if it can.
     */
    fun toneReason(
        now: Long,
        startedAt: Long,
        lastProgressAt: Long,
        screenVisible: Boolean,
        videoFailed: Boolean,
        silenced: String?,
        toneSince: Long? = null,
    ): String? = when {
        !screenVisible && now - startedAt > SCREEN_GRACE_MS -> "no screen"
        videoFailed -> "video failed"
        now - lastProgressAt > STALL_MS -> "stalled"
        silenced != null -> silenced
        toneSince != null && lastProgressAt <= toneSince -> "not back yet"
        else -> null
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
     * The volume to raise a stream to so it's at least [percent] of max, or null if it already is: a minimum,
     * so a louder setting is never turned down.
     */
    fun raisedVolume(current: Int, max: Int, percent: Int): Int? {
        val target = (max * percent + 99) / 100 // rounded up: 80% of 7 is 6, of 15 is 12
        return if (current < target) target else null
    }

    /**
     * Whether a volume raised for a ring the process ending cut off ([raised], once [from], set to [to]) is put
     * back long after, now at [current]: only if it's still what the ring set. Changed since, it's the user's.
     */
    fun restoreLater(raised: RaisedVolume, current: Int) = current == raised.to
}

/** A stream's volume the alarm raised while ringing: from [from] to [to]. Saved, so a ring cut off still puts it back. */
data class RaisedVolume(val stream: Int, val from: Int, val to: Int) {
    /** As saved in the settings. */
    fun encode() = "$stream:$from:$to"

    companion object {
        /** One [encode] made; null if it isn't one. */
        fun decode(s: String): RaisedVolume? {
            val (stream, from, to) = s.split(":").takeIf { it.size == 3 }?.map { it.toIntOrNull() ?: return null } ?: return null
            return RaisedVolume(stream, from, to)
        }
    }
}
