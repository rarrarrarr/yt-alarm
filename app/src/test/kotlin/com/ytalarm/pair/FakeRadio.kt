package com.ytalarm.pair

import android.app.Activity
import android.os.SystemClock

/** An NFC radio that only records its calls, on Robolectric's clock, and keeps the reader's callback for a test to call. */
class FakeRadio(override val canQuietCard: Boolean = true) : NfcRadio {
    override var support = TapSupport.READY
    val calls = mutableListOf<Pair<String, Long>>()
    var onCard: ((CardLink) -> Unit)? = null

    private fun record(name: String) {
        calls += name to SystemClock.elapsedRealtime()
    }

    override fun readerOn(host: Activity, onCard: (CardLink) -> Unit) {
        this.onCard = onCard
        record("reader on")
    }

    override fun readerOff(host: Activity) = record("reader off")
    override fun quietCard(host: Activity) = record("quiet card")
    override fun pollingBack(host: Activity) = record("polling back")
    override fun dispatch(host: Activity, on: Boolean) = record(if (on) "dispatch on" else "dispatch off")
    fun names() = calls.map { it.first }
    fun last() = calls.last().first
}
