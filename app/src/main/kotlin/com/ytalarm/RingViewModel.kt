package com.ytalarm

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.stateIn

/** What the ring screen shows: the service's ring state (AlarmService.ring) and the snooze length. */
data class RingScreenState(val ring: AlarmService.Companion.RingState = AlarmService.Companion.RingState(), val snoozeMinutes: Int = 0)

/**
 * The ring screen's state and its buttons. The alarm itself is AlarmService's; this only follows it. The video
 * (player view or WebView) stays with RingActivity: a view mustn't outlive its activity, and a ViewModel can.
 */
class RingViewModel(app: Application) : AndroidViewModel(app) {
    // The snooze length the ring started with (AlarmService.ringSettings), or else read here: it can't change while
    // the alarm rings. 0 until known; the Snooze button is off until the ring is ready anyway.
    private val snoozeMinutes = MutableStateFlow(AlarmService.instance?.ringSettings?.snoozeMinutes ?: 0)

    init {
        if (snoozeMinutes.value == 0) viewModelScope.launch { snoozeMinutes.value = AlarmScheduler.settings(app).snoozeMinutes }
    }

    val state: StateFlow<RingScreenState> = combine(AlarmService.ring, snoozeMinutes) { ring, minutes -> RingScreenState(ring, minutes) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), RingScreenState(AlarmService.ring.value, snoozeMinutes.value))

    /**
     * STOP. False, doing nothing, while steps are left to walk (the button is off then, but a click can still be
     * sent: accessibility tools) or the ring hasn't fully started (AlarmService.ready, a few milliseconds).
     */
    fun stop(): Boolean {
        if (AlarmService.instance?.stopAllowed == false) return false
        AlarmService.stop(getApplication())
        return true
    }

    /** Snooze. False, doing nothing, while it needs steps walked first (as [stop]). */
    fun snooze(): Boolean {
        if (AlarmService.instance?.snoozeAllowed == false) return false
        AlarmService.snooze(getApplication())
        return true
    }

    companion object {
        /** Makes it with the screen's Application (see ScreenViewModel.app). */
        val Factory = viewModelFactory { initializer { RingViewModel(this[APPLICATION_KEY]!!) } }
    }
}
