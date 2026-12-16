package com.ytalarm.pair

import com.ytalarm.pair.TapBench.Companion.alarm
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Send my alarm" and "Get an alarm": the pairing tap, which also copies the alarm. */
class PairingTest {
    private val bench = TapBench()
    private val senderKeys = PairingKeys.generate()
    private val receiverKeys = PairingKeys.generate()
    private fun send(alarm: ByteArray = alarm(10)) = Armed.Send("Sender", senderKeys, alarm)
    private fun receive() = Armed.Receive("Receiver", receiverKeys)

    @Test fun readerSendsToCard() {
        bench.cardArmed = receive()
        val reader = bench.read(send(alarm(10))) as TapOutcome.Paired
        val card = bench.cardSaw().single() as TapOutcome.Paired

        assertNull("the sender gets no alarm", reader.alarm)
        assertArrayEquals(alarm(10), card.alarm)
        assertEquals("Receiver", reader.pair.name)
        assertEquals("Sender", card.pair.name)
        assertArrayEquals(reader.pair.key, card.pair.key)
        assertFalse(card.repeat)
    }

    @Test fun readerGetsFromCard() {
        bench.cardArmed = send(alarm(10))
        val reader = bench.read(receive()) as TapOutcome.Paired
        val card = bench.cardSaw().single() as TapOutcome.Paired

        assertArrayEquals(alarm(10), reader.alarm)
        assertNull(card.alarm)
        assertArrayEquals(reader.pair.key, card.pair.key)
    }

    @Test fun aLargeAlarmGoesInParts() {
        val big = alarm(TapProtocol.MAX_ALARM)
        bench.cardArmed = receive()
        bench.read(send(big))
        assertArrayEquals(big, (bench.cardSaw().single() as TapOutcome.Paired).alarm)
        assertEquals(TapProtocol.MAX_ALARM / TapProtocol.PART + 1, bench.sent.count { it == Apdu.INS_PAIR_PUT })

        val other = TapBench()
        other.cardArmed = send(big)
        assertArrayEquals(big, (other.read(receive()) as TapOutcome.Paired).alarm)
    }

    @Test fun anAlarmOfExactlyWholePartsArrives() {
        val exact = alarm(TapProtocol.PART * 3)
        bench.cardArmed = receive()
        bench.read(send(exact))
        assertArrayEquals(exact, (bench.cardSaw().single() as TapOutcome.Paired).alarm)
    }

    @Test fun tooLargeAnAlarmIsRefusedBeforeAnyTap() {
        assertTrue(runCatching { send(alarm(TapProtocol.MAX_ALARM + 1)) }.isFailure)
        assertTrue(runCatching { send(ByteArray(0)) }.isFailure)
    }

    @Test fun eachPairingMakesANewKey() {
        bench.cardArmed = receive()
        val first = bench.read(send()) as TapOutcome.Paired
        val again = TapBench()
        again.cardArmed = Armed.Receive("Receiver", PairingKeys.generate())
        val second = again.read(Armed.Send("Sender", PairingKeys.generate(), alarm(10))) as TapOutcome.Paired
        assertFalse(first.pair.key.contentEquals(second.pair.key))
        assertNotEquals(first.pair, second.pair)
    }

    @Test fun bothSendingIsAMismatchOnBothPhones() {
        bench.cardArmed = Armed.Send("Other", PairingKeys.generate(), alarm(10))
        assertEquals(TapOutcome.Mismatch(Mode.SEND, Mode.SEND), bench.read(send()))
        assertEquals(listOf(TapOutcome.Mismatch(Mode.SEND, Mode.SEND)), bench.cardSaw())
    }

    @Test fun pairingWithATappingPhoneIsAMismatch() {
        val (pair, _) = TapBench.pairedPhones()
        bench.cardArmed = Armed.Tap(pair, Action.STOP, "ring", ByteArray(0))
        assertEquals(TapOutcome.Mismatch(Mode.RECEIVE, Mode.TAP), bench.read(receive()))
        assertEquals(listOf(TapOutcome.Mismatch(Mode.TAP, Mode.RECEIVE)), bench.cardSaw())
    }

    @Test fun aCardNotArmedSaysSoAndShowsNothing() {
        assertEquals(TapOutcome.OtherNotReady, bench.read(send()))
        assertEquals(emptyList<TapOutcome>(), bench.cardSaw())
    }

    @Test fun aChangedAlarmFailsTheProof() {
        bench.cardArmed = send(alarm(500))
        bench.tamper = { ins, answer ->
            if (ins == Apdu.INS_PAIR_GET) answer.copyOf().also { it[0] = (it[0] + 1).toByte() } else answer
        }
        assertEquals(TapOutcome.BadProof, bench.read(receive()))
        assertEquals("the card never got a finish", emptyList<TapOutcome>(), bench.cardSaw().filterNot { it is TapOutcome.LinkLost })
    }

    @Test fun aChangedPublicKeyFailsTheProof() {
        bench.cardArmed = receive()
        bench.tamper = { ins, answer ->
            // Swaps the card's public key for another one: a phone in the middle.
            if (ins == Apdu.INS_PAIR_HELLO) {
                val other = PairingKeys.generate().public
                answer.copyOf().also { other.copyInto(it, 1) }
            } else answer
        }
        assertEquals(TapOutcome.BadProof, bench.read(send()))
    }

    @Test fun lostOkIsRepeatedForTheSameReader() {
        bench.cardArmed = receive()
        bench.loseAnswerTo = Apdu.INS_PAIR_FINISH
        assertEquals(TapOutcome.LinkLost("finish"), bench.read(send()))
        val card = bench.cardSaw().single() as TapOutcome.Paired
        assertFalse(card.repeat)

        // The receiving screen moves on, but the card still answers the same sender for a while.
        bench.cardArmed = null
        bench.time += TapProtocol.REPEAT_MS - 1
        val reader = bench.read(send()) as TapOutcome.Paired
        val repeat = bench.cardSaw().single() as TapOutcome.Paired
        assertTrue(repeat.repeat)
        assertArrayEquals("the same key as the first try", card.pair.key, reader.pair.key)
    }

    @Test fun noRepeatForAnotherReader() {
        bench.cardArmed = receive()
        bench.loseAnswerTo = Apdu.INS_PAIR_FINISH
        bench.read(send())
        bench.cardSaw()
        bench.cardArmed = null
        val stranger = Armed.Send("Stranger", PairingKeys.generate(), alarm(10))
        assertEquals(TapOutcome.OtherNotReady, bench.read(stranger))
    }

    @Test fun noRepeatAfterTheWindow() {
        bench.cardArmed = receive()
        bench.loseAnswerTo = Apdu.INS_PAIR_FINISH
        bench.read(send())
        bench.cardArmed = null
        bench.time += TapProtocol.REPEAT_MS
        assertEquals(TapOutcome.OtherNotReady, bench.read(send()))
    }

    @Test fun aLinkLostMidwayPairsNeitherAndTheRetryWorks() {
        bench.cardArmed = receive()
        bench.loseAnswerTo = Apdu.INS_PAIR_PUT
        assertEquals(TapOutcome.LinkLost("data"), bench.read(send(alarm(1000))))
        assertEquals(listOf(TapOutcome.LinkLost("pairing")), bench.cardSaw())

        val reader = bench.read(send(alarm(1000))) as TapOutcome.Paired
        val card = bench.cardSaw().single() as TapOutcome.Paired
        assertFalse(card.repeat)
        assertArrayEquals(reader.pair.key, card.pair.key)
    }

    @Test fun namesAreCutWithoutSplittingACharacter() {
        // 9 bytes, then 2 a character: 11 fit in the 23 left, and the 12th would split.
        val long = "OnePlus8 " + "é".repeat(40)
        bench.cardArmed = Armed.Receive(long, receiverKeys)
        val reader = bench.read(send()) as TapOutcome.Paired
        assertTrue(long.startsWith(reader.pair.name))
        assertTrue(reader.pair.name.encodeToByteArray().size <= TapProtocol.MAX_NAME)
        assertEquals(TapProtocol.MAX_NAME - 1, reader.pair.name.encodeToByteArray().size)
    }
}
