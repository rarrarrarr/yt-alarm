package com.ytalarm.ui.ring

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlinx.coroutines.flow.stateIn
import com.ytalarm.alarm.RingState
import com.ytalarm.alarm.Ringing
import com.ytalarm.pair.Action
import com.ytalarm.pair.TapStop
import com.ytalarm.pair.TapStopState
import com.ytalarm.pair.Taps
import com.ytalarm.settings.AlarmSettingsRepository

/** What the ring screen says about tapping the paired phone. */
enum class TapHint {
    /** Nothing: not paired, or no NFC. */
    NONE,

    /** Touch the phones to stop or snooze (RingScreenState.tapAction). */
    TAP,

    /** This phone is locked, so it can't read: one of the two must be unlocked. */
    UNLOCK,

    /** Tapped; the alarm stops or snoozes once the steps are walked ("Tapping phones needs walking too"). */
    WALK,
}

/**
 * What the ring screen shows: the ring's state (Ringing.state), the snooze length, what to say about tapping, and
 * what a tap does ([tapAction]: Snooze chooses snooze).
 */
data class RingScreenState(
    val ring: RingState = RingState(),
    val snoozeMinutes: Int = 0,
    val tap: TapHint = TapHint.NONE,
    val tapAction: Action = Action.STOP,
)

/**
 * The ring screen's state and its buttons. The alarm itself is AlarmService's; this only follows it (Ringing). The video
 * (player view or WebView) stays with RingActivity: a view mustn't outlive its activity, and a ViewModel can.
 */
@HiltViewModel
class RingViewModel @Inject constructor(
    app: Application,
    settings: AlarmSettingsRepository,
    private val ringing: Ringing,
    private val tapStop: TapStop,
    taps: Taps,
) : AndroidViewModel(app) {
    // The snooze length the ring started with (RingControl.ringSettings), or else read here: it can't change while
    // the alarm rings. 0 until known; the Snooze button is off until the ring is ready anyway.
    private val snoozeMinutes = MutableStateFlow(ringing.current?.ringSettings?.snoozeMinutes ?: 0)

    init {
        if (snoozeMinutes.value == 0) viewModelScope.launch { snoozeMinutes.value = settings.current().snoozeMinutes }
    }

    val state: StateFlow<RingScreenState> = combine(
        ringing.state, snoozeMinutes, tapStop.state, tapStop.action, taps.locked,
    ) { ring, minutes, tap, action, locked ->
        RingScreenState(ring, minutes, hint(tap, locked), action)
    }.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5_000),
        RingScreenState(ringing.state.value, snoozeMinutes.value, hint(tapStop.state.value, taps.locked.value), tapStop.action.value),
    )

    private fun hint(tap: TapStopState, locked: Boolean) = when (tap) {
        TapStopState.OFF -> TapHint.NONE
        TapStopState.ARMED -> if (locked) TapHint.UNLOCK else TapHint.TAP
        TapStopState.TAPPED -> TapHint.WALK
    }

    /**
     * STOP. False, doing nothing, while steps are left to walk (the button is off then, but a click can still be
     * sent: accessibility tools) or the ring hasn't fully started (RingControl.ready, a few milliseconds).
     */
    fun stop(): Boolean {
        if (!ringing.stopAllowed) return false
        ringing.stop()
        return true
    }

    /**
     * Snooze. False, doing nothing, while it needs steps walked first (as [stop]). Armed to tap the paired phone, the
     * first press only chooses snooze for the tap, so both phones snooze; the second ("Just this phone") snoozes this
     * one alone, for when the other isn't there; not while the other is seen ringing too (Ringing.tapNeeded).
     */
    fun snooze(): Boolean {
        if (!ringing.snoozeAllowed) return false
        if (tapStop.state.value == TapStopState.ARMED && tapStop.action.value == Action.STOP) {
            tapStop.choose(Action.SNOOZE)
            return true
        }
        if (!ringing.snoozeAloneAllowed) return false
        ringing.snooze()
        return true
    }
}
