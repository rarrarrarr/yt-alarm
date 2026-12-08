package com.ytalarm.alarm

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import com.ytalarm.settings.AlarmSettings
import com.ytalarm.settings.AlarmSettingsRepository
import com.ytalarm.AppWork
import com.ytalarm.alarmlog.AlarmLog
import com.ytalarm.alarmlog.LogKind

/**
 * The ringing alarm's hold on the phone's audio: audio focus, the volumes it raises and puts back (Volumes), and
 * whether a streamed video can be heard at all. One ring at a time: [start] sets it up afresh for each, [stop]
 * puts everything back. Main thread only. Making it reads nothing, so it's safe before the phone's first unlock.
 */
@Singleton
class RingAudio @Inject constructor(
    @ApplicationContext context: Context,
    private val volumes: Volumes,
    private val settings: AlarmSettingsRepository,
    private val log: AlarmLog,
    private val appWork: AppWork,
) {
    private var ring: String? = null
    private val c = context.applicationContext
    private val am get() = c.getSystemService(AudioManager::class.java)
    private var focus: AudioFocusRequest? = null
    // Volumes raised while ringing, to put back on stop. Also saved in the settings (see raise).
    private var raised = emptyList<RaisedVolume>()
    // Whether the volumes were raised again with the ring screen in front (screenShown).
    private var raisedAgain = false

    /**
     * A new ring, with ring ID [ring] (AlarmLog, whose VOLUME lines say what changed and what the phone refused):
     * takes audio focus, which pauses whatever else is playing (the video you fell asleep to).
     */
    fun start(ring: String? = null) {
        this.ring = ring
        raisedAgain = false
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
            .setOnAudioFocusChangeListener { }
            .build()
        am.requestAudioFocus(req)
        focus = req
    }

    /**
     * With "Raise the volume" on, raises the media volume (the streamed video) and the alarm volume (the tone, a
     * saved video) to at least its minimum for the length of the alarm: a low volume would be too quiet to wake
     * you. A louder setting is left alone. What it changes is saved before it changes it, so that should the
     * process end mid-ring they're put back all the same (AlarmScheduler.resumeRing); a ring resumed after that
     * keeps the volumes it had saved. [stopped]: whether the ring has ended meanwhile.
     */
    suspend fun raise(s: AlarmSettings, stopped: () -> Boolean) {
        val plan = volumes.plan(s.volumeFloor.takeIf { s.raiseVolume }, settings.raisedVolumes())
        // Stopped already: what a ring cut off had raised goes back now (the ring's ringEnded forgets the record).
        if (stopped()) return volumes.putBack(plan)
        if (plan.isEmpty()) return
        settings.saveRaisedVolumes(plan)
        if (stopped()) return volumes.putBack(plan)
        volumes.raise(plan)
        raised = plan
        log.add(LogKind.VOLUME, ring, *Volumes.logDetail("raise", plan, volumes.refused(plan) { it.to }))
    }

    /**
     * The ring screen is in front. The volumes are raised as the ring begins, a moment before its screen opens,
     * and some phones (OnePlus, Oppo, Realme) silently refuse volume changes from an app that isn't in front: so
     * raise again any still below what they were raised to. Once per ring, so a volume turned down while it rings
     * stays down. Should the phone refuse again, the tone covers a muted video ([silenced]).
     */
    fun screenShown() {
        if (raisedAgain || raised.isEmpty()) return
        raisedAgain = true
        val low = volumes.below(raised)
        if (low.isEmpty()) return
        val still = volumes.raiseAgain(raised)
        val ring = ring
        appWork.launch { log.add(LogKind.VOLUME, ring, *Volumes.logDetail("raise again", low, still)) }
    }

    /**
     * Whether a video streaming in the ring screen can't be heard, whatever it reports: headphones are connected
     * (its sound goes only to them, the tone's also to the speaker), Do Not Disturb is silencing media, or the
     * phone's media volume is 0 or muted (raising it can be refused).
     */
    fun silenced(): Boolean = silencedBy() != null

    /** Why a streaming video can't be heard, as [silenced] says, in words for the log; null if it can. */
    fun silencedBy(): String? = when {
        headphonesConnected() -> "headphones"
        DoNotDisturb.blocksMediaNow(c) -> "do not disturb"
        mediaMuted() -> "media muted"
        else -> null
    }

    /** The ring ended: gives up audio focus and puts the volumes back. */
    fun stop() {
        focus?.let { am.abandonAudioFocusRequest(it) }
        focus = null
        volumes.putBack(raised)
        if (raised.isNotEmpty()) {
            val back = raised
            val refused = volumes.refused(back) { it.from }
            val ring = ring
            appWork.launch { log.add(LogKind.VOLUME, ring, *Volumes.logDetail("put back", back, refused)) }
        }
        raised = emptyList()
    }

    private fun mediaMuted(): Boolean =
        am.isStreamMute(AudioManager.STREAM_MUSIC) || am.getStreamVolume(AudioManager.STREAM_MUSIC) == 0

    private fun headphonesConnected(): Boolean =
        am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in HEADPHONES }

    private companion object {
        val HEADPHONES = buildSet {
            add(AudioDeviceInfo.TYPE_WIRED_HEADSET)
            add(AudioDeviceInfo.TYPE_WIRED_HEADPHONES)
            add(AudioDeviceInfo.TYPE_USB_HEADSET)
            add(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
            add(AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
            add(AudioDeviceInfo.TYPE_HEARING_AID)
            // Bluetooth LE Audio headsets exist from Android 12; older versions never report one.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(AudioDeviceInfo.TYPE_BLE_HEADSET)
        }
    }
}
