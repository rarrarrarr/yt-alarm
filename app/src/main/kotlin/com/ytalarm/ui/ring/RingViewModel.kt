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
import com.ytalarm.settings.AlarmSettingsRepository

/** What the ring screen shows: the ring's state (Ringing.state) and the snooze length. */
data class RingScreenState(val ring: RingState = RingState(), val snoozeMinutes: Int = 0)

/**
 * The ring screen's state and its buttons. The alarm itself is AlarmService's; this only follows it (Ringing). The video
 * (player view or WebView) stays with RingActivity: a view mustn't outlive its activity, and a ViewModel can.
 */
@HiltViewModel
class RingViewModel @Inject constructor(
    app: Application,
    settings: AlarmSettingsRepository,
    private val ringing: Ringing,
) : AndroidViewModel(app) {
    // The snooze length the ring started with (RingControl.ringSettings), or else read here: it can't change while
    // the alarm rings. 0 until known; the Snooze button is off until the ring is ready anyway.
    private val snoozeMinutes = MutableStateFlow(ringing.current?.ringSettings?.snoozeMinutes ?: 0)

    init {
        if (snoozeMinutes.value == 0) viewModelScope.launch { snoozeMinutes.value = settings.current().snoozeMinutes }
    }

    val state: StateFlow<RingScreenState> = combine(ringing.state, snoozeMinutes) { ring, minutes -> RingScreenState(ring, minutes) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), RingScreenState(ringing.state.value, snoozeMinutes.value))

    /**
     * STOP. False, doing nothing, while steps are left to walk (the button is off then, but a click can still be
     * sent: accessibility tools) or the ring hasn't fully started (RingControl.ready, a few milliseconds).
     */
    fun stop(): Boolean {
        if (!ringing.stopAllowed) return false
        ringing.stop()
        return true
    }

    /** Snooze. False, doing nothing, while it needs steps walked first (as [stop]). */
    fun snooze(): Boolean {
        if (!ringing.snoozeAllowed) return false
        ringing.snooze()
        return true
    }
}
