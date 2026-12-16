package com.ytalarm.pair

import android.app.Activity
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.SystemClock
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.ytalarm.IoDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The phone's side of tapping phones together (docs/decisions.md): what it's armed for, the card that answers
 * other phones (through [TapCardService], whether or not a screen is up), and the reader, which needs a screen in
 * front ([attach]).
 *
 * While armed and in front, an unlocked phone alternates: reader mode on, then off (answering as a card), for random
 * stretches of 100–300 ms, so two phones drift out of step and one reads while the other answers. A locked phone only
 * answers: it can't read.
 */
@Singleton
class Taps @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val radio: NfcRadio,
    @IoDispatcher io: CoroutineDispatcher,
    private val logger: TapLogger = TapLogger {},
) {
    /** One NFC call at a time, off the main thread, so a stall doesn't freeze the screen. Tests run it in place. */
    private val nfc = if (io === Dispatchers.Unconfined) io else io.limitedParallelism(1)

    private val _armed = MutableStateFlow<Armed?>(null)

    /** What a tap does now; null when the phone isn't armed (its card answers only repeats, TapProtocol). */
    val armed: StateFlow<Armed?> = _armed.asStateFlow()

    private val _outcomes = MutableSharedFlow<TapOutcome>(extraBufferCapacity = 16)

    /** How each exchange ended, as the reader or the card. */
    val outcomes: SharedFlow<TapOutcome> = _outcomes.asSharedFlow()

    private val _locked = MutableStateFlow(false)

    /** Whether the lock screen is up (even behind a screen shown over it), as last seen by an attached screen. */
    val locked: StateFlow<Boolean> = _locked.asStateFlow()

    val support: TapSupport get() = radio.support

    fun arm(armed: Armed) {
        _armed.value = armed
        lastRing = (armed as? Armed.Tap)?.ringId
    }

    /** The ring of the last arming, for the log: a card's repeat comes once the phone is disarmed. */
    @Volatile private var lastRing: String? = null

    fun disarm() {
        _armed.value = null
    }

    // The card, on the main thread (where Android calls TapCardService).

    private val card = TapCard({ _armed.value }, ::cardEnded, SystemClock::elapsedRealtime)

    /** When the card's exchange began: its SELECT. */
    private var cardStartedAt = 0L

    /**
     * Until when (elapsedRealtime) a card exchange may still be going. Changing NFC settings mid-exchange cuts the link
     * before the last answer goes out, so the loop waits for it: until the link ends, or [CARD_BUSY_MS] after the last
     * command.
     */
    @Volatile private var cardBusyUntil = 0L

    internal fun cardCommand(command: ByteArray): ByteArray {
        cardBusyUntil = SystemClock.elapsedRealtime() + CARD_BUSY_MS
        if (Apdu.ins(command) == Apdu.INS_SELECT) cardStartedAt = SystemClock.elapsedRealtime()
        return card.process(command)
    }

    internal fun cardDeactivated() {
        card.deactivated()
        cardBusyUntil = 0L
    }

    // The reader, on the binder thread NFC calls back on.

    /** A read is under way: reader mode stays on until it ends. */
    @Volatile private var readerBusy = false

    private fun read(link: CardLink) {
        val a = _armed.value ?: return
        readerBusy = true
        try {
            val start = SystemClock.elapsedRealtime()
            val outcome = TapReader.exchange(a, link)
            emit(outcome)
            logger.log(TapEvent(outcome, reader = true, SystemClock.elapsedRealtime() - start, (a as? Armed.Tap)?.ringId))
        } finally {
            readerBusy = false
        }
    }

    private fun emit(outcome: TapOutcome) {
        _outcomes.tryEmit(outcome)
    }

    private fun cardEnded(outcome: TapOutcome) {
        emit(outcome)
        val ring = (_armed.value as? Armed.Tap)?.ringId ?: lastRing
        logger.log(TapEvent(outcome, reader = false, SystemClock.elapsedRealtime() - cardStartedAt, ring))
    }

    // The screen in front.

    /**
     * Reads while [activity] is resumed and the phone is armed. The ring screen, the pairing screen and the main
     * screen call it from onCreate.
     */
    fun attach(activity: ComponentActivity) {
        activity.lifecycle.addObserver(object : DefaultLifecycleObserver {
            private var job: Job? = null

            /** The lock state changes with the screen going off or on, and with an unlock. */
            private val lockWatcher = object : BroadcastReceiver() {
                override fun onReceive(c: Context, intent: Intent) = checkLock()
            }

            override fun onResume(owner: LifecycleOwner) {
                val filter = IntentFilter().apply {
                    addAction(Intent.ACTION_SCREEN_ON)
                    addAction(Intent.ACTION_SCREEN_OFF)
                    addAction(Intent.ACTION_USER_PRESENT)
                }
                ContextCompat.registerReceiver(activity, lockWatcher, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
                checkLock()
                job = activity.lifecycleScope.launch { run(activity) }
            }

            override fun onPause(owner: LifecycleOwner) {
                job?.cancel()
                job = null
                // Before onPause ends, as Android requires; the rest winds down on the NFC thread.
                if (dispatching) dispatch(activity, false)
                activity.unregisterReceiver(lockWatcher)
            }
        })
    }

    private fun checkLock() {
        _locked.value = context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
    }

    private var dispatching = false

    private fun dispatch(host: Activity, on: Boolean) {
        dispatching = on
        try {
            radio.dispatch(host, on)
        } catch (e: RuntimeException) {
            Log.w(TAG, "foreground dispatch ${if (on) "on" else "off"} failed", e)
        }
    }

    /**
     * While [host] is resumed (on the main thread): drives NFC whenever the phone is armed, as it's locked or not.
     * Foreground dispatch stays on the whole time, armed or not: after a tap the phones are often still touching, and
     * a read by Android's own polling would otherwise end in "no app for this tag" (seen on the OnePlus, 2026-12-15).
     */
    internal suspend fun run(host: Activity) {
        if (radio.support != TapSupport.READY) return // a screen that's resumed again rechecks (NFC turned on)
        if (!dispatching) dispatch(host, true)
        combine(_armed, _locked) { armed, locked -> (armed != null) to locked }
            .distinctUntilChanged()
            .collectLatest { (armed, locked) -> if (armed) drive(host, locked) }
    }

    /** Alternates reader mode on and off (card only when [locked]) until cancelled, then leaves NFC as it found it. */
    internal suspend fun drive(host: Activity, locked: Boolean) {
        var readerOn = false
        var quiet = false
        try {
            if (locked) {
                if (radio.canQuietCard) quiet = call("quiet card") { radio.quietCard(host) }
                awaitCancellation()
            }
            while (true) {
                if (quiet) quiet = !call("polling back") { radio.pollingBack(host) }
                readerOn = call("reader on") { radio.readerOn(host, ::read) }
                delay(stretch())
                while (readerBusy) delay(WAIT_MS)
                readerOn = !call("reader off") { radio.readerOff(host) }
                if (radio.canQuietCard) quiet = call("quiet card") { radio.quietCard(host) }
                delay(stretch())
                while (cardBusy()) delay(WAIT_MS)
            }
        } finally {
            withContext(NonCancellable) {
                // Neither link may be cut: a reader that loses it mid-exchange retries, but a card that
                // confirmed and lost its last answer leaves the other phone ringing.
                withTimeoutOrNull(WIND_DOWN_MS) {
                    while (readerBusy || cardBusy()) delay(WAIT_MS)
                }
                if (readerOn) call("reader off") { radio.readerOff(host) }
                if (quiet) call("polling back") { radio.pollingBack(host) }
            }
        }
    }

    private fun cardBusy() = SystemClock.elapsedRealtime() < cardBusyUntil

    private fun stretch() = (STRETCH_MIN_MS..STRETCH_MAX_MS).random()

    /** Makes one NFC call on the NFC thread; true when it went through. A slow one is logged: the stalls are known. */
    private suspend fun call(name: String, block: () -> Unit): Boolean = withContext(nfc) {
        val start = SystemClock.elapsedRealtime()
        try {
            block()
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: RuntimeException) {
            // NFC off mid-ring, or the activity no longer resumed: the next stretch tries again.
            Log.w(TAG, "$name failed", e)
            false
        } finally {
            val ms = SystemClock.elapsedRealtime() - start
            if (ms >= STALL_MS) Log.w(TAG, "$name took $ms ms")
        }
    }

    internal companion object {
        const val TAG = "Taps"
        const val STRETCH_MIN_MS = 100L
        const val STRETCH_MAX_MS = 300L
        const val WAIT_MS = 20L
        const val CARD_BUSY_MS = 1500L
        const val WIND_DOWN_MS = 3000L
        const val STALL_MS = 500L
    }
}
