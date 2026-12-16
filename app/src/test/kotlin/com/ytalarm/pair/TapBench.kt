package com.ytalarm.pair

import org.junit.Assert.assertTrue
import java.io.IOException

/**
 * Two phones touched together, in memory: a reader ([read]) and the other phone's [card], whose answers travel
 * through a link that can lose them or change them. Every frame is checked against the short APDU limits.
 */
internal class TapBench(cardVersion: Int = TapProtocol.VERSION) {
    var time = 1_000_000L
    var cardArmed: Armed? = null
    val cardOutcomes = mutableListOf<TapOutcome>()
    val card = TapCard({ cardArmed }, { cardOutcomes += it }, { time }, cardVersion)

    /** The card handles this command, then the link drops before its answer arrives. */
    var loseAnswerTo: Int? = null

    /** Changes an answer on its way to the reader: (instruction, answer) → answer. */
    var tamper: (Int, ByteArray) -> ByteArray = { _, answer -> answer }

    /** Every command the reader sent, by instruction. */
    val sent = mutableListOf<Int>()

    /** One touch: the reader armed as [armed] runs an exchange, then the link ends, as Android tells the card. */
    fun read(armed: Armed, readerVersion: Int = TapProtocol.VERSION): TapOutcome {
        val link = CardLink { command ->
            assertTrue("a ${command.size}-byte command", command.size <= 5 + Apdu.MAX_COMMAND_DATA + 1)
            val ins = Apdu.ins(command)
            sent += ins
            val answer = card.process(command)
            assertTrue("a ${answer.size}-byte answer", answer.size <= Apdu.MAX_RESPONSE_BODY + 2)
            if (ins == loseAnswerTo) {
                loseAnswerTo = null
                throw IOException("link lost")
            }
            tamper(ins, answer)
        }
        return try {
            TapReader.exchange(armed, link, readerVersion)
        } finally {
            card.deactivated()
        }
    }

    /** The card's outcomes since the last call. */
    fun cardSaw(): List<TapOutcome> = cardOutcomes.toList().also { cardOutcomes.clear() }

    companion object {
        fun alarm(size: Int) = ByteArray(size) { (it * 7 + 3).toByte() }

        /** Two phones paired with each other, as each holds it. */
        fun pairedPhones(): Pair<PairedPhone, PairedPhone> {
            val bench = TapBench()
            bench.cardArmed = Armed.Receive("Card phone", PairingKeys.generate())
            val reader = bench.read(Armed.Send("Reader phone", PairingKeys.generate(), alarm(10))) as TapOutcome.Paired
            val card = bench.cardSaw().single() as TapOutcome.Paired
            return reader.pair to card.pair
        }
    }
}
