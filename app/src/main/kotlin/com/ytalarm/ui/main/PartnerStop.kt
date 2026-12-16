package com.ytalarm.ui.main

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ytalarm.ui.Palette
import com.ytalarm.ui.Pill
import com.ytalarm.ui.pair.syncText

/**
 * On the main screen of a paired phone: "Stop Galaxy's alarm", which waits for the phones to touch, then says how it
 * went (PartnerStopViewModel); it waits by itself while Galaxy is heard ringing. Says when the two alarms no longer
 * match (PairSync). Nothing when not paired.
 */
@Composable
fun PartnerStop(modifier: Modifier = Modifier, vm: PartnerStopViewModel = hiltViewModel()) {
    val s by vm.state.collectAsStateWithLifecycle()
    // Listens for the partner ringing while the screen is in front.
    LifecycleResumeEffect(vm) {
        vm.resumed()
        onPauseOrDispose { vm.paused() }
    }
    val name = s.partner ?: return
    val view = LocalView.current
    DisposableEffect(s.keepScreenOn) {
        view.keepScreenOn = s.keepScreenOn
        onDispose { view.keepScreenOn = false }
    }
    Column(modifier) {
        if (s.armed) {
            Text(
                if (s.partnerRinging) "$name's alarm is ringing. Touch the backs of the phones together to stop it."
                else "Touch the backs of the phones together to stop $name's alarm.",
                Modifier.fillMaxWidth(), fontSize = 15.sp, textAlign = TextAlign.Center,
            )
            Pill("Cancel", filled = false, onClick = vm::cancel, Modifier.fillMaxWidth().padding(top = 8.dp), height = 48.dp)
        } else {
            Pill("Stop $name's alarm", filled = false, onClick = vm::arm, Modifier.fillMaxWidth(), height = 48.dp)
        }
        s.message?.let {
            Text(
                it, Modifier.fillMaxWidth().padding(top = 6.dp),
                color = if (s.error) Palette.Error else Palette.TextDim, fontSize = 14.sp, textAlign = TextAlign.Center,
            )
        }
        syncText(s.sync, name, here = false)?.let {
            Text(
                it, Modifier.fillMaxWidth().padding(top = 6.dp),
                color = Palette.TextDim, fontSize = 14.sp, textAlign = TextAlign.Center,
            )
        }
    }
}
