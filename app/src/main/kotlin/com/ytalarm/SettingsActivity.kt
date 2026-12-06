package com.ytalarm

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.NumberPicker
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView

/** The app's preferences. Each one is saved as soon as it changes. */
class SettingsActivity : Activity() {
    private lateinit var walkSteps: View
    private lateinit var walkHow: TextView
    private lateinit var offline: OfflineSettings
    private val handler = Handler(Looper.getMainLooper())
    // Each second while showing: download progress in the saved videos list.
    private val updateOffline = object : Runnable {
        override fun run() {
            offline.update()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val snoozeLabel = label("Snooze length (minutes)")
        val snooze = NumberPicker(this).apply {
            minValue = 1
            maxValue = MAX_SNOOZE_MINUTES
            value = AlarmScheduler.snoozeMinutes(this@SettingsActivity).coerceIn(1, MAX_SNOOZE_MINUTES)
            wrapSelectorWheel = false
            setOnValueChangedListener { _, _, minutes -> AlarmScheduler.setSnoozeMinutes(this@SettingsActivity, minutes) }
        }

        val walk = Switch(this).apply {
            text = "Walk to stop"
            textSize = 18f
            setPadding(0, 72, 0, 0)
            isChecked = AlarmScheduler.walkToStop(this@SettingsActivity)
            setOnCheckedChangeListener { _, on ->
                AlarmScheduler.setWalkToStop(this@SettingsActivity, on)
                if (on) askForStepSensor()
                refresh()
            }
        }
        val walkAbout = TextView(this).apply {
            text = "STOP stays off until you've walked this many steps (about 2 feet each), so you have to " +
                "get out of bed."
        }
        val steps = NumberPicker(this).apply {
            minValue = 1
            maxValue = MAX_WALK_STEPS
            value = AlarmScheduler.walkSteps(this@SettingsActivity).coerceIn(1, MAX_WALK_STEPS)
            wrapSelectorWheel = false
            setOnValueChangedListener { _, _, n -> AlarmScheduler.setWalkSteps(this@SettingsActivity, n) }
        }
        val walkSnooze = Switch(this).apply {
            text = "Snooze needs walking too"
            textSize = 16f
            setPadding(0, 24, 0, 0)
            isChecked = AlarmScheduler.walkToSnooze(this@SettingsActivity)
            setOnCheckedChangeListener { _, on -> AlarmScheduler.setWalkToSnooze(this@SettingsActivity, on) }
        }
        val walkEscape = Switch(this).apply {
            text = "Unlock without walking after ${Rules.WALK_ESCAPE_MS / 60_000} minutes of ringing"
            textSize = 16f
            setPadding(0, 24, 0, 0)
            isChecked = AlarmScheduler.walkEscape(this@SettingsActivity)
            setOnCheckedChangeListener { _, on -> AlarmScheduler.setWalkEscape(this@SettingsActivity, on) }
        }
        walkHow = TextView(this).apply { setPadding(0, 24, 0, 0) }
        walkSteps = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            listOf(walkAbout, label("Steps"), steps, walkSnooze, walkEscape, walkHow).forEach {
                addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
        }

        offline = OfflineSettings(this)
        val divider = View(this).apply { setBackgroundColor(VideoViews.PLACEHOLDER) }

        setContentView(ScrollView(this).apply {
            fitsSystemWindows = true
            addView(LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(48, 48, 48, 48)
                listOf(snoozeLabel, snooze, walk, walkSteps).forEach {
                    addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                }
                addView(divider, LinearLayout.LayoutParams(MATCH_PARENT, 2).apply { setMargins(0, 48, 0, 36) })
                addView(offline.view, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            })
        })
    }

    override fun onResume() {
        super.onResume()
        refresh()
        offline.update(force = true)
        handler.post(updateOffline)
    }

    override fun onPause() {
        handler.removeCallbacks(updateOffline)
        super.onPause()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        refresh()
    }

    private fun label(s: String) = TextView(this).apply {
        text = s
        textSize = 18f
        setPadding(0, 24, 0, 0)
    }

    private fun stepPermission() =
        checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED

    private fun hasStepDetector() =
        getSystemService(SensorManager::class.java)?.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR) != null

    /** The step detector is more accurate than counting from the accelerometer, but needs "Physical activity". */
    private fun askForStepSensor() {
        if (hasStepDetector() && !stepPermission()) {
            requestPermissions(arrayOf(Manifest.permission.ACTIVITY_RECOGNITION), 1)
        }
    }

    /** Shows the step settings while walk to stop is on, and how the steps will be counted. */
    private fun refresh() {
        walkSteps.visibility = if (AlarmScheduler.walkToStop(this)) View.VISIBLE else View.GONE
        walkHow.text = when {
            !hasStepDetector() ->
                "This phone has no step sensor, so steps are counted from its motion. Shaking the phone may count too."
            !stepPermission() ->
                "Allow \"Physical activity\" (in the app's permissions) to count steps with the step sensor. " +
                    "Until then they're counted from the phone's motion, and shaking it may count too."
            else -> "Steps are counted by the phone's step sensor."
        }
    }

    companion object {
        const val MAX_SNOOZE_MINUTES = 60
        const val MAX_WALK_STEPS = 50
    }
}
