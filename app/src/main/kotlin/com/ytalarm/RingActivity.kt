package com.ytalarm

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import android.os.UserManager
import android.view.View
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.annotation.OptIn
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Shows the video and the buttons. The alarm itself (tone, stall check, volume, a saved video's player)
 * is AlarmService: leaving this screen without STOP doesn't end it. A saved video's sound carries on;
 * a streamed one pauses and the tone plays instead.
 *
 * The activity makes the player view or WebView and runs its lifecycle; RingScreen (Compose) only lays it
 * out with the buttons, whose state and clicks are RingViewModel's.
 */
@AndroidEntryPoint
class RingActivity : ComponentActivity() {
    @Inject lateinit var settings: AlarmSettingsRepository
    private var web: WebView? = null
    private var playerView: PlayerView? = null
    // Out of sight since onStop (Back, Home, power button), until onStart.
    private var hidden = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Reopened from Recent apps after the alarm ended (its card outlived the app, e.g. the app was
        // killed): nothing is ringing, so close and take the card away.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0 && AlarmService.instance == null) {
            finishAndRemoveTask()
            return
        }
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        AlarmService.screenCreated(this)
        // Usually at once, before this returns: the service has chosen its video by the time this opens.
        lifecycleScope.launch {
            val id = videoToShow()
            if (!isFinishing) show(id)
        }
    }

    /**
     * The video the service chose, waiting for it if the ring hasn't fully started (AlarmService.ready, a few
     * milliseconds: the full-screen notification can open this first). Opened from the fallback banner, nothing
     * is ringing yet: the one played last, streamed here.
     */
    private suspend fun videoToShow(): String {
        AlarmService.ring.first { it.ready }
        return AlarmService.instance?.ringingVideo ?: settings.current().let { it.lastPlayed ?: it.wakeVideo }
    }

    @SuppressLint("SetJavaScriptEnabled")
    @OptIn(UnstableApi::class) // PlayerView.setShutterBackgroundColor
    private fun show(videoId: String) {
        // A saved video already plays in the service: show its picture. Its sound doesn't depend on this screen.
        playerView = AlarmService.instance?.videoPlayer?.let { p ->
            PlayerView(this).apply {
                useController = false
                setShutterBackgroundColor(Color.BLACK)
                setBackgroundColor(Color.BLACK)
                player = p
            }
        }
        // Otherwise it streams in a WebView.
        // Creating a WebView can fail (Android System WebView mid-update, low memory); the tone covers it.
        // Before the phone's first unlock since a reboot it can't run at all (its files are locked),
        // so don't try: the tone plays instead.
        web = if (playerView != null) {
            null
        } else if (!getSystemService(UserManager::class.java).isUserUnlocked) {
            AlarmService.videoFailed()
            null
        } else try {
            WebView(this).apply {
                settings.javaScriptEnabled = true
                // Without this, a WebView won't start video with sound until the user taps it.
                settings.mediaPlaybackRequiresUserGesture = false
                webChromeClient = WebChromeClient()
                webViewClient = object : WebViewClient() {
                    // Without this, a crashed page renderer takes the whole app (and the alarm) down with it.
                    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                        AlarmService.videoFailed()
                        return true
                    }
                }
                addJavascriptInterface(Bridge(), "Alarm")
                setBackgroundColor(Color.BLACK)
                // An https base URL gives the embed an origin/Referer; YouTube refuses embeds without one (error 153).
                loadDataWithBaseURL("https://github.com/rarrarrarr/yt-alarm", playerHtml(videoId, play = !hidden), "text/html", "utf-8", null)
            }
        } catch (_: Exception) {
            AlarmService.videoFailed()
            null
        }
        val content: View? = playerView ?: web
        setContent {
            YtAlarmTheme {
                RingScreen(content, onDone = ::finishAndRemoveTask)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        hidden = false
        AlarmService.screenVisible(this, true)
        web?.evaluateJavascript("window.wantPlay = true; window.player && player.playVideo && player.playVideo()", null)
    }

    override fun onResume() {
        super.onResume()
        // Opened from the fallback banner, because Android wouldn't start the service from the background.
        // With this screen in front it's allowed.
        if (AlarmService.instance == null && !isFinishing) {
            try {
                startForegroundService(Intent(this, AlarmService::class.java))
            } catch (_: Exception) {
                // The banner keeps ringing until STOP.
            }
        }
    }

    // Out of sight (Back, Home, power button): the video pauses and the service plays the tone.
    override fun onStop() {
        hidden = true
        AlarmService.screenVisible(this, false)
        web?.evaluateJavascript("window.wantPlay = false; window.player && player.pauseVideo && player.pauseVideo()", null)
        super.onStop()
    }

    override fun onDestroy() {
        AlarmService.screenDestroyed(this)
        playerView?.player = null
        web?.destroy()
        super.onDestroy()
    }

    /** The page that streams video [id]; [play]: whether the screen is showing, for window.wantPlay. */
    private fun playerHtml(id: String, play: Boolean) = """
        <!DOCTYPE html><html><head>
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <style>html,body{margin:0;height:100%;background:#000}#p{width:100%;height:100%}</style>
        </head><body><div id="p"></div>
        <script src="https://www.youtube.com/iframe_api"></script>
        <script>
          // Whether the ring screen is showing, so the video should be playing. Set by onStart/onStop.
          window.wantPlay = $play;
          function onYouTubeIframeAPIReady() {
            window.player = new YT.Player('p', {
              videoId: '$id',
              playerVars: { autoplay: 1, playsinline: 1, loop: 1, playlist: '$id', origin: 'https://github.com' },
              events: {
                onReady: function (e) { e.target.unMute(); e.target.setVolume(100); e.target.playVideo(); },
                onError: function () { Alarm.failed(); }
              }
            });
            setInterval(function () {
              if (!player.getPlayerState) return;
              // YouTube may start a video muted even after onReady unmuted it; keep asking.
              if (player.isMuted()) player.unMute();
              // A single playVideo() when the screen comes back isn't always obeyed (seen on the emulator:
              // the video stayed paused), so keep asking while it's paused, cued or not started.
              var s = player.getPlayerState();
              if (window.wantPlay && (s == -1 || s == 2 || s == 5)) player.playVideo();
              Alarm.position(player.getPlayerState(), player.getCurrentTime(), player.isMuted(), player.getVolume());
            }, 1000);
          }
        </script></body></html>
    """.trimIndent()

    inner class Bridge {
        @JavascriptInterface fun position(state: Int, time: Double, muted: Boolean, volume: Int) =
            runOnUiThread { AlarmService.videoPosition(state, time, muted || volume == 0) }
        @JavascriptInterface fun failed() = runOnUiThread { AlarmService.videoFailed() }
    }
}

/**
 * The ring screen, from RingViewModel: the video ([content], the activity's player view or WebView), and Snooze
 * and STOP. [onDone] closes the screen once one of them has ended the alarm.
 */
@Composable
fun RingScreen(content: View?, onDone: () -> Unit, vm: RingViewModel = hiltViewModel()) {
    val s by vm.state.collectAsStateWithLifecycle()
    RingScreen(
        content, s,
        onStop = { if (vm.stop()) onDone() },
        onSnooze = { if (vm.snooze()) onDone() },
    )
}

/**
 * The ring screen on black: the video ([content]), and Snooze and STOP below it. With no video (null), or one
 * that never started, it says why the tone plays instead. STOP's words and whether each button works come from
 * the service's ring state, which changes with each step (walk to stop).
 */
@Composable
fun RingScreen(content: View?, s: RingScreenState, onStop: () -> Unit, onSnooze: () -> Unit) {
    // Not ringing (opened from the fallback banner and the service couldn't start): STOP must work, as RingState's default.
    val ring = s.ring
    val left = ring.stepsLeft
    val snoozeAllowed = ring.snoozeAllowed
    Column(Modifier.fillMaxSize().background(ComposeColor.Black).safeDrawingPadding()) {
        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
            if (content != null) AndroidView({ content }, Modifier.fillMaxSize())
            // Over the video, which stays in place so that it can still start (and then this goes away).
            if (content == null || ring.videoNotPlaying) {
                Box(Modifier.fillMaxSize().background(ComposeColor.Black), contentAlignment = Alignment.Center) {
                    Text(
                        "The video can't play, so the alarm tone is playing.",
                        Modifier.padding(horizontal = 24.dp),
                        fontSize = 20.sp,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 28.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            RingButton(
                "Snooze ${s.snoozeMinutes} min", filled = false, enabled = snoozeAllowed, onClick = onSnooze,
                fontSize = 20.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f),
            )
            RingButton(
                when (left) {
                    0 -> "STOP"
                    1 -> "Walk 1 more step"
                    else -> "Walk $left more steps"
                },
                filled = true, enabled = left == 0, onClick = onStop,
                fontSize = if (left == 0) 28.sp else 20.sp, fontWeight = FontWeight.Bold,
                letterSpacing = 0.05.em, modifier = Modifier.weight(1f),
            )
        }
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
