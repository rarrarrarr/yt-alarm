package com.ytalarm.pair

import com.ytalarm.pair.Apdu.SW_BAD_PROOF
import com.ytalarm.pair.Apdu.SW_MALFORMED
import com.ytalarm.pair.Apdu.SW_NOT_ARMED
import com.ytalarm.pair.Apdu.SW_NOT_PAIRED
import com.ytalarm.pair.Apdu.SW_UNKNOWN

/**
 * The card's side of a tap (TapProtocol): answers one command at a time, as Android's card emulation hands them over.
 * One for the app, not one per card service: the repeat window has to outlast the service.
 *
 * [armed] says what the phone is ready for at each SELECT; [report] hears how each exchange ended, repeats included;
 * [now] is a clock in milliseconds that doesn't jump (elapsedRealtime). [version] is for tests.
 */
class TapCard(
    private val armed: () -> Armed?,
    private val report: (TapOutcome) -> Unit,
    private val now: () -> Long,
    private val version: Int = TapProtocol.VERSION,
) {
    /** The last confirmed exchange: [reader] is the reader's public key (pairing) or the pair ID (a tap). */
    private class Confirmed(val at: Long, val armed: Armed, val reader: ByteArray)

    /** The exchange under way, from SELECT until it ends. */
    private sealed class Session {
        /** Selected: [armed] then, and the confirmed exchange a repeat could match. */
        class Selected(val armed: Armed?, val last: Confirmed?) : Session()

        class Pairing(
            val armed: Armed,
            val reader: ByteArray,
            val key: ByteArray,
            val transcript: ByteArray,
            val readerName: String,
            /** The alarm coming in, when this phone gets one; filled by PAIR_PUT. */
            val incoming: ByteArray?,
            val repeat: Boolean,
        ) : Session() {
            var received = 0
        }

        class Tapping(
            val armed: Armed.Tap,
            val readerAction: Action,
            val readerRingId: String?,
            val readerAlarmHash: ByteArray,
            val readerProof: ByteArray,
            val repeat: Boolean,
        ) : Session()
    }

    private var session: Session? = null
    private var last: Confirmed? = null

    /** Answers [command]. */
    fun process(command: ByteArray): ByteArray {
        val data = Apdu.data(command) ?: return Apdu.status(SW_MALFORMED)
        return try {
            when (Apdu.ins(command)) {
                Apdu.INS_SELECT -> select()
                Apdu.INS_ABORT -> abort(data)
                Apdu.INS_PAIR_HELLO -> pairHello(data)
                Apdu.INS_PAIR_PUT -> pairPut(data)
                Apdu.INS_PAIR_GET -> pairGet(data)
                Apdu.INS_PAIR_FINISH -> pairFinish(data)
                Apdu.INS_TAP_HELLO -> tapHello(data)
                Apdu.INS_TAP_FINISH -> tapFinish(data)
                else -> Apdu.status(SW_UNKNOWN)
            }
        } catch (_: Malformed) {
            end(TapOutcome.Malformed)
            Apdu.status(SW_MALFORMED)
        }
    }

    /** The link ended. Reports a lost link if an exchange was past its hello. */
    fun deactivated() {
        val step = when (session) {
            is Session.Pairing -> "pairing"
            is Session.Tapping -> "tap"
            else -> null
        }
        session = null
        if (step != null) report(TapOutcome.LinkLost(step))
    }

    private fun select(): ByteArray {
        val a = armed()
        val l = last?.takeIf { now() - it.at < TapProtocol.REPEAT_MS }
        session = Session.Selected(a, l)
        val mode = (a ?: l?.armed)?.mode ?: Mode.NONE
        return Apdu.ok(byteArrayOf(version.toByte(), mode.code.toByte()))
    }

    private fun abort(data: ByteArray): ByteArray {
        val s = session as? Session.Selected
        session = null
        val ours = (s?.armed ?: s?.last?.armed)?.mode ?: return Apdu.ok()
        val r = MessageReader(data)
        val theirVersion = r.u8()
        val theirMode = r.u8()
        report(
            if (theirVersion != version) TapOutcome.OtherVersion(theirVersion)
            else TapOutcome.Mismatch(ours, Mode.of(theirMode) ?: Mode.NONE),
        )
        return Apdu.ok()
    }

    private fun pairHello(data: ByteArray): ByteArray {
        val s = session as? Session.Selected ?: return Apdu.status(SW_NOT_ARMED)
        val r = MessageReader(data)
        val theirMode = Mode.of(r.u8()) ?: throw Malformed()
        val readerKey = r.field()
        val readerName = r.field().decodeToString()
        val readerAlarm = r.u16()
        r.end()

        val repeatOf = s.last?.takeIf { it.armed.mode.matches(theirMode) && PairCrypto.same(it.reader, readerKey) }
        val a = repeatOf?.armed ?: s.armed
        val keys = when (a) {
            is Armed.Send -> a.keys
            is Armed.Receive -> a.keys
            else -> null
        }
        if (a == null || keys == null || !a.mode.matches(theirMode)) {
            return notArmed(a, theirMode)
        }
        if (a is Armed.Receive && readerAlarm !in 1..TapProtocol.MAX_ALARM) throw Malformed()
        if (a is Armed.Send && readerAlarm != 0) throw Malformed()
        val secret = PairCrypto.sharedSecret(keys, readerKey) ?: throw Malformed()

        val body = MessageWriter()
            .field(keys.public)
            .field(TapProtocol.nameBytes((a as? Armed.Send)?.name ?: (a as Armed.Receive).name))
            .u16((a as? Armed.Send)?.alarm?.size ?: 0)
            .build()
        val transcript = PairCrypto.hash(data, body)
        val key = PairCrypto.pairKey(secret, transcript)
        val proof = PairCrypto.proof(key, "card pair", transcript, PairCrypto.hash((a as? Armed.Send)?.alarm ?: ByteArray(0)))
        session = Session.Pairing(
            armed = a,
            reader = readerKey,
            key = key,
            transcript = transcript,
            readerName = readerName,
            incoming = if (a is Armed.Receive) ByteArray(readerAlarm) else null,
            repeat = repeatOf != null,
        )
        return Apdu.ok(body + proof)
    }

    private fun pairPut(data: ByteArray): ByteArray {
        val s = session as? Session.Pairing ?: return Apdu.status(SW_NOT_ARMED)
        val incoming = s.incoming ?: return Apdu.status(SW_NOT_ARMED)
        val r = MessageReader(data)
        val index = r.u16()
        val part = r.bytes(data.size - 2)
        val expected = minOf(TapProtocol.PART, incoming.size - s.received)
        if (index * TapProtocol.PART != s.received || part.size != expected || expected == 0) throw Malformed()
        part.copyInto(incoming, s.received)
        s.received += part.size
        return Apdu.ok()
    }

    private fun pairGet(data: ByteArray): ByteArray {
        val s = session as? Session.Pairing ?: return Apdu.status(SW_NOT_ARMED)
        val alarm = (s.armed as? Armed.Send)?.alarm ?: return Apdu.status(SW_NOT_ARMED)
        val r = MessageReader(data)
        val from = r.u16() * TapProtocol.PART
        r.end()
        if (from >= alarm.size) throw Malformed()
        return Apdu.ok(alarm.copyOfRange(from, minOf(alarm.size, from + TapProtocol.PART)))
    }

    private fun pairFinish(data: ByteArray): ByteArray {
        val s = session as? Session.Pairing ?: return Apdu.status(SW_NOT_ARMED)
        if (s.incoming != null && s.received < s.incoming.size) return Apdu.status(SW_NOT_ARMED)
        val alarm = s.incoming ?: (s.armed as Armed.Send).alarm
        if (!PairCrypto.same(data, PairCrypto.proof(s.key, "reader pair", s.transcript, PairCrypto.hash(alarm)))) {
            end(TapOutcome.BadProof)
            return Apdu.status(SW_BAD_PROOF)
        }
        last = Confirmed(now(), s.armed, s.reader)
        end(TapOutcome.Paired(PairedPhone(s.readerName, s.key), s.incoming, s.repeat))
        return Apdu.ok()
    }

    private fun tapHello(data: ByteArray): ByteArray {
        val s = session as? Session.Selected ?: return Apdu.status(SW_NOT_ARMED)
        val r = MessageReader(data)
        val pairId = r.bytes(PairCrypto.PAIR_ID)
        val readerNonce = r.bytes(PairCrypto.NONCE)
        val readerFields = r.bytes(data.size - PairCrypto.PAIR_ID - PairCrypto.NONCE)
        val f = MessageReader(readerFields)
        val readerAction = Action.of(f.u8()) ?: throw Malformed()
        val readerRingId = f.field().takeIf { it.isNotEmpty() }?.decodeToString()
        val readerAlarmHash = f.field()
        f.end()

        val repeatOf = s.last?.takeIf { it.armed is Armed.Tap && PairCrypto.same(it.reader, pairId) }
        val a = repeatOf?.armed ?: s.armed
        if (a !is Armed.Tap) return notArmed(a, Mode.TAP)
        if (!PairCrypto.same(pairId, a.pair.id)) {
            end(TapOutcome.NotPaired)
            return Apdu.status(SW_NOT_PAIRED)
        }

        val cardNonce = PairCrypto.nonce()
        val cardFields = fields(a)
        val key = a.pair.key
        val parts = arrayOf(pairId, readerNonce, cardNonce, readerFields, cardFields)
        session = Session.Tapping(
            armed = a,
            readerAction = readerAction,
            readerRingId = readerRingId,
            readerAlarmHash = readerAlarmHash,
            readerProof = PairCrypto.proof(key, "reader tap", *parts),
            repeat = repeatOf != null,
        )
        return Apdu.ok(cardNonce + cardFields + PairCrypto.proof(key, "card tap", *parts))
    }

    private fun tapFinish(data: ByteArray): ByteArray {
        val s = session as? Session.Tapping ?: return Apdu.status(SW_NOT_ARMED)
        if (!PairCrypto.same(data, s.readerProof)) {
            end(TapOutcome.BadProof)
            return Apdu.status(SW_BAD_PROOF)
        }
        last = Confirmed(now(), s.armed, s.armed.pair.id)
        end(TapOutcome.Tapped(Action.resolve(s.readerAction, s.armed.action), s.readerRingId, s.readerAlarmHash, s.repeat))
        return Apdu.ok()
    }

    /** Not armed for a reader in [theirMode]: says so to the reader, and to this phone's screen if it is armed. */
    private fun notArmed(a: Armed?, theirMode: Mode): ByteArray {
        if (a != null) end(TapOutcome.Mismatch(a.mode, theirMode)) else session = null
        return Apdu.status(SW_NOT_ARMED)
    }

    private fun end(outcome: TapOutcome) {
        session = null
        report(outcome)
    }

    internal companion object {
        /** A tap's fields: the action, the ring ID and the alarm hash. */
        fun fields(a: Armed.Tap): ByteArray = MessageWriter()
            .u8(a.action.code)
            .field(a.ringId?.encodeToByteArray() ?: ByteArray(0))
            .field(a.alarmHash)
            .build()
    }
}
