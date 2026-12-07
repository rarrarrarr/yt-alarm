package com.ytalarm

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** What the ring screen shows: the service's ring state (AlarmService.ring) and the snooze length. */
data class RingScreenState(val ring: AlarmService.Companion.RingState = AlarmService.Companion.RingState(), val snoozeMinutes: Int = 0)

/**
 * The ring screen's state and its buttons. The alarm itself is AlarmService's; this only follows it. The video
 * (player view or WebView) stays with RingActivity: a view mustn't outlive its activity, and a ViewModel can.
 */
class RingViewModel(app: Application) : AndroidViewModel(app) {
    // Read once: the snooze length can't change while the alarm rings.
    private val snoozeMinutes = AlarmScheduler.snoozeMinutes(app)

    val state: StateFlow<RingScreenState> = AlarmService.ring
        .map { RingScreenState(it, snoozeMinutes) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), RingScreenState(AlarmService.ring.value, snoozeMinutes))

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
