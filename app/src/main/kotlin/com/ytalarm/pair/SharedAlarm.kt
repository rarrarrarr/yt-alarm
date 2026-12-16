package com.ytalarm.pair

import com.ytalarm.alarm.AlarmRules
import com.ytalarm.settings.AlarmSettings
import com.ytalarm.videos.VideoRules
import java.time.DayOfWeek

/** A video as another phone gets it: its ID, and where the alarm starts it (null: from the beginning). */
data class SharedVideo(val id: String, val startSeconds: Int?)

/**
 * What "Send my alarm" copies to the other phone (docs/two-phone-plan.md): the alarm's time, days and on/off, the
 * wake-up video, shuffle and its list, snooze length, and walk to stop. Volume, raise-volume, vibrate, quality,
 * Wi-Fi only and save videos stay each phone's own.
 *
 * [shuffleList] is the sender's shuffle pool (saved, not left out), sent only with shuffle on: the two phones' video
 * lists differ, so it's sent as the videos themselves.
 *
 * Encoded for the tap ([encode]); changing the encoding means raising TapProtocol.VERSION.
 */
data class SharedAlarm(
    val enabled: Boolean,
    val hour: Int,
    val minute: Int,
    val days: Set<DayOfWeek>,
    val wakeVideo: SharedVideo,
    val shuffle: Boolean,
    val shuffleList: List<SharedVideo>,
    val snoozeMinutes: Int,
    val walkToStop: Boolean,
    val walkSteps: Int,
    val walkEscape: Boolean,
    val walkToSnooze: Boolean,
    val walkToTap: Boolean = false,
) {
    /**
     * What tells two phones' alarms apart (PairSync): a hash of this, but for the shuffle list and the videos' start
     * times. A phone that got an alarm adds the shuffle's videos to its pool one by one as they save, and a paired
     * ring picks from the synced list anyway (SharedShuffle), so the list would only flag a change that isn't one.
     */
    fun syncHash(): ByteArray =
        PairCrypto.hash(copy(wakeVideo = SharedVideo(wakeVideo.id, null), shuffleList = emptyList()).encode()).copyOf(SYNC_HASH)

    fun encode(): ByteArray {
        val w = MessageWriter()
            .u8(flag(enabled, 0) or flag(shuffle, 1) or flag(walkToStop, 2) or flag(walkEscape, 3) or flag(walkToSnooze, 4) or
                flag(walkToTap, 5))
            .u8(hour)
            .u8(minute)
            .u8(AlarmRules.encodeDays(days))
            .u8(snoozeMinutes)
            .u8(walkSteps)
        video(w, wakeVideo)
        w.u16(shuffleList.size)
        shuffleList.forEach { video(w, it) }
        return w.build()
    }

    companion object {
        /** How much of the hash a tap sends ([syncHash]). */
        const val SYNC_HASH = 16

        /**
         * This phone's alarm as [syncHash] covers it, from its settings alone: no shuffle list, no start times. Reads no
         * video list, so it works before the phone's first unlock.
         */
        fun of(s: AlarmSettings) = SharedAlarm(
            enabled = s.enabled,
            hour = s.hour,
            minute = s.minute,
            days = s.days,
            wakeVideo = SharedVideo(s.wakeVideo, null),
            shuffle = s.shuffle,
            shuffleList = emptyList(),
            snoozeMinutes = s.snoozeMinutes,
            walkToStop = s.walkToStop,
            walkSteps = s.walkSteps,
            walkEscape = s.walkEscape,
            walkToSnooze = s.walkToSnooze,
            walkToTap = s.walkToTap,
        )

        /**
         * The most videos a shuffle list sends: each takes at most 17 bytes, and the whole alarm must fit in
         * TapProtocol.MAX_ALARM. A pool larger than this sends its oldest.
         */
        const val MAX_SHUFFLE = 900

        /** The alarm [b] encodes; null when it doesn't parse or a value is out of range. */
        fun decode(b: ByteArray): SharedAlarm? = try {
            val r = MessageReader(b)
            val flags = r.u8()
            val hour = r.u8()
            val minute = r.u8()
            val days = AlarmRules.decodeDays(r.u8())
            val snooze = r.u8()
            val steps = r.u8()
            val wake = video(r)
            val list = List(r.u16()) { video(r) }
            r.end()
            SharedAlarm(
                enabled = flags and 1 != 0,
                hour = hour,
                minute = minute,
                days = days,
                wakeVideo = wake,
                shuffle = flags and 2 != 0,
                shuffleList = list,
                snoozeMinutes = snooze,
                walkToStop = flags and 4 != 0,
                walkSteps = steps,
                walkEscape = flags and 8 != 0,
                walkToSnooze = flags and 16 != 0,
                walkToTap = flags and 32 != 0,
            ).takeIf { it.valid() }
        } catch (_: Malformed) {
            null
        }

        private fun flag(on: Boolean, bit: Int) = if (on) 1 shl bit else 0

        private fun video(w: MessageWriter, v: SharedVideo) {
            w.field(v.id.encodeToByteArray())
            val start = v.startSeconds
            if (start == null) w.u8(0) else w.u8(1).int(start)
        }

        private fun video(r: MessageReader): SharedVideo {
            val id = r.field().decodeToString()
            val start = if (r.u8() == 0) null else r.int()
            return SharedVideo(id, start)
        }
    }

    private fun valid(): Boolean {
        fun ok(v: SharedVideo) = VideoRules.parseVideoId(v.id) == v.id && (v.startSeconds ?: 1) > 0
        return hour in 0..23 && minute in 0..59 && days.isNotEmpty() && snoozeMinutes > 0 && walkSteps > 0 &&
            ok(wakeVideo) && shuffleList.all(::ok)
    }
}
