package com.ytalarm

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings

/**
 * Owns a ringing alarm from the moment it fires until STOP. Android keeps a foreground service running
 * whatever happens to the ring screen, so leaving that screen (Back, Home, power button, a crash)
 * doesn't silence the alarm: the tone plays instead, and the notification brings the screen back.
 *
 * The video can't play here (a WebView that isn't on screen gets paused), so it stays in RingActivity,
 * which reports each second whether it's playing. Everything else lives here: the tone, the stall
 * check, audio focus and the media volume.
 */
class AlarmService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var tone: Ringtone? = null
    private var focus: AudioFocusRequest? = null
    // Volumes raised while ringing, by stream, to put back on STOP.
    private val savedVolumes = mutableMapOf<Int, Int>()
    private var startedAt = 0L
    private var stopped = false

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopAlarm()
            return START_NOT_STICKY
        }
        // Every startForegroundService must be answered with startForeground, even when already ringing.
        try {
            startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } catch (_: Exception) {
            // Android refused; ring the old way, with a banner that has its own sound.
            if (instance == null) {
                postFallbackNotification(this)
                stopSelf()
            }
            return START_NOT_STICKY
        }
        if (instance == null) begin()
        return START_NOT_STICKY
    }

    private fun begin() {
        instance = this
        stopped = false
        startedAt = SystemClock.elapsedRealtime()
        lastProgressAt = startedAt
        getSystemService(NotificationManager::class.java).cancel(FALLBACK_NOTIFICATION_ID)
        raiseVolume(AudioManager.STREAM_MUSIC) // the video
        raiseVolume(AudioManager.STREAM_ALARM) // the tone: a low alarm volume would make it too quiet to wake you
        takeAudioFocus()
        // With "Display over other apps" granted, Android lets us open the ring screen from the
        // background even while the phone is unlocked and in use, so it takes over from the video.
        // Otherwise the full-screen notification opens it when the phone is locked, and while the
        // phone is in use there's a banner and the tone.
        if (Settings.canDrawOverlays(this)) {
            try {
                startActivity(ringIntent(this))
            } catch (_: Exception) {
            }
        }
        handler.post(watchdog)
    }

    /**
     * The fallback that makes this safe to rely on. The tone plays whenever the video isn't doing the job:
     * - the ring screen isn't showing (left with Back or Home, never opened, crashed)
     * - the video failed to load (no internet, embed blocked, page crashed)
     * - its position hasn't moved for a while (stalled stream, paused, ad stuck)
     * - headphones are connected: the video's sound goes only to them, the alarm tone also to the speaker.
     * - Do Not Disturb is silencing media: the video plays without sound, but alarms may still be allowed.
     * - the video plays without sound anyway: YouTube has it muted or at volume 0, or the phone's media
     *   volume is 0 or muted (raising it can be refused).
     * Each of these is checked rather than assumed: a silent video still moves, so the stall check misses it.
     * It stops again once the video is playing.
     */
    private val watchdog = object : Runnable {
        override fun run() {
            check()
            handler.postDelayed(this, 1000)
        }
    }

    private fun check() {
        val now = SystemClock.elapsedRealtime()
        val noScreen = !screenVisible && now - startedAt > SCREEN_GRACE_MS
        val stalled = now - lastProgressAt > STALL_MS
        val silenced = headphonesConnected() || DoNotDisturb.blocksMediaNow(this) || videoMuted || mediaMuted()
        if (noScreen || videoFailed || stalled || silenced) startTone() else stopTone()
    }

    fun stopAlarm() {
        if (stopped) return
        stopped = true
        handler.removeCallbacksAndMessages(null)
        stopTone()
        val am = getSystemService(AudioManager::class.java)
        focus?.let { am.abandonAudioFocusRequest(it) }
        focus = null
        for ((stream, volume) in savedVolumes) {
            try {
                am.setStreamVolume(stream, volume, 0)
            } catch (_: SecurityException) {
            }
        }
        savedVolumes.clear()
        if (instance === this) instance = null
        screen?.finish()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        stopAlarm()
        super.onDestroy()
    }

    private fun mediaMuted(): Boolean {
        val am = getSystemService(AudioManager::class.java)
        return am.isStreamMute(AudioManager.STREAM_MUSIC) || am.getStreamVolume(AudioManager.STREAM_MUSIC) == 0
    }

    private fun headphonesConnected(): Boolean =
        getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in HEADPHONES }

    /** Raises a stream to at least 80% for the length of the alarm; a louder setting is left alone. */
    private fun raiseVolume(stream: Int) {
        val am = getSystemService(AudioManager::class.java)
        val now = am.getStreamVolume(stream)
        val target = (am.getStreamMaxVolume(stream) * 0.8).toInt()
        if (now < target) {
            try {
                am.setStreamVolume(stream, target, 0)
                savedVolumes[stream] = now
            } catch (_: SecurityException) {
                // Do Not Disturb can refuse volume changes. For media the tone covers it (mediaMuted).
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
        tone = RingtoneManager.getRingtone(this, alarmSound(this))?.apply {
            audioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
            isLooping = true
            play()
        }
    }

    private fun stopTone() {
        tone?.stop()
        tone = null
    }

    /** Silent: the service plays the tone itself, and stops it while the video plays. */
    private fun notification(): Notification {
        createChannels(this)
        val ring = PendingIntent.getActivity(
            this, 2, ringIntent(this),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 3, Intent(this, AlarmService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("WAKE UP")
            .setContentText("Tap to open")
            .setCategory(Notification.CATEGORY_ALARM)
            .setFullScreenIntent(ring, true)
            .setContentIntent(ring)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null as Icon?, "Stop", stop).build())
            .build()
    }

    companion object {
        /** The ringing alarm, or null when nothing is ringing. */
        var instance: AlarmService? = null
            private set

        private const val ACTION_STOP = "com.ytalarm.STOP"
        private const val NOTIFICATION_ID = 1
        private const val FALLBACK_NOTIFICATION_ID = 2
        private const val CHANNEL = "ringing"
        private const val FALLBACK_CHANNEL = "alarm_ring"
        private const val OLD_SILENT_CHANNEL = "alarm"
        private const val STALL_MS = 20_000L
        // How long the ring screen gets to appear before the tone plays.
        private const val SCREEN_GRACE_MS = 3_000L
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

        // What the ring screen reports. Kept here rather than on the service so that a screen opened
        // before the service started (the fallback banner) isn't lost. Main thread only.
        @SuppressLint("StaticFieldLeak") // cleared in RingActivity.onDestroy
        private var screen: RingActivity? = null
        private var screenVisible = false
        private var videoFailed = false
        private var lastVideoTime = -1.0
        private var videoMuted = false
        private var lastProgressAt = 0L

        /** STOP: ends the alarm however it is ringing. */
        fun stop(c: Context) {
            instance?.stopAlarm()
            c.getSystemService(NotificationManager::class.java).cancel(FALLBACK_NOTIFICATION_ID)
            screen?.finish()
        }

        fun ringIntent(c: Context): Intent = Intent(c, RingActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        fun screenCreated(a: RingActivity) {
            screen = a
            videoFailed = false
            lastVideoTime = -1.0
            videoMuted = false
        }

        fun screenDestroyed(a: RingActivity) {
            if (screen !== a) return
            screen = null
            screenVisible = false
            instance?.check()
        }

        fun screenVisible(a: RingActivity, visible: Boolean) {
            if (screen !== a) return
            screenVisible = visible
            instance?.check()
        }

        /** Counts as progress only when the player says it's playing and the position has actually moved. */
        fun videoPosition(state: Int, time: Double, muted: Boolean) {
            videoMuted = muted
            if (state == PLAYING && time != lastVideoTime) lastProgressAt = SystemClock.elapsedRealtime()
            lastVideoTime = time
        }

        fun videoFailed() {
            videoFailed = true
            instance?.check()
        }

        private fun alarmSound(c: Context) = RingtoneManager.getActualDefaultRingtoneUri(c, RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)

        private fun createChannels(c: Context) {
            val nm = c.getSystemService(NotificationManager::class.java)
            nm.deleteNotificationChannel(OLD_SILENT_CHANNEL)
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Alarm", NotificationManager.IMPORTANCE_HIGH).apply { setSound(null, null) },
            )
            // A channel's sound can't be changed once created, hence a separate one for the banner that rings.
            nm.createNotificationChannel(
                NotificationChannel(FALLBACK_CHANNEL, "Alarm (fallback)", NotificationManager.IMPORTANCE_HIGH).apply {
                    setSound(alarmSound(c), AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
                },
            )
        }

        /**
         * For when Android won't start the service from the background: a banner whose own sound loops
         * (insistent) until it's tapped. Opening the ring screen starts the service from the foreground,
         * which is allowed, and the service takes over and removes this banner.
         */
        fun postFallbackNotification(c: Context) {
            createChannels(c)
            val ring = PendingIntent.getActivity(
                c, 4, ringIntent(c),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val n = Notification.Builder(c, FALLBACK_CHANNEL)
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle("WAKE UP")
                .setContentText("Tap to open")
                .setCategory(Notification.CATEGORY_ALARM)
                .setFullScreenIntent(ring, true)
                .setContentIntent(ring)
                .setOngoing(true)
                .build()
            n.flags = n.flags or Notification.FLAG_INSISTENT
            c.getSystemService(NotificationManager::class.java).notify(FALLBACK_NOTIFICATION_ID, n)
            if (Settings.canDrawOverlays(c)) {
                try {
                    c.startActivity(ringIntent(c))
                } catch (_: Exception) {
                }
            }
        }
    }
}
