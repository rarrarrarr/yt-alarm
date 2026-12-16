package com.ytalarm.ui.pair

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.ytalarm.pair.BleRadio
import com.ytalarm.pair.BleSupport
import com.ytalarm.pair.Mode
import com.ytalarm.pair.TapSupport
import com.ytalarm.pair.Taps
import com.ytalarm.ui.AccentTextButton
import com.ytalarm.ui.Palette
import com.ytalarm.ui.Pill
import com.ytalarm.ui.TopBar
import com.ytalarm.ui.YtAlarmTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/** Pairing with another phone, by touching them together; one sends its alarm, the other gets it. */
@AndroidEntryPoint
class PairActivity : ComponentActivity() {
    @Inject lateinit var taps: Taps

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        taps.attach(this) // reads while this screen is in front and the phone is armed
        setContent { YtAlarmTheme { PairScreen(onBack = ::finish) } }
    }
}

/** The Two phones screen, from PairViewModel. Read again on coming back, as after turning NFC on in the phone's settings. */
@Composable
fun PairScreen(onBack: () -> Unit, vm: PairViewModel = hiltViewModel()) {
    val c = LocalContext.current
    val s by vm.state.collectAsStateWithLifecycle()
    LifecycleResumeEffect(vm) {
        vm.refresh()
        onPauseOrDispose {}
    }
    var confirming by rememberSaveable { mutableStateOf(false) }
    // "Nearby devices": read again however it was answered.
    val nearby = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { vm.refresh() }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        TopBar("Two phones", onBack = onBack)
        Column(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                "Touch two phones together to pair them and copy one's alarm to the other: the time and days, the " +
                    "videos, snooze and walk to stop. Volume and video settings stay each phone's own.",
                color = Palette.TextDim, fontSize = 14.sp,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(s.pairedWith?.let { "Paired with $it" } ?: "Not paired", Modifier.weight(1f), fontSize = 16.sp)
                if (s.pairedWith != null && s.armed == Mode.NONE) AccentTextButton("Forget", onClick = vm::forget)
            }
            when (s.support) {
                TapSupport.NONE -> Text("This phone has no NFC, so it can't pair by touch.", color = Palette.Error)
                TapSupport.OFF -> {
                    Text("NFC is off.", color = Palette.Error)
                    Pill("Turn on NFC", filled = true, onClick = { c.startActivity(Intent(Settings.ACTION_NFC_SETTINGS)) })
                }
                TapSupport.READY -> if (s.armed == Mode.NONE) {
                    Pill("Send my alarm", filled = true, onClick = vm::send, modifier = Modifier.fillMaxWidth())
                    Pill("Get an alarm", filled = false, onClick = { confirming = true }, modifier = Modifier.fillMaxWidth())
                } else {
                    Text("Hold the backs of the phones together", fontSize = 22.sp, fontWeight = FontWeight.Medium)
                    Text(
                        if (s.armed == Mode.SEND) {
                            "Sending your alarm. On the other phone, choose Get an alarm. Keep both unlocked."
                        } else {
                            "Waiting for the other phone's alarm. On it, choose Send my alarm. Keep both unlocked."
                        },
                        color = Palette.TextDim, fontSize = 14.sp,
                    )
                    Pill("Cancel", filled = false, onClick = vm::cancel, modifier = Modifier.fillMaxWidth())
                }
            }
            s.message?.let { Text(it.text, color = if (it.error) Palette.Error else Palette.Ok, fontSize = 15.sp) }
            s.pairedWith?.takeIf { s.armed == Mode.NONE }?.let { syncText(s.sync, it, here = true) }?.let {
                Text(it, color = Palette.Error, fontSize = 14.sp)
            }
            // Hearing the partner ring: then only touching the phones stops both (pair.RingBeacon).
            val partner = s.pairedWith
            if (partner != null && s.armed == Mode.NONE) {
                when (s.ble) {
                    BleSupport.NEEDS_PERMISSION -> {
                        Text(
                            "Allow Nearby devices, so this phone hears when $partner rings too. Then only touching " +
                                "the phones stops them, so neither can be turned off from bed.",
                            color = Palette.TextDim, fontSize = 14.sp,
                        )
                        Pill("Allow", filled = false, onClick = { nearby.launch(BleRadio.PERMISSIONS) }, modifier = Modifier.fillMaxWidth())
                    }
                    BleSupport.OFF -> Text(
                        "Bluetooth is off, so this phone can't hear when $partner rings: STOP works on its own.",
                        color = Palette.TextDim, fontSize = 14.sp,
                    )
                    BleSupport.NONE, BleSupport.READY -> {}
                }
            }
            s.saving?.let { (saved, all) ->
                Text(
                    if (saved == all) "Its videos are saved." else "Saving its videos: $saved of $all.",
                    color = Palette.TextDim, fontSize = 14.sp,
                )
            }
        }
    }

    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text("Replace your alarm?") },
            text = {
                Text(
                    "The other phone's alarm takes the place of this one's: the time and days, the videos, snooze and " +
                        "walk to stop." + (s.pairedWith?.let { " This phone stops being paired with $it." } ?: ""),
                )
            },
            confirmButton = {
                TextButton({
                    confirming = false
                    vm.get()
                }) { Text("Get alarm") }
            },
            dismissButton = { TextButton({ confirming = false }) { Text("Cancel") } },
        )
    }
}
