package com.ytalarm.alarm

/**
 * Counts steps from the accelerometer, for phones without a step detector sensor or without the
 * "Physical activity" permission it needs. Each step jolts the phone: the overall acceleration
 * (gravity included, about 9.8 m/s² at rest) rises above [HIGH] and falls back below [LOW] once per
 * step. A step counts when it rises above [HIGH] again, after having dropped below [LOW], and at least
 * [MIN_STEP_MS] after the last one. The readings are smoothed first, so sensor noise and small
 * movements in bed don't count.
 *
 * Less exact than the step detector: shaking the phone in a rhythm also counts. Free of Android
 * calls, so plain unit tests can feed it readings (AccelStepsTest).
 */
class AccelSteps {
    private var smoothed = GRAVITY
    private var armed = false
    private var lastStepAt = Long.MIN_VALUE / 2

    /** Feeds one reading: [timeMs] when it was taken, [magnitude] the length of the acceleration vector. Returns whether it ends a step. */
    fun add(timeMs: Long, magnitude: Double): Boolean {
        smoothed += SMOOTHING * (magnitude - smoothed)
        if (smoothed < LOW) armed = true
        if (armed && smoothed > HIGH && timeMs - lastStepAt >= MIN_STEP_MS) {
            armed = false
            lastStepAt = timeMs
            return true
        }
        return false
    }

    companion object {
        const val GRAVITY = 9.81
        const val HIGH = GRAVITY + 1.5
        const val LOW = GRAVITY - 0.5
        const val SMOOTHING = 0.4
        const val MIN_STEP_MS = 250L
    }
}
