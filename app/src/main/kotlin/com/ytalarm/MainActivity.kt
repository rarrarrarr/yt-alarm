package com.ytalarm

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.format.DateFormat
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerDefaults
import androidx.compose.material3.TimePickerDialog
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            YtAlarmTheme {
                MainScreen(openSettings = { startActivity(Intent(this, SettingsActivity::class.java)) })
            }
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    override fun onResume() {
        super.onResume()
        // Ringing, but the ring screen was left and its notification swiped away (Android 14+ allows that):
        // opening the app is the way back to STOP.
        if (AlarmService.instance != null) {
            startActivity(AlarmService.ringIntent(this))
            return
        }
        // The settings can say "on" with nothing scheduled: after a reinstall (a new app isn't sent the update
        // broadcast until it's first opened) or a force stop (which may cancel the app's alarms). Set it again.
        AlarmScheduler.scheduleNext(this)
        Downloads.queueAll(this)
    }
}

/**
 * The time (tap it to change it), the one permission problem that would stop the alarm working, the wake-up
 * video card, Set alarm, Turn off, Test in 10 s, Settings, and a line saying what the alarm will do.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(openSettings: () -> Unit) {
    val c = LocalContext.current
    // The time shown, which Set alarm uses: the alarm's own until another is picked.
    var hour by rememberSaveable { mutableIntStateOf(AlarmScheduler.hour(c)) }
    var minute by rememberSaveable { mutableIntStateOf(AlarmScheduler.minute(c)) }
    var pickingTime by rememberSaveable { mutableStateOf(false) }
    // What the last button did ("Alarm set for…", "Test alarm in 10 seconds…"); else the line says what's set.
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    // Each second while showing, for the card's download percentage.
    val tick = pollWhile(1000)
    // Bumped by the buttons, so the screen reads the alarm again at once.
    var changed by remember { mutableIntStateOf(0) }
    // Permissions are read again each time the screen comes back (from the phone's settings, after Fix).
    var resumes by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        resumes++
        if (!AlarmScheduler.isEnabled(c)) message = null
        onPauseOrDispose {}
    }
    val problem = remember(resumes, changed) { permissionProblem(c) }
    val alarm = remember(tick, changed) { AlarmState.read(c) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).windowInsetsPadding(WindowInsets.safeDrawing)) {
        TopBar("YT Alarm")
        Column(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 20.dp)) {
            Clock(hour, minute, pending = alarm.enabled && (hour != alarm.hour || minute != alarm.minute), onClick = { pickingTime = true })
            if (problem != null) Problem(problem.first, problem.second, Modifier.padding(top = 16.dp))
            VideoCard(tick + changed, Modifier.padding(top = 16.dp))
            Pill(
                "Set alarm (daily)", filled = true,
                onClick = {
                    val at = AlarmScheduler.enable(c, hour, minute)
                    if (at > 0) message = "Alarm set for " + DateFormat.format("EEE HH:mm", at)
                    changed++
                },
                Modifier.fillMaxWidth().padding(top = 16.dp), height = 52.dp, fontSize = 16.sp,
            )
            Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Pill("Turn off", filled = false, onClick = {
                    AlarmScheduler.disable(c)
                    message = null
                    changed++
                }, Modifier.weight(1f), height = 48.dp)
                Pill("Test in 10 s", filled = false, onClick = {
                    AlarmScheduler.testIn(c, 10)
                    message = "Test alarm in 10 seconds. Lock the screen, or open a video and leave it playing."
                }, Modifier.weight(1f), height = 48.dp)
            }
            AccentTextButton(
                "Settings", onClick = openSettings,
                Modifier.fillMaxWidth().padding(top = 10.dp).heightIn(min = 48.dp), fontSize = 15.sp,
            )
            Text(
                statusLine(alarm, message), Modifier.fillMaxWidth().padding(top = 6.dp),
                fontSize = 16.sp, textAlign = TextAlign.Center,
            )
        }
    }

    if (pickingTime) {
        AlarmTimeDialog(hour, minute, onSet = { h, m ->
            hour = h
            minute = m
        }, onDismiss = { pickingTime = false })
    }
}

/**
 * Material 3's time picker in a dialog, in the phone's 12- or 24-hour style: the clock face, or typing the
 * time (the keyboard button), as the Material Components picker had.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AlarmTimeDialog(hour: Int, minute: Int, onSet: (Int, Int) -> Unit, onDismiss: () -> Unit) {
    val state = rememberTimePickerState(hour, minute, is24Hour = DateFormat.is24HourFormat(LocalContext.current))
    var typing by rememberSaveable { mutableStateOf(false) }
    // AM/PM: only the chosen one filled, without M3's dark pill behind the other.
    val colors = TimePickerDefaults.colors(periodSelectorContainerColor = Color.Transparent)
    TimePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton({ onSet(state.hour, state.minute); onDismiss() }) { Text("OK") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
        title = { Text("Alarm time", style = MaterialTheme.typography.labelMedium) },
        modeToggleButton = {
            IconButton({ typing = !typing }) {
                Icon(
                    painterResource(if (typing) R.drawable.ic_clock else R.drawable.ic_keyboard),
                    contentDescription = if (typing) "Pick the time on the clock" else "Type the time",
                    tint = Palette.TextDim,
                )
            }
        },
    ) {
        if (typing) TimeInput(state) else TimePicker(state, colors = colors)
    }
}

/**
 * The time, large, as in the mockups, in the phone's 12- or 24-hour style, with a hint under it: tap to
 * change it, or that the time picked isn't set yet. A screen reader reads it all as one button.
 */
@Composable
private fun Clock(hour: Int, minute: Int, pending: Boolean, onClick: () -> Unit) {
    val h24 = DateFormat.is24HourFormat(LocalContext.current)
    val time = if (h24) "%02d:%02d".format(hour, minute) else "%d:%02d".format((hour + 11) % 12 + 1, minute)
    val amPm = if (h24) "" else if (hour < 12) "AM" else "PM"
    val hint = if (pending) "Not set yet: tap Set alarm to use this time" else "Tap to change the time"
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick)
            .padding(top = 4.dp, bottom = 8.dp)
            .clearAndSetSemantics {
                contentDescription = "Alarm time $time $amPm. $hint"
                role = Role.Button
                onClick { onClick(); true }
            },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row {
            Text(time, Modifier.alignByBaseline(), fontSize = 64.sp, letterSpacing = (-0.02).em)
            if (amPm.isNotEmpty()) {
                Text(amPm, Modifier.alignByBaseline().padding(start = 8.dp), color = Palette.TextDim, fontSize = 22.sp)
            }
        }
        Text(hint, Modifier.padding(top = 2.dp), color = if (pending) Palette.Accent else Palette.TextDim, fontSize = 14.sp)
    }
}

/** The one permission problem that would stop the alarm working, with Fix, which opens the setting. */
@Composable
private fun Problem(text: String, fix: Intent, modifier: Modifier = Modifier) {
    val c = LocalContext.current
    Column(
        modifier.fillMaxWidth().background(Palette.Surface, RoundedCornerShape(16.dp)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AppIcon(R.drawable.ic_warning, Palette.Error)
            Text(text, Modifier.weight(1f), color = Palette.Error, fontSize = 14.sp)
        }
        Pill("Fix", filled = false, onClick = {
            try {
                c.startActivity(fix)
            } catch (_: ActivityNotFoundException) {
                // Some phones leave out a settings page (Do Not Disturb's, on some brands).
                c.startActivity(Intent(Settings.ACTION_SETTINGS))
            }
        }, height = 40.dp, fontSize = 14.sp)
    }
}

/** The alarm as AlarmScheduler has it. */
private data class AlarmState(val enabled: Boolean, val hour: Int, val minute: Int, val snoozedUntil: Long) {
    companion object {
        fun read(c: Context) = AlarmState(
            AlarmScheduler.isEnabled(c), AlarmScheduler.hour(c), AlarmScheduler.minute(c), AlarmScheduler.snoozedUntil(c),
        )
    }
}

/** Snoozed until when, else what the last button did, else whether the alarm is on and when. */
private fun statusLine(a: AlarmState, message: String?): String = when {
    a.snoozedUntil > System.currentTimeMillis() -> "Snoozed until " + DateFormat.format("HH:mm", a.snoozedUntil)
    message != null -> message
    a.enabled -> "Alarm on: every day at %02d:%02d".format(a.hour, a.minute)
    else -> "Alarm off"
}

/** The one permission problem that would stop the alarm from working, and the settings page that fixes it. */
private fun permissionProblem(c: Context): Pair<String, Intent>? {
    val nm = c.getSystemService(NotificationManager::class.java)
    val pkg = c.packageName
    return when {
        !nm.areNotificationsEnabled() -> "Notifications are off: the alarm can't show." to
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, pkg)
        Build.VERSION.SDK_INT >= 34 && !nm.canUseFullScreenIntent() ->
            "Allow full-screen alerts, or the alarm only shows as a small banner." to
                Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:$pkg"))
        !AlarmScheduler.canScheduleExact(c) -> "Allow alarms & reminders, or the alarm can't be set." to
            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$pkg"))
        !Settings.canDrawOverlays(c) ->
            "Allow display over other apps, or the alarm only rings as a banner while you're using the phone." to
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$pkg"))
        !c.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(pkg) ->
            "Set battery use to unrestricted, or the phone may put the app to sleep and skip the alarm." to
                @SuppressLint("BatteryLife")
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$pkg"))
        DoNotDisturb.blocksAlarms(c) ->
            "Do Not Disturb is set to block alarms, so it would silence this one too. Let alarms through." to
                Intent(Settings.ACTION_ZEN_MODE_PRIORITY_SETTINGS)
        else -> null
    }
}
