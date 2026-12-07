package com.ytalarm

import android.Manifest
import android.os.Bundle
import dagger.hilt.android.AndroidEntryPoint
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel

/** The app's preferences. Each one is saved as soon as it changes. */
@AndroidEntryPoint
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
 * Snooze length, walk to stop and its settings, then Offline video, from SettingsViewModel. Read again when a
 * setting changes, after the "Physical activity" prompt, and on coming back to the screen, as after allowing
 * that permission in the phone's settings.
 */
@Composable
fun SettingsScreen(onBack: () -> Unit, vm: SettingsViewModel = hiltViewModel()) {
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
                Text(s.how, Modifier.padding(top = 6.dp), color = Palette.TextDim, fontSize = 13.sp)
            }
            SectionDivider(Modifier.padding(top = 8.dp, bottom = 16.dp))
            OfflineSettings(
                s.offline, progress,
                onSave = vm::setSaveVideos, onQuality = vm::setQuality, onWifiOnly = vm::setWifiOnly,
                onRetry = vm::retry, onDelete = vm::delete,
            )
            SectionDivider(Modifier.padding(top = 16.dp, bottom = 16.dp))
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
