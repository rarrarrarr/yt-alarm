package com.ytalarm.pair

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The frames, the version check, and what a card does with commands it can't use. */
class TapMessagesTest {
    private val keys = PairingKeys.generate()
    private val send = Armed.Send("Sender", keys, TapBench.alarm(10))
    private val receive = Armed.Receive("Receiver", PairingKeys.generate())

    @Test fun anOlderReaderAndANewerCardBothSeeTheVersions() {
        val bench = TapBench(cardVersion = TapProtocol.VERSION + 1)
        bench.cardArmed = receive
        assertEquals(TapOutcome.OtherVersion(TapProtocol.VERSION + 1), bench.read(send))
        assertEquals(listOf(TapOutcome.OtherVersion(TapProtocol.VERSION)), bench.cardSaw())
    }

    @Test fun aNewerReaderAndAnOlderCardBothSeeTheVersions() {
        val bench = TapBench()
        bench.cardArmed = receive
        assertEquals(TapOutcome.OtherVersion(TapProtocol.VERSION), bench.read(send, readerVersion = TapProtocol.VERSION + 1))
        assertEquals(listOf(TapOutcome.OtherVersion(TapProtocol.VERSION + 1)), bench.cardSaw())
    }

    @Test fun anotherVersionStillSaysSoWhenTheCardIsNotArmed() {
        val bench = TapBench(cardVersion = TapProtocol.VERSION + 1)
        assertEquals(TapOutcome.OtherVersion(TapProtocol.VERSION + 1), bench.read(send))
        assertEquals("nothing to show on a phone that isn't armed", emptyList<TapOutcome>(), bench.cardSaw())
    }

    @Test fun aPhoneWithoutTheAppIsNotOurApp() {
        val fileNotFound = byteArrayOf(0x6A, 0x82.toByte())
        assertEquals(TapOutcome.NotOurApp, TapReader.exchange(send, { fileNotFound }))
    }

    @Test fun selectAnswersTheVersionAndMode() {
        val card = TapCard({ receive }, {}, { 0L })
        val answer = card.process(Apdu.SELECT)
        assertEquals(Apdu.SW_OK, Apdu.sw(answer))
        assertArrayEquals(byteArrayOf(TapProtocol.VERSION.toByte(), Mode.RECEIVE.code.toByte()), Apdu.body(answer))
    }

    @Test fun theCardRefusesStepsOutOfOrder() {
        val seen = mutableListOf<TapOutcome>()
        val card = TapCard({ receive }, { seen += it }, { 0L })
        assertEquals(Apdu.SW_NOT_ARMED, Apdu.sw(card.process(Apdu.command(Apdu.INS_PAIR_FINISH, ByteArray(16)))))
        assertEquals(Apdu.SW_NOT_ARMED, Apdu.sw(card.process(Apdu.command(Apdu.INS_PAIR_HELLO, ByteArray(3)))))
        assertEquals(emptyList<TapOutcome>(), seen)
    }

    @Test fun theCardRefusesMalformedCommands() {
        val seen = mutableListOf<TapOutcome>()
        val card = TapCard({ receive }, { seen += it }, { 0L })
        card.process(Apdu.SELECT)
        assertEquals(Apdu.SW_MALFORMED, Apdu.sw(card.process(Apdu.command(Apdu.INS_PAIR_HELLO, byteArrayOf(1, 50)))))
        assertEquals(listOf(TapOutcome.Malformed), seen)
        // A length byte that doesn't match the command's size.
        assertEquals(Apdu.SW_MALFORMED, Apdu.sw(card.process(byteArrayOf(0x80.toByte(), 0x20, 0, 0, 9, 1))))
        assertEquals(Apdu.SW_UNKNOWN, Apdu.sw(card.process(Apdu.command(0x7E, ByteArray(0)))))
    }

    @Test fun aPublicKeyThatIsNotOnTheCurveIsRefused() {
        val seen = mutableListOf<TapOutcome>()
        val card = TapCard({ receive }, { seen += it }, { 0L })
        card.process(Apdu.SELECT)
        val notAKey = ByteArray(91) { 4 }
        val hello = MessageWriter().u8(Mode.SEND.code).field(notAKey).field("x".encodeToByteArray()).u16(10).build()
        assertEquals(Apdu.SW_MALFORMED, Apdu.sw(card.process(Apdu.command(Apdu.INS_PAIR_HELLO, hello))))
        assertEquals(listOf(TapOutcome.Malformed), seen)
    }

    @Test fun commandsAndAnswersParse() {
        val c = Apdu.command(Apdu.INS_TAP_HELLO, byteArrayOf(1, 2, 3))
        assertEquals(Apdu.INS_TAP_HELLO, Apdu.ins(c))
        assertArrayEquals(byteArrayOf(1, 2, 3), Apdu.data(c))
        assertArrayEquals(ByteArray(0), Apdu.data(Apdu.command(Apdu.INS_TAP_HELLO, ByteArray(0))))
        assertNull(Apdu.data(byteArrayOf(1, 2)))
        val a = Apdu.ok(byteArrayOf(7))
        assertEquals(Apdu.SW_OK, Apdu.sw(a))
        assertArrayEquals(byteArrayOf(7), Apdu.body(a))
        assertEquals(-1, Apdu.sw(byteArrayOf(1)))
    }
}
