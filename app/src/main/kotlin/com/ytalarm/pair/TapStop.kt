package com.ytalarm.pair

import com.ytalarm.AppWork
import com.ytalarm.alarm.StopCondition
import com.ytalarm.alarm.WalkToStop
import com.ytalarm.settings.AlarmSettings
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.onSubscription
import javax.inject.Inject
import javax.inject.Singleton

/** Where a ring's tap stands, for the ring screen. */
enum class TapStopState {
    /** Not armed: not paired, no NFC, or nothing ringing. */
    OFF,

    /** Armed: touching the paired phone stops the ring. */
    ARMED,

    /** Tapped, but "Tapping phones needs walking too" waits for the steps. */
    TAPPED,
}

/**
 * Tapping the paired phone, as a way to stop a ring (docs/two-phone-plan.md). From the moment a ring is ready on a
 * paired phone until it ends, the phone is armed to tap (Taps): its card answers the other phone whether or not the
 * ring screen is up, and the ring screen reads while it's in front. A confirmed tap stops the ring, even with steps
 * left to walk; with "Tapping phones needs walking too" on, once the steps are walked. AlarmService does the stopping
 * ([start]'s onChange). One ring at a time; main thread only. Making it reads nothing.
 */
@Singleton
class TapStop @Inject constructor(
    private val taps: Taps,
    private val pairs: PairStore,
    private val walk: WalkToStop,
    private val appWork: AppWork,
) : StopCondition {
    private var job: Job? = null
    private var listening: Job? = null

    /** Where the listening runs: as long as the ring, not in AppWork, whose work ends. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var needsSteps = false
    private val _state = MutableStateFlow(TapStopState.OFF)

    val state: StateFlow<TapStopState> = _state.asStateFlow()

    override val met get() = _state.value == TapStopState.TAPPED && (!needsSteps || walk.stepsLeft == 0)

    /**
     * Arms the phone for the ring with ID [ringId] and settings [s], if it's paired and has NFC. [onChange] is called
     * when it's armed and when a tap comes.
     */
    fun start(s: AlarmSettings, ringId: String?, onChange: () -> Unit) {
        stop()
        needsSteps = s.walkToStop && s.walkToTap
        if (taps.support == TapSupport.NONE) return
        job = appWork.launch {
            val pairing = pairs.get() ?: return@launch
            // At once, on this thread, up to the arming (Main.immediate).
            listening = scope.launch { listen(pairing, ringId, onChange) }
        }
    }

    private suspend fun listen(pairing: Pairing, ringId: String?, onChange: () -> Unit) {
        taps.outcomes
            // Listening before arming, so no tap can come in between.
            .onSubscription {
                // The alarm hash is for telling the phones' alarms apart (step 9 of the plan): none yet.
                taps.arm(Armed.Tap(pairing.phone, Action.STOP, ringId, ByteArray(0)))
                _state.value = TapStopState.ARMED
                onChange()
            }
            .collect { outcome ->
                // A repeat (the card answering the other phone again) is the same tap.
                if (outcome is TapOutcome.Tapped && _state.value == TapStopState.ARMED) {
                    _state.value = TapStopState.TAPPED
                    onChange()
                }
            }
    }

    /** The ring ended: disarms. The card still answers a repeat from the other phone (TapCard), unarmed. */
    fun stop() {
        job?.cancel()
        job = null
        listening?.cancel()
        listening = null
        if (_state.value != TapStopState.OFF) taps.disarm()
        _state.value = TapStopState.OFF
    }
}

/** A tap is a way to stop. */
@Module
@InstallIn(SingletonComponent::class)
abstract class TapStopModule {
    @Binds @IntoSet
    abstract fun tap(tap: TapStop): StopCondition
}
