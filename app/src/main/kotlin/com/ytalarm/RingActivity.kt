package com.ytalarm

import android.annotation.SuppressLint
import android.app.Activity
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Intent
import android.graphics.Color
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout

class RingActivity : Activity() {
    private lateinit var web: WebView
    private var tone: Ringtone? = null
    private var videoFailed = false
    private var lastVideoTime = -1.0
    private var lastProgressAt = 0L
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
            webViewClient = object : WebViewClient() {
                // Without this, a crashed page renderer takes the whole app (and the alarm) down with it.
                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    videoFailed = true
                    startTone()
                    return true
                }
            }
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

        lastProgressAt = SystemClock.elapsedRealtime()
        handler.post(watchdog)
    }

    /**
     * The fallback that makes this safe to rely on. The page reports the video's position every second;
     * if it hasn't moved for a while (no internet, embed blocked, stalled stream, paused, ad stuck,
     * page crashed) the normal alarm tone plays until the video moves again. The tone also plays
     * whenever headphones are connected: the video's sound goes only to them, the alarm tone also
     * to the phone's speaker.
     */
    private val watchdog = object : Runnable {
        override fun run() {
            val stalled = SystemClock.elapsedRealtime() - lastProgressAt > STALL_MS
            if (videoFailed || stalled || headphonesConnected()) startTone() else stopTone()
            handler.postDelayed(this, 1000)
        }
    }

    private fun headphonesConnected(): Boolean =
        getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in HEADPHONES }

    private fun playerHtml(id: String) = """
        <!DOCTYPE html><html><head>
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <style>html,body{margin:0;height:100%;background:#000}#p{width:100%;height:100%}</style>
        </head><body><div id="p"></div>
        <script src="https://www.youtube.com/iframe_api"></script>
        <script>
          function onYouTubeIframeAPIReady() {
            var player = new YT.Player('p', {
              videoId: '$id',
              playerVars: { autoplay: 1, playsinline: 1, loop: 1, playlist: '$id', origin: 'https://github.com' },
              events: {
                onReady: function (e) { e.target.unMute(); e.target.setVolume(100); e.target.playVideo(); },
                onError: function () { Alarm.failed(); }
              }
            });
            setInterval(function () {
              if (player.getPlayerState) Alarm.position(player.getPlayerState(), player.getCurrentTime());
            }, 1000);
          }
        </script></body></html>
    """.trimIndent()

    inner class Bridge {
        /** Counts as progress only when the player says it's playing and the position has actually moved. */
        @JavascriptInterface fun position(state: Int, time: Double) = runOnUiThread {
            if (state == PLAYING && time != lastVideoTime) lastProgressAt = SystemClock.elapsedRealtime()
            lastVideoTime = time
        }
        @JavascriptInterface fun failed() = runOnUiThread { videoFailed = true; startTone() }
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

    companion object {
        private const val STALL_MS = 20_000L
        private const val PLAYING = 1 // YT.PlayerState.PLAYING
        private val HEADPHONES = setOf(
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_HEARING_AID,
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
