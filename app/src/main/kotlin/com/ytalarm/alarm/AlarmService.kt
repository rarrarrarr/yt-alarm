package com.ytalarm.alarm

import android.app.Service
import android.content.Context
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.UserManager
import java.util.UUID
import com.ytalarm.alarmlog.AlarmLog
import com.ytalarm.alarmlog.LogKind
import android.provider.Settings
import com.ytalarm.settings.AlarmSettings
import com.ytalarm.settings.AlarmSettingsRepository
import com.ytalarm.AppIo
import com.ytalarm.pair.Action
import com.ytalarm.pair.PairedShuffle
import com.ytalarm.pair.TapStop
import com.ytalarm.videos.VideoFiles
import com.ytalarm.videos.VideoLibrary
import com.ytalarm.videos.VideoRules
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
 * whether it's playing, and leaving the screen plays the tone instead. The stall check (the watchdog) lives
 * here; the tone, the audio and walk to stop are AlarmTone, RingAudio and WalkToStop.
 */
@AndroidEntryPoint
class AlarmService : Service(), RingControl {
    @Inject lateinit var settings: AlarmSettingsRepository
    @Inject lateinit var scheduler: AlarmScheduler
    @Inject lateinit var players: PlayerMaker
    @Inject lateinit var library: VideoLibrary
    @Inject lateinit var notifications: RingNotifications
    @Inject lateinit var walk: WalkToStop
    @Inject lateinit var tone: AlarmTone
    @Inject lateinit var audio: RingAudio
    @Inject lateinit var vibration: RingVibration
    @Inject lateinit var ringing: Ringing
    @Inject lateinit var log: AlarmLog
    @Inject lateinit var appWork: AppWork
    @Inject lateinit var appIo: AppIo
    @Inject lateinit var pairedShuffle: PairedShuffle
    @Inject lateinit var tapStop: TapStop

    private val handler = Handler(Looper.getMainLooper())
    private var startedAt = 0L
    private var stopped = false
    // The saved video, playing from when the alarm begins; null when there's none and the WebView streams it.
    private var player: VideoPlayback? = null
    /** The video this alarm plays (AlarmSettingsRepository.startRing): saved, or streamed in the ring screen. Set once [ready]. */
    override var ringingVideo: String? = null
        private set
    override var ringingStart = 0
        private set
    private var playerFailed = false
    /** This ring's ID (AlarmLog), from the alarm that started it. */
    override var ringId: String? = null
        private set

    /**
     * Whether the ring has fully started: the settings read and the video chosen (see [begin]). Until then STOP
     * and Snooze wait (walk to stop may be on), and the ring screen waits to know what to show.
     */
    override var ready = false
        private set
    /** The settings this ring started with (the notification's buttons, the ring screen's snooze length); null until [ready]. */
    override var ringSettings: AlarmSettings? = null
        private set

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // No intent: Android starting the service again after it ended the process while ringing (low memory),
        // as START_STICKY asks. The ring is resumed through an alarm (AlarmScheduler.resumeRing), the start Android
        // allows from the background; this start only answers Android and ends.
        if (intent == null) {
            if (ringing.current == null) {
                try {
                    startForeground(RingNotifications.ID, notifications.ringing(ringSettings), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
                } catch (e: Exception) {
                    // Not allowed from here: the alarm rings without it.
                    appWork.launch { log.warn("notification", e) }
                }
                appWork.launch {
                    scheduler.resumeRing()
                    // Unless the resumed ring has begun meanwhile, in this same service.
                    if (ringing.current == null) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf(startId)
                    }
                }
            }
            return START_NOT_STICKY
        }
        // From the notification. Refused while ringing if the steps aren't walked yet: a notification shown before
        // walk to stop was turned on still has its buttons. Not ringing (an old notification), they just end.
        if (intent.action == RingNotifications.ACTION_STOP) {
            if (ringing.current !== this || ringing.stopAllowed) stopAlarm(STOP_NOTIFICATION)
            return sticky()
        }
        if (intent.action == RingNotifications.ACTION_SNOOZE) {
            if (ringing.current !== this || ringing.snoozeAloneAllowed) ringing.snooze()
            return sticky()
        }
        // Every startForegroundService must be answered with startForeground, even when already ringing.
        try {
            startForeground(RingNotifications.ID, notifications.ringing(ringSettings), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } catch (_: Exception) {
            // Android refused; ring the old way, with a banner that has its own sound.
            if (ringing.current == null) {
                notifications.postFallback()
                val ring = intent.getStringExtra(EXTRA_RING)
                appWork.launch {
                    log.add(LogKind.BANNER, ring)
                    settings.alarmRang() // as AlarmReceiver, without a service
                }
                stopSelf()
            }
            return START_NOT_STICKY
        }
        if (ringing.current == null) {
            begin(intent.getStringExtra(EXTRA_RING) ?: UUID.randomUUID().toString(), intent.getLongExtra(EXTRA_DUE, 0L))
        } else {
            // Another alarm while this one rings (a snooze during the daily one): it's forgotten as it would be.
            appWork.launch { settings.alarmRang() }
        }
        return sticky()
    }

    /**
     * While ringing, Android is asked to start the service again if it ends the process (low memory), so the
     * ring resumes (see the no-intent start above). Android goes by the answer to the latest start.
     */
    private fun sticky() = if (ringing.current != null) START_STICKY else START_NOT_STICKY

    /**
     * Starts ringing: what needs no setting at once, the rest once the settings are read ([ready]). The watchdog
     * runs from the start, so that if the reading never ended the tone would still play (see [check]).
     */
    private fun begin(ring: String, due: Long) {
        ringId = ring
        stopped = false
        ready = false
        startedAt = SystemClock.elapsedRealtime()
        ringing.began(this, startedAt)
        tone.reset(ring)
        notifications.cancelFallback()
        audio.start(ring)
        playerFailed = false
        handler.post(watchdog)
        ringing.publish()
        appWork.launch {
            // A snooze due now is the one ringing: forget it, and have startRing replay its video. Here, just
            // before startRing, rather than in AlarmReceiver, which would race the service to it.
            settings.alarmRang()
            val s = settings.current()
            audio.raise(s) { stopped }
            // Paired, shuffle picks what the other phone picks for the same ring (pair.SharedShuffle).
            val video = settings.startRing(ring = ring, paired = pairedShuffle.forRing(due))
            // The saved video's files and where it starts, read on IO: the list and the folders are on disk, and a
            // slow read here, on the main thread, would hold up the ring screen just as the alarm goes off.
            val (files, start) = appIo.run {
                (if (s.saveVideos) VideoFiles.find(this@AlarmService, video) else null) to
                    VideoRules.startOf(library.get(video))
            }
            // Stopped while startRing was saving: its record of the ring would outlive the ring.
            if (!stopped) ready(s, video, files, start) else settings.ringEnded()
        }
    }

    /**
     * The ring's settings and video are known: [files] are the saved video's (null with "Save videos on the phone"
     * off, or none saved: it streams), and [start] where it starts, in seconds.
     */
    private fun ready(s: AlarmSettings, video: String, files: VideoFiles.Files?, start: Int) {
        walk.start(s, startedAt, ::stopConditionChanged)
        tapStop.start(s, ringId, ::stopConditionChanged)
        if (s.vibrate) vibration.start()
        ringingVideo = video
        ringingStart = start
        player = files?.let { files ->
            try {
                players.make(this, files, start) {
                    playerFailed = true
                    check()
                }
            } catch (e: Exception) {
                val ring = ringId
                appWork.launch { log.warn("saved player", e, ring) }
                null // the WebView streams it instead
            }
        }
        ringSettings = s
        ready = true
        // What it plays: a saved video, the stream in the ring screen, or the tone: before the first unlock the
        // ring screen can't stream (RingActivity).
        val source = when {
            player != null -> "saved"
            getSystemService(UserManager::class.java)?.isUserUnlocked == false -> "tone"
            else -> "stream"
        }
        val ring = ringId
        appWork.launch { log.add(LogKind.RANG, ring, "video" to video, "source" to source) }
        // The notification again, with the buttons the walk settings allow.
        try {
            startForeground(RingNotifications.ID, notifications.ringing(ringSettings), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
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
            } catch (e: Exception) {
                // The full-screen notification, the banner and the tone still ring.
                val ring = ringId
                appWork.launch { log.warn("ring screen", e, ring) }
            }
        }
        ringing.publish()
    }

    /** A step walked, or the phones tapped: the ring screen follows, and a tap that may stop or snooze the ring now does. */
    private fun stopConditionChanged() {
        ringing.publish()
        if (stopped || !ready) return
        when (tapStop.due) {
            Action.STOP -> ringing.stop(Ringing.TAP)
            Action.SNOOZE -> ringing.snooze(byTap = true)
            null -> {}
        }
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

    override fun check() {
        // Once stopped, nothing may start the tone again: it would play on with no service to stop it.
        // (Releasing the player can report an error, which calls this, while stopAlarm is still running.)
        if (stopped) return
        // Not started yet ([begin]): normally a few milliseconds. Should it take longer, the tone plays.
        if (!ready) {
            if (SystemClock.elapsedRealtime() - startedAt > AlarmRules.SCREEN_GRACE_MS) startTone("not started")
            return
        }
        val p = player
        val why = if (p != null) {
            ringing.videoPosition(if (p.isPlaying) AlarmRules.PLAYING else 0, p.position, false)
            // The screen isn't needed: the sound plays here.
            AlarmRules.toneReason(SystemClock.elapsedRealtime(), startedAt, ringing.lastProgressAt, true, playerFailed, null, tone.since)
        } else {
            val silenced = if (ringing.videoMuted) "video muted" else audio.silencedBy()
            AlarmRules.toneReason(
                SystemClock.elapsedRealtime(), startedAt, ringing.lastProgressAt, ringing.screenVisible, ringing.videoFailed, silenced, tone.since,
            )
        }
        if (why != null) startTone(why) else stopTone()
    }

    /** The saved video's player, for the ring screen to show; null when the video streams in the ring screen. */
    override val videoPlayer: androidx.media3.common.Player? get() = player?.view

    override fun stopAlarm(how: String) {
        if (stopped) return
        stopped = true
        // Ended on purpose (STOP, Snooze): nothing to resume. Only this service's own ring: an extra start that
        // ends (an old notification's button, the no-intent start) mustn't forget one that was cut off.
        if (ringing.current === this) {
            val detail = mutableListOf<Pair<String, Any>>("how" to how, "rangMs" to SystemClock.elapsedRealtime() - startedAt)
            if (walk.stepsNeeded > 0) {
                detail += "steps" to walk.stepsWalked
                // "Unlock without walking" let it stop with steps still to walk.
                if (walk.stepsWalked < walk.stepsNeeded && walk.stepsLeft == 0) detail += "escaped" to true
            }
            val ring = ringId
            appWork.launch {
                log.add(LogKind.STOPPED, ring, *detail.toTypedArray())
                settings.ringEnded()
            }
        }
        handler.removeCallbacksAndMessages(null)
        stopTone(logIt = false) // STOPPED says it ended
        player?.release()
        player = null
        walk.stop()
        tapStop.stop()
        vibration.stop()
        audio.stop()
        // Closes the ring screen too.
        ringing.ended(this)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        stopAlarm(STOP_ENDED)
        super.onDestroy()
    }

    /** The ring screen is in front: raise the volumes again, if the phone refused them before (RingAudio.screenShown). */
    override fun screenShown() {
        if (!stopped) audio.screenShown()
    }

    /**
     * Plays the tone, or checks it's still heard and moves to the next sound if not (see Tone). [why]: for the
     * log's TONE line, written as it comes on (each change, never each second's check).
     */
    private fun startTone(why: String) {
        // With a saved video, what its player was doing: nothing else tells why it stalled or failed.
        if (!tone.isOn) logTone("on" to true, "why" to why, *player?.logDetail.orEmpty().toList().toTypedArray())
        tone.keepPlaying(SystemClock.elapsedRealtime())
        ringing.publish()
    }

    private fun stopTone(logIt: Boolean = true) {
        if (logIt && tone.isOn) logTone("on" to false)
        tone.stop()
        ringing.publish()
    }

    private fun logTone(vararg detail: Pair<String, Any>) {
        val ring = ringId
        appWork.launch { log.add(LogKind.TONE, ring, *detail) }
    }

    /** For tests: whether the watchdog has the tone on. Robolectric has no alarm sound to actually play. */
    override val tonePlaying get() = tone.isOn

    /** For tests: whether the tone is the generated beep, because no sound could be heard. */
    internal val beeping get() = tone.beeping

    companion object {
        /** How a ring ended, in the log's STOPPED line ([stopAlarm]); Ringing has the others. */
        const val STOP_NOTIFICATION = "notification"
        const val STOP_ENDED = "service ended"
        private const val EXTRA_RING = "ring"
        private const val EXTRA_DUE = "due"

        /** Starts the ring for the alarm with ring ID [ring] (AlarmLog), due at [due] (epoch millis; 0 if unknown). */
        fun startIntent(c: Context, ring: String, due: Long = 0L): Intent =
            Intent(c, AlarmService::class.java).putExtra(EXTRA_RING, ring).putExtra(EXTRA_DUE, due)

        /**
         * Opens the ring screen. [fromBanner]: from the fallback banner (RingNotifications.postFallback), the one
         * case where the screen starts the ring itself; opened any other way with nothing ringing, it just closes.
         */
        fun ringIntent(c: Context, fromBanner: Boolean = false): Intent =
            Intent(c, RingActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .apply { if (fromBanner) putExtra(EXTRA_FROM_BANNER, true) }

        /** Set on the ring screen's intent when the fallback banner opens it ([ringIntent]). */
        const val EXTRA_FROM_BANNER = "from_banner"
    }
}
