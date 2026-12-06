package com.ytalarm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Choosing the wake-up video, and which videos can be deleted or left out of the shuffle. */
class VideoRulesTest {
    private val abc = listOf("a", "b", "c")

    private fun pick(
        saved: List<String> = abc,
        selected: String = "a",
        shuffle: Boolean = false,
        excluded: Set<String> = emptySet(),
        lastPlayed: String? = null,
        seed: Int = 0,
    ) = Rules.pickVideo(saved, selected, shuffle, excluded, lastPlayed, Random(seed))

    @Test fun shuffleOffPlaysTheChosenVideo() {
        assertEquals("b", pick(selected = "b", lastPlayed = "b"))
    }

    @Test fun shuffleOffChosenVideoNotSavedYetStreams() {
        assertNull(pick(saved = listOf("a", "b"), selected = "z"))
        assertNull(pick(saved = emptyList(), selected = "a"))
    }

    @Test fun shuffleNeverRepeatsLastPlayed() {
        repeat(200) { seed ->
            assertNotEquals("b", pick(shuffle = true, lastPlayed = "b", seed = seed))
        }
    }

    @Test fun shufflePicksEveryVideoInTurn() {
        val picked = (0 until 200).map { pick(shuffle = true, lastPlayed = "a", seed = it) }.toSet()
        assertEquals(setOf("b", "c"), picked)
    }

    @Test fun shuffleSkipsExcluded() {
        repeat(200) { seed ->
            assertEquals("c", pick(shuffle = true, excluded = setOf("a", "b"), lastPlayed = null, seed = seed))
        }
    }

    @Test fun shuffleWithOneVideoRepeatsIt() {
        assertEquals("c", pick(shuffle = true, excluded = setOf("a", "b"), lastPlayed = "c"))
        assertEquals("a", pick(saved = listOf("a"), shuffle = true, lastPlayed = "a"))
    }

    @Test fun shuffleWithEverythingExcludedPlaysTheChosenVideo() {
        assertEquals("b", pick(selected = "b", shuffle = true, excluded = abc.toSet()))
        assertNull(pick(saved = emptyList(), shuffle = true))
    }

    @Test fun shuffleOnlyPicksSavedVideos() {
        repeat(50) { seed ->
            // "a" is chosen but not saved; "z" is excluded but was never saved.
            assertEquals("b", pick(saved = listOf("b"), selected = "a", shuffle = true, excluded = setOf("z"), seed = seed))
        }
    }

    // --- deleting ---

    private fun canDelete(
        id: String,
        all: List<String> = abc,
        saved: List<String> = abc,
        selected: String = "a",
        shuffle: Boolean = false,
        excluded: Set<String> = emptySet(),
    ) = Rules.canDelete(id, all, saved, selected, shuffle, excluded)

    @Test fun shuffleOffWakeUpVideoCantBeDeleted() {
        assertFalse(canDelete("a"))
        assertTrue(canDelete("b"))
    }

    @Test fun shuffleOnAnyCanBeDeletedWhileOneStaysIn() {
        assertTrue(canDelete("a", shuffle = true))
        assertTrue(canDelete("b", shuffle = true, excluded = setOf("c")))
        assertFalse("the last one in the shuffle", canDelete("b", shuffle = true, excluded = setOf("a", "c")))
        assertTrue("left out, so the shuffle keeps b", canDelete("a", shuffle = true, excluded = setOf("a", "c")))
    }

    @Test fun videoNotSavedYetCanBeDeletedUnlessItsTheWakeUpVideo() {
        assertTrue(canDelete("c", saved = listOf("a", "b")))
        assertFalse(canDelete("a", saved = listOf("b")))
        assertTrue(canDelete("c", saved = listOf("a"), shuffle = true))
    }

    @Test fun lastVideoCantBeDeleted() {
        assertFalse(canDelete("a", all = listOf("a"), saved = listOf("a"), shuffle = true))
        assertFalse(canDelete("a", all = listOf("a"), saved = emptyList(), selected = "z"))
    }

    @Test fun leavingTheShuffle() {
        assertTrue(Rules.canLeaveShuffle("a", abc, setOf("b")))
        assertFalse(Rules.canLeaveShuffle("a", abc, setOf("b", "c")))
        assertFalse(Rules.canLeaveShuffle("a", listOf("a"), emptySet()))
        assertTrue("not saved, so not in it", Rules.canLeaveShuffle("z", listOf("a"), emptySet()))
    }

    // --- showing lengths and sizes ---

    @Test fun durations() {
        assertEquals("0:05", Rules.duration(5))
        assertEquals("3:42", Rules.duration(222))
        assertEquals("1:02:03", Rules.duration(3723))
    }

    @Test fun sizes() {
        assertEquals("1 MB", Rules.size(1))
        assertEquals("48 MB", Rules.size(48_400_000))
        assertEquals("33 MB", Rules.size(33_152_106))
        assertEquals("1.2 GB", Rules.size(1_200_000_000))
    }
}
