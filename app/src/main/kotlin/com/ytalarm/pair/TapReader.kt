package com.ytalarm.pair

import java.io.IOException

/** A link to the other phone's card: sends one command, returns the answer, throws IOException when the link is lost. */
fun interface CardLink {
    fun transceive(command: ByteArray): ByteArray
}

/** The reader's side of a tap (TapProtocol). Blocking: run it off the main thread. */
object TapReader {
    /** Runs one exchange with the card at the end of [link], armed as [armed]. [version] is for tests. */
    fun exchange(armed: Armed, link: CardLink, version: Int = TapProtocol.VERSION): TapOutcome {
        var step = "select"
        fun send(ins: Int, data: ByteArray) = link.transceive(Apdu.command(ins, data))
        return try {
            val select = link.transceive(Apdu.SELECT)
            if (Apdu.sw(select) != Apdu.SW_OK) return TapOutcome.NotOurApp
            val r = MessageReader(Apdu.body(select))
            val theirVersion = r.u8()
            val theirMode = r.u8()
            // Tells an armed card why the reader stops here, so its screen can say so too.
            fun abort() {
                if (theirMode != Mode.NONE.code) send(Apdu.INS_ABORT, byteArrayOf(version.toByte(), armed.mode.code.toByte()))
            }
            if (theirVersion != version) {
                abort()
                return TapOutcome.OtherVersion(theirVersion)
            }
            val mode = Mode.of(theirMode) ?: throw Malformed()
            if (mode == Mode.NONE) return TapOutcome.OtherNotReady
            if (!armed.mode.matches(mode)) {
                abort()
                return TapOutcome.Mismatch(armed.mode, mode)
            }
            when (armed) {
                is Armed.Tap -> tap(armed, ::send) { step = it }
                is Armed.Send -> pair(armed.name, armed.keys, armed.alarm, ::send) { step = it }
                is Armed.Receive -> pair(armed.name, armed.keys, null, ::send) { step = it }
            }
        } catch (_: IOException) {
            TapOutcome.LinkLost(step)
        } catch (_: Malformed) {
            TapOutcome.Malformed
        }
    }

    private fun pair(
        name: String,
        keys: PairingKeys,
        outgoing: ByteArray?,
        send: (Int, ByteArray) -> ByteArray,
        at: (String) -> Unit,
    ): TapOutcome {
        at("hello")
        val hello = MessageWriter()
            .u8((if (outgoing != null) Mode.SEND else Mode.RECEIVE).code)
            .field(keys.public)
            .field(TapProtocol.nameBytes(name))
            .u16(outgoing?.size ?: 0)
            .build()
        val answer = send(Apdu.INS_PAIR_HELLO, hello)
        failure(answer)?.let { return it }
        val r = MessageReader(Apdu.body(answer))
        val cardKey = r.field()
        val cardName = r.field().decodeToString()
        val cardAlarm = r.u16()
        val cardProof = r.bytes(PairCrypto.PROOF)
        r.end()
        if (outgoing == null && cardAlarm !in 1..TapProtocol.MAX_ALARM) throw Malformed()
        if (outgoing != null && cardAlarm != 0) throw Malformed()
        val secret = PairCrypto.sharedSecret(keys, cardKey) ?: throw Malformed()
        val body = Apdu.body(answer).copyOf(Apdu.body(answer).size - PairCrypto.PROOF)
        val transcript = PairCrypto.hash(hello, body)
        val key = PairCrypto.pairKey(secret, transcript)

        at("data")
        val alarm = outgoing ?: ByteArray(cardAlarm)
        for (index in 0 until (alarm.size + TapProtocol.PART - 1) / TapProtocol.PART) {
            val from = index * TapProtocol.PART
            val to = minOf(alarm.size, from + TapProtocol.PART)
            val i = MessageWriter().u16(index).build()
            if (outgoing != null) {
                failure(send(Apdu.INS_PAIR_PUT, i + outgoing.copyOfRange(from, to)))?.let { return it }
            } else {
                val part = send(Apdu.INS_PAIR_GET, i)
                failure(part)?.let { return it }
                val bytes = Apdu.body(part)
                if (bytes.size != to - from) throw Malformed()
                bytes.copyInto(alarm, from)
            }
        }
        val cardSent = if (outgoing == null) alarm else ByteArray(0)
        if (!PairCrypto.same(cardProof, PairCrypto.proof(key, "card pair", transcript, PairCrypto.hash(cardSent)))) {
            return TapOutcome.BadProof
        }

        at("finish")
        failure(send(Apdu.INS_PAIR_FINISH, PairCrypto.proof(key, "reader pair", transcript, PairCrypto.hash(alarm))))
            ?.let { return it }
        return TapOutcome.Paired(PairedPhone(cardName, key), alarm.takeIf { outgoing == null })
    }

    private fun tap(armed: Armed.Tap, send: (Int, ByteArray) -> ByteArray, at: (String) -> Unit): TapOutcome {
        at("hello")
        val pairId = armed.pair.id
        val readerNonce = PairCrypto.nonce()
        val readerFields = TapCard.fields(armed)
        val answer = send(Apdu.INS_TAP_HELLO, pairId + readerNonce + readerFields)
        failure(answer)?.let { return it }
        val b = Apdu.body(answer)
        if (b.size < PairCrypto.NONCE + PairCrypto.PROOF) throw Malformed()
        val r = MessageReader(b)
        val cardNonce = r.bytes(PairCrypto.NONCE)
        val cardFields = r.bytes(b.size - PairCrypto.NONCE - PairCrypto.PROOF)
        val cardProof = r.bytes(PairCrypto.PROOF)
        val f = MessageReader(cardFields)
        val cardAction = Action.of(f.u8()) ?: throw Malformed()
        val cardRingId = f.field().takeIf { it.isNotEmpty() }?.decodeToString()
        val cardAlarmHash = f.field()
        f.end()

        val key = armed.pair.key
        val parts = arrayOf(pairId, readerNonce, cardNonce, readerFields, cardFields)
        if (!PairCrypto.same(cardProof, PairCrypto.proof(key, "card tap", *parts))) return TapOutcome.BadProof

        at("finish")
        failure(send(Apdu.INS_TAP_FINISH, PairCrypto.proof(key, "reader tap", *parts)))?.let { return it }
        return TapOutcome.Tapped(Action.resolve(armed.action, cardAction), cardRingId, cardAlarmHash)
    }

    /** What a refusal from the card means for this phone; null when [answer] is OK. */
    private fun failure(answer: ByteArray): TapOutcome? = when (Apdu.sw(answer)) {
        Apdu.SW_OK -> null
        Apdu.SW_NOT_ARMED -> TapOutcome.OtherNotReady
        Apdu.SW_NOT_PAIRED -> TapOutcome.NotPaired
        Apdu.SW_BAD_PROOF -> TapOutcome.BadProof
        else -> TapOutcome.Malformed
    }
}
