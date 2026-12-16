package com.ytalarm.ui.main

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.ytalarm.ui.TopBar
import com.ytalarm.ui.Pill
import com.ytalarm.ui.AccentTextButton
import com.ytalarm.ui.AppIcon
import com.ytalarm.ui.Palette
import com.ytalarm.R
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Locale

/**
 * The time (tap it to change it), the days it rings on, the one permission problem that would stop the alarm
 * working, the wake-up video card, Set alarm, Turn off, Test in 10 s, stopping the paired phone's alarm, Settings,
 * and a line saying what the alarm will do.
 */
@Composable
fun MainScreen(
    openSettings: () -> Unit,
    vm: MainViewModel = hiltViewModel(),
    partner: PartnerStopViewModel = hiltViewModel(),
) {
    // Read again when a setting changes (the buttons here, a snooze, the alarm moving to the next day), and
    // the permissions each time the screen comes back (from the phone's settings, after Fix).
    val s by vm.state.collectAsStateWithLifecycle()
    val progress by vm.progress.collectAsStateWithLifecycle()
    LifecycleResumeEffect(vm) {
        vm.onResume()
        onPauseOrDispose {}
    }
    // Which dialog or sheet is open is the screen's own business, not the ViewModel's.
    var pickingTime by rememberSaveable { mutableStateOf(false) }
    var pickingVideo by rememberSaveable { mutableStateOf(false) }
    val alarm = s.alarm
    val locale = LocalConfiguration.current.locales[0]

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).windowInsetsPadding(WindowInsets.safeDrawing)) {
        TopBar("YT Alarm")
        Column(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 20.dp)) {
            Clock(s.hour, s.minute, pending = alarm.enabled && (s.hour != alarm.hour || s.minute != alarm.minute), onClick = { pickingTime = true })
            RingDays(s.days, locale, pending = alarm.enabled && s.days != alarm.days, onToggle = vm::toggleDay, Modifier.padding(top = 8.dp))
            s.problem?.let { (text, fix) -> Problem(text, fix, Modifier.padding(top = 16.dp)) }
            VideoCard(s.card, progress, onChange = { pickingVideo = true }, onRetry = vm::retryFailed, Modifier.padding(top = 16.dp))
            Pill(
                "Set alarm", filled = true, onClick = vm::setAlarm,
                Modifier.fillMaxWidth().padding(top = 16.dp), height = 52.dp, fontSize = 16.sp,
                enabled = s.days.isNotEmpty(),
            )
            Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Pill("Turn off", filled = false, onClick = vm::turnOff, Modifier.weight(1f), height = 48.dp)
                Pill("Test in 10 s", filled = false, onClick = vm::testIn10s, Modifier.weight(1f), height = 48.dp)
            }
            // Paired: stopping the other phone's alarm from this one.
            PartnerStop(Modifier.padding(top = 10.dp), partner)
            AccentTextButton(
                "Settings", onClick = openSettings,
                Modifier.fillMaxWidth().padding(top = 10.dp).heightIn(min = 48.dp), fontSize = 15.sp,
            )
            Text(
                statusLine(alarm, s.message, locale), Modifier.fillMaxWidth().padding(top = 6.dp),
                fontSize = 16.sp, textAlign = TextAlign.Center,
            )
            if (s.days.isEmpty()) {
                Text(
                    "Pick at least one day to set the alarm, or tap Turn off.", Modifier.fillMaxWidth().padding(top = 6.dp),
                    color = Palette.TextDim, fontSize = 14.sp, textAlign = TextAlign.Center,
                )
            }
        }
    }

    if (pickingTime) {
        AlarmTimeDialog(s.hour, s.minute, onSet = vm::pickTime, onDismiss = { pickingTime = false })
    }
    if (pickingVideo) {
        VideoPicker(
            s.picker, progress, onAdd = vm::addVideo, onShuffle = vm::setShuffle, onPick = vm::pick,
            onClose = { pickingVideo = false },
        )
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

/**
 * A button per day, in the phone's week order, filled in the card colour when the alarm rings that day; under
 * them the days in words, and "Not set yet" while they differ from the alarm's. A screen reader reads each as
 * a checkbox with the day's full name.
 */
@Composable
private fun RingDays(days: Set<DayOfWeek>, locale: Locale, pending: Boolean, onToggle: (DayOfWeek) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            DaysText.order(locale).forEach { day ->
                val on = day in days
                Box(
                    Modifier.size(44.dp).clip(CircleShape)
                        .background(if (on) Palette.Surface else Color.Transparent)
                        .border(1.dp, if (on) Palette.Surface else Palette.OutlineDim, CircleShape)
                        .toggleable(on, role = Role.Checkbox, onValueChange = { onToggle(day) })
                        .semantics { contentDescription = day.getDisplayName(TextStyle.FULL, locale) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        day.getDisplayName(TextStyle.NARROW, locale), Modifier.clearAndSetSemantics {},
                        color = if (on) Palette.Text else Palette.Outline, fontSize = 15.sp, fontWeight = FontWeight.Medium,
                    )
                }
            }
        }
        Row(Modifier.padding(top = 10.dp)) {
            Text(DaysText.summary(days, locale), color = Palette.TextDim, fontSize = 14.sp)
            if (pending) Text(" · Not set yet", color = Palette.Accent, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        }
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

/** Snoozed until when, else what the last button did, else whether the alarm is on, on which days and when. */
private fun statusLine(a: AlarmState, message: String?, locale: Locale): String = when {
    a.snoozedUntil != 0L -> "Snoozed until " + DateFormat.format("HH:mm", a.snoozedUntil)
    message != null -> message
    a.enabled -> "Alarm on: %s at %02d:%02d".format(DaysText.inSentence(a.days, locale), a.hour, a.minute)
    else -> "Alarm off"
}
