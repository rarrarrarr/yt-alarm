package com.ytalarm

import android.annotation.SuppressLint
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.UserManager
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.ui.PlayerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.R as MR

/**
 * Shows the video and the buttons. The alarm itself (tone, stall check, volume, a saved video's player)
 * is AlarmService: leaving this screen without STOP doesn't end it. A saved video's sound carries on;
 * a streamed one pauses and the tone plays instead.
 */
class RingActivity : AppCompatActivity() {
    private var web: WebView? = null
    private var playerView: PlayerView? = null
    private lateinit var stop: MaterialButton
    private lateinit var snooze: MaterialButton
    private val handler = Handler(Looper.getMainLooper())

    /** Walk to stop: keeps STOP disabled, showing the steps left, until they're walked. */
    private val updateStop = object : Runnable {
        override fun run() {
            // Not ringing (opened from the fallback banner and the service couldn't start): STOP must work.
            val left = AlarmService.instance?.stepsLeft ?: 0
            stop.isEnabled = left == 0
            stop.text = when (left) {
                0 -> "STOP"
                1 -> "Walk 1 more step"
                else -> "Walk $left more steps"
            }
            stop.textSize = if (left == 0) 28f else 20f
            snooze.isEnabled = AlarmService.instance?.snoozeAllowed ?: true
            handler.postDelayed(this, 250)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        AlarmService.screenCreated(this)

        // Opened from the fallback banner, the service hasn't chosen yet: stream the one played last.
        val videoId = AlarmService.instance?.ringingVideo ?: AlarmScheduler.lastPlayed(this) ?: AlarmScheduler.wakeVideo(this)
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
                loadDataWithBaseURL("https://github.com/rarrarrarr/yt-alarm", playerHtml(videoId), "text/html", "utf-8", null)
            }
        } catch (_: Exception) {
            AlarmService.videoFailed()
            null
        }
        val content: View = playerView ?: web ?: TextView(this).apply {
            text = "The video can't play, so the alarm tone is playing."
            textSize = 20f
            setTextColor(Ui.TEXT)
            setPadding(Ui.dp(this@RingActivity, 24), 0, Ui.dp(this@RingActivity, 24), 0)
            gravity = Gravity.CENTER
        }

        stop = ringButton(filled = true).apply {
            text = "STOP"
            textSize = 28f
            letterSpacing = 0.05f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setOnClickListener {
                // Disabled until the steps are walked, but a click can still be sent (accessibility tools).
                if ((AlarmService.instance?.stepsLeft ?: 0) > 0) return@setOnClickListener
                AlarmService.stop(this@RingActivity)
                finish()
            }
        }
        snooze = ringButton(filled = false).apply {
            text = "Snooze ${AlarmScheduler.snoozeMinutes(this@RingActivity)} min"
            textSize = 20f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setOnClickListener {
                // Disabled until the steps are walked (if it needs them), but a click can still be sent.
                if (AlarmService.instance?.snoozeAllowed == false) return@setOnClickListener
                AlarmService.snooze(this@RingActivity)
                finish()
            }
        }
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(Ui.dp(this@RingActivity, 16), Ui.dp(this@RingActivity, 16), Ui.dp(this@RingActivity, 16), Ui.dp(this@RingActivity, 28))
            addView(snooze, LinearLayout.LayoutParams(0, Ui.dp(this@RingActivity, 84), 1f))
            addView(stop, LinearLayout.LayoutParams(0, Ui.dp(this@RingActivity, 84), 1f).apply {
                marginStart = Ui.dp(this@RingActivity, 12)
            })
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            fitsSystemWindows = true
            addView(content, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(buttons, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        })
    }

    /**
     * STOP (M3 filled, in the accent) or Snooze (M3 outlined, on the card colour), as in the mockups. While walk
     * to stop keeps one off it turns dark, but its words stay readable (M3's disabled 38% would be too faint for
     * "Walk 12 more steps" half asleep).
     */
    private fun ringButton(filled: Boolean): MaterialButton =
        (if (filled) MaterialButton(this) else MaterialButton(this, null, MR.attr.materialButtonOutlinedStyle)).apply {
            insetTop = 0
            insetBottom = 0
            cornerRadius = Ui.dp(this@RingActivity, 20)
            val off = intArrayOf(-android.R.attr.state_enabled)
            backgroundTintList = ColorStateList(
                arrayOf(off, intArrayOf()),
                intArrayOf(Ui.SURFACE, if (filled) Ui.ACCENT else Ui.SURFACE),
            )
            setTextColor(ColorStateList(arrayOf(off, intArrayOf()), intArrayOf(Ui.TEXT_DIM, if (filled) Ui.ON_ACCENT else Ui.TEXT)))
            strokeWidth = Ui.dp(this@RingActivity, 1)
            strokeColor = ColorStateList(
                arrayOf(off, intArrayOf()),
                intArrayOf(Ui.OUTLINE_DIM, if (filled) Color.TRANSPARENT else Ui.OUTLINE),
            )
        }

    override fun onStart() {
        super.onStart()
        AlarmService.screenVisible(this, true)
        handler.post(updateStop)
        web?.evaluateJavascript("window.wantPlay = true; window.player && player.playVideo && player.playVideo()", null)
    }

    override fun onResume() {
        super.onResume()
        // Opened from the fallback banner, because Android wouldn't start the service from the background.
        // With this screen in front it's allowed.
        if (AlarmService.instance == null) {
            try {
                startForegroundService(Intent(this, AlarmService::class.java))
            } catch (_: Exception) {
                // The banner keeps ringing until STOP.
            }
        }
    }

    // Out of sight (Back, Home, power button): the video pauses and the service plays the tone.
    override fun onStop() {
        handler.removeCallbacks(updateStop)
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

    private fun playerHtml(id: String) = """
        <!DOCTYPE html><html><head>
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <style>html,body{margin:0;height:100%;background:#000}#p{width:100%;height:100%}</style>
        </head><body><div id="p"></div>
        <script src="https://www.youtube.com/iframe_api"></script>
        <script>
          // Whether the ring screen is showing, so the video should be playing. Set by onStart/onStop.
          window.wantPlay = true;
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
