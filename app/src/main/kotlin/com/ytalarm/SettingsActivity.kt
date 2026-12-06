package com.ytalarm

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The app's preferences. Each one is saved as soon as it changes. */
class SettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { YtAlarmTheme { SettingsScreen(onBack = ::finish) } }
    }

    companion object {
        const val MAX_SNOOZE_MINUTES = 60
        const val MAX_WALK_STEPS = 50
    }
}

private enum class NumberSetting { SNOOZE, STEPS }

/**
 * Snooze length, walk to stop and its settings, then Offline video. The values are read from AlarmScheduler
 * each time they could have changed: when one is set here, and each second while the screen shows (also
 * on coming back to it, as after allowing "Physical activity" in the phone's settings).
 */
@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val c = LocalContext.current
    val tick = pollWhile(1000)
    // Bumped when a setting changes here, so the screen reads it at once rather than at the next tick.
    var changed by remember { mutableIntStateOf(0) }
    val stepPermission = rememberLauncherForActivityResult(RequestPermission()) { changed++ }
    var asking by rememberSaveable { mutableStateOf<NumberSetting?>(null) }

    // Read on each tick and change; the keys make the reads run again.
    val s = remember(tick, changed) {
        Prefs(
            snooze = AlarmScheduler.snoozeMinutes(c),
            walk = AlarmScheduler.walkToStop(c),
            steps = AlarmScheduler.walkSteps(c),
            walkSnooze = AlarmScheduler.walkToSnooze(c),
            walkEscape = AlarmScheduler.walkEscape(c),
            how = stepCountingText(c),
        )
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        TopBar("Settings", onBack = onBack)
        Column(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 20.dp)) {
            ValueRow("Snooze length", "${s.snooze} min", onClick = { asking = NumberSetting.SNOOZE })
            SwitchRow(
                "Walk to stop", if (s.walk) "On · ${s.steps} ${if (s.steps == 1) "step" else "steps"}" else "Off", s.walk,
                onChange = { on ->
                    AlarmScheduler.setWalkToStop(c, on)
                    // The step detector is more accurate than counting from the accelerometer, but needs "Physical activity".
                    if (on && hasStepDetector(c) && !hasStepPermission(c)) {
                        stepPermission.launch(Manifest.permission.ACTIVITY_RECOGNITION)
                    }
                    changed++
                },
                Modifier.padding(top = 2.dp),
            )
            if (s.walk) {
                Text(
                    "STOP stays off until you've walked this many steps (about 2 feet each), so you have to get out of bed.",
                    color = Palette.TextDim, fontSize = 13.sp,
                )
                ValueRow("Steps", "${s.steps}", onClick = { asking = NumberSetting.STEPS })
                SwitchRow("Snooze needs walking too", null, s.walkSnooze, onChange = {
                    AlarmScheduler.setWalkToSnooze(c, it)
                    changed++
                })
                SwitchRow(
                    "Unlock without walking",
                    "After ${Rules.WALK_ESCAPE_MS / 60_000} minutes of ringing, STOP works without the steps.",
                    s.walkEscape,
                    onChange = {
                        AlarmScheduler.setWalkEscape(c, it)
                        changed++
                    },
                )
                Text(s.how, Modifier.padding(top = 6.dp), color = Palette.TextDim, fontSize = 13.sp)
            }
            SectionDivider(Modifier.padding(top = 8.dp, bottom = 16.dp))
            OfflineSettings(tick)
            SectionDivider(Modifier.padding(top = 16.dp, bottom = 16.dp))
            Text("YT Alarm ${appVersion(c)}", color = Palette.TextDim, fontSize = 13.sp)
        }
    }

    when (asking) {
        NumberSetting.SNOOZE -> NumberDialog(
            "Snooze length", "min", 1, SettingsActivity.MAX_SNOOZE_MINUTES, s.snooze,
            onSet = { AlarmScheduler.setSnoozeMinutes(c, it); changed++ },
            onDismiss = { asking = null },
        )
        NumberSetting.STEPS -> NumberDialog(
            "Steps to walk", "steps", 1, SettingsActivity.MAX_WALK_STEPS, s.steps,
            onSet = { AlarmScheduler.setWalkSteps(c, it); changed++ },
            onDismiss = { asking = null },
        )
        null -> {}
    }
}

private data class Prefs(
    val snooze: Int,
    val walk: Boolean,
    val steps: Int,
    val walkSnooze: Boolean,
    val walkEscape: Boolean,
    val how: String,
)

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
