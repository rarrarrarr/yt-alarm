package com.ytalarm.pair

import com.ytalarm.WallClock
import com.ytalarm.alarm.AlarmRules
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Shuffle on paired phones (docs/two-phone-plan.md): both must wake to the same video, so the pick depends only on
 * what the two share: the shuffle list as last synced, in its order, the pair's key, and the ring's date.
 *
 * The rings are numbered: the nth ringing day (of the synced days) since a fixed Monday. They go in rounds of one ring
 * per video; each round plays the list in an order shuffled from the key and the round's number, so every video plays
 * once a round. Where two rounds meet, the new round's first two swap if its first is the old round's last, so the
 * same video never rings twice in a row. No ring depends on the rings before it, so a phone that missed one (a dead
 * battery) still picks what the other does.
 *
 * The shuffle is the app's own (HMAC-driven Fisher–Yates), not the standard library's, so an update to that can't
 * change the order on one phone only.
 */
object SharedShuffle {
    /** A Monday, so whole weeks from it are easy to count. */
    private val START: LocalDate = LocalDate.of(1970, 1, 5)

    /** The video the ring on [date] plays, from [list]; null when [list] is empty. */
    fun pick(list: List<String>, key: ByteArray, date: LocalDate, days: Set<DayOfWeek>): String? {
        val videos = list.distinct()
        val n = videos.size
        if (n <= 1) return videos.firstOrNull()
        val ring = ringNumber(date, days)
        val round = Math.floorDiv(ring, n.toLong())
        return order(videos, key, round)[Math.floorMod(ring, n.toLong()).toInt()]
    }

    /** How many ringing days (of [days], or every day if empty) come before [date], since [START]. */
    internal fun ringNumber(date: LocalDate, days: Set<DayOfWeek>): Long {
        val ringDays = days.ifEmpty { AlarmRules.EVERY_DAY }
        val weeks = Math.floorDiv(ChronoUnit.DAYS.between(START, date), 7L)
        var n = weeks * ringDays.size
        var d = START.plusWeeks(weeks)
        while (d < date) {
            if (d.dayOfWeek in ringDays) n++
            d = d.plusDays(1)
        }
        return n
    }

    /** Round [round]'s order, its first not the last of the round before. */
    internal fun order(videos: List<String>, key: ByteArray, round: Long): List<String> {
        // Only two: they must alternate, so every round has the first round's order.
        if (videos.size == 2) return shuffled(videos, key, 0)
        val o = shuffled(videos, key, round)
        if (o.first() == shuffled(videos, key, round - 1).last()) {
            o[0] = o[1].also { o[1] = o[0] } // three or more: the last stays where it is
        }
        return o
    }

    private fun shuffled(videos: List<String>, key: ByteArray, round: Long): MutableList<String> {
        val o = videos.toMutableList()
        for (i in o.lastIndex downTo 1) {
            val j = Math.floorMod(number(key, round, i), (i + 1).toLong()).toInt()
            o[i] = o[j].also { o[j] = o[i] }
        }
        return o
    }

    /** A number from the key, the round and the step: the shuffle's random source. */
    private fun number(key: ByteArray, round: Long, step: Int): Long {
        val p = PairCrypto.proof(key, "shuffle", longBytes(round), longBytes(step.toLong()))
        return (0 until 8).fold(0L) { v, i -> (v shl 8) or (p[i].toLong() and 0xFF) } ushr 1
    }

    private fun longBytes(v: Long) = ByteArray(8) { (v shr (56 - 8 * it)).toByte() }
}

/** Shuffle's pick for a ring on a paired phone ([SharedShuffle]), from the pairing as saved. */
@Singleton
class PairedShuffle @Inject constructor(private val pairs: PairStore, private val clock: WallClock) {
    /**
     * The video the ring due at [due] (epoch millis; 0 when unknown: now) plays on both phones; null when not paired,
     * or the synced alarm's shuffle is off or has no videos. The date is [due]'s, not the time the ring started:
     * one phone may ring a little late, and an alarm just before midnight must still pick the same.
     */
    suspend fun forRing(due: Long): String? {
        val p = pairs.get() ?: return null
        val a = p.synced?.takeIf { it.shuffle && it.shuffleList.isNotEmpty() } ?: return null
        val date = Instant.ofEpochMilli(if (due > 0) due else clock.now()).atZone(ZoneId.systemDefault()).toLocalDate()
        return SharedShuffle.pick(a.shuffleList.map { it.id }, p.phone.key, date, a.days)
    }
}
