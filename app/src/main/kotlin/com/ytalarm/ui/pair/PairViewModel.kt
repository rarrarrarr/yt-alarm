package com.ytalarm.ui.pair

import android.app.Application
import android.os.Build
import android.provider.Settings
import androidx.lifecycle.viewModelScope
import com.ytalarm.IoDispatcher
import com.ytalarm.pair.AlarmCopy
import com.ytalarm.pair.Armed
import com.ytalarm.pair.BleSupport
import com.ytalarm.pair.Mode
import com.ytalarm.pair.PairStore
import com.ytalarm.pair.PairSync
import com.ytalarm.pair.PairingKeys
import com.ytalarm.pair.RingBeacon
import com.ytalarm.pair.SharedAlarm
import com.ytalarm.pair.SyncStatus
import com.ytalarm.pair.TapOutcome
import com.ytalarm.pair.TapSupport
import com.ytalarm.pair.Taps
import com.ytalarm.settings.AlarmSettingsRepository
import com.ytalarm.ui.ScreenViewModel
import com.ytalarm.ui.main.DaysText
import com.ytalarm.videos.Downloads
import com.ytalarm.videos.VideoLibrary
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import java.util.Locale
import javax.inject.Inject

/** A line under the buttons: how the last tap went. */
data class PairMessage(val text: String, val error: Boolean = false)

/** What the Two phones screen shows. */
data class PairState(
    val support: TapSupport,
    /** The paired phone's name, or null. */
    val pairedWith: String?,
    /** What the phone is armed for: SEND, RECEIVE, or NONE (the two buttons show). */
    val armed: Mode,
    val message: PairMessage?,
    /** After getting an alarm: how many of the videos it brought are saved, and of how many. */
    val saving: Pair<Int, Int>?,
    /** Whether the phone can hear its partner ringing over Bluetooth (RingBeacon). */
    val ble: BleSupport = BleSupport.NONE,
    /** Whether the two alarms still match (PairSync); null when not paired. */
    val sync: SyncStatus? = null,
)

/**
 * The Two phones screen: "Send my alarm" and "Get an alarm" arm the phone (pair.Taps) with a new key pair, kept
 * while it's armed so a retried tap derives the same key. A tap that pairs saves the pair and, on the phone that
 * got an alarm, makes it this phone's (AlarmCopy).
 */
@HiltViewModel
class PairViewModel @Inject constructor(
    app: Application,
    @IoDispatcher io: CoroutineDispatcher,
    settings: AlarmSettingsRepository,
    library: VideoLibrary,
    downloads: Downloads,
    private val taps: Taps,
    private val pairs: PairStore,
    private val copy: AlarmCopy,
    private val beacon: RingBeacon,
    private val sync: PairSync,
) : ScreenViewModel<PairState>(app, io, settings, library, downloads) {
    private val armed = MutableStateFlow(Mode.NONE)
    private val message = MutableStateFlow<PairMessage?>(null)

    /** The videos the alarm got here brought, to show their downloads. */
    private val received = MutableStateFlow<List<String>>(emptyList())

    init {
        viewModelScope.launch { taps.outcomes.collect { handle(it) } }
    }

    override fun changes() = merge(
        super.changes(),
        pairs.changes.drop(1).map {},
        armed.drop(1).map {},
        message.drop(1).map {},
        received.drop(1).map {},
    )

    override suspend fun read(): PairState {
        val ids = received.value
        val saving = if (ids.isEmpty()) {
            null
        } else {
            val saved = library.savedIds().toSet()
            ids.count { it in saved } to ids.size
        }
        return PairState(taps.support, pairs.get()?.phone?.name, armed.value, message.value, saving, beacon.support, sync.status())
    }

    /** The alarm "Send my alarm" is sending, kept as the pair's synced alarm once it's across. */
    private var sending: SharedAlarm? = null

    fun send() {
        viewModelScope.launch {
            val a = copy.current()
            sending = a
            arm(Armed.Send(phoneName(), PairingKeys.generate(), a.encode()))
        }
    }

    /** "Get an alarm", once the screen has asked: it replaces this phone's alarm. */
    fun get() = arm(Armed.Receive(phoneName(), PairingKeys.generate()))

    private fun arm(a: Armed) {
        taps.arm(a)
        message.value = null
        received.value = emptyList()
        armed.value = a.mode
    }

    fun cancel() {
        taps.disarm()
        armed.value = Mode.NONE
        message.value = null
    }

    fun forget() {
        viewModelScope.launch { pairs.forget() }
    }

    override fun onCleared() {
        if (armed.value != Mode.NONE) taps.disarm()
    }

    private suspend fun handle(o: TapOutcome) {
        // A pairing that went through counts even if Cancel came during it: the other phone has paired too.
        if (o is TapOutcome.Paired) {
            if (!o.repeat) paired(o)
            return
        }
        val mode = armed.value
        if (mode == Mode.NONE) return
        val other = if (mode == Mode.SEND) "Get an alarm" else "Send my alarm"
        val hint = when (o) {
            TapOutcome.OtherNotReady -> "The other phone isn't ready: open Two phones on it and choose $other."
            TapOutcome.NotOurApp -> "That phone doesn't have YT Alarm, or it answered as a payment card."
            is TapOutcome.Mismatch -> when {
                o.theirs == Mode.SEND && mode == Mode.SEND -> "Both phones are set to send. Choose Get an alarm on the other one."
                o.theirs == Mode.RECEIVE && mode == Mode.RECEIVE ->
                    "Both phones are set to get an alarm. Choose Send my alarm on the other one."
                else -> "The other phone isn't pairing: open Two phones on it and choose $other."
            }
            is TapOutcome.OtherVersion -> "The phones have different versions of YT Alarm. Update both, then try again."
            is TapOutcome.LinkLost, TapOutcome.BadProof, TapOutcome.Malformed ->
                "The phones lost touch too soon. Hold them together again."
            TapOutcome.NotPaired, is TapOutcome.Tapped, is TapOutcome.Paired -> return
        }
        message.value = PairMessage(hint, error = true)
    }

    private suspend fun paired(o: TapOutcome.Paired) {
        taps.disarm()
        armed.value = Mode.NONE
        val name = o.pair.name
        val bytes = o.alarm ?: run {
            // This phone sent: the alarm it sent is what the two share. (A pairing finished as Cancel came, with
            // nothing kept, shares this phone's alarm as it is now.)
            pairs.save(o.pair, sending ?: copy.current())
            message.value = PairMessage("Paired with $name, and it has your alarm now.")
            return
        }
        val a = SharedAlarm.decode(bytes) ?: run {
            message.value = PairMessage("Couldn't read ${name}'s alarm. Update both phones, then pair again.", error = true)
            return
        }
        pairs.save(o.pair, a)
        copy.apply(a)
        received.value = copy.videos(a)
        val days = DaysText.inSentence(a.days, Locale.getDefault())
        val time = "%02d:%02d".format(a.hour, a.minute)
        message.value = PairMessage(
            "Paired with $name. Its alarm is yours now: " + if (a.enabled) "$days at $time." else "off, set for $time.",
        )
    }

    /** What the other phone calls this one: the name set in the phone's settings, else its model. */
    private fun phoneName(): String =
        Settings.Global.getString(app.contentResolver, Settings.Global.DEVICE_NAME)?.takeIf { it.isNotBlank() } ?: Build.MODEL
}
