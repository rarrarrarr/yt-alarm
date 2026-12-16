package com.ytalarm.pair

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate

/** Shuffle on paired phones: the same pick on both, never the same video twice in a row, each once a round. */
class SharedShuffleTest {
    private val key = ByteArray(PairCrypto.KEY) { it.toByte() }
    private val otherKey = ByteArray(PairCrypto.KEY) { (it * 3).toByte() }
    private val everyDay = DayOfWeek.entries.toSet()
    private val weekdays = DayOfWeek.entries.take(5).toSet()
    private val start = LocalDate.of(2026, 12, 14)
    private fun videos(n: Int) = (1..n).map { "video%05d".format(it) }

    /** The picks of the rings on [days] over [count] days from [start]. */
    private fun picks(list: List<String>, days: Set<DayOfWeek>, count: Int = 400, k: ByteArray = key) =
        (0L until count).map { start.plusDays(it) }.filter { it.dayOfWeek in days }
            .map { SharedShuffle.pick(list, k, it, days)!! }

    @Test fun theSameInputsPickTheSame() {
        // Two phones are two calls: nothing but the inputs goes in.
        assertEquals(picks(videos(7), weekdays), picks(videos(7), weekdays))
    }

    @Test fun neverTheSameVideoTwiceInARow() {
        for (n in 2..9) for (days in listOf(everyDay, weekdays, setOf(DayOfWeek.SATURDAY))) {
            val p = picks(videos(n), days, count = 1500)
            p.zipWithNext().forEachIndexed { i, (a, b) -> assertNotEquals("$n videos, ring $i", a, b) }
        }
    }

    @Test fun eachVideoOnceARound() {
        for (n in 3..8) {
            val p = picks(videos(n), everyDay, count = 1000)
            val first = SharedShuffle.ringNumber(start, everyDay)
            // Rounds start where the ring number is a multiple of n.
            val skip = Math.floorMod(-first, n.toLong()).toInt()
            p.drop(skip).chunked(n).filter { it.size == n }.forEach { round ->
                assertEquals(videos(n).toSet(), round.toSet())
            }
        }
    }

    @Test fun twoVideosAlternate() {
        val p = picks(videos(2), weekdays)
        assertTrue(p.zipWithNext().all { (a, b) -> a != b })
    }

    @Test fun anotherPairShufflesOtherwise() {
        assertNotEquals(picks(videos(8), everyDay, k = key), picks(videos(8), everyDay, k = otherKey))
    }

    @Test fun oneOrNoVideo() {
        assertEquals("only", SharedShuffle.pick(listOf("only"), key, start, everyDay))
        assertNull(SharedShuffle.pick(emptyList(), key, start, everyDay))
    }

    @Test fun ringsAreNumberedByRingingDay() {
        val monday = LocalDate.of(2026, 12, 14)
        val n = SharedShuffle.ringNumber(monday, weekdays)
        assertEquals(n + 1, SharedShuffle.ringNumber(monday.plusDays(1), weekdays))
        // Friday, then the weekend doesn't count: Monday is the next ring.
        assertEquals(n + 5, SharedShuffle.ringNumber(monday.plusDays(7), weekdays))
        assertEquals(n + 4, SharedShuffle.ringNumber(monday.plusDays(4), weekdays))
        // No days set rings every day, as AlarmRules has it.
        assertEquals(SharedShuffle.ringNumber(monday, everyDay), SharedShuffle.ringNumber(monday, emptySet()))
    }
}
