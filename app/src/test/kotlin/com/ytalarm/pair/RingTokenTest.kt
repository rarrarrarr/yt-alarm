package com.ytalarm.pair

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The token a ringing phone advertises (RingToken): only its partner recognizes it, and only for a minute or so. */
class RingTokenTest {
    private val key = ByteArray(PairCrypto.KEY) { it.toByte() }
    private val theirs = byteArrayOf(1, 2, 3, 4)
    private val mine = byteArrayOf(5, 6, 7, 8)
    private val now = 1_765_000_000_000L

    @Test fun thePartnersTokenIsRecognized() {
        assertTrue(RingToken.isPartners(key, RingToken.make(key, now, theirs), now, mine))
    }

    @Test fun itFitsALegacyAdvert() {
        // 31 bytes: flags (3), and the manufacturer data's length, type and ID (4).
        assertTrue(RingToken.make(key, now, theirs).size <= 31 - 3 - 4)
    }

    @Test fun ownTokenIsNot() {
        assertFalse(RingToken.isPartners(key, RingToken.make(key, now, mine), now, mine))
    }

    @Test fun anotherPairsTokenIsNot() {
        val other = ByteArray(PairCrypto.KEY) { 7 }
        assertFalse(RingToken.isPartners(key, RingToken.make(other, now, theirs), now, mine))
    }

    @Test fun clocksAMinuteApartStillMatch() {
        val token = RingToken.make(key, now, theirs)
        assertTrue(RingToken.isPartners(key, token, now + RingToken.BUCKET_MS, mine))
        assertTrue(RingToken.isPartners(key, token, now - RingToken.BUCKET_MS, mine))
    }

    @Test fun anOldTokenIsNot() {
        assertFalse(RingToken.isPartners(key, RingToken.make(key, now, theirs), now + 3 * RingToken.BUCKET_MS, mine))
    }

    @Test fun anythingElseIsNot() {
        val token = RingToken.make(key, now, theirs)
        assertFalse(RingToken.isPartners(key, token.copyOf(token.size - 1), now, mine))
        assertFalse(RingToken.isPartners(key, byteArrayOf(0) + token.copyOfRange(1, token.size), now, mine))
        val changed = token.copyOf().also { it[it.lastIndex] = (it.last() + 1).toByte() }
        assertFalse(RingToken.isPartners(key, changed, now, mine))
    }
}
