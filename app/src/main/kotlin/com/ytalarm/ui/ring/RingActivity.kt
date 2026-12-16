package com.ytalarm.ui.ring

import android.annotation.SuppressLint
import android.app.KeyguardManager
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
import androidx.lifecycle.lifecycleScope
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import com.ytalarm.AppWork
import com.ytalarm.R
import com.ytalarm.alarmlog.AlarmLog
import com.ytalarm.settings.AlarmSettingsRepository
import com.ytalarm.ui.YtAlarmTheme
import com.ytalarm.alarm.AlarmService
import com.ytalarm.alarm.Ringing
import com.ytalarm.pair.Taps
import com.ytalarm.videos.VideoLibrary
import com.ytalarm.videos.VideoRules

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
    @Inject lateinit var ringing: Ringing
    @Inject lateinit var library: VideoLibrary
    @Inject lateinit var log: AlarmLog
    @Inject lateinit var appWork: AppWork
    @Inject lateinit var taps: Taps
    // This screen's token for its reports to Ringing; null if it closed at once.
    private var token: Any? = null
    private var web: WebView? = null
    private var playerView: PlayerView? = null
    // Out of sight since onStop (Back, Home, power button), until onStart.
    private var hidden = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Reopened from Recent apps after the alarm ended (its card outlived the app, e.g. the app was
        // killed): nothing is ringing, so close and take the card away.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0 && ringing.current == null) {
            finishAndRemoveTask()
            return
        }
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Reads the paired phone while in front and armed (pair.TapStop arms it while ringing).
        taps.attach(this)
        // AndRemoveTask, when the ring ends: also takes this screen's card out of Recent apps.
        token = ringing.screenOpened(::finishAndRemoveTask)
        // Stopped by a tap, the screen stays up a while (Ringing.tapWindow): silence a streamed video. (A saved one's
        // player went with the ring.)
        lifecycleScope.launch {
            ringing.state.first { it.tapEnded != null }
            web?.loadUrl("about:blank")
        }
        // Usually at once, before this returns: the service has chosen its video by the time this opens.
        lifecycleScope.launch {
            val (id, start) = videoToShow()
            if (!isFinishing) show(id, start)
        }
    }

    /**
     * The video the service chose and where it starts, waiting for them if the ring hasn't fully started
     * (RingControl.ready, a few milliseconds: the full-screen notification can open this first). Opened from the
     * fallback banner, nothing is ringing yet: the one played last, streamed here, its start read from the list
     * on IO.
     */
    private suspend fun videoToShow(): Pair<String, Int> {
        ringing.state.first { it.ready }
        ringing.current?.ringingVideo?.let { return it to ringing.current!!.ringingStart }
        val id = settings.current().let { it.lastPlayed ?: it.wakeVideo }
        return id to VideoRules.startOf(library.get(id))
    }

    // InflateParams: the player view has no parent to inflate into; RingScreen places it (AndroidView), with its own size.
    @SuppressLint("SetJavaScriptEnabled", "InflateParams")
    private fun show(videoId: String, start: Int) {
        // A saved video already plays in the service: show its picture. Its sound doesn't depend on this screen.
        // From a layout with no controls in it (ring_player_view.xml), so PlayerView doesn't make them.
        playerView = ringing.current?.videoPlayer?.let { p ->
            (layoutInflater.inflate(R.layout.ring_player_view, null) as PlayerView).apply { player = p }
        }
        // Otherwise it streams in a WebView.
        // Creating a WebView can fail (Android System WebView mid-update, low memory); the tone covers it.
        // Before the phone's first unlock since a reboot it can't run at all (its files are locked),
        // so don't try: the tone plays instead.
        web = if (playerView != null) {
            null
        } else if (!getSystemService(UserManager::class.java).isUserUnlocked) {
            ringing.videoFailed()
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
                        ringing.videoFailed()
                        return true
                    }
                }
                addJavascriptInterface(Bridge(), "Alarm")
                setBackgroundColor(Color.BLACK)
                // An https base URL gives the embed an origin/Referer; YouTube refuses embeds without one (error 153).
                loadDataWithBaseURL("https://github.com/rarrarrarr/yt-alarm", playerHtml(videoId, start, play = !hidden), "text/html", "utf-8", null)
            }
        } catch (_: Exception) {
            ringing.videoFailed()
            null
        }
        val content: View? = playerView ?: web
        setContent {
            YtAlarmTheme {
                RingScreen(content, onDone = ::finishAndRemoveTask, onUnlock = ::unlock)
            }
        }
    }

    /** The real unlock prompt: a phone must be unlocked to read the other (Taps.locked). */
    private fun unlock() {
        getSystemService(KeyguardManager::class.java)?.requestDismissKeyguard(this, null)
    }

    // singleInstance: a later open (the banner tapped while this shows) arrives here; onResume reads it.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        hidden = false
        token?.let { ringing.screenVisible(it, true) }
        web?.evaluateJavascript("window.wantPlay = true; window.player && player.playVideo && player.playVideo()", null)
    }

    override fun onResume() {
        super.onResume()
        // Stopped by a tap: stays up for the repeat window (Ringing.tapWindow), then closes.
        if (ringing.current == null && !ringing.tapWindow && !isFinishing) {
            if (intent.getBooleanExtra(AlarmService.EXTRA_FROM_BANNER, false)) {
                // Opened from the fallback banner, because Android wouldn't start the service from the background.
                // With this screen in front it's allowed.
                try {
                    startForegroundService(Intent(this, AlarmService::class.java))
                } catch (e: Exception) {
                    // The banner keeps ringing until STOP.
                    appWork.launch { log.warn("service from banner", e) }
                }
            } else {
                // Nothing rings, and not from the banner: opened as a ring ended (the app behind it reopens the
                // ring screen while a ring is under way). Starting the service here would ring all over again.
                finishAndRemoveTask()
            }
        }
    }

    // Out of sight (Back, Home, power button): the video pauses and the service plays the tone.
    override fun onStop() {
        hidden = true
        token?.let { ringing.screenVisible(it, false) }
        web?.evaluateJavascript("window.wantPlay = false; window.player && player.pauseVideo && player.pauseVideo()", null)
        super.onStop()
    }

    override fun onDestroy() {
        token?.let { ringing.screenClosed(it) }
        playerView?.player = null
        web?.destroy()
        super.onDestroy()
    }

    /**
     * The page that streams video [id] from [start] seconds, and back there each time it ends; [play]: whether the
     * screen is showing, for window.wantPlay.
     */
    private fun playerHtml(id: String, start: Int, play: Boolean) = """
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
              // No loop: 1 (with playlist: id): it would loop back to 0:00. onStateChange loops it to the start.
              playerVars: { autoplay: 1, playsinline: 1, start: $start, origin: 'https://github.com' },
              events: {
                onReady: function (e) { e.target.unMute(); e.target.setVolume(100); e.target.playVideo(); },
                // 0: ended. Back to the start and on.
                onStateChange: function (e) { if (e.data == 0) { e.target.seekTo($start, true); e.target.playVideo(); } },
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
              // Ended and onStateChange's loop didn't take: loop it from here.
              if (s == 0) { player.seekTo($start, true); player.playVideo(); }
              Alarm.position(player.getPlayerState(), player.getCurrentTime(), player.isMuted(), player.getVolume());
            }, 1000);
          }
        </script></body></html>
    """.trimIndent()

    inner class Bridge {
        @JavascriptInterface fun position(state: Int, time: Double, muted: Boolean, volume: Int) =
            runOnUiThread { ringing.videoPosition(state, time, muted || volume == 0) }
        @JavascriptInterface fun failed() = runOnUiThread { ringing.videoFailed() }
    }
}
