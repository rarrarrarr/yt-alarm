package com.ytalarm.ui.ring

import android.view.View
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.ytalarm.pair.Action
import com.ytalarm.ui.Palette
import com.ytalarm.ui.YtAlarmTheme

/**
 * The ring screen, from RingViewModel: the video ([content], the activity's player view or WebView), and Snooze
 * and STOP. [onDone] closes the screen once STOP has ended the alarm. Snooze leaves it to the ring: it rings on until
 * the snooze is saved, and the ring closes its screen as it ends (Ringing.ended). Closed sooner, the app's main
 * screen behind it came back while the ring was still under way, and opened the ring screen again. [onUnlock] opens
 * the unlock prompt, for tapping phones.
 */
@Composable
fun RingScreen(content: View?, onDone: () -> Unit, onUnlock: () -> Unit, vm: RingViewModel = hiltViewModel()) {
    val s by vm.state.collectAsStateWithLifecycle()
    RingScreen(
        content, s,
        onStop = { if (vm.stop()) onDone() },
        onSnooze = { vm.snooze() },
        onUnlock = onUnlock,
        onClose = onDone,
    )
}

/**
 * The ring screen on black: the video ([content]), and Snooze and STOP below it. With no video (null), or one
 * that never started, it says why the tone plays instead. STOP's words and whether each button works come from
 * the service's ring state, which changes with each step (walk to stop). Paired, a line above the buttons says the
 * phones can be touched to stop, or to snooze once Snooze has chosen that (then Snooze says "Just this phone").
 * Stopped or snoozed by a tap, it says so in place of the buttons, with Close, for the repeat window
 * (Ringing.tapWindow).
 */
@Composable
fun RingScreen(
    content: View?,
    s: RingScreenState,
    onStop: () -> Unit,
    onSnooze: () -> Unit,
    onUnlock: () -> Unit = {},
    onClose: () -> Unit = {},
) {
    // Not ringing (opened from the fallback banner and the service couldn't start): STOP must work, as RingState's default.
    val ring = s.ring
    val left = ring.stepsLeft
    val snoozeAllowed = ring.snoozeAllowed
    Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
            // Stopped by a tap: no video, just the words below.
            if (ring.tapEnded != null) return@Box
            if (content != null) AndroidView({ content }, Modifier.fillMaxSize())
            // Over the video, which stays in place so that it can still start (and then this goes away).
            if (content == null || ring.videoNotPlaying) {
                Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                    Text(
                        "The video can't play, so the alarm tone is playing.",
                        Modifier.padding(horizontal = 24.dp),
                        fontSize = 20.sp,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
        ring.tapEnded?.let {
            EndedByTap(it, onClose)
            return@Column
        }
        TapLine(s.tap, s.tapAction, s.snoozeMinutes, ring.tapNeeded, onUnlock)
        // Snooze chosen for the tap: the button now snoozes this phone alone.
        val snoozeChosen = s.tapAction == Action.SNOOZE && (s.tap == TapHint.TAP || s.tap == TapHint.UNLOCK)
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 28.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            RingButton(
                if (snoozeChosen) "Just this phone" else "Snooze ${s.snoozeMinutes} min", filled = false,
                enabled = snoozeAllowed && !(snoozeChosen && ring.tapNeeded), onClick = onSnooze,
                fontSize = 20.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f),
            )
            // The other phone rings too: only a tap stops both (the line above says how).
            val stop = left == 0 && !ring.tapNeeded
            RingButton(
                when {
                    ring.tapNeeded -> "Touch the phones"
                    left == 0 -> "STOP"
                    left == 1 -> "Walk 1 more step"
                    else -> "Walk $left more steps"
                },
                filled = true, enabled = stop, onClick = onStop,
                fontSize = if (stop) 28.sp else 20.sp, fontWeight = FontWeight.Bold,
                letterSpacing = 0.05.em, modifier = Modifier.weight(1f),
            )
        }
    }
}

/**
 * What the ring screen says about tapping the paired phone, above the buttons; nothing when not paired. [action] is
 * what a tap does, [minutes] the snooze length; [needed]: the other phone rings too, so only a tap will do.
 */
@Composable
private fun TapLine(hint: TapHint, action: Action, minutes: Int, needed: Boolean, onUnlock: () -> Unit) {
    val snooze = action == Action.SNOOZE
    val too = if (needed) "The other phone is ringing too. " else ""
    val text = when (hint) {
        TapHint.NONE -> return
        TapHint.TAP -> too + when {
            snooze -> "Touch the backs of the phones together to snooze both for $minutes min."
            needed -> "Touch the backs of the phones together to stop both."
            else -> "Or touch the backs of the phones together to stop both."
        }
        TapHint.UNLOCK -> too + "To ${if (snooze) "snooze" else "stop"} both by touching the phones, unlock one of them."
        TapHint.WALK -> "Phones touched. The alarm ${if (snooze) "snoozes" else "stops"} once you've walked the steps."
    }
    Row(
        Modifier.fillMaxWidth().padding(start = 24.dp, top = 12.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, Modifier.weight(1f), color = Palette.TextDim, fontSize = 15.sp)
        if (hint == TapHint.UNLOCK) TextButton(onUnlock) { Text("Unlock", fontSize = 15.sp) }
    }
}

/** In place of the buttons once a tap has stopped or snoozed ([action]) the ring, while the other phone may still touch again. */
@Composable
private fun EndedByTap(action: Action, onClose: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            "${if (action == Action.SNOOZE) "Snoozed" else "Stopped"} by touching the phones. If the other one still rings, touch them again.",
            Modifier.padding(horizontal = 8.dp, vertical = 12.dp),
            fontSize = 18.sp,
            textAlign = TextAlign.Center,
        )
        RingButton(
            "Close", filled = false, enabled = true, onClick = onClose,
            fontSize = 20.sp, fontWeight = FontWeight.Medium, modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * STOP (M3 filled, in the accent) or Snooze (M3 outlined look, on the card colour), 84 dp tall, as in the
 * mockups. While walk to stop keeps one off it turns dark, but its words stay readable (M3's disabled 38%
 * would be too faint for "Walk 12 more steps" half asleep).
 */
@Composable
private fun RingButton(
    label: String,
    filled: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    fontSize: TextUnit,
    fontWeight: FontWeight,
    modifier: Modifier = Modifier,
    letterSpacing: TextUnit = TextUnit.Unspecified,
) {
    Button(
        onClick,
        modifier.height(84.dp),
        enabled = enabled,
        shape = RoundedCornerShape(20.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (filled) Palette.Accent else Palette.Surface,
            contentColor = if (filled) Palette.OnAccent else Palette.Text,
            disabledContainerColor = Palette.Surface,
            disabledContentColor = Palette.TextDim,
        ),
        border = when {
            !enabled -> BorderStroke(1.dp, Palette.OutlineDim)
            filled -> null
            else -> BorderStroke(1.dp, Palette.Outline)
        },
    ) {
        Text(label, fontSize = fontSize, fontWeight = fontWeight, letterSpacing = letterSpacing, textAlign = TextAlign.Center)
    }
}

@Preview(widthDp = 411, heightDp = 891)
@Composable
private fun RingScreenPreview() = YtAlarmTheme { RingScreen(null, RingScreenState(snoozeMinutes = 8), {}, {}) }
