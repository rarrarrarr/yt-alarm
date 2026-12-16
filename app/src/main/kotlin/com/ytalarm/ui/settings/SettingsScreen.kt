package com.ytalarm.ui.settings

import android.Manifest
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.ytalarm.alarm.AlarmRules
import com.ytalarm.ui.TopBar
import com.ytalarm.ui.SectionDivider
import com.ytalarm.ui.SwitchRow
import com.ytalarm.ui.ValueRow
import com.ytalarm.ui.NumberDialog
import com.ytalarm.ui.Palette
import com.ytalarm.ui.log.AlarmLogActivity
import com.ytalarm.ui.pair.PairActivity
import kotlin.math.roundToInt

private enum class NumberSetting { SNOOZE, STEPS }

/**
 * Snooze length, the volume, walk to stop and its settings, then Offline video, from SettingsViewModel. Read again when a
 * setting changes, after the "Physical activity" prompt, and on coming back to the screen, as after allowing
 * that permission in the phone's settings.
 */
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    vm: SettingsViewModel = hiltViewModel(),
    openLog: (() -> Unit)? = null,
) {
    val c = LocalContext.current
    val showLog = openLog ?: { c.startActivity(Intent(c, AlarmLogActivity::class.java)) }
    val s by vm.state.collectAsStateWithLifecycle()
    val progress by vm.progress.collectAsStateWithLifecycle()
    LifecycleResumeEffect(vm) {
        vm.refresh()
        onPauseOrDispose {}
    }
    val stepPermission = rememberLauncherForActivityResult(RequestPermission()) { vm.refresh() }
    var asking by rememberSaveable { mutableStateOf<NumberSetting?>(null) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        TopBar("Settings", onBack = onBack)
        Column(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 20.dp)) {
            ValueRow("Snooze length", "${s.snooze} min", onClick = { asking = NumberSetting.SNOOZE })
            SwitchRow(
                "Raise the volume", if (s.raiseVolume) "To at least ${s.volumeFloor}% while ringing" else "Off", s.raiseVolume,
                onChange = vm::setRaiseVolume,
                Modifier.padding(top = 2.dp),
            )
            if (s.raiseVolume) VolumeFloorRow(s.volumeFloor, onSet = vm::setVolumeFloor)
            SwitchRow(
                "Vibrate", if (s.vibrate) "While ringing" else "Off", s.vibrate,
                onChange = vm::setVibrate,
                Modifier.padding(top = 2.dp),
            )
            SwitchRow(
                "Walk to stop", if (s.walk) "On · ${s.steps} ${if (s.steps == 1) "step" else "steps"}" else "Off", s.walk,
                onChange = { on ->
                    if (vm.setWalkToStop(on)) stepPermission.launch(Manifest.permission.ACTIVITY_RECOGNITION)
                },
                Modifier.padding(top = 2.dp),
            )
            if (s.walk) {
                Text(
                    "STOP stays off until you've walked this many steps (about 2 feet each), so you have to get out of bed.",
                    color = Palette.TextDim, fontSize = 13.sp,
                )
                ValueRow("Steps", "${s.steps}", onClick = { asking = NumberSetting.STEPS })
                SwitchRow("Snooze needs walking too", null, s.walkSnooze, onChange = vm::setWalkToSnooze)
                SwitchRow(
                    "Unlock without walking",
                    "After ${AlarmRules.WALK_ESCAPE_MS / 60_000} minutes of ringing, STOP works without the steps.",
                    s.walkEscape,
                    onChange = vm::setWalkEscape,
                )
                if (s.twoPhones != null) {
                    SwitchRow(
                        "Tapping phones needs walking too",
                        "Off, tapping your paired phone stops the alarm with steps still to walk.",
                        s.walkTap,
                        onChange = vm::setWalkToTap,
                    )
                }
                Text(s.how, Modifier.padding(top = 6.dp), color = Palette.TextDim, fontSize = 13.sp)
            }
            SectionDivider(Modifier.padding(top = 8.dp, bottom = 16.dp))
            OfflineSettings(
                s.offline, progress,
                onSave = vm::setSaveVideos, onQuality = vm::setQuality, onWifiOnly = vm::setWifiOnly,
                onRetry = vm::retry, onDelete = vm::delete,
            )
            SectionDivider(Modifier.padding(top = 16.dp, bottom = 8.dp))
            s.twoPhones?.let { ValueRow("Two phones", it, onClick = { c.startActivity(Intent(c, PairActivity::class.java)) }) }
            // What each alarm did: set, rang, the tone, the volume, how it stopped (AlarmLog).
            ValueRow("Recent alarms", "View", onClick = showLog)
            SectionDivider(Modifier.padding(top = 8.dp, bottom = 16.dp))
            Text("YT Alarm ${s.version}", color = Palette.TextDim, fontSize = 13.sp)
        }
    }

    when (asking) {
        NumberSetting.SNOOZE -> NumberDialog(
            "Snooze length", "min", 1, SettingsActivity.MAX_SNOOZE_MINUTES, s.snooze,
            onSet = vm::setSnoozeMinutes,
            onDismiss = { asking = null },
        )
        NumberSetting.STEPS -> NumberDialog(
            "Steps to walk", "steps", 1, SettingsActivity.MAX_WALK_STEPS, s.steps,
            onSet = vm::setWalkSteps,
            onDismiss = { asking = null },
        )
        null -> {}
    }
}

/**
 * The lowest volume, in steps of [VOLUME_STEP]%, on a slider. Saved when the slider is let go, not at each step
 * of the drag; it shows the value being dragged meanwhile.
 */
@Composable
private fun VolumeFloorRow(percent: Int, onSet: (Int) -> Unit) {
    var dragging by remember { mutableStateOf<Int?>(null) }
    val shown = dragging ?: percent
    val slider = remember {
        // steps: the stops between the two ends
        SliderState(percent.toFloat(), steps = 100 / VOLUME_STEP - 2, VOLUME_STEP.toFloat()..100f)
    }
    // Follows the saved value, except while it's being dragged.
    LaunchedEffect(percent) { if (dragging == null) slider.value = percent.toFloat() }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Slider(
            slider,
            onValueChange = {
                slider.value = it
                dragging = (it / VOLUME_STEP).roundToInt() * VOLUME_STEP
            },
            onValueChangeFinished = {
                dragging?.let(onSet)
                dragging = null
            },
            modifier = Modifier.weight(1f).semantics { contentDescription = "Lowest volume" },
        )
        Text("$shown%", color = Palette.TextDim, fontSize = 16.sp)
    }
}

private const val VOLUME_STEP = 10
