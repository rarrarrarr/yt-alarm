package com.ytalarm.alarm

import android.content.Context
import android.media.AudioManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The volumes the ringing alarm raises ("Raise the volume" in Settings) and puts back after: media, for a video
 * streaming in the ring screen, and alarm, for the tone and a saved video. Used by RingAudio while ringing, and
 * by AlarmScheduler for a ring cut off too long ago to resume.
 */
@Singleton
class Volumes @Inject constructor(@ApplicationContext context: Context) {
    private val am = context.applicationContext.getSystemService(AudioManager::class.java)

    /**
     * What to raise each stream to so it's at least [percent] of max; with null, none is raised. [earlier] is
     * what a ring cut off had raised, when this ring resumes it: those volumes are already up, and their [from]
     * is still the one to put back.
     */
    fun plan(percent: Int?, earlier: List<RaisedVolume>): List<RaisedVolume> {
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
    fun raise(volumes: List<RaisedVolume>) = set(volumes) { it.to }

    /**
     * Raises again the streams still below their [RaisedVolume.to]: some phones (OnePlus, Oppo, Realme) refuse
     * volume changes, without an error, from an app that isn't in front. Returns those still below after.
     */
    fun raiseAgain(volumes: List<RaisedVolume>): List<RaisedVolume> {
        val low = volumes.filter { am.getStreamVolume(it.stream) < it.to }
        raise(low)
        return low.filter { am.getStreamVolume(it.stream) < it.to }
    }

    /** Puts each stream back to its [RaisedVolume.from], when the alarm ends. */
    fun putBack(volumes: List<RaisedVolume>) = set(volumes) { it.from }

    /**
     * Puts back the volumes of a ring the process ending cut off, too long ago to ring again: only those still
     * as the ring left them (AlarmRules.restoreLater).
     */
    fun putBackLater(volumes: List<RaisedVolume>) {
        putBack(volumes.filter { AlarmRules.restoreLater(it, am.getStreamVolume(it.stream)) })
    }

    private fun set(volumes: List<RaisedVolume>, volume: (RaisedVolume) -> Int) {
        for (v in volumes) {
            try {
                am.setStreamVolume(v.stream, volume(v), 0)
            } catch (_: SecurityException) {
                // Do Not Disturb can refuse volume changes. For media the tone covers it (RingAudio.silenced).
            }
        }
    }

    private companion object {
        val STREAMS = listOf(AudioManager.STREAM_MUSIC, AudioManager.STREAM_ALARM)
    }
}
