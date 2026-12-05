package com.ytalarm

import android.annotation.SuppressLint
import android.app.Activity
import android.app.KeyguardManager
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.UserManager
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Shows the video and the buttons. The alarm itself (tone, stall check, volume) is AlarmService:
 * leaving this screen without STOP doesn't end it, the tone plays instead.
 */
class RingActivity : Activity() {
    private var web: WebView? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        AlarmService.screenCreated(this)

        val videoId = AlarmScheduler.videoId(this)
        // Creating a WebView can fail (Android System WebView mid-update, low memory); the tone covers it.
        // Before the phone's first unlock since a reboot it can't run at all (its files are locked),
        // so don't try: the tone plays instead.
        web = if (!getSystemService(UserManager::class.java).isUserUnlocked) {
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
        val content: View = web ?: TextView(this).apply {
            text = "The video can't play, so the alarm tone is playing."
            textSize = 20f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }

        val stop = Button(this).apply {
            text = "STOP"
            textSize = 28f
            setOnClickListener { AlarmService.stop(this@RingActivity); finish() }
        }
        val openYt = Button(this).apply {
            text = "Open in YouTube"
            setOnClickListener { openInYouTube(videoId) }
        }
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(openYt, LinearLayout.LayoutParams(0, 200, 1f))
            addView(stop, LinearLayout.LayoutParams(0, 200, 1f))
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            fitsSystemWindows = true
            addView(content, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(buttons, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        })
    }

    override fun onStart() {
        super.onStart()
        AlarmService.screenVisible(this, true)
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
        AlarmService.screenVisible(this, false)
        web?.evaluateJavascript("window.wantPlay = false; window.player && player.pauseVideo && player.pauseVideo()", null)
        super.onStop()
    }

    override fun onDestroy() {
        AlarmService.screenDestroyed(this)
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

    private fun openInYouTube(id: String) {
        // YouTube can't show over the lock screen, so ask the user to unlock first.
        getSystemService(KeyguardManager::class.java).requestDismissKeyguard(
            this,
            object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=$id")))
                    AlarmService.stop(this@RingActivity)
                    finish()
                }
            },
        )
    }
}
