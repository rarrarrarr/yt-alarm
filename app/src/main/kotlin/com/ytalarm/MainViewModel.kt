package com.ytalarm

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
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** What the main screen shows: the time, the alarm, any permission problem, the video card and the picker. */
data class MainState(
    /** The time shown, which Set alarm uses: the alarm's own until another is picked. */
    val hour: Int,
    val minute: Int,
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
class MainViewModel(
    app: Application,
    private val saved: SavedStateHandle,
    private val now: () -> Long = System::currentTimeMillis,
    io: CoroutineDispatcher = Dispatchers.IO,
) : ScreenViewModel<MainState>(app, io) {
    val progress = downloadProgress()

    // Read through StateFlows: read() runs off the main thread, and a SavedStateHandle's own map isn't safe there.
    private val savedHour = saved.getStateFlow<Int?>(HOUR, null)
    private val savedMinute = saved.getStateFlow<Int?>(MINUTE, null)
    private val savedMessage = saved.getStateFlow<String?>(MESSAGE, null)
    private val savedMessageUntil = saved.getStateFlow(MESSAGE_UNTIL, 0L)

    override suspend fun read(): MainState {
        val s = AlarmScheduler.settings(app)
        val entries = VideoLibrary.all(app)
        return MainState(
            hour = savedHour.value ?: s.hour,
            minute = savedMinute.value ?: s.minute,
            alarm = AlarmState.from(s),
            problem = permissionProblem(app),
            message = message(),
            card = CardState.from(s, entries),
            picker = PickerState.from(s, entries),
        )
    }

    /** The last button's message, until the time of the alarm it set: after that it'd be out of date. */
    private fun message(): String? = savedMessage.value?.takeIf { now() < savedMessageUntil.value }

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

    /** The time picked, or else the alarm's: as the state shows it, without waiting for pickTime's read. */
    fun setAlarm() {
        val hour = savedHour.value ?: state.value.hour
        val minute = savedMinute.value ?: state.value.minute
        viewModelScope.launch {
            val at = AlarmScheduler.enable(app, hour, minute)
            if (at > 0) showMessage("Alarm set for " + DateFormat.format("EEE HH:mm", at), until = at)
            refresh()
        }
    }

    fun turnOff() {
        viewModelScope.launch {
            AlarmScheduler.disable(app)
            showMessage(null)
            refresh()
        }
    }

    fun testIn10s() {
        AlarmScheduler.testIn(app, TEST_SECONDS)
        showMessage(
            "Test alarm in $TEST_SECONDS seconds. Lock the screen, or open a video and leave it playing.",
            until = now() + TEST_SECONDS * 1000L,
        )
        refresh()
    }

    /** The card's Try again: every video the alarm uses that failed to save. */
    fun retryFailed() {
        val failed = state.value.card.failed
        viewModelScope.launch { failed.forEach { Downloads.retry(app, it.id) } }
    }

    /**
     * Adds the video [link] points to: with shuffle on it joins the shuffle once saved; otherwise it's the new
     * wake-up video. False if [link] isn't a YouTube link.
     */
    fun addVideo(link: String): Boolean {
        val id = Rules.parseVideoId(link) ?: return false
        viewModelScope.launch {
            val s = AlarmScheduler.settings(app)
            if (s.saveVideos && s.shuffle) VideoLibrary.add(app, id) else AlarmScheduler.setVideo(app, id)
            Downloads.queueAll(app)
        }
        return true
    }

    fun setShuffle(on: Boolean) {
        viewModelScope.launch { AlarmScheduler.setShuffle(app, on) }
    }

    /**
     * A video's row tapped in the picker: with shuffle on, in or out of the shuffle; otherwise the wake-up video.
     * False if it was refused: one saved video has to stay in the shuffle.
     */
    fun pick(id: String): Boolean {
        // Decided from what the sheet shows; setInShuffle checks again against the settings as saved.
        val p = state.value.picker
        if (!p.shuffle) {
            viewModelScope.launch { AlarmScheduler.setVideo(app, id) }
            return true
        }
        val on = id in p.excluded
        if (!on && !Rules.canLeaveShuffle(id, p.savedIds, p.excluded)) return false
        viewModelScope.launch { AlarmScheduler.setInShuffle(app, id, on) }
        return true
    }

    companion object {
        private const val HOUR = "hour"
        private const val MINUTE = "minute"
        private const val MESSAGE = "message"
        private const val MESSAGE_UNTIL = "message_until"
        private const val TEST_SECONDS = 10

        /** Makes it with the screen's Application (see ScreenViewModel.app) and its saved state. */
        val Factory = viewModelFactory { initializer { MainViewModel(this[APPLICATION_KEY]!!, createSavedStateHandle()) } }
    }
}

/** The alarm as AlarmScheduler has it. */
data class AlarmState(val enabled: Boolean, val hour: Int, val minute: Int, val snoozedUntil: Long) {
    companion object {
        fun from(s: AlarmSettings) = AlarmState(s.enabled, s.hour, s.minute, s.snoozedUntil)
    }
}

/** The one permission problem that would stop the alarm from working, and the settings page that fixes it. */
internal fun permissionProblem(c: Context): Pair<String, Intent>? {
    val nm = c.getSystemService(NotificationManager::class.java)
    val pkg = c.packageName
    return when {
        !nm.areNotificationsEnabled() -> "Notifications are off: the alarm can't show." to
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, pkg)
        Build.VERSION.SDK_INT >= 34 && !nm.canUseFullScreenIntent() ->
            "Allow full-screen alerts, or the alarm only shows as a small banner." to
                Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, "package:$pkg".toUri())
        !AlarmScheduler.canScheduleExact(c) -> "Allow alarms & reminders, or the alarm can't be set." to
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
