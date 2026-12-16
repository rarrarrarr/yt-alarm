package com.ytalarm.nfctest

import android.content.Context
import android.nfc.Tag
import android.nfc.tech.IsoDep
import android.os.SystemClock
import java.security.MessageDigest

/** The reader's side of the tap (Protocol). Blocking: call it off the main thread. */
object Reader {
    fun exchange(context: Context, tag: Tag, role: String) {
        val iso = IsoDep.get(tag)
        if (iso == null) {
            Lab.log("$role: read a tag without IsoDep (${tag.techList.joinToString { it.substringAfterLast('.') }})")
            return
        }
        if (!Lab.armed.value) {
            Lab.log("$role: read something while not armed; ignored")
            return
        }
        Lab.contact(role)
        Lab.readerBusy = true
        val t0 = SystemClock.elapsedRealtime()
        fun ms() = SystemClock.elapsedRealtime() - t0
        try {
            Lab.log("$role: found a card, connecting")
            iso.connect()
            iso.timeout = 2000
            val select = iso.transceive(Protocol.selectApdu())
            if (!Protocol.isOk(select)) {
                val why = when (Protocol.status(select)) {
                    "6985" -> " (it isn't armed)"
                    "6A82" -> " (no such app: not running the test app?)"
                    else -> ""
                }
                Lab.log("$role: the other phone answered ${Protocol.status(select)} to SELECT$why")
                return
            }
            val peer = Protocol.body(select).decodeToString()
            val nR = Protocol.nonce()
            val hello = iso.transceive(Protocol.command(Protocol.INS_HELLO, nR + Protocol.myName()))
            if (!Protocol.isOk(hello)) {
                Lab.log("$role: $peer answered ${Protocol.status(hello)} to HELLO")
                return
            }
            val b = Protocol.body(hello)
            val nC = b.copyOfRange(0, Protocol.NONCE)
            val macC = b.copyOfRange(Protocol.NONCE, b.size)
            if (!MessageDigest.isEqual(macC, Protocol.mac("card", nR, nC))) {
                Lab.log("$role: $peer's proof failed the check")
                return
            }
            val finish = iso.transceive(Protocol.command(Protocol.INS_FINISH, Protocol.mac("reader", nC, nR)))
            if (!Protocol.isOk(finish)) {
                Lab.log("$role: $peer rejected our proof (${Protocol.status(finish)})")
                return
            }
            Lab.confirmed(context, role, peer, ms())
        } catch (e: Exception) {
            Lab.log("$role: link lost after ${ms()} ms: ${e.javaClass.simpleName}${e.message?.let { ": $it" } ?: ""}")
        } finally {
            runCatching { iso.close() }
            Lab.readerBusy = false
        }
    }
}
