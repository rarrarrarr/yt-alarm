package com.ytalarm.alarm

import android.content.Context
import android.media.AudioManager

/**
 * The volumes the ringing alarm raises ("Raise the volume" in Settings) and puts back after: media, for a video
 * streaming in the ring screen, and alarm, for the tone and a saved video.
 */
internal object Volumes {
    private val STREAMS = listOf(AudioManager.STREAM_MUSIC, AudioManager.STREAM_ALARM)

    /**
     * What to raise each stream to so it's at least [percent] of max; with null, none is raised. [earlier] is
     * what a ring cut off had raised, when this ring resumes it: those volumes are already up, and their [from]
     * is still the one to put back.
     */
    fun plan(c: Context, percent: Int?, earlier: List<RaisedVolume>): List<RaisedVolume> {
        val am = c.getSystemService(AudioManager::class.java)
        return STREAMS.mapNotNull { stream ->
            val now = am.getStreamVolume(stream)
            val target = percent?.let { AlarmRules.raisedVolume(now, am.getStreamMaxVolume(stream), it) }
            val before = earlier.find { it.stream == stream }
            when {
                before != null -> before.copy(to = target ?: now)
                target != null -> RaisedVolume(stream, now, target)
                else -> null
            }
        }
    }

    /** Sets each stream to its [RaisedVolume.to]. */
    fun raise(c: Context, volumes: List<RaisedVolume>) = set(c, volumes) { it.to }

    /**
     * Raises again the streams still below their [RaisedVolume.to]: some phones (OnePlus, Oppo, Realme) refuse
     * volume changes, without an error, from an app that isn't in front. Returns those still below after.
     */
    fun raiseAgain(c: Context, volumes: List<RaisedVolume>): List<RaisedVolume> {
        val am = c.getSystemService(AudioManager::class.java)
        val low = volumes.filter { am.getStreamVolume(it.stream) < it.to }
        raise(c, low)
        return low.filter { am.getStreamVolume(it.stream) < it.to }
    }

    /** Puts each stream back to its [RaisedVolume.from], when the alarm ends. */
    fun putBack(c: Context, volumes: List<RaisedVolume>) = set(c, volumes) { it.from }

    /**
     * Puts back the volumes of a ring the process ending cut off, too long ago to ring again: only those still
     * as the ring left them (AlarmRules.restoreLater).
     */
    fun putBackLater(c: Context, volumes: List<RaisedVolume>) {
        val am = c.getSystemService(AudioManager::class.java)
        putBack(c, volumes.filter { AlarmRules.restoreLater(it, am.getStreamVolume(it.stream)) })
    }

    private fun set(c: Context, volumes: List<RaisedVolume>, volume: (RaisedVolume) -> Int) {
        val am = c.getSystemService(AudioManager::class.java)
        for (v in volumes) {
            try {
                am.setStreamVolume(v.stream, volume(v), 0)
            } catch (_: SecurityException) {
                // Do Not Disturb can refuse volume changes. For media the tone covers it (AlarmService.mediaMuted).
            }
        }
    }
}
