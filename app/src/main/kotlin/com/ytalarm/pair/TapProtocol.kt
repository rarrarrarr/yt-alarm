package com.ytalarm.pair

/**
 * What two phones say when touched (docs/two-phone-plan.md). One reads ([TapReader]), the other answers as a
 * contactless card ([TapCard]); neither knows which it will be, so both are armed the same way and either side can
 * run.
 *
 * Every exchange starts the same, in every version:
 *  - SELECT the app's AID → [version, mode]. The reader stops there when the versions or modes don't match, and
 *    sends ABORT [its version, its mode] so the card can say so too. These two messages never change.
 *
 * Pairing ("Send my alarm" on one phone, "Get an alarm" on the other):
 *  - PAIR_HELLO mode, public key, name, alarm size (if the reader sends) →
 *    public key, name, alarm size (if the card sends), card's proof
 *  - PAIR_PUT index + part (reader sends), or PAIR_GET index → part (card sends), until the alarm is across
 *  - PAIR_FINISH reader's proof → OK
 *
 * Each side derives the pair key from ECDH and the hello messages; each proof covers the hello messages and the
 * alarm as sent, so both phones know they hold the same key and the same alarm.
 *
 * A tap between paired phones (stop or snooze):
 *  - TAP_HELLO pair ID, reader's nonce, reader's fields → card's nonce, card's fields, card's proof
 *  - TAP_FINISH reader's proof → OK
 *
 * The fields are the action ([Action]), the ring ID and the alarm hash.
 *
 * The card confirms one step before the reader, so a link lost just then leaves the reader unconfirmed. For
 * [REPEAT_MS] after confirming, the card answers the same phone again, as it did, though no longer armed.
 */
object TapProtocol {
    /** Raised whenever a message changes. Phones with different versions say so, instead of failing oddly. */
    const val VERSION = 1

    /** How long a card answers the phone it just confirmed with again (docs/two-phone-plan.md). */
    const val REPEAT_MS = 10_000L

    /** The largest alarm "Send my alarm" sends: the settings are a few KB at most. */
    const val MAX_ALARM = 16 * 1024

    /** How much of the alarm one message carries. */
    internal const val PART = 240

    /** The most of a name that's sent, in UTF-8 bytes. */
    internal const val MAX_NAME = 32

    /** The most of a ring ID or alarm hash that's sent, in bytes. */
    internal const val MAX_FIELD = 64

    /** [name] cut to [MAX_NAME] UTF-8 bytes, without splitting a character. */
    internal fun nameBytes(name: String): ByteArray {
        var end = name.length
        while (name.substring(0, end).encodeToByteArray().size > MAX_NAME) {
            end = name.offsetByCodePoints(end, -1)
        }
        return name.substring(0, end).encodeToByteArray()
    }
}

/** What a phone is armed to do, as the SELECT answer says. */
enum class Mode(internal val code: Int) {
    NONE(0),
    SEND(1),
    RECEIVE(2),
    TAP(3),
    ;

    /** Whether a phone in this mode can run an exchange with one in [other]. */
    fun matches(other: Mode) = when (this) {
        NONE -> false
        SEND -> other == RECEIVE
        RECEIVE -> other == SEND
        TAP -> other == TAP
    }

    internal companion object {
        fun of(code: Int) = entries.firstOrNull { it.code == code }
    }
}

/** What a tap does to both phones. */
enum class Action(internal val code: Int) {
    STOP(1),
    SNOOZE(2),
    ;

    internal companion object {
        fun of(code: Int) = entries.firstOrNull { it.code == code }

        /**
         * What a tap between a phone that chose [a] and one that chose [b] does: snooze if either chose it, since
         * snooze is picked on purpose (the ring screen's Snooze button) and stop is what a tap does otherwise.
         */
        fun resolve(a: Action, b: Action) = if (a == SNOOZE || b == SNOOZE) SNOOZE else STOP
    }
}

/** The other phone of a pair: its [name], and the [key] the two derived when they paired. */
class PairedPhone(val name: String, key: ByteArray) {
    private val k = key.copyOf()

    val key: ByteArray get() = k.copyOf()

    /** The pair's public ID: the same on both phones. */
    internal val id: ByteArray = PairCrypto.pairId(k)

    override fun equals(other: Any?) = other is PairedPhone && other.name == name && other.k.contentEquals(k)

    override fun hashCode() = 31 * name.hashCode() + k.contentHashCode()

    override fun toString() = "PairedPhone($name)"
}

/** What a phone is ready to do when touched to another. Both phones' screens arm them; either may end up the card. */
sealed interface Armed {
    val mode: Mode

    /** "Send my alarm": [alarm] is the alarm's shared settings, encoded; [name] is this phone's, for the other. */
    class Send(val name: String, val keys: PairingKeys, alarm: ByteArray) : Armed {
        val alarm: ByteArray = alarm.copyOf()
        override val mode get() = Mode.SEND

        init {
            require(alarm.size in 1..TapProtocol.MAX_ALARM) { "an alarm of ${alarm.size} bytes" }
        }
    }

    /** "Get an alarm": replaces this phone's alarm once paired; the screen has asked first. */
    class Receive(val name: String, val keys: PairingKeys) : Armed {
        override val mode get() = Mode.RECEIVE
    }

    /**
     * A tap with [pair]: [action] is what this phone chose, [ringId] its ring (null when it isn't ringing), and
     * [alarmHash] its alarm's shared settings, hashed, so each phone learns whether the other's alarm differs.
     */
    class Tap(val pair: PairedPhone, val action: Action, val ringId: String?, alarmHash: ByteArray) : Armed {
        val alarmHash: ByteArray = alarmHash.copyOf()
        override val mode get() = Mode.TAP

        init {
            require(alarmHash.size <= TapProtocol.MAX_FIELD)
            require((ringId?.encodeToByteArray()?.size ?: 0) <= TapProtocol.MAX_FIELD)
        }
    }
}

/** How an exchange ended, for this phone. */
sealed interface TapOutcome {
    /**
     * Paired with [pair]. [alarm] is the alarm it sent, on the phone that got one (null on the sender). [repeat]: the
     * card answering a reader that missed its last OK; it was paired already.
     */
    class Paired(val pair: PairedPhone, val alarm: ByteArray?, val repeat: Boolean = false) : TapOutcome

    /**
     * A confirmed tap: both phones do [action]. [theirRingId] and [theirAlarmHash] are the other phone's. [repeat]:
     * as for [Paired]; the card acted on this tap already.
     */
    class Tapped(
        val action: Action,
        val theirRingId: String?,
        val theirAlarmHash: ByteArray,
        val repeat: Boolean = false,
    ) : TapOutcome

    /** The other phone runs the app but isn't armed (not on a tap screen, or not ringing). Reader only. */
    data object OtherNotReady : TapOutcome

    /** The other phone answered, but not as the app does: it doesn't have it, or it's a payment card. Reader only. */
    data object NotOurApp : TapOutcome

    /** Both armed, but not for each other: both sending, both getting, or one pairing while the other taps. */
    data class Mismatch(val ours: Mode, val theirs: Mode) : TapOutcome

    /** The other phone runs another version of the protocol: one of the two needs an update. */
    data class OtherVersion(val theirs: Int) : TapOutcome

    /** Both armed to tap, but paired with other phones. */
    data object NotPaired : TapOutcome

    /** A proof didn't check out: a corrupted message, or a phone pretending. */
    data object BadProof : TapOutcome

    /**
     * The link ended during [step]: on the reader the message it was sending (select, hello, data or finish), on the
     * card the exchange it had answered the hello of (pairing or tap). Retrying is up to the people holding the phones.
     */
    data class LinkLost(val step: String) : TapOutcome

    /** A message that didn't parse. */
    data object Malformed : TapOutcome
}
