package com.ytalarm.alarm

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.ytalarm.settings.AlarmSettings
import com.ytalarm.settings.AlarmSettingsRepository
import com.ytalarm.videos.VideoFiles
import com.ytalarm.videos.VideoPlayback
import com.ytalarm.videos.PlayerMaker
import com.ytalarm.AppWork
import com.ytalarm.ui.ring.RingActivity

/**
 * Owns a ringing alarm from the moment it fires until STOP. Android keeps a foreground service running
 * whatever happens to the ring screen, so leaving that screen (Back, Home, power button, a crash)
 * doesn't silence the alarm, and the notification brings the screen back.
 *
 * A saved video (VideoFiles) plays here, in a VideoPlayer, so its sound carries on when the ring screen
 * is left; the screen only shows its picture. Without one, the video streams in the ring screen's
 * WebView, which can't play here (a WebView that isn't on screen gets paused): it reports each second
 * whether it's playing, and leaving the screen plays the tone instead. Everything else lives here: the
 * tone, the stall check, audio focus and the volumes.
 */
@AndroidEntryPoint
class AlarmService : Service() {
    @Inject lateinit var settings: AlarmSettingsRepository
    @Inject lateinit var scheduler: AlarmScheduler
    @Inject lateinit var players: PlayerMaker

    private val handler = Handler(Looper.getMainLooper())
    // Created when the alarm begins, from the sounds set at that moment.
    private var tone: Tone? = null
    // Whether the watchdog wants the tone, even if nothing could be played (Tone retries each second).
    private var toneWanted = false
    // When the tone last started (elapsedRealtime), while it's on.
    private var toneSince: Long? = null
    private var focus: AudioFocusRequest? = null
    // Volumes raised while ringing, to put back on STOP. Also saved in the settings (see raiseVolumes).
    private var raisedVolumes = emptyList<RaisedVolume>()
    // Whether the volumes were raised again with the ring screen in front ([screenShown]).
    private var raisedAgain = false
    private var startedAt = 0L
    private var stopped = false
    // Walk to stop: the steps needed (0 when it's off, set when the alarm begins) and walked so far.
    private var stepsNeeded = 0
    private var stepsTaken = 0
    private var snoozeNeedsSteps = false
    private var walkEscape = false
    private var accelSteps: AccelSteps? = null
    // The saved video, playing from when the alarm begins; null when there's none and the WebView streams it.
    private var player: VideoPlayback? = null
    /** The video this alarm plays (AlarmSettingsRepository.startRing): saved, or streamed in the ring screen. Set once [ready]. */
    var ringingVideo: String? = null
        private set
    private var playerFailed = false

    /**
     * Whether the ring has fully started: the settings read and the video chosen (see [begin]). Until then STOP
     * and Snooze wait (walk to stop may be on), and the ring screen waits to know what to show.
     */
    var ready = false
        private set
    /** The settings this ring started with (the notification's buttons, the ring screen's snooze length); null until [ready]. */
    var ringSettings: AlarmSettings? = null
        private set

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // No intent: Android starting the service again after it ended the process while ringing (low memory),
        // as START_STICKY asks. The ring is resumed through an alarm (AlarmScheduler.resumeRing), the start Android
        // allows from the background; this start only answers Android and ends.
        if (intent == null) {
            if (instance == null) {
                try {
                    startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
                } catch (_: Exception) {
                    // Not allowed from here: the alarm rings without it.
                }
                AppWork.launch {
                    scheduler.resumeRing()
                    // Unless the resumed ring has begun meanwhile, in this same service.
                    if (instance == null) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf(startId)
                    }
                }
            }
            return START_NOT_STICKY
        }
        // From the notification. Refused while ringing if the steps aren't walked yet: a notification shown before
        // walk to stop was turned on still has its buttons. Not ringing (an old notification), they just end.
        if (intent.action == ACTION_STOP) {
            if (instance !== this || stopAllowed) stopAlarm()
            return sticky()
        }
        if (intent.action == ACTION_SNOOZE) {
            if (instance !== this || snoozeAllowed) snooze(this, scheduler)
            return sticky()
        }
        // Every startForegroundService must be answered with startForeground, even when already ringing.
        try {
            startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } catch (_: Exception) {
            // Android refused; ring the old way, with a banner that has its own sound.
            if (instance == null) {
                postFallbackNotification(this)
                AppWork.launch { settings.snoozeRang() } // as AlarmReceiver, without a service
                stopSelf()
            }
            return START_NOT_STICKY
        }
        if (instance == null) {
            begin()
        } else {
            // Another alarm while this one rings (a snooze during the daily one): it's forgotten as it would be.
            AppWork.launch { settings.snoozeRang() }
        }
        return sticky()
    }

    /**
     * While ringing, Android is asked to start the service again if it ends the process (low memory), so the
     * ring resumes (see the no-intent start above). Android goes by the answer to the latest start.
     */
    private fun sticky() = if (instance != null) START_STICKY else START_NOT_STICKY

    /**
     * Starts ringing: what needs no setting at once, the rest once the settings are read ([ready]). The watchdog
     * runs from the start, so that if the reading never ended the tone would still play (see [check]).
     */
    private fun begin() {
        instance = this
        stopped = false
        ready = false
        raisedAgain = false
        startedAt = SystemClock.elapsedRealtime()
        lastProgressAt = startedAt
        tone = Tone(toneCandidates(this).map { uri -> { ringtone(uri) } }, ::beep)
        getSystemService(NotificationManager::class.java).cancel(FALLBACK_NOTIFICATION_ID)
        takeAudioFocus()
        playerFailed = false
        handler.post(watchdog)
        publish()
        AppWork.launch {
            // A snooze due now is the one ringing: forget it, and have startRing replay its video. Here, just
            // before startRing, rather than in AlarmReceiver, which would race the service to it.
            settings.snoozeRang()
            val s = settings.current()
            raiseVolumes(s)
            val video = settings.startRing()
            // Stopped while startRing was saving: its record of the ring would outlive the ring.
            if (!stopped) ready(s, video) else settings.ringEnded()
        }
    }

    private fun ready(s: AlarmSettings, video: String) {
        if (s.walkToStop) {
            stepsNeeded = s.walkSteps
            stepsTaken = 0
            snoozeNeedsSteps = s.walkToSnooze
            walkEscape = s.walkEscape
            // With no sensor to count them, steps could never be walked: don't ask for any.
            if (!countSteps()) stepsNeeded = 0
            // "Unlock without walking": STOP turns on after a while with no step to announce it.
            if (walkEscape && stepsNeeded > 0) handler.postDelayed(::publish, AlarmRules.WALK_ESCAPE_MS)
        }
        ringingVideo = video
        // With "Save videos on the phone" off, it streams as it did before saved videos.
        val files = if (s.saveVideos) VideoFiles.find(this, video) else null
        player = files?.let { files ->
            try {
                players.make(this, files) {
                    playerFailed = true
                    check()
                }
            } catch (_: Exception) {
                null // the WebView streams it instead
            }
        }
        ringSettings = s
        ready = true
        // The notification again, with the buttons the walk settings allow.
        try {
            startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } catch (_: Exception) {
            // It's already in the foreground, with the first notification: that one still opens the ring screen.
        }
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
        publish()
    }

    /**
     * The fallback that makes this safe to rely on. The tone plays whenever the video isn't doing the job.
     * For a saved video playing here:
     * - the file can't be played (VideoPlayer reports an error)
     * - its position hasn't moved for a while
     * Its sound plays as an alarm, like the tone, so whatever silences it (Do Not Disturb blocking alarms,
     * alarm volume 0) would silence the tone too: those aren't checked.
     *
     * For a video streaming in the ring screen:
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
        // Once stopped, nothing may start the tone again: it would play on with no service to stop it.
        // (Releasing the player can report an error, which calls this, while stopAlarm is still running.)
        if (stopped) return
        // Not started yet ([begin]): normally a few milliseconds. Should it take longer, the tone plays.
        if (!ready) {
            if (SystemClock.elapsedRealtime() - startedAt > AlarmRules.SCREEN_GRACE_MS) startTone()
            return
        }
        val p = player
        val needed = if (p != null) {
            videoPosition(if (p.isPlaying) AlarmRules.PLAYING else 0, p.position, false)
            // The screen isn't needed: the sound plays here.
            AlarmRules.toneNeeded(SystemClock.elapsedRealtime(), startedAt, lastProgressAt, true, playerFailed, false, toneSince)
        } else {
            val silenced = headphonesConnected() || DoNotDisturb.blocksMediaNow(this) || videoMuted || mediaMuted()
            AlarmRules.toneNeeded(
                SystemClock.elapsedRealtime(), startedAt, lastProgressAt, screenVisible, videoFailed, silenced, toneSince,
            )
        }
        if (needed) startTone() else stopTone()
    }

    /** The saved video's player, for the ring screen to show; null when the video streams in the ring screen. */
    val videoPlayer: androidx.media3.common.Player? get() = player?.view

    fun stopAlarm() {
        if (stopped) return
        stopped = true
        // Ended on purpose (STOP, Snooze): nothing to resume. Only this service's own ring: an extra start that
        // ends (an old notification's button, the no-intent start) mustn't forget one that was cut off.
        if (instance === this) AppWork.launch { settings.ringEnded() }
        handler.removeCallbacksAndMessages(null)
        stopTone()
        player?.release()
        player = null
        getSystemService(SensorManager::class.java)?.unregisterListener(stepListener)
        val am = getSystemService(AudioManager::class.java)
        focus?.let { am.abandonAudioFocusRequest(it) }
        focus = null
        Volumes.putBack(this, raisedVolumes)
        raisedVolumes = emptyList()
        if (instance === this) instance = null
        publish()
        // AndRemoveTask: also takes the ring screen's card out of Recent apps.
        screen?.finishAndRemoveTask()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        stopAlarm()
        super.onDestroy()
    }

    /** Steps still to walk before STOP works; 0 when walk to stop is off. */
    val stepsLeft get() = AlarmRules.stepsLeft(stepsNeeded, stepsTaken, SystemClock.elapsedRealtime() - startedAt, walkEscape)

    /** Whether STOP works yet: once [ready], with no steps left. */
    val stopAllowed get() = ready && stepsLeft == 0

    /** Whether Snooze works yet: once [ready], unless "Snooze needs walking too" is on and steps are left. */
    val snoozeAllowed get() = ready && (!snoozeNeedsSteps || stepsLeft == 0)

    /**
     * Counts steps while ringing, here rather than on the ring screen so that walking with the screen
     * off counts too (a foreground service gets sensor readings). The step detector is the accurate
     * way, but needs a sensor some phones lack and the "Physical activity" permission; otherwise
     * steps are counted from the accelerometer (AccelSteps). Returns false if neither could be used.
     */
    private fun countSteps(): Boolean {
        val sm = getSystemService(SensorManager::class.java) ?: return false
        val allowed = checkSelfPermission(android.Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED
        val detector = if (allowed) sm.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR) else null
        if (detector != null && sm.registerListener(stepListener, detector, SensorManager.SENSOR_DELAY_FASTEST)) return true
        val accel = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return false
        accelSteps = AccelSteps()
        return sm.registerListener(stepListener, accel, SensorManager.SENSOR_DELAY_GAME)
    }

    private val stepListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            when (e.sensor.type) {
                Sensor.TYPE_STEP_DETECTOR -> stepTaken()
                Sensor.TYPE_ACCELEROMETER -> {
                    val (x, y, z) = e.values
                    val magnitude = Math.sqrt((x * x + y * y + z * z).toDouble())
                    if (accelSteps?.add(e.timestamp / 1_000_000, magnitude) == true) stepTaken()
                }
            }
        }

        override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {}
    }

    /** A step walked (from the sensor; tests call it too). */
    internal fun stepTaken() {
        stepsTaken++
        publish()
    }

    private fun mediaMuted(): Boolean {
        val am = getSystemService(AudioManager::class.java)
        return am.isStreamMute(AudioManager.STREAM_MUSIC) || am.getStreamVolume(AudioManager.STREAM_MUSIC) == 0
    }

    private fun headphonesConnected(): Boolean =
        getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in HEADPHONES }

    /**
     * With "Raise the volume" on, raises the media volume (the streamed video) and the alarm volume (the tone, a
     * saved video) to at least its minimum for the length of the alarm: a low volume would be too quiet to wake
     * you. A louder setting is left alone. What it changes is saved before it changes it, so that should the
     * process end mid-ring they're put back all the same (AlarmScheduler.resumeRing); a ring resumed after that
     * keeps the volumes it had saved.
     */
    private suspend fun raiseVolumes(s: AlarmSettings) {
        val raised = Volumes.plan(this, s.volumeFloor.takeIf { s.raiseVolume }, settings.raisedVolumes())
        // Stopped already: what a ring cut off had raised goes back now (begin's ringEnded forgets the record).
        if (stopped) return Volumes.putBack(this, raised)
        if (raised.isEmpty()) return
        settings.saveRaisedVolumes(raised)
        if (stopped) return Volumes.putBack(this, raised)
        Volumes.raise(this, raised)
        raisedVolumes = raised
    }

    /**
     * The ring screen is in front. The volumes are raised as the ring begins, a moment before its screen opens,
     * and some phones (OnePlus, Oppo, Realme) silently refuse volume changes from an app that isn't in front: so
     * raise again any still below what they were raised to. Once per ring, so a volume turned down while it rings
     * stays down. Should the phone refuse again, the tone covers a muted video (mediaMuted).
     */
    private fun screenShown() {
        if (raisedAgain || stopped || raisedVolumes.isEmpty()) return
        raisedAgain = true
        Volumes.raiseAgain(this, raisedVolumes)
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

    /** Plays the tone, or checks it's still heard and moves to the next sound if not (see Tone). */
    private fun startTone() {
        if (!toneWanted) toneSince = SystemClock.elapsedRealtime()
        toneWanted = true
        tone?.keepPlaying(SystemClock.elapsedRealtime())
        publish()
    }

    private fun stopTone() {
        toneWanted = false
        toneSince = null
        tone?.stop()
        publish()
    }

    /** A ringtone, looping, played as an alarm at the alarm volume; null if it can't be loaded. */
    private fun ringtone(uri: Uri): Sound? {
        val r = RingtoneManager.getRingtone(this, uri) ?: return null
        r.audioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
        r.isLooping = true
        return object : Sound {
            override fun play() = r.play()
            override fun stop() = r.stop()
            override val isPlaying get() = r.isPlaying
        }
    }

    /** The last resort: a generated beep on the alarm volume, which needs no sound file. Plays until stopped. */
    private fun beep(): Sound {
        val g = ToneGenerator(AudioManager.STREAM_ALARM, ToneGenerator.MAX_VOLUME)
        return object : Sound {
            override fun play() {
                g.startTone(ToneGenerator.TONE_CDMA_EMERGENCY_RINGBACK)
            }
            override fun stop() {
                g.stopTone()
                g.release()
            }
            override val isPlaying get() = true // can't be asked; trusted
        }
    }

    /** For tests: whether the watchdog has the tone on. Robolectric has no alarm sound to actually play. */
    internal val tonePlaying get() = toneWanted

    /** For tests: whether the tone is the generated beep, because no sound could be heard. */
    internal val beeping get() = tone?.beeping == true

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
        val snooze = PendingIntent.getService(
            this, 5, Intent(this, AlarmService::class.java).setAction(ACTION_SNOOZE),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("WAKE UP")
            .setContentText(if (ringSettings?.walkToStop == true) "Tap to open, then walk to stop" else "Tap to open")
            .setCategory(Notification.CATEGORY_ALARM)
            .setFullScreenIntent(ring, true)
            .setContentIntent(ring)
            .setOngoing(true)
        // With walk to stop, STOP (and Snooze, if it needs walking too) is only on the ring screen,
        // where it shows the steps left. Before the settings are read ([ready]) there are no buttons yet.
        val s = ringSettings ?: return b.build()
        if (!s.walkToStop || !s.walkToSnooze) {
            b.addAction(Notification.Action.Builder(null as Icon?, "Snooze", snooze).build())
        }
        if (!s.walkToStop) {
            b.addAction(Notification.Action.Builder(null as Icon?, "Stop", stop).build())
        }
        return b.build()
    }

    companion object {
        /** The ringing alarm, or null when nothing is ringing. */
        var instance: AlarmService? = null
            private set

        private const val ACTION_STOP = "com.ytalarm.STOP"
        private const val ACTION_SNOOZE = "com.ytalarm.SNOOZE"
        private const val NOTIFICATION_ID = 1
        private const val FALLBACK_NOTIFICATION_ID = 2
        private const val CHANNEL = "ringing"
        private const val FALLBACK_CHANNEL = "alarm_ring"
        private val HEADPHONES = buildSet {
            add(AudioDeviceInfo.TYPE_WIRED_HEADSET)
            add(AudioDeviceInfo.TYPE_WIRED_HEADPHONES)
            add(AudioDeviceInfo.TYPE_USB_HEADSET)
            add(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
            add(AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
            add(AudioDeviceInfo.TYPE_HEARING_AID)
            // Bluetooth LE Audio headsets exist from Android 12; older versions never report one.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(AudioDeviceInfo.TYPE_BLE_HEADSET)
        }

        // What the ring screen reports. Kept here rather than on the service so that a screen opened
        // before the service started (the fallback banner) isn't lost. Main thread only.
        @SuppressLint("StaticFieldLeak") // cleared in RingActivity.onDestroy
        private var screen: RingActivity? = null
        private var screenVisible = false
        private var videoFailed = false
        // Whether the video has played at all since the ring screen opened.
        private var videoStarted = false
        private var lastVideoTime = -1.0
        private var videoMuted = false
        private var lastProgressAt = 0L

        /** STOP: ends the alarm however it is ringing. */
        fun stop(c: Context) {
            instance?.stopAlarm()
            c.getSystemService(NotificationManager::class.java).cancel(FALLBACK_NOTIFICATION_ID)
            screen?.finishAndRemoveTask()
        }

        /** Snooze: ends the alarm now and sets it to ring again after the snooze length (Settings). */
        fun snooze(c: Context, scheduler: AlarmScheduler) {
            val video = instance?.ringingVideo
            // Rings on until the snooze is saved (milliseconds): stopping first, the process could end before it was.
            AppWork.launch {
                scheduler.snooze(video)
                stop(c)
            }
        }

        fun ringIntent(c: Context): Intent = Intent(c, RingActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        fun screenCreated(a: RingActivity) {
            screen = a
            videoFailed = false
            videoStarted = false
            lastVideoTime = -1.0
            videoMuted = false
            publish()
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
            if (visible) instance?.screenShown()
            instance?.check()
        }

        fun videoPosition(state: Int, time: Double, muted: Boolean) {
            videoMuted = muted
            if (AlarmRules.isProgress(state, time, lastVideoTime)) {
                lastProgressAt = SystemClock.elapsedRealtime()
                videoStarted = true
            }
            lastVideoTime = time
            publish()
        }

        /**
         * For the ring screen: the tone is playing because the video never started (a video that doesn't
         * exist leaves YouTube's player waiting without an error) or failed, so the screen says why.
         * Not for a video that played and then stalled: its picture can still show.
         */
        val videoNotPlaying get() = instance?.tonePlaying == true && (videoFailed || !videoStarted)

        /** What the ring screen shows, from the service's state. Not ringing: no steps, Snooze works, no message. */
        /** [ready]: see AlarmService.ready; true when nothing is ringing, as there's nothing to wait for. */
        data class RingState(
            val stepsLeft: Int = 0,
            val snoozeAllowed: Boolean = true,
            val videoNotPlaying: Boolean = false,
            val ready: Boolean = true,
        )

        private val ringState = MutableStateFlow(RingState())

        /**
         * The ring screen's state, sent whenever it changes, so the screen needn't poll. Everything that changes
         * what it's made of calls [publish]: a step, the tone starting or stopping, the video's reports, the
         * alarm beginning and ending, and the walk-to-stop escape's timer.
         */
        val ring: StateFlow<RingState> = ringState.asStateFlow()

        private fun publish() {
            ringState.value = instance?.let { RingState(it.stepsLeft, it.snoozeAllowed, videoNotPlaying, it.ready) } ?: RingState()
        }

        /** For device tests: the video position the ring screen last reported, in seconds. */
        internal val videoTime get() = lastVideoTime

        fun videoFailed() {
            videoFailed = true
            instance?.check()
            publish()
        }

        private fun alarmSound(c: Context) = RingtoneManager.getActualDefaultRingtoneUri(c, RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)

        /**
         * Sounds for the tone, in order: your alarm sound; the "default alarm" link, which Android resolves
         * itself and may replace with a built-in sound; your ringtone; your notification sound.
         */
        private fun toneCandidates(c: Context): List<Uri> = listOfNotNull(
            RingtoneManager.getActualDefaultRingtoneUri(c, RingtoneManager.TYPE_ALARM),
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
            RingtoneManager.getActualDefaultRingtoneUri(c, RingtoneManager.TYPE_RINGTONE),
            RingtoneManager.getActualDefaultRingtoneUri(c, RingtoneManager.TYPE_NOTIFICATION),
        ).distinct()

        private fun createChannels(c: Context) {
            val nm = c.getSystemService(NotificationManager::class.java)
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
