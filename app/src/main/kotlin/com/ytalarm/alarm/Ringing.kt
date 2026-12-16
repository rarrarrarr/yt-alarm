package com.ytalarm.alarm

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.Player
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.ytalarm.AppWork
import com.ytalarm.pair.Action
import com.ytalarm.pair.TapProtocol
import com.ytalarm.pair.TapStop
import com.ytalarm.settings.AlarmSettings

/** What a ringing alarm offers the rest of the app: AlarmService, while it rings. */
interface RingControl {
    /** Whether the ring has fully started: the settings read and the video chosen. */
    val ready: Boolean
    /** The video this ring plays: saved, or streamed in the ring screen. Null until [ready]. */
    val ringingVideo: String?
    /** Where [ringingVideo] starts, in seconds (VideoRules.startOf); 0 until [ready]. */
    val ringingStart: Int get() = 0
    /** The settings this ring started with; null until [ready]. */
    val ringSettings: AlarmSettings?
    /** The saved video's player, for the ring screen to show; null when the video streams in the ring screen. */
    val videoPlayer: Player?
    /** Whether the tone is playing (the watchdog has it on). */
    val tonePlaying: Boolean
    /** The ring's ID (AlarmLog), or null if it has none. */
    val ringId: String? get() = null
    /** Ends the ring; [how] is for the log's STOPPED line. */
    fun stopAlarm(how: String = Ringing.STOP)
    /** Asks the watchdog to decide again, now: something it goes by changed. */
    fun check()
    /** The ring screen is in front. */
    fun screenShown()
}

/**
 * What the ring screen shows. Not ringing: no steps, Snooze works, no message. [ready]: see [RingControl.ready];
 * true when nothing is ringing, as there's nothing to wait for. [tapEnded]: the ring just ended with a tap (stopped or
 * snoozed), and the screen stays up for the repeat window (Ringing.tapWindow); null otherwise. [tapNeeded]: the paired
 * phone rings too, so only a tap stops or snoozes (TapStop.needed).
 */
data class RingState(
    val stepsLeft: Int = 0,
    val snoozeAllowed: Boolean = true,
    val videoNotPlaying: Boolean = false,
    val ready: Boolean = true,
    val tapEnded: Action? = null,
    val tapNeeded: Boolean = false,
)

/**
 * The alarm that's ringing, if any, and what its ring screen reports: the meeting point of AlarmService, the ring
 * screen, the notification's buttons and the rest of the app. It decides whether STOP and Snooze work yet, and
 * publishes [state] for the screen.
 *
 * The screen's reports are kept here rather than on the service, so that a screen opened before the service
 * started (from the fallback banner) isn't lost. A screen identifies itself by the token [screenOpened] gives it,
 * so a report from a screen already replaced by another is ignored. Main thread only. Making it reads nothing,
 * so it's safe before the phone's first unlock.
 */
@Singleton
class Ringing @Inject constructor(
    private val walk: WalkToStop,
    private val notifications: RingNotifications,
    private val scheduler: AlarmScheduler,
    private val appWork: AppWork,
    private val stopConditions: Set<@JvmSuppressWildcards StopCondition>,
    private val tapStop: TapStop,
) {
    private val handler = Handler(Looper.getMainLooper())

    /** The ringing alarm, or null when nothing is ringing. */
    var current: RingControl? = null
        private set

    private var screen: Any? = null
    private var closeScreen: (() -> Unit)? = null

    /** Whether the ring screen is showing (started, not stopped). */
    var screenVisible = false
        private set
    /** Whether the streamed video failed (the page couldn't load it, or crashed). */
    var videoFailed = false
        private set
    // Whether the video has played at all since the ring screen opened.
    private var videoStarted = false
    private var lastVideoTime = -1.0
    /** Whether the video plays without sound: YouTube has it muted or at volume 0. */
    var videoMuted = false
        private set
    /** When the video last moved (elapsedRealtime). */
    var lastProgressAt = 0L
        private set

    /** A ring began at [startedAt] (elapsedRealtime). */
    fun began(control: RingControl, startedAt: Long) {
        handler.removeCallbacks(endTapWindow)
        tapEnded = null
        current = control
        lastProgressAt = startedAt
        publish()
    }

    /** [control]'s ring ended (STOP, Snooze, the service going): closes the ring screen. */
    fun ended(control: RingControl) {
        if (current === control) current = null
        publish()
        close()
    }

    /**
     * Whether the ring ended with a tap less than TapProtocol.REPEAT_MS ago. The ring screen stays up meanwhile
     * (saying so), keeping the screen on: the other phone may have missed this one's last answer and touch again,
     * and an Android 13 card stops answering once its screen goes off (docs/two-phone-plan.md).
     */
    val tapWindow get() = tapEnded != null

    // What the tap that ended the ring did, during the window.
    private var tapEnded: Action? = null

    private val endTapWindow = Runnable {
        tapEnded = null
        publish()
        closeScreen?.invoke()
    }

    /** Closes the ring screen, unless the tap window keeps it up. */
    private fun close() {
        if (!tapWindow) closeScreen?.invoke()
    }

    /** Steps still to walk before STOP works; 0 when walk to stop is off (WalkToStop). */
    val stepsLeft get() = walk.stepsLeft

    /**
     * Whether STOP works yet: once the ring is ready, and one of the ways to stop is met (StopCondition: no steps
     * left, or a tap). True when nothing rings: an old notification's button, or a screen opened from the fallback
     * banner, must still be able to end things.
     */
    val stopAllowed get() = current?.let { it.ready && stopConditions.any { c -> c.met } } ?: true

    /** Whether Snooze works yet: once the ring is ready, unless "Snooze needs walking too" is on and steps are left. */
    val snoozeAllowed get() = current?.let { it.ready && (!walk.snoozeNeedsSteps || stepsLeft == 0) } ?: true

    /** Whether only a tap stops or snoozes the ring: the paired phone rings too (TapStop.needed). */
    val tapNeeded get() = current != null && tapStop.needed

    /**
     * Whether Snooze may snooze this phone alone (the notification's button, "Just this phone"): as [snoozeAllowed],
     * but not while [tapNeeded]. The ring screen's Snooze still chooses snooze for the tap then.
     */
    val snoozeAloneAllowed get() = snoozeAllowed && !tapNeeded

    /** STOP: ends the alarm however it is ringing, the fallback banner included. [how]: for the log. */
    fun stop(how: String = STOP) {
        val byTap = when (how) {
            TAP -> Action.STOP
            TAP_SNOOZE -> Action.SNOOZE
            else -> null
        }
        if (byTap != null && current != null) {
            tapEnded = byTap
            handler.postDelayed(endTapWindow, TapProtocol.REPEAT_MS)
        }
        current?.stopAlarm(how)
        notifications.cancelFallback()
        close()
    }

    /**
     * Snooze: ends the alarm now and sets it to ring again after the snooze length (Settings). [byTap]: a tap with the
     * paired phone, which snoozes too (pair.TapStop).
     */
    fun snooze(byTap: Boolean = false) {
        // A second tap (the button or the notification's) while the first is saving: one snooze.
        if (snoozing) return
        snoozing = true
        val video = current?.ringingVideo
        val ring = current?.ringId
        // Rings on until the snooze is saved (milliseconds): stopping first, the process could end before it was.
        appWork.launch {
            try {
                scheduler.snooze(video, after = ring)
                stop(if (byTap) TAP_SNOOZE else SNOOZE)
            } finally {
                snoozing = false
            }
        }
    }
    private var snoozing = false

    /**
     * A ring screen opened. Returns its token, for its other reports. [close] closes it; it's called when the
     * ring ends, and forgotten when the screen reports [screenClosed].
     */
    fun screenOpened(close: () -> Unit): Any {
        val token = Any()
        screen = token
        closeScreen = close
        videoFailed = false
        videoStarted = false
        lastVideoTime = -1.0
        videoMuted = false
        publish()
        return token
    }

    fun screenClosed(token: Any) {
        if (screen !== token) return
        screen = null
        closeScreen = null
        screenVisible = false
        current?.check()
    }

    fun screenVisible(token: Any, visible: Boolean) {
        if (screen !== token) return
        screenVisible = visible
        if (visible) current?.screenShown()
        current?.check()
    }

    /** The video's report, each second: its player's [state], its position [time] in seconds, and whether it's [muted]. */
    fun videoPosition(state: Int, time: Double, muted: Boolean) {
        videoMuted = muted
        if (AlarmRules.isProgress(state, time, lastVideoTime)) {
            lastProgressAt = SystemClock.elapsedRealtime()
            videoStarted = true
        }
        lastVideoTime = time
        publish()
    }

    fun videoFailed() {
        videoFailed = true
        current?.check()
        publish()
    }

    /** For device tests: the video position the ring screen last reported, in seconds. */
    internal val videoTime get() = lastVideoTime

    /**
     * For the ring screen: the tone is playing because the video never started (a video that doesn't
     * exist leaves YouTube's player waiting without an error) or failed, so the screen says why.
     * Not for a video that played and then stalled: its picture can still show.
     */
    private val videoNotPlaying get() = current?.tonePlaying == true && (videoFailed || !videoStarted)

    private val mutableState = MutableStateFlow(RingState())

    /**
     * The ring screen's state, sent whenever it changes, so the screen needn't poll. Everything that changes
     * what it's made of calls [publish]: a step, the tone starting or stopping, the video's reports, the
     * alarm beginning and ending, and the walk-to-stop escape's timer.
     */
    val state: StateFlow<RingState> = mutableState.asStateFlow()

    companion object {
        /** How a ring ended, in the log's STOPPED line: STOP, or Snooze (from the screen or the notification). */
        const val STOP = "stop"
        const val SNOOZE = "snooze"
        /** A tap with the paired phone (pair.TapStop). */
        const val TAP = "tap"
        const val TAP_SNOOZE = "tap snooze"
    }

    fun publish() {
        mutableState.value = current?.let { RingState(stepsLeft, snoozeAllowed, videoNotPlaying, it.ready, tapNeeded = tapNeeded) }
            ?: RingState(tapEnded = tapEnded)
    }
}
