package com.ytalarm.ui.main

import android.annotation.SuppressLint
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.text.format.DateFormat
import androidx.core.net.toUri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineDispatcher
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import java.time.DayOfWeek
import javax.inject.Inject
import com.ytalarm.IoDispatcher
import com.ytalarm.alarm.AlarmRules
import com.ytalarm.alarm.AlarmScheduler
import com.ytalarm.alarm.DoNotDisturb
import com.ytalarm.settings.AlarmSettings
import com.ytalarm.settings.AlarmSettingsRepository
import com.ytalarm.ui.ScreenViewModel
import com.ytalarm.videos.Downloads
import com.ytalarm.videos.VideoLibrary
import com.ytalarm.videos.VideoRules
import com.ytalarm.WallClock

/** What the main screen shows: the time, the alarm, any permission problem, the video card and the picker. */
data class MainState(
    /** The time shown, which Set alarm uses: the alarm's own until another is picked. */
    val hour: Int,
    val minute: Int,
    /** The days shown, which Set alarm uses: the alarm's own until some are tapped. */
    val days: Set<DayOfWeek>,
    val alarm: AlarmState,
    val problem: Pair<String, Intent>?,
    /**
     * What the last button did ("Alarm set for…", "Test alarm in 10 seconds…") until the alarm it set has rung;
     * else the line says what's set.
     */
    val message: String?,
    val card: CardState,
    val picker: PickerState,
)

/**
 * The main screen's state and what its buttons, the video card and the picker do. The time picked and the
 * last button's message are kept in [saved], so they outlast the app being closed in the background.
 */
@HiltViewModel
class MainViewModel @Inject constructor(
    app: Application,
    private val saved: SavedStateHandle,
    private val clock: WallClock,
    @IoDispatcher io: CoroutineDispatcher,
    settings: AlarmSettingsRepository,
    private val scheduler: AlarmScheduler,
    library: VideoLibrary,
    private val downloads: Downloads,
) : ScreenViewModel<MainState>(app, io, settings, library, downloads) {
    val progress = downloadProgress()

    // Read through StateFlows: read() runs off the main thread, and a SavedStateHandle's own map isn't safe there.
    private val savedHour = saved.getStateFlow<Int?>(HOUR, null)
    private val savedMinute = saved.getStateFlow<Int?>(MINUTE, null)
    private val savedDays = saved.getStateFlow<Int?>(DAYS, null)
    private val savedMessage = saved.getStateFlow<String?>(MESSAGE, null)
    private val savedMessageUntil = saved.getStateFlow(MESSAGE_UNTIL, 0L)

    override suspend fun read(): MainState {
        val s = settings.current()
        val entries = library.load()
        return MainState(
            hour = savedHour.value ?: s.hour,
            minute = savedMinute.value ?: s.minute,
            days = savedDays.value?.let(AlarmRules::decodeDays) ?: s.days,
            alarm = AlarmState.from(s, clock.now()),
            problem = permissionProblem(app, scheduler),
            message = message(),
            card = CardState.from(s, entries),
            picker = PickerState.from(s, entries),
        )
    }

    /** The last button's message, until the time of the alarm it set: after that it'd be out of date. */
    private fun message(): String? = savedMessage.value?.takeIf { clock.now() < savedMessageUntil.value }

    private fun showMessage(text: String?, until: Long = 0L) {
        saved[MESSAGE] = text
        saved[MESSAGE_UNTIL] = until
    }

    /**
     * Back on the screen (from the ring screen, or from the phone's settings after Fix): read it all again,
     * the permissions and the message's time included.
     */
    fun onResume() = refresh()

    fun pickTime(hour: Int, minute: Int) {
        saved[HOUR] = hour
        saved[MINUTE] = minute
        refresh()
    }

    /** A day button tapped: that day on or off. Not saved until Set alarm, as a time picked isn't. */
    fun toggleDay(day: DayOfWeek) {
        // From the days as tapped so far, not the state: a second quick tap may come before the state is read again.
        val days = shownDays()
        saved[DAYS] = AlarmRules.encodeDays(if (day in days) days - day else days + day)
        refresh()
    }

    private fun shownDays() = savedDays.value?.let(AlarmRules::decodeDays) ?: state.value.days

    /**
     * The time and days picked, or else the alarm's: as the state shows them, without waiting for a read. Does
     * nothing with no day picked (the button is off then).
     */
    fun setAlarm() {
        val hour = savedHour.value ?: state.value.hour
        val minute = savedMinute.value ?: state.value.minute
        val days = shownDays()
        if (days.isEmpty()) return
        viewModelScope.launch {
            val at = scheduler.enable(hour, minute, days)
            if (at > 0) showMessage("Alarm set for " + DateFormat.format("EEE HH:mm", at), until = at)
            refresh()
        }
    }

    fun turnOff() {
        viewModelScope.launch {
            scheduler.disable()
            showMessage(null)
            refresh()
        }
    }

    fun testIn10s() {
        viewModelScope.launch {
            scheduler.testIn(TEST_SECONDS)
            showMessage(
                "Test alarm in $TEST_SECONDS seconds. Lock the screen, or open a video and leave it playing.",
                until = clock.now() + TEST_SECONDS * 1000L,
            )
            refresh()
        }
    }

    /** The card's Try again: every video the alarm uses that failed to save. */
    fun retryFailed() {
        val failed = state.value.card.failed
        viewModelScope.launch { failed.forEach { downloads.retry(it.id) } }
    }

    /**
     * Adds the video [link] points to: with shuffle on it joins the shuffle once saved; otherwise it's the new
     * wake-up video. It starts where the link's `t=` says, or from the beginning without one. False if [link] isn't
     * a YouTube link.
     */
    fun addVideo(link: String): Boolean {
        val id = VideoRules.parseVideoId(link) ?: return false
        val start = VideoRules.parseStartSeconds(link)
        viewModelScope.launch {
            val s = settings.current()
            if (s.saveVideos && s.shuffle) library.add(id) else settings.setVideo(id)
            library.setStart(id, start)
            downloads.queueAll()
        }
        return true
    }

    fun setShuffle(on: Boolean) {
        viewModelScope.launch { settings.setShuffle(on) }
    }

    /**
     * A video's row tapped in the picker: with shuffle on, in or out of the shuffle; otherwise the wake-up video.
     * False if it was refused: one saved video has to stay in the shuffle.
     */
    fun pick(id: String): Boolean {
        // Decided from what the sheet shows; setInShuffle checks again against the settings as saved.
        val p = state.value.picker
        if (!p.shuffle) {
            viewModelScope.launch { settings.setVideo(id) }
            return true
        }
        val on = id in p.excluded
        if (!on && !VideoRules.canLeaveShuffle(id, p.savedIds, p.excluded)) return false
        viewModelScope.launch { settings.setInShuffle(id, on) }
        return true
    }

    companion object {
        private const val HOUR = "hour"
        private const val MINUTE = "minute"
        private const val DAYS = "days"
        private const val MESSAGE = "message"
        private const val MESSAGE_UNTIL = "message_until"
        private const val TEST_SECONDS = 10
    }
}

/** The alarm as the settings have it, [now] (epoch millis). [snoozedUntil] is 0 unless a snooze is still to ring. */
data class AlarmState(val enabled: Boolean, val hour: Int, val minute: Int, val days: Set<DayOfWeek>, val snoozedUntil: Long) {
    companion object {
        fun from(s: AlarmSettings, now: Long) =
            AlarmState(s.enabled, s.hour, s.minute, s.days, s.snoozedUntil.takeIf { it > now } ?: 0L)
    }
}

/** The one permission problem that would stop the alarm from working, and the settings page that fixes it. */
internal fun permissionProblem(c: Context, scheduler: AlarmScheduler): Pair<String, Intent>? {
    val nm = c.getSystemService(NotificationManager::class.java)
    val pkg = c.packageName
    return when {
        !nm.areNotificationsEnabled() -> "Notifications are off: the alarm can't show." to
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, pkg)
        Build.VERSION.SDK_INT >= 34 && !nm.canUseFullScreenIntent() ->
            "Allow full-screen alerts, or the alarm only shows as a small banner." to
                Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, "package:$pkg".toUri())
        !scheduler.canScheduleExact() -> "Allow alarms & reminders, or the alarm can't be set." to
            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, "package:$pkg".toUri())
        !Settings.canDrawOverlays(c) ->
            "Allow display over other apps, or the alarm only rings as a banner while you're using the phone." to
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "package:$pkg".toUri())
        !c.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(pkg) ->
            "Set battery use to unrestricted, or the phone may put the app to sleep and skip the alarm." to
                @SuppressLint("BatteryLife")
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, "package:$pkg".toUri())
        DoNotDisturb.blocksAlarms(c) ->
            "Do Not Disturb is set to block alarms, so it would silence this one too. Let alarms through." to
                Intent(Settings.ACTION_ZEN_MODE_PRIORITY_SETTINGS)
        else -> null
    }
}
