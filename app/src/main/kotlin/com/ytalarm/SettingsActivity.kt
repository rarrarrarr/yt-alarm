package com.ytalarm

import android.Manifest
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
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/** The app's preferences. Each one is saved as soon as it changes. */
class SettingsActivity : AppCompatActivity() {
    private lateinit var walk: Ui.SwitchRow
    private lateinit var walkSteps: View
    private lateinit var walkHow: TextView
    private lateinit var snooze: Ui.ValueRow
    private lateinit var steps: Ui.ValueRow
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

        snooze = Ui.ValueRow(this, "Snooze length") {
            Ui.askNumber(this, "Snooze length", "min", 1, MAX_SNOOZE_MINUTES, AlarmScheduler.snoozeMinutes(this)) {
                AlarmScheduler.setSnoozeMinutes(this, it)
                refresh()
            }
        }
        walk = Ui.SwitchRow(this, "Walk to stop", "", AlarmScheduler.walkToStop(this)) { on ->
            AlarmScheduler.setWalkToStop(this, on)
            if (on) askForStepSensor()
            refresh()
        }
        val walkAbout = Ui.text(
            this,
            "STOP stays off until you've walked this many steps (about 2 feet each), so you have to get out of bed.",
            13f, Ui.TEXT_DIM,
        )
        steps = Ui.ValueRow(this, "Steps") {
            Ui.askNumber(this, "Steps to walk", "steps", 1, MAX_WALK_STEPS, AlarmScheduler.walkSteps(this)) {
                AlarmScheduler.setWalkSteps(this, it)
                refresh()
            }
        }
        val walkSnooze = Ui.SwitchRow(this, "Snooze needs walking too", null, AlarmScheduler.walkToSnooze(this)) { on ->
            AlarmScheduler.setWalkToSnooze(this, on)
        }
        val walkEscape = Ui.SwitchRow(
            this, "Unlock without walking", "After ${Rules.WALK_ESCAPE_MS / 60_000} minutes of ringing, STOP works without the steps.",
            AlarmScheduler.walkEscape(this),
        ) { on -> AlarmScheduler.setWalkEscape(this, on) }
        walkHow = Ui.text(this, "", 13f, Ui.TEXT_DIM)
        walkSteps = Ui.column(this, 0, walkAbout, steps.view, walkSnooze.view, walkEscape.view, walkHow).apply {
            (walkHow.layoutParams as LinearLayout.LayoutParams).topMargin = Ui.dp(this@SettingsActivity, 6)
        }

        offline = OfflineSettings(this)

        setContentView(ScrollView(this).apply {
            fitsSystemWindows = true
            // Opened without a touch first (keyboard, adb), it takes focus and greys the whole screen.
            defaultFocusHighlightEnabled = false
            addView(Ui.column(
                this@SettingsActivity, 0,
                Ui.topBar(this@SettingsActivity, "Settings", back = true),
                LinearLayout(this@SettingsActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(Ui.dp(this@SettingsActivity, 20), 0, Ui.dp(this@SettingsActivity, 20), Ui.dp(this@SettingsActivity, 20))
                    listOf(snooze.view to 0, walk.view to 2, walkSteps to 0).forEach { (v, gap) ->
                        addView(v, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = Ui.dp(this@SettingsActivity, gap) })
                    }
                    addView(Ui.divider(this@SettingsActivity), LinearLayout.LayoutParams(MATCH_PARENT, Ui.dp(this@SettingsActivity, 1)).apply {
                        setMargins(0, Ui.dp(this@SettingsActivity, 8), 0, Ui.dp(this@SettingsActivity, 16))
                    })
                    addView(offline.view, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                },
            ))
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
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refresh()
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

    /** Shows the values, the step settings while walk to stop is on, and how the steps will be counted. */
    private fun refresh() {
        snooze.value.text = "${AlarmScheduler.snoozeMinutes(this)} min"
        val walkOn = AlarmScheduler.walkToStop(this)
        val n = AlarmScheduler.walkSteps(this)
        steps.value.text = "$n"
        walk.about.text = if (walkOn) "On · $n ${if (n == 1) "step" else "steps"}" else "Off"
        walkSteps.visibility = if (walkOn) View.VISIBLE else View.GONE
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
