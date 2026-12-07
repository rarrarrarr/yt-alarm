package com.ytalarm

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.runBlocking

/** What the Settings screen shows: snooze, walk to stop and its settings, the Offline video section, the version. */
data class SettingsState(
    val snooze: Int,
    val walk: Boolean,
    val steps: Int,
    val walkSnooze: Boolean,
    val walkEscape: Boolean,
    /** How the steps will be counted. */
    val how: String,
    val offline: OfflineState,
    val version: String,
)

/**
 * The Settings screen's state and what its rows do. Each setting is saved as soon as it changes; the state
 * then follows (appChanges). Answering the "Physical activity" prompt changes no setting, so the screen calls
 * [refresh] after it.
 */
class SettingsViewModel(app: Application, io: CoroutineDispatcher = Dispatchers.IO) : ScreenViewModel<SettingsState>(app, io) {
    val progress = downloadProgress()

    /**
     * The yt-dlp line's status, kept here so that read() needn't wait for DataStore (see ScreenViewModel). The
     * first value is read when the ViewModel is made, on the main thread, as the rest of the first read.
     */
    private val ytDlp: StateFlow<YtDlpStatus> = YtDlpUpdater.status(app).let { status ->
        status.stateIn(viewModelScope, SharingStarted.Eagerly, runBlocking { status.first() })
    }

    // A StateFlow's value is set before its collectors hear of it, so the read this starts sees the new status.
    override fun changes() = merge(appChanges(app), ytDlp.drop(1).map {})

    override fun read() = SettingsState(
        snooze = AlarmScheduler.snoozeMinutes(app),
        walk = AlarmScheduler.walkToStop(app),
        steps = AlarmScheduler.walkSteps(app),
        walkSnooze = AlarmScheduler.walkToSnooze(app),
        walkEscape = AlarmScheduler.walkEscape(app),
        how = stepCountingText(app),
        offline = OfflineState.read(app, ytDlp.value),
        version = appVersion(app),
    )

    fun setSnoozeMinutes(minutes: Int) = AlarmScheduler.setSnoozeMinutes(app, minutes)
    fun setWalkSteps(steps: Int) = AlarmScheduler.setWalkSteps(app, steps)
    fun setWalkToSnooze(on: Boolean) = AlarmScheduler.setWalkToSnooze(app, on)
    fun setWalkEscape(on: Boolean) = AlarmScheduler.setWalkEscape(app, on)

    /**
     * Walk to stop on or off. True if the screen should ask for "Physical activity": the step detector is more
     * accurate than counting from the accelerometer, but needs it.
     */
    fun setWalkToStop(on: Boolean): Boolean {
        AlarmScheduler.setWalkToStop(app, on)
        return on && hasStepDetector(app) && !hasStepPermission(app)
    }

    fun setSaveVideos(on: Boolean) {
        AlarmScheduler.setSaveVideos(app, on)
        if (on) Downloads.queueAll(app) else Downloads.cancelAll(app)
    }

    fun setQuality(quality: Int) = AlarmScheduler.setQuality(app, quality)

    fun setWifiOnly(on: Boolean) {
        AlarmScheduler.setWifiOnly(app, on)
        Downloads.requeue(app)
    }

    fun retry(id: String) = Downloads.retry(app, id)
    fun delete(id: String) {
        Downloads.delete(app, id)
    }

    companion object {
        /** Makes it with the screen's Application (see ScreenViewModel.app). */
        val Factory = viewModelFactory { initializer { SettingsViewModel(this[APPLICATION_KEY]!!) } }
    }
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
