package com.ytalarm.nfctest

import android.content.Context
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import java.io.File
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class Mode(val label: String, val help: String) {
    ALTERNATE("Alternate", "Reader mode on and off for random stretches, so two phones drift out of step: one reads while the other is a card."),
    DEFAULT("Default", "No reader mode. Android's own polling loop both reads and listens; reads arrive by foreground dispatch."),
    READER("Reader", "Reader mode stays on: this phone only reads. Put the other phone on Card."),
    CARD("Card", "Only answers as a card. Anything this phone reads is ignored."),
}

enum class Timing(val label: String, val range: LongRange) {
    FASTEST("50–200 ms", 50L..200L),
    FAST("100–300 ms", 100L..300L),
    MEDIUM("300–700 ms", 300L..700L),
    SLOW("0.7–1.5 s", 700L..1500L),
}

/** The test's state, shared by the screen, the reader and the card service (all in one process). */
object Lab {
    private const val TAG = "NfcTest"
    private val clock = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")
    private val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")

    /**
     * The log, also kept in a file so it outlives the phone's logcat buffer (OxygenOS fills it in minutes).
     * experiments/nfc-test/pull-logs.sh prints it from every connected phone.
     */
    @Volatile private var file: File? = null
    private val writer = Executors.newSingleThreadExecutor()
    private const val FILE_MAX = 1_000_000L

    /** Called by the Application, before anything logs. */
    fun init(context: Context) {
        file = File(context.createDeviceProtectedStorageContext().filesDir, "nfc-log.txt")
    }

    private val _log = MutableStateFlow<List<String>>(emptyList())
    val log: StateFlow<List<String>> = _log.asStateFlow()

    val mode = MutableStateFlow(Mode.ALTERNATE)
    val timing = MutableStateFlow(Timing.MEDIUM)

    /**
     * Android 15+: while this phone is only a card (Card mode, or Alternate's card stretches), turn its polling off
     * with setDiscoveryTechnology, so Android's own polling loop doesn't grab the other phone.
     */
    val quietCard = MutableStateFlow(false)

    /** Whether the lock screen is up (even hidden behind our screen): a locked phone can't read, only answer as a card. */
    val locked = MutableStateFlow(false)

    private val _armed = MutableStateFlow(false)
    val armed: StateFlow<Boolean> = _armed.asStateFlow()

    private val _result = MutableStateFlow<String?>(null)
    val result: StateFlow<String?> = _result.asStateFlow()

    @Volatile private var armedAt = 0L

    /** Who we last confirmed with, and when (elapsedRealtime): the card repeats its finish for them for GRACE_MS. */
    @Volatile private var lastPeer: String? = null
    @Volatile private var lastConfirmAt = 0L
    const val GRACE_MS = 10_000L

    /** The peer we confirmed with in the last GRACE_MS, if still armed is false; else null. */
    fun confirmedPeer(): String? =
        lastPeer.takeIf { !_armed.value && SystemClock.elapsedRealtime() - lastConfirmAt < GRACE_MS }

    /** When this phone first touched the other one since arming (elapsedRealtime), or 0. */
    @Volatile private var contactAt = 0L

    /** A read is in progress: Alternate keeps reader mode on until it ends. */
    @Volatile var readerBusy = false

    /** A card exchange is in progress (elapsedRealtime): Alternate keeps reader mode off until then. */
    @Volatile var cardBusyUntil = 0L

    /** How long each kind of NFC call took since arming: count, total ms, max ms. */
    private val calls = linkedMapOf<String, LongArray>()

    fun log(text: String) {
        Log.i(TAG, text)
        val line = "${LocalTime.now().format(clock)}  $text"
        _log.update { (listOf(line) + it).take(400) }
        val f = file ?: return
        val stamped = "${LocalDateTime.now().format(stamp)}  $text\n"
        writer.execute {
            runCatching {
                if (f.length() > FILE_MAX) f.renameTo(File(f.parentFile, f.name + ".old"))
                f.appendText(stamped)
            }.onFailure { Log.w(TAG, "log file", it) }
        }
    }

    fun clearLog() = _log.update { emptyList() }

    fun arm() {
        synchronized(this) { calls.clear() }
        armedAt = SystemClock.elapsedRealtime()
        contactAt = 0L
        lastPeer = null
        _result.value = null
        _armed.value = true
        val m = mode.value
        val quiet = if (quietCard.value && m in QUIET_MODES) ", no polling while a card" else ""
        val lock = if (locked.value) " (LOCKED: can't read)" else ""
        log("armed: ${m.label}" + (if (m == Mode.ALTERNATE) " ${timing.value.label}" else "") + quiet + lock)
    }

    fun disarm(why: String) {
        if (!_armed.compareAndSet(expect = true, update = false)) return
        log("disarmed: $why")
        logSwitches()
    }

    /** The other phone showed up (a read began, or a reader selected our card). Only the first since arming counts. */
    @Synchronized
    fun contact(role: String) {
        if (!_armed.value || contactAt != 0L) return
        contactAt = SystemClock.elapsedRealtime()
        log("first contact, as $role, %.1f s after arming".format((contactAt - armedAt) / 1000.0))
    }

    fun confirmed(context: Context, role: String, peer: String, exchangeMs: Long) {
        if (!_armed.compareAndSet(expect = true, update = false)) return
        val now = SystemClock.elapsedRealtime()
        lastPeer = peer
        lastConfirmAt = now
        val sinceContact = (now - (contactAt.takeIf { it != 0L } ?: now)) / 1000.0
        val sinceArmed = (now - armedAt) / 1000.0
        val text = "CONFIRMED as $role with $peer: %.2f s after first contact (%.1f s after arming); the exchange took $exchangeMs ms"
            .format(sinceContact, sinceArmed)
        _result.value = text
        log(text)
        logSwitches()
        context.getSystemService(Vibrator::class.java)
            ?.vibrate(VibrationEffect.createOneShot(400, VibrationEffect.DEFAULT_AMPLITUDE))
    }

    /** Runs one NFC call ("reader on", "polling off"...) and counts how long it took. */
    inline fun <T> timed(name: String, call: () -> T): T {
        val t = SystemClock.elapsedRealtime()
        try {
            return call()
        } finally {
            recordCall(name, SystemClock.elapsedRealtime() - t)
        }
    }

    @Synchronized
    fun recordCall(name: String, ms: Long) {
        val c = calls.getOrPut(name) { LongArray(3) }
        c[0]++
        c[1] += ms
        c[2] = maxOf(c[2], ms)
    }

    @Synchronized
    private fun logSwitches() {
        if (calls.isEmpty()) return
        log("calls: " + calls.entries.joinToString("; ") { (name, c) -> "$name ${c[0]}×, avg ${c[1] / c[0]} ms (max ${c[2]})" })
    }

    val QUIET_MODES = setOf(Mode.ALTERNATE, Mode.CARD)
}
