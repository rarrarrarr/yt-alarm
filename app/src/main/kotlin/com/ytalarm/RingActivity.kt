package com.ytalarm

import android.annotation.SuppressLint
import android.app.Activity
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Intent
import android.graphics.Color
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.Button
import android.widget.LinearLayout

class RingActivity : Activity() {
    private lateinit var web: WebView
    private var tone: Ringtone? = null
    private var playing = false
    private var savedVolume = -1
    private var focus: AudioFocusRequest? = null
    private val handler = Handler(Looper.getMainLooper())

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        getSystemService(NotificationManager::class.java).cancel(AlarmReceiver.NOTIFICATION_ID)

        raiseMediaVolume()
        takeAudioFocus()

        val videoId = AlarmScheduler.videoId(this)
        web = WebView(this).apply {
            settings.javaScriptEnabled = true
            // Without this, a WebView won't start video with sound until the user taps it.
            settings.mediaPlaybackRequiresUserGesture = false
            webChromeClient = WebChromeClient()
            addJavascriptInterface(Bridge(), "Alarm")
            setBackgroundColor(Color.BLACK)
        }
        // An https base URL gives the embed an origin/Referer; YouTube refuses embeds without one (error 153).
        web.loadDataWithBaseURL("https://github.com/rarrarrarr/yt-alarm", playerHtml(videoId), "text/html", "utf-8", null)

        val stop = Button(this).apply {
            text = "STOP"
            textSize = 28f
            setOnClickListener { finish() }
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
            addView(web, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(buttons, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        })

        // The fallback that makes this safe to rely on: no internet, embed blocked, ad stuck, anything:
        // if the video isn't playing in 20 s, you get a normal alarm tone.
        handler.postDelayed({ if (!playing) startTone() }, 20_000)
    }

    private fun playerHtml(id: String) = """
        <!DOCTYPE html><html><head>
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <style>html,body{margin:0;height:100%;background:#000}#p{width:100%;height:100%}</style>
        </head><body><div id="p"></div>
        <script src="https://www.youtube.com/iframe_api"></script>
        <script>
          function onYouTubeIframeAPIReady() {
            new YT.Player('p', {
              videoId: '$id',
              playerVars: { autoplay: 1, playsinline: 1, loop: 1, playlist: '$id', origin: 'https://github.com' },
              events: {
                onReady: function (e) { e.target.unMute(); e.target.setVolume(100); e.target.playVideo(); },
                onStateChange: function (e) { if (e.data === YT.PlayerState.PLAYING) Alarm.playing(); },
                onError: function () { Alarm.failed(); }
              }
            });
          }
        </script></body></html>
    """.trimIndent()

    inner class Bridge {
        @JavascriptInterface fun playing() = runOnUiThread { playing = true; stopTone() }
        @JavascriptInterface fun failed() = runOnUiThread { startTone() }
    }

    private fun raiseMediaVolume() {
        val am = getSystemService(AudioManager::class.java)
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val now = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        val target = (max * 0.8).toInt()
        if (now < target) {
            try {
                am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
                savedVolume = now
            } catch (_: SecurityException) {
                // Do Not Disturb can refuse volume changes; the fallback tone uses the alarm stream anyway.
            }
        }
    }

    /** Pauses whatever else is playing (the video you fell asleep to) so the alarm is heard over it. */
    private fun takeAudioFocus() {
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
            .setOnAudioFocusChangeListener { }
            .build()
        getSystemService(AudioManager::class.java).requestAudioFocus(req)
        focus = req
    }

    private fun startTone() {
        if (tone != null) return
        val uri = RingtoneManager.getActualDefaultRingtoneUri(this, RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
        tone = RingtoneManager.getRingtone(this, uri)?.apply {
            audioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
            isLooping = true
            play()
        }
    }

    private fun stopTone() {
        tone?.stop()
        tone = null
    }

    private fun openInYouTube(id: String) {
        // YouTube can't show over the lock screen, so ask the user to unlock first.
        getSystemService(KeyguardManager::class.java).requestDismissKeyguard(
            this,
            object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=$id")))
                    finish()
                }
            },
        )
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        stopTone()
        web.destroy()
        focus?.let { getSystemService(AudioManager::class.java).abandonAudioFocusRequest(it) }
        if (savedVolume >= 0) {
            getSystemService(AudioManager::class.java).setStreamVolume(AudioManager.STREAM_MUSIC, savedVolume, 0)
        }
        super.onDestroy()
    }
}
