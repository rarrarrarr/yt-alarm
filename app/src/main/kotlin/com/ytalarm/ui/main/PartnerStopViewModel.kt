package com.ytalarm.ui.main

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ytalarm.pair.Action
import com.ytalarm.pair.Armed
import com.ytalarm.pair.PairStore
import com.ytalarm.pair.PairedPhone
import com.ytalarm.pair.TapOutcome
import com.ytalarm.pair.TapProtocol
import com.ytalarm.pair.TapSupport
import com.ytalarm.pair.Taps
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The main screen's "Stop the other phone's alarm" part. [partner]: the paired phone's name, null to hide it (not
 * paired, or no NFC). [armed]: waiting for the phones to touch. [keepScreenOn]: while armed, and for the repeat
 * window after a tap (an Android 13 card stops answering with its screen off).
 */
data class PartnerStopState(
    val partner: String? = null,
    val armed: Boolean = false,
    val message: String? = null,
    val error: Boolean = false,
    val keepScreenOn: Boolean = false,
)

/**
 * Stopping the paired phone's alarm from this one, which isn't ringing (docs/two-phone-plan.md, step 7). The phone is
 * armed to tap only when asked, and for [ARM_MS] at most: while an app has reader mode on, the phone can't pay by tap.
 * The other phone does what the tap says (its own TapStop): stop, or snooze if it chose that.
 *
 * Until the phones see each other ringing over Bluetooth (step 8), this is a button; then it can come up by itself.
 */
@HiltViewModel
class PartnerStopViewModel @Inject constructor(
    private val taps: Taps,
    private val pairs: PairStore,
) : ViewModel() {
    private val _state = MutableStateFlow(PartnerStopState())
    val state: StateFlow<PartnerStopState> = _state.asStateFlow()

    private var partner: PairedPhone? = null

    /** What this screen armed the phone with, so it never disarms another's (a ring that started meanwhile). */
    private var armedAs: Armed.Tap? = null
    private var timeout: Job? = null
    private var window: Job? = null

    init {
        viewModelScope.launch {
            pairs.changes.collect {
                val p = if (taps.support == TapSupport.NONE) null else pairs.get()?.phone
                partner = p
                if (p == null) disarm()
                _state.update { it.copy(partner = p?.name) }
            }
        }
        viewModelScope.launch { taps.outcomes.collect(::handle) }
    }

    /** Waits for the phones to touch, for [ARM_MS] at most. */
    fun arm() {
        val p = partner ?: return
        // No ring ID: this phone isn't ringing. The alarm hash comes with step 9.
        val a = Armed.Tap(p, Action.STOP, null, ByteArray(0))
        taps.arm(a)
        armedAs = a
        window?.cancel()
        timeout?.cancel()
        timeout = viewModelScope.launch {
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
        timeout?.cancel()
        timeout = null
        _state.update { it.copy(armed = false) }
    }

    override fun onCleared() = disarm()

    private fun handle(o: TapOutcome) {
        // Not armed here (the ring screen's tap, or the pairing screen's), or a repeat after this screen's tap.
        if (armedAs == null) return
        val name = partner?.name ?: return
        val text = when (o) {
            is TapOutcome.Tapped -> {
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
