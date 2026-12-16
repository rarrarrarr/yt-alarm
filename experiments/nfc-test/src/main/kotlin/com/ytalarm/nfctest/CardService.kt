package com.ytalarm.nfctest

import android.app.KeyguardManager
import android.nfc.cardemulation.HostApduService
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import java.security.MessageDigest

/** The card's side of the tap (Protocol). Android starts it when a reader selects our AID, even with the app closed. */
class CardService : HostApduService() {
    private var nR: ByteArray? = null
    private var nC: ByteArray? = null
    private var peer = "?"
    private var startedAt = 0L

    /**
     * This exchange is a repeat for a reader that missed our last OK: the card confirms before sending it, so a link
     * lost just then leaves the reader unconfirmed. Within Lab.GRACE_MS of confirming, the same reader may finish again.
     */
    private var repeat = false

    override fun processCommandApdu(apdu: ByteArray, extras: Bundle?): ByteArray {
        Lab.cardBusyUntil = SystemClock.elapsedRealtime() + 1500
        if (apdu.size < 4) return Protocol.UNKNOWN
        return when (apdu[1].toInt() and 0xFF) {
            0xA4 -> select()
            Protocol.INS_HELLO -> hello(Protocol.data(apdu))
            Protocol.INS_FINISH -> finish(Protocol.data(apdu))
            else -> Protocol.UNKNOWN
        }
    }

    private fun select(): ByteArray {
        reset()
        val screen = screenState()
        if (!Lab.armed.value) {
            if (Lab.confirmedPeer() == null) {
                Lab.log("card: selected by a reader, but not armed ($screen)")
                return Protocol.NOT_ARMED
            }
            repeat = true
        } else {
            Lab.contact("card")
        }
        startedAt = SystemClock.elapsedRealtime()
        Lab.log("card: selected by a reader" + (if (repeat) " after confirming; may be a repeat" else "") + " ($screen)")
        return Protocol.myName() + Protocol.OK
    }

    private fun hello(d: ByteArray): ByteArray {
        if (startedAt == 0L || d.size < Protocol.NONCE) return Protocol.NOT_ARMED
        val r = d.copyOf(Protocol.NONCE)
        val c = Protocol.nonce()
        val name = d.copyOfRange(Protocol.NONCE, d.size).decodeToString()
        if (repeat && name != Lab.confirmedPeer()) {
            // Only the reader we confirmed with gets a repeat. (By name here; a real version would use the paired key.)
            Lab.log("card: $name isn't the reader we just confirmed with; not armed")
            reset()
            return Protocol.NOT_ARMED
        }
        nR = r
        nC = c
        peer = name
        return c + Protocol.mac("card", r, c) + Protocol.OK
    }

    private fun finish(d: ByteArray): ByteArray {
        val r = nR
        val c = nC
        if (r == null || c == null) return Protocol.NOT_ARMED
        if (!MessageDigest.isEqual(d, Protocol.mac("reader", c, r))) {
            Lab.log("card: $peer's proof failed the check")
            reset()
            return Protocol.BAD_PROOF
        }
        if (repeat) {
            Lab.log("card: repeated the finish for $peer, which missed our OK last time")
        } else {
            Lab.confirmed(this, "card", peer, SystemClock.elapsedRealtime() - startedAt)
        }
        reset()
        return Protocol.OK
    }

    override fun onDeactivated(reason: Int) {
        if (startedAt != 0L) {
            val why = if (reason == DEACTIVATION_LINK_LOSS) "link lost" else "deselected"
            Lab.log("card: $why after ${SystemClock.elapsedRealtime() - startedAt} ms, before finishing")
        }
        reset()
        // The link is over: the screen may change NFC settings now instead of waiting out cardBusyUntil.
        Lab.cardBusyUntil = 0L
    }

    private fun screenState(): String {
        val on = getSystemService(PowerManager::class.java)?.isInteractive == true
        val locked = getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
        return (if (on) "screen on" else "screen off") + if (locked) ", locked" else ""
    }

    private fun reset() {
        nR = null
        nC = null
        peer = "?"
        startedAt = 0L
        repeat = false
    }
}
