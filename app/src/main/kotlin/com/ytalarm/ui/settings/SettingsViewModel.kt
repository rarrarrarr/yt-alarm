package com.ytalarm.ui.settings

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineDispatcher
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import javax.inject.Inject
import com.ytalarm.IoDispatcher
import com.ytalarm.pair.PairStore
import com.ytalarm.pair.TapSupport
import com.ytalarm.pair.Taps
import com.ytalarm.settings.AlarmSettingsRepository
import com.ytalarm.ui.ScreenViewModel
import com.ytalarm.videos.Downloads
import com.ytalarm.videos.VideoLibrary
import com.ytalarm.ytdlp.YtDlpStatus
import com.ytalarm.ytdlp.YtDlpUpdater

/** What the Settings screen shows: snooze, the volume, vibration, walk to stop and its settings, the Offline video section, the version. */
data class SettingsState(
    val snooze: Int,
    val raiseVolume: Boolean,
    /** The lowest volume, in percent, with [raiseVolume] on. */
    val volumeFloor: Int,
    val vibrate: Boolean,
    val walk: Boolean,
    val steps: Int,
    val walkSnooze: Boolean,
    val walkEscape: Boolean,
    /** "Tapping phones needs walking too": shown with walk to stop on, on a phone that can tap ([twoPhones]). */
    val walkTap: Boolean,
    /** How the steps will be counted. */
    val how: String,
    val offline: OfflineState,
    val version: String,
    /** The Two phones row: the paired phone's name, "Not paired", or null to hide it (no NFC or card emulation). */
    val twoPhones: String?,
)

/**
 * The Settings screen's state and what its rows do. Each setting is saved as soon as it changes; the state
 * then follows (ScreenViewModel.changes). Answering the "Physical activity" prompt changes no setting, so the screen calls
 * [refresh] after it.
 */
@HiltViewModel
class SettingsViewModel @Inject constructor(
    app: Application,
    @IoDispatcher io: CoroutineDispatcher,
    settings: AlarmSettingsRepository,
    library: VideoLibrary,
    private val downloads: Downloads,
    ytDlpUpdater: YtDlpUpdater,
    private val taps: Taps,
    private val pairs: PairStore,
) : ScreenViewModel<SettingsState>(app, io, settings, library, downloads) {
    val progress = downloadProgress()

    /**
     * The yt-dlp line's status, kept here so that read() needn't wait for DataStore (see ScreenViewModel). The
     * first value is read when the ViewModel is made, on the main thread, as the rest of the first read.
     */
    private val ytDlp: StateFlow<YtDlpStatus> = ytDlpUpdater.status.let { status ->
        status.stateIn(viewModelScope, SharingStarted.Eagerly, runBlocking { status.first() })
    }

    // A StateFlow's value is set before its collectors hear of it, so the read this starts sees the new status.
    override fun changes() = merge(super.changes(), ytDlp.drop(1).map {}, pairs.changes.drop(1).map {})

    override suspend fun read(): SettingsState {
        val s = settings.current()
        return SettingsState(
            snooze = s.snoozeMinutes,
            raiseVolume = s.raiseVolume,
            volumeFloor = s.volumeFloor,
            vibrate = s.vibrate,
            walk = s.walkToStop,
            steps = s.walkSteps,
            walkSnooze = s.walkToSnooze,
            walkEscape = s.walkEscape,
            walkTap = s.walkToTap,
            how = stepCountingText(app),
            offline = OfflineState.from(s, library.all(), ytDlp.value),
            version = appVersion(app),
            twoPhones = if (taps.support == TapSupport.NONE) null else pairs.get()?.phone?.name ?: "Not paired",
        )
    }

    /** Runs a setting's change; the state follows once it's saved (AlarmSettingsRepository.changes). */
    private fun change(block: suspend () -> Unit) {
        viewModelScope.launch { block() }
    }

    fun setSnoozeMinutes(minutes: Int) = change { settings.setSnoozeMinutes(minutes) }
    fun setRaiseVolume(on: Boolean) = change { settings.setRaiseVolume(on) }
    fun setVolumeFloor(percent: Int) = change { settings.setVolumeFloor(percent) }
    fun setVibrate(on: Boolean) = change { settings.setVibrate(on) }
    fun setWalkSteps(steps: Int) = change { settings.setWalkSteps(steps) }
    fun setWalkToSnooze(on: Boolean) = change { settings.setWalkToSnooze(on) }
    fun setWalkEscape(on: Boolean) = change { settings.setWalkEscape(on) }
    fun setWalkToTap(on: Boolean) = change { settings.setWalkToTap(on) }

    /**
     * Walk to stop on or off. True if the screen should ask for "Physical activity": the step detector is more
     * accurate than counting from the accelerometer, but needs it.
     */
    fun setWalkToStop(on: Boolean): Boolean {
        change { settings.setWalkToStop(on) }
        return on && hasStepDetector(app) && !hasStepPermission(app)
    }

    fun setSaveVideos(on: Boolean) = change {
        settings.setSaveVideos(on)
        if (on) downloads.queueAll() else downloads.cancelAll()
    }

    fun setQuality(quality: Int) = change { settings.setQuality(quality) }

    fun setWifiOnly(on: Boolean) = change {
        settings.setWifiOnly(on)
        downloads.requeue()
    }

    fun retry(id: String) = change { downloads.retry(id) }
    fun delete(id: String) = change { downloads.delete(id) }
}

/** The version name the build gave the app (app/build.gradle.kts): its commit, so a build can be traced. */
private fun appVersion(c: Context): String =
    c.packageManager.getPackageInfo(c.packageName, 0).versionName ?: "unknown"

private fun hasStepPermission(c: Context) =
    c.checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED

private fun hasStepDetector(c: Context) =
    c.getSystemService(SensorManager::class.java)?.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR) != null

/** How the steps will be counted. */
private fun stepCountingText(c: Context) = when {
    !hasStepDetector(c) ->
        "This phone has no step sensor, so steps are counted from its motion. Shaking the phone may count too."
    !hasStepPermission(c) ->
        "Allow \"Physical activity\" (in the app's permissions) to count steps with the step sensor. " +
            "Until then they're counted from the phone's motion, and shaking it may count too."
    else -> "Steps are counted by the phone's step sensor."
}
