package com.ytalarm.alarm

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import com.ytalarm.settings.AlarmSettings

/**
 * Walk to stop, for the ring in progress: how many steps STOP still needs, counted from the phone's sensors.
 * Counted here, for AlarmService, rather than on the ring screen, so that walking with the screen off counts
 * too (a foreground service gets sensor readings). One ring at a time: [start] sets it up afresh for each.
 * Main thread only. Making it reads nothing, so it's safe before the phone's first unlock.
 */
@Singleton
class WalkToStop @Inject constructor(@ApplicationContext context: Context) : StopCondition {
    private val c = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    // The steps needed (0 when walk to stop is off, or no sensor can count) and walked so far.
    private var needed = 0
    private var taken = 0
    private var escape = false
    // When the ring started (elapsedRealtime), for "Unlock without walking".
    private var startedAt = 0L
    private var accelSteps: AccelSteps? = null
    private var onChange: () -> Unit = {}

    /** Whether Snooze needs the steps walked too ("Snooze needs walking too"). */
    var snoozeNeedsSteps = false
        private set

    /** Steps this ring needs (0 when walk to stop is off, or no sensor can count) and has walked: for the log. */
    val stepsNeeded get() = needed
    val stepsWalked get() = taken

    /** Steps still to walk before STOP works; 0 when walk to stop is off. */
    val stepsLeft get() = AlarmRules.stepsLeft(needed, taken, SystemClock.elapsedRealtime() - startedAt, escape)

    /** Met once no steps are left to walk. */
    override val met get() = stepsLeft == 0

    /**
     * Sets up walk to stop for a ring that began at [ringStartedAt] (elapsedRealtime), from its settings [s].
     * [onChange] is called whenever [stepsLeft] changes: a step, or the escape's time coming.
     */
    fun start(s: AlarmSettings, ringStartedAt: Long, onChange: () -> Unit) {
        stop()
        this.onChange = onChange
        startedAt = ringStartedAt
        taken = 0
        needed = if (s.walkToStop) s.walkSteps else 0
        snoozeNeedsSteps = s.walkToStop && s.walkToSnooze
        escape = s.walkToStop && s.walkEscape
        if (needed == 0) return
        // With no sensor to count them, steps could never be walked: don't ask for any.
        if (!countSteps()) needed = 0
        // "Unlock without walking": STOP turns on after a while with no step to announce it.
        if (escape && needed > 0) handler.postDelayed({ this.onChange() }, AlarmRules.WALK_ESCAPE_MS)
    }

    /** Stops counting: the ring ended. */
    fun stop() {
        handler.removeCallbacksAndMessages(null)
        c.getSystemService(SensorManager::class.java)?.unregisterListener(listener)
        accelSteps = null
        onChange = {}
    }

    /**
     * The step detector is the accurate way, but needs a sensor some phones lack and the "Physical activity"
     * permission; otherwise steps are counted from the accelerometer (AccelSteps). False if neither could be used.
     */
    private fun countSteps(): Boolean {
        val sm = c.getSystemService(SensorManager::class.java) ?: return false
        val allowed = c.checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED
        val detector = if (allowed) sm.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR) else null
        if (detector != null && sm.registerListener(listener, detector, SensorManager.SENSOR_DELAY_FASTEST)) return true
        val accel = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return false
        accelSteps = AccelSteps()
        return sm.registerListener(listener, accel, SensorManager.SENSOR_DELAY_GAME)
    }

    private val listener = object : SensorEventListener {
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
        taken++
        onChange()
    }
}
