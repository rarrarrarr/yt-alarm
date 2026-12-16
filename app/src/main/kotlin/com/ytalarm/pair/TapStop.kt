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

    /** Armed: touching the paired phone stops the ring, or snoozes it (TapStop.action). */
    ARMED,

    /** Tapped, but "Tapping phones needs walking too" waits for the steps. */
    TAPPED,
}

/**
 * Tapping the paired phone, as a way to stop or snooze a ring (docs/two-phone-plan.md). From the moment a ring is
 * ready on a paired phone until it ends, the phone is armed to tap (Taps): its card answers the other phone whether or
 * not the ring screen is up, and the ring screen reads while it's in front. A tap stops both phones, or snoozes both
 * if either chose snooze ([choose]; Action.resolve). It acts even with steps left to walk; with "Tapping phones needs
 * walking too" on, once the steps are walked. AlarmService does the stopping or snoozing ([due], when [start]'s
 * onChange calls). One ring at a time; main thread only. Making it reads nothing.
 */
@Singleton
class TapStop @Inject constructor(
    private val taps: Taps,
    private val pairs: PairStore,
    private val walk: WalkToStop,
    private val appWork: AppWork,
    private val beacon: RingBeacon,
    private val sync: PairSync,
) : StopCondition {
    private var job: Job? = null
    private var listening: Job? = null

    /** Where the listening runs: as long as the ring, not in AppWork, whose work ends. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var needsSteps = false
    private val _state = MutableStateFlow(TapStopState.OFF)
    private val _action = MutableStateFlow(Action.STOP)
    // What the phone is armed with, to arm again with another action.
    private var pairing: Pairing? = null
    private var ringId: String? = null
    // This phone's alarm, hashed, for the other phone to compare (PairSync).
    private var alarmHash = ByteArray(0)

    val state: StateFlow<TapStopState> = _state.asStateFlow()

    /** What a tap does: the action chosen while [TapStopState.ARMED], the one the tap carried once [TapStopState.TAPPED]. */
    val action: StateFlow<Action> = _action.asStateFlow()

    /** What a tap has asked of this ring and may be done now; null until then. */
    val due: Action?
        get() = _action.value.takeIf { _state.value == TapStopState.TAPPED && (!needsSteps || walk.stepsLeft == 0) }

    override val met get() = due == Action.STOP

    /**
     * Whether only a tap stops or snoozes this ring: the partner is seen ringing too (RingBeacon), and this phone can
     * tap (NFC on). Seen or not, a tap always works; not seen, so does the normal way (NormalStop).
     */
    val needed get() = _state.value != TapStopState.OFF && taps.support == TapSupport.READY && beacon.partnerRinging.value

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
            alarmHash = sync.localHash()
            this@TapStop.pairing = pairing
            this@TapStop.ringId = ringId
            // At once, on this thread, up to the arming (Main.immediate).
            listening = scope.launch { listen(pairing, ringId, onChange) }
            beacon.ring(pairing.phone.key, onChange)
        }
    }

    private suspend fun listen(pairing: Pairing, ringId: String?, onChange: () -> Unit) {
        taps.outcomes
            // Listening before arming, so no tap can come in between.
            .onSubscription {
                arm(pairing, ringId, Action.STOP)
                _state.value = TapStopState.ARMED
                onChange()
            }
            .collect { outcome ->
                // A repeat (the card answering the other phone again) is the same tap.
                if (outcome is TapOutcome.Tapped && _state.value == TapStopState.ARMED) {
                    val theirs = outcome.theirAlarmHash
                    appWork.launch { sync.heard(theirs) }
                    _action.value = outcome.action
                    _state.value = TapStopState.TAPPED
                    onChange()
                }
            }
    }

    private fun arm(pairing: Pairing, ringId: String?, action: Action) {
        taps.arm(Armed.Tap(pairing.phone, action, ringId, alarmHash))
        _action.value = action
    }

    /** What the next tap does, from the ring screen's Snooze button. Only while armed and not yet tapped. */
    fun choose(action: Action) {
        val p = pairing ?: return
        if (_state.value == TapStopState.ARMED) arm(p, ringId, action)
    }

    /** The ring ended: disarms. The card still answers a repeat from the other phone (TapCard), unarmed. */
    fun stop() {
        job?.cancel()
        job = null
        listening?.cancel()
        listening = null
        beacon.endRing()
        if (_state.value != TapStopState.OFF) taps.disarm()
        _state.value = TapStopState.OFF
        _action.value = Action.STOP
        pairing = null
        ringId = null
        alarmHash = ByteArray(0)
    }
}

/**
 * The normal way to stop: the walk-to-stop steps walked (met at once with walk to stop off), unless the paired phone is
 * seen ringing too, when only a tap stops both (TapStop.needed).
 */
class NormalStop @Inject constructor(private val walk: WalkToStop, private val tapStop: TapStop) : StopCondition {
    override val met get() = walk.stepsLeft == 0 && !tapStop.needed
}

/** The ways to stop a ring (StopCondition). */
@Module
@InstallIn(SingletonComponent::class)
abstract class TapStopModule {
    @Binds @IntoSet
    abstract fun normal(normal: NormalStop): StopCondition

    @Binds @IntoSet
    abstract fun tap(tap: TapStop): StopCondition
}
