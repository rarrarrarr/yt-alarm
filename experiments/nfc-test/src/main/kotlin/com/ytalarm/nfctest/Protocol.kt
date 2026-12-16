package com.ytalarm.nfctest

import android.os.Build
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * The tap's exchange, as ISO 7816 APDUs. The reader sends, the card answers; one tap proves both phones to each other:
 *
 *  1. SELECT our AID            → card's name
 *  2. HELLO  nR + reader's name → nC + mac("card", nR, nC)    (reader checks the card)
 *  3. FINISH mac("reader", nC, nR) → OK                       (card checks the reader)
 *
 * The key is fixed for the test. A real version would give each pair of phones its own key when they're paired.
 */
object Protocol {
    val AID = hex("F05954414C41524D")

    const val INS_HELLO = 0x10
    const val INS_FINISH = 0x12

    val OK = byteArrayOf(0x90.toByte(), 0x00)
    /** "Conditions of use not satisfied": not armed, or a step out of order. */
    val NOT_ARMED = byteArrayOf(0x69, 0x85.toByte())
    /** "Security status not satisfied": a proof didn't check out. */
    val BAD_PROOF = byteArrayOf(0x69, 0x82.toByte())
    val UNKNOWN = byteArrayOf(0x6D, 0x00)

    const val NONCE = 16
    private const val MAC = 16
    private val KEY = SecretKeySpec("yt-alarm NFC test key; not a secret".toByteArray(), "HmacSHA256")
    private val random = SecureRandom()

    fun nonce() = ByteArray(NONCE).also(random::nextBytes)

    fun mac(label: String, vararg parts: ByteArray): ByteArray {
        val m = Mac.getInstance("HmacSHA256")
        m.init(KEY)
        m.update(label.toByteArray())
        parts.forEach(m::update)
        return m.doFinal().copyOf(MAC)
    }

    fun myName(): ByteArray = Build.MODEL.toByteArray().take(32).toByteArray()

    fun selectApdu() = byteArrayOf(0x00, 0xA4.toByte(), 0x04, 0x00, AID.size.toByte()) + AID + 0x00

    fun command(ins: Int, data: ByteArray) =
        byteArrayOf(0x80.toByte(), ins.toByte(), 0x00, 0x00, data.size.toByte()) + data + 0x00

    /** A command APDU's data field. */
    fun data(apdu: ByteArray): ByteArray {
        if (apdu.size < 6) return ByteArray(0)
        val lc = apdu[4].toInt() and 0xFF
        return apdu.copyOfRange(5, minOf(apdu.size, 5 + lc))
    }

    fun isOk(response: ByteArray) = response.size >= 2 && response.takeLast(2).toByteArray().contentEquals(OK)
    fun body(response: ByteArray) = response.copyOf(maxOf(0, response.size - 2))
    fun status(response: ByteArray) = response.takeLast(2).joinToString("") { "%02X".format(it) }

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
