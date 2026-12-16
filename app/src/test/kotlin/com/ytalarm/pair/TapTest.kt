package com.ytalarm.pair

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A tap between paired phones: stop or snooze, the proofs, and the repeat window. */
class TapTest {
    private val bench = TapBench()
    private val phones = TapBench.pairedPhones()

    /** The reader's view of the pair, and the card's. */
    private val readerPair = phones.first
    private val cardPair = phones.second

    private fun reader(action: Action = Action.STOP, ring: String? = "reader-ring", hash: ByteArray = byteArrayOf(1, 2)) =
        Armed.Tap(readerPair, action, ring, hash)

    private fun card(action: Action = Action.STOP, ring: String? = "card-ring", hash: ByteArray = byteArrayOf(3, 4)) =
        Armed.Tap(cardPair, action, ring, hash)

    @Test fun bothPhonesHoldTheSameKeyAndId() {
        assertArrayEquals(readerPair.key, cardPair.key)
        assertArrayEquals(readerPair.id, cardPair.id)
    }

    @Test fun aTapStopsBothAndSwapsRingIdsAndHashes() {
        bench.cardArmed = card()
        val reader = bench.read(reader()) as TapOutcome.Tapped
        val card = bench.cardSaw().single() as TapOutcome.Tapped

        assertEquals(Action.STOP, reader.action)
        assertEquals(Action.STOP, card.action)
        assertEquals("card-ring", reader.theirRingId)
        assertEquals("reader-ring", card.theirRingId)
        assertArrayEquals(byteArrayOf(3, 4), reader.theirAlarmHash)
        assertArrayEquals(byteArrayOf(1, 2), card.theirAlarmHash)
        assertFalse(card.repeat)
    }

    @Test fun snoozeOnEitherPhoneSnoozesBoth() {
        for ((r, c) in listOf(Action.SNOOZE to Action.STOP, Action.STOP to Action.SNOOZE, Action.SNOOZE to Action.SNOOZE)) {
            val b = TapBench()
            b.cardArmed = card(c)
            assertEquals(Action.SNOOZE, (b.read(reader(r)) as TapOutcome.Tapped).action)
            assertEquals(Action.SNOOZE, (b.cardSaw().single() as TapOutcome.Tapped).action)
        }
    }

    @Test fun aPhoneThatIsNotRingingCanStopTheOther() {
        bench.cardArmed = card()
        val reader = bench.read(reader(ring = null, hash = ByteArray(0))) as TapOutcome.Tapped
        val card = bench.cardSaw().single() as TapOutcome.Tapped
        assertEquals(Action.STOP, reader.action)
        assertNull(card.theirRingId)
        assertEquals(0, card.theirAlarmHash.size)
    }

    @Test fun phonesPairedWithOthersSaySo() {
        val (strangersPair, _) = TapBench.pairedPhones()
        bench.cardArmed = card()
        assertEquals(TapOutcome.NotPaired, bench.read(Armed.Tap(strangersPair, Action.STOP, "x", ByteArray(0))))
        assertEquals(listOf(TapOutcome.NotPaired), bench.cardSaw())
    }

    @Test fun aWrongKeyWithTheRightIdFailsTheProof() {
        // Can't happen by accident (the ID comes from the key); a phone pretending would have to guess the key.
        val forged = PairedPhone("Forger", ByteArray(PairCrypto.KEY) { 9 })
        bench.cardArmed = card()
        val pretender = Armed.Tap(forged, Action.STOP, null, ByteArray(0))
        val link = CardLink { command ->
            val c = command.copyOf()
            // Puts the real pair's ID in the hello.
            if (Apdu.ins(c) == Apdu.INS_TAP_HELLO) cardPair.id.copyInto(c, 5)
            bench.card.process(c)
        }
        assertEquals(TapOutcome.BadProof, TapReader.exchange(pretender, link))
        bench.card.deactivated()
        assertEquals(listOf(TapOutcome.LinkLost("tap")), bench.cardSaw())
    }

    @Test fun aChangedAnswerFailsTheProof() {
        bench.cardArmed = card(Action.STOP)
        bench.tamper = { ins, answer ->
            // Changes the card's action from stop to snooze.
            if (ins == Apdu.INS_TAP_HELLO) answer.copyOf().also { it[PairCrypto.NONCE] = Action.SNOOZE.code.toByte() } else answer
        }
        assertEquals(TapOutcome.BadProof, bench.read(reader()))
        assertTrue(bench.cardSaw().none { it is TapOutcome.Tapped })
    }

    @Test fun aChangedFinishFailsOnTheCard() {
        bench.cardArmed = card()
        val link = CardLink { command ->
            val c = command.copyOf()
            if (Apdu.ins(c) == Apdu.INS_TAP_FINISH) c[5] = (c[5] + 1).toByte()
            bench.card.process(c)
        }
        assertEquals(TapOutcome.BadProof, TapReader.exchange(reader(), link))
        assertEquals(listOf(TapOutcome.BadProof), bench.cardSaw())
    }

    @Test fun aReaderThatMissedTheOkFinishesWithinTheWindow() {
        bench.cardArmed = card(Action.SNOOZE)
        bench.loseAnswerTo = Apdu.INS_TAP_FINISH
        assertEquals(TapOutcome.LinkLost("finish"), bench.read(reader()))
        val first = bench.cardSaw().single() as TapOutcome.Tapped
        assertEquals(Action.SNOOZE, first.action)
        assertFalse(first.repeat)

        // The card's ring has stopped: it answers only as a repeat, with what it said before.
        bench.cardArmed = null
        bench.time += 4_000
        val reader = bench.read(reader()) as TapOutcome.Tapped
        assertEquals("the same action as the card took", Action.SNOOZE, reader.action)
        assertEquals("card-ring", reader.theirRingId)
        val repeat = bench.cardSaw().single() as TapOutcome.Tapped
        assertTrue(repeat.repeat)
    }

    @Test fun theWindowCloses() {
        bench.cardArmed = card()
        bench.loseAnswerTo = Apdu.INS_TAP_FINISH
        bench.read(reader())
        bench.cardSaw()
        bench.cardArmed = null
        bench.time += TapProtocol.REPEAT_MS
        assertEquals(TapOutcome.OtherNotReady, bench.read(reader()))
        assertEquals(emptyList<TapOutcome>(), bench.cardSaw())
    }

    @Test fun theWindowIsOnlyForThePairedPhone() {
        bench.cardArmed = card()
        bench.read(reader())
        bench.cardSaw()
        bench.cardArmed = null
        val (strangersPair, _) = TapBench.pairedPhones()
        assertEquals(TapOutcome.OtherNotReady, bench.read(Armed.Tap(strangersPair, Action.STOP, null, ByteArray(0))))
    }

    @Test fun aRingingPhoneMeetingAPairingOneIsAMismatch() {
        bench.cardArmed = Armed.Send("Sender", PairingKeys.generate(), TapBench.alarm(10))
        assertEquals(TapOutcome.Mismatch(Mode.TAP, Mode.SEND), bench.read(reader()))
        assertEquals(listOf(TapOutcome.Mismatch(Mode.SEND, Mode.TAP)), bench.cardSaw())
    }

    @Test fun aLinkLostBeforeTheCardHeardAnythingCostsOnlyARetry() {
        bench.cardArmed = card()
        bench.loseAnswerTo = Apdu.INS_SELECT
        assertEquals(TapOutcome.LinkLost("select"), bench.read(reader()))
        assertEquals(emptyList<TapOutcome>(), bench.cardSaw())
        assertTrue(bench.read(reader()) is TapOutcome.Tapped)
    }
}
