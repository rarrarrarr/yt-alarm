package com.ytalarm.alarm

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The ringing alarm's vibration ("Vibrate" in Settings): on and off until the ring ends, as an alarm, so silent
 * mode and Do Not Disturb treat it as they treat the alarm. Main thread only. Making it reads nothing, so it's
 * safe before the phone's first unlock.
 */
@Singleton
class RingVibration @Inject constructor(@param:ApplicationContext context: Context) {
    private val c = context.applicationContext
    private val vibrator: Vibrator?
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            c.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION") c.getSystemService(Vibrator::class.java)
        }

    /** Whether it's vibrating. */
    var isOn = false
        private set

    /** Starts vibrating, if the phone can. */
    fun start() {
        val v = vibrator?.takeIf { it.hasVibrator() } ?: return
        val buzz = VibrationEffect.createWaveform(PATTERN, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            v.vibrate(buzz, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
        } else {
            @Suppress("DEPRECATION")
            v.vibrate(buzz, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
        }
        isOn = true
    }

    fun stop() {
        if (!isOn) return
        isOn = false
        vibrator?.cancel()
    }

    private companion object {
        // Off, then on and off, repeated from the on (index 1): 0.8 s of buzz each 1.4 s.
        val PATTERN = longArrayOf(0, 800, 600)
    }
}
