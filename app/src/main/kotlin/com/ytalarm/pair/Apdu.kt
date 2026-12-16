package com.ytalarm.pair

import java.io.ByteArrayOutputStream

/**
 * The frames a tap's messages travel in: ISO 7816-4 short APDUs, what NFC card emulation carries. The reader sends a
 * command (at most 255 bytes of data), the card answers (at most 254 bytes, then a two-byte status word).
 */
internal object Apdu {
    /**
     * The app's ID, which a reader selects first: F0 (proprietary) + "YTALARMP". Not the one the throwaway
     * NFC test app used ("YTALARM"), so both could be installed on one phone without Android asking which answers.
     */
    val AID: ByteArray = byteArrayOf(0xF0.toByte()) + "YTALARMP".encodeToByteArray()

    const val CLA = 0x80
    const val INS_SELECT = 0xA4
    const val INS_ABORT = 0x0F
    const val INS_PAIR_HELLO = 0x20
    const val INS_PAIR_PUT = 0x22
    const val INS_PAIR_GET = 0x24
    const val INS_PAIR_FINISH = 0x26
    const val INS_TAP_HELLO = 0x30
    const val INS_TAP_FINISH = 0x32

    const val SW_OK = 0x9000
    /** "Conditions of use not satisfied": not armed for this, or a step out of order. */
    const val SW_NOT_ARMED = 0x6985
    /** "Security status not satisfied": a proof didn't check out. */
    const val SW_BAD_PROOF = 0x6982
    /** "Referenced data not found": the reader's pair isn't this phone's. */
    const val SW_NOT_PAIRED = 0x6A88
    /** "Incorrect data": a message that doesn't parse. */
    const val SW_MALFORMED = 0x6A80
    const val SW_UNKNOWN = 0x6D00

    const val MAX_COMMAND_DATA = 255
    const val MAX_RESPONSE_BODY = 254

    val SELECT: ByteArray = byteArrayOf(0x00, INS_SELECT.toByte(), 0x04, 0x00, AID.size.toByte()) + AID + 0x00

    fun command(ins: Int, data: ByteArray): ByteArray {
        require(data.size <= MAX_COMMAND_DATA) { "${data.size} bytes is too much for one command" }
        return byteArrayOf(CLA.toByte(), ins.toByte(), 0, 0, data.size.toByte()) + data + 0x00
    }

    /** A command's instruction byte, or -1 when it's too short to have one. */
    fun ins(command: ByteArray) = if (command.size >= 4) command[1].toInt() and 0xFF else -1

    /** A command's data, or null when its length byte doesn't match its size. */
    fun data(command: ByteArray): ByteArray? {
        if (command.size <= 5) return if (command.size >= 4) ByteArray(0) else null
        val lc = command[4].toInt() and 0xFF
        if (command.size != 5 + lc && command.size != 6 + lc) return null
        return command.copyOfRange(5, 5 + lc)
    }

    fun ok(body: ByteArray = ByteArray(0)): ByteArray {
        check(body.size <= MAX_RESPONSE_BODY) { "${body.size} bytes is too much for one answer" }
        return status(body, SW_OK)
    }

    fun status(sw: Int) = status(ByteArray(0), sw)

    private fun status(body: ByteArray, sw: Int) = body + byteArrayOf((sw shr 8).toByte(), sw.toByte())

    /** An answer's status word, or -1 when it's too short to have one. */
    fun sw(response: ByteArray) =
        if (response.size < 2) -1
        else ((response[response.size - 2].toInt() and 0xFF) shl 8) or (response.last().toInt() and 0xFF)

    fun body(response: ByteArray): ByteArray = response.copyOf(maxOf(0, response.size - 2))
}

/** A message that doesn't parse: too short, too long, or a field out of range. */
internal class Malformed : Exception()

/** Builds a message: bytes, numbers, and length-prefixed fields. */
internal class MessageWriter {
    private val out = ByteArrayOutputStream()

    fun u8(v: Int) = apply {
        require(v in 0..0xFF)
        out.write(v)
    }

    fun u16(v: Int) = apply {
        require(v in 0..0xFFFF)
        out.write(v shr 8)
        out.write(v and 0xFF)
    }

    fun int(v: Int) = apply { u16(v ushr 16).u16(v and 0xFFFF) }

    fun bytes(b: ByteArray) = apply { out.write(b) }

    /** [b] after a one-byte length. */
    fun field(b: ByteArray) = apply { u8(b.size).bytes(b) }

    fun build(): ByteArray = out.toByteArray()
}

/** Reads a message that MessageWriter built; anything out of place throws [Malformed]. */
internal class MessageReader(private val b: ByteArray) {
    private var at = 0

    fun u8(): Int {
        if (at >= b.size) throw Malformed()
        return b[at++].toInt() and 0xFF
    }

    fun u16() = (u8() shl 8) or u8()

    fun int() = (u16() shl 16) or u16()

    fun bytes(n: Int): ByteArray {
        if (n < 0 || at + n > b.size) throw Malformed()
        return b.copyOfRange(at, at + n).also { at += n }
    }

    fun field(): ByteArray = bytes(u8())

    /** Checks that nothing is left over. */
    fun end() {
        if (at != b.size) throw Malformed()
    }
}
