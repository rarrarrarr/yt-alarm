package com.ytalarm.ui.main

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ytalarm.pair.Action
import com.ytalarm.pair.Armed
import com.ytalarm.pair.PairStore
import com.ytalarm.pair.PairSync
import com.ytalarm.pair.PairedPhone
import com.ytalarm.pair.RingBeacon
import com.ytalarm.pair.TapOutcome
import com.ytalarm.pair.TapProtocol
import com.ytalarm.pair.SyncStatus
import com.ytalarm.pair.TapSupport
import com.ytalarm.pair.Taps
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The main screen's "Stop the other phone's alarm" part. [partner]: the paired phone's name, null to hide it (not
 * paired, or no NFC). [armed]: waiting for the phones to touch. [partnerRinging]: the partner is heard ringing over
 * Bluetooth (RingBeacon). [keepScreenOn]: while armed, and for the repeat window after a tap (an Android 13 card stops
 * answering with its screen off).
 */
data class PartnerStopState(
    val partner: String? = null,
    val armed: Boolean = false,
    val partnerRinging: Boolean = false,
    val message: String? = null,
    val error: Boolean = false,
    val keepScreenOn: Boolean = false,
    /** Whether the two alarms still match (PairSync); null when unknown. */
    val sync: SyncStatus? = null,
)

/**
 * Stopping the paired phone's alarm from this one, which isn't ringing (docs/two-phone-plan.md, step 7). The phone is
 * armed to tap only when asked, and for [ARM_MS] at most: while an app has reader mode on, the phone can't pay by tap.
 * The other phone does what the tap says (its own TapStop): stop, or snooze if it chose that.
 *
 * While the screen is in front it listens for the partner ringing over Bluetooth (RingBeacon), and while it hears it,
 * the phone is armed by itself, with no time limit. The button stays, for a partner that isn't heard (no Bluetooth,
 * "Nearby devices" not allowed, Android before 12).
 */
@HiltViewModel
class PartnerStopViewModel @Inject constructor(
    private val taps: Taps,
    private val pairs: PairStore,
    private val beacon: RingBeacon,
    private val sync: PairSync,
) : ViewModel() {
    private val _state = MutableStateFlow(PartnerStopState())
    val state: StateFlow<PartnerStopState> = _state.asStateFlow()

    private var partner: PairedPhone? = null

    // This phone's alarm, hashed, for the other phone to compare (PairSync). Kept up to date: arming can't wait.
    private var alarmHash = ByteArray(0)

    /** What this screen armed the phone with, so it never disarms another's (a ring that started meanwhile). */
    private var armedAs: Armed.Tap? = null
    private var timeout: Job? = null
    private var window: Job? = null

    /** Armed because the partner was heard ringing, not by the button: disarmed when it no longer is. */
    private var auto = false

    /** The key the screen listens with while in front ([resumed]), null while it isn't. */
    private var watching: ByteArray? = null
    private var resumed = false

    init {
        viewModelScope.launch {
            pairs.changes.collect {
                val p = if (taps.support == TapSupport.NONE) null else pairs.get()?.phone
                partner = p
                if (p == null) disarm()
                _state.update { it.copy(partner = p?.name) }
                watch()
            }
        }
        viewModelScope.launch { taps.outcomes.collect(::handle) }
        viewModelScope.launch {
            sync.changes.onStart { emit(Unit) }.collect {
                alarmHash = sync.localHash()
                val status = sync.status()
                _state.update { it.copy(sync = status) }
            }
        }
        viewModelScope.launch {
            beacon.partnerRinging.collect { ringing ->
                _state.update { it.copy(partnerRinging = ringing) }
                if (ringing && armedAs == null && partner != null && resumed) {
                    arm(timeLimit = false)
                    auto = true
                } else if (!ringing && auto) {
                    disarm()
                    _state.update { it.copy(keepScreenOn = false) }
                }
            }
        }
    }

    /** The screen is in front: listens for the partner ringing. */
    fun resumed() {
        resumed = true
        watch()
        if (beacon.partnerRinging.value && armedAs == null && partner != null) {
            arm(timeLimit = false)
            auto = true
        }
    }

    /** The screen is no longer in front: stops listening, and disarms if it armed by itself. */
    fun paused() {
        resumed = false
        watch()
        if (auto) disarm()
    }

    /** Listens with the partner's key while in front and paired; stops otherwise. */
    private fun watch() {
        val key = partner?.key?.takeIf { resumed }
        if (watching != null && !(key != null && key.contentEquals(watching))) {
            beacon.unwatch()
            watching = null
        }
        if (key != null && watching == null) {
            beacon.watch(key)
            watching = key
        }
    }

    /** The button: waits for the phones to touch, for [ARM_MS] at most. */
    fun arm() = arm(timeLimit = true)

    private fun arm(timeLimit: Boolean) {
        val p = partner ?: return
        // No ring ID: this phone isn't ringing.
        val a = Armed.Tap(p, Action.STOP, null, alarmHash)
        taps.arm(a)
        armedAs = a
        auto = false
        window?.cancel()
        timeout?.cancel()
        if (timeLimit) timeout = viewModelScope.launch {
            delay(ARM_MS)
            disarm()
            _state.update { it.copy(message = null, keepScreenOn = false) }
        }
        _state.update { it.copy(armed = true, message = null, error = false, keepScreenOn = true) }
    }

    fun cancel() {
        disarm()
        _state.update { it.copy(message = null, error = false, keepScreenOn = false) }
    }

    private fun disarm() {
        if (armedAs != null && taps.armed.value === armedAs) taps.disarm()
        armedAs = null
        auto = false
        timeout?.cancel()
        timeout = null
        _state.update { it.copy(armed = false) }
    }

    override fun onCleared() {
        paused()
        disarm()
    }

    private fun handle(o: TapOutcome) {
        // Not armed here (the ring screen's tap, or the pairing screen's), or a repeat after this screen's tap.
        if (armedAs == null) return
        val name = partner?.name ?: return
        val text = when (o) {
            is TapOutcome.Tapped -> {
                val theirs = o.theirAlarmHash
                viewModelScope.launch { sync.heard(theirs) }
                // Two phones touched, neither ringing: nothing to stop.
                if (o.theirRingId == null) {
                    "$name isn't ringing."
                } else {
                    done("${if (o.action == Action.SNOOZE) "Snoozed" else "Stopped"} $name's alarm.")
                    return
                }
            }
            TapOutcome.OtherNotReady -> "$name isn't ringing."
            TapOutcome.NotPaired -> "That phone isn't $name: it's paired with another."
            is TapOutcome.Mismatch -> "The other phone is pairing, not ringing."
            is TapOutcome.OtherVersion -> "The phones have different versions of YT Alarm. Update both."
            TapOutcome.NotOurApp -> "That phone doesn't have YT Alarm, or it answered as a payment card."
            is TapOutcome.LinkLost, TapOutcome.BadProof, TapOutcome.Malformed ->
                "The phones lost touch too soon. Hold them together again."
            is TapOutcome.Paired -> return
        }
        _state.update { it.copy(message = text, error = true) }
    }

    /** The tap went through: disarmed, the screen kept on for the repeat window. */
    private fun done(text: String) {
        disarm()
        _state.update { it.copy(message = text, error = false, keepScreenOn = true) }
        window = viewModelScope.launch {
            delay(TapProtocol.REPEAT_MS)
            _state.update { it.copy(keepScreenOn = false) }
        }
    }

    internal companion object {
        /** How long "Stop …'s alarm" waits for the phones to touch. */
        const val ARM_MS = 60_000L
    }
}
