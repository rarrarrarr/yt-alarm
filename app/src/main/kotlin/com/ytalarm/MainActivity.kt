package com.ytalarm

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.format.DateFormat
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.TimePicker

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var fixButton: Button
    // The wake-up video's download: saved, saving with a percentage, or failed with Try again.
    private lateinit var videoState: TextView
    private lateinit var tryAgain: Button
    private val handler = Handler(Looper.getMainLooper())
    private val updateVideoState = object : Runnable {
        override fun run() {
            showVideoState()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val picker = TimePicker(this).apply {
            setIs24HourView(DateFormat.is24HourFormat(this@MainActivity))
            hour = AlarmScheduler.hour(this@MainActivity)
            minute = AlarmScheduler.minute(this@MainActivity)
        }
        val link = EditText(this).apply {
            hint = "YouTube link"
            setSingleLine()
            setText("https://www.youtube.com/watch?v=" + AlarmScheduler.wakeVideo(this@MainActivity))
        }
        status = TextView(this).apply { textSize = 18f; setPadding(0, 24, 0, 24) }
        videoState = TextView(this).apply { textSize = 16f; setPadding(0, 8, 0, 8) }
        tryAgain = Button(this).apply {
            text = "Try again"
            setOnClickListener {
                Downloads.retry(this@MainActivity, AlarmScheduler.wakeVideo(this@MainActivity))
                showVideoState()
            }
        }

        val set = Button(this).apply {
            text = "Set alarm (daily)"
            setOnClickListener {
                if (!saveVideo(link)) return@setOnClickListener
                val at = AlarmScheduler.enable(this@MainActivity, picker.hour, picker.minute)
                if (at > 0) status.text = "Alarm set for " + DateFormat.format("EEE HH:mm", at)
                refresh()
            }
        }
        val off = Button(this).apply {
            text = "Turn off"
            setOnClickListener { AlarmScheduler.disable(this@MainActivity); refresh() }
        }
        val test = Button(this).apply {
            text = "Test in 10 s"
            setOnClickListener {
                if (!saveVideo(link)) return@setOnClickListener
                AlarmScheduler.testIn(this@MainActivity, 10)
                status.text = "Test alarm in 10 seconds. Lock the screen, or open a video and leave it playing."
            }
        }
        val settings = Button(this).apply {
            text = "Settings"
            setOnClickListener { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }
        }
        fixButton = Button(this)

        setContentView(ScrollView(this).apply {
            fitsSystemWindows = true
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(48, 48, 48, 48)
                listOf(picker, link, videoState, tryAgain, set, off, test, settings, status, fixButton).forEach {
                    addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                }
            })
        })

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    override fun onResume() {
        super.onResume()
        // Ringing, but the ring screen was left and its notification swiped away (Android 14+ allows that):
        // opening the app is the way back to STOP.
        if (AlarmService.instance != null) {
            startActivity(AlarmService.ringIntent(this))
            return
        }
        refresh()
        Downloads.queueAll(this)
        handler.post(updateVideoState)
    }

    override fun onPause() {
        handler.removeCallbacks(updateVideoState)
        super.onPause()
    }

    private fun showVideoState() {
        val e = VideoLibrary.get(this, AlarmScheduler.wakeVideo(this))
        videoState.text = when (e?.state) {
            VideoLibrary.State.SAVED -> "Saved on the phone" + (e.title?.let { ": $it" } ?: "")
            VideoLibrary.State.FAILED -> "Couldn't save the video: ${e.error}. The alarm streams it instead."
            else -> e?.let { Downloads.progress[it.id] }?.let { "Saving the video: $it%" }
                ?: "Waiting to save the video" + if (AlarmScheduler.wifiOnly(this)) " (on Wi-Fi)" else ""
        }
        tryAgain.visibility = if (e?.state == VideoLibrary.State.FAILED) Button.VISIBLE else Button.GONE
    }

    private fun saveVideo(link: EditText): Boolean {
        val id = Rules.parseVideoId(link.text.toString())
        if (id == null) {
            link.error = "That doesn't look like a YouTube link"
            return false
        }
        AlarmScheduler.setVideo(this, id)
        Downloads.queueAll(this)
        showVideoState()
        return true
    }

    /** Shows the one permission problem that would stop the alarm from working, with a button to fix it. */
    private fun refresh() {
        val nm = getSystemService(NotificationManager::class.java)
        val problem: Pair<String, Intent>? = when {
            !nm.areNotificationsEnabled() -> "Notifications are off: the alarm can't show." to
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            Build.VERSION.SDK_INT >= 34 && !nm.canUseFullScreenIntent() ->
                "Allow full-screen alerts, or the alarm only shows as a small banner." to
                    Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:$packageName"))
            !AlarmScheduler.canScheduleExact(this) -> "Allow alarms & reminders, or the alarm can't be set." to
                Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName"))
            !Settings.canDrawOverlays(this) ->
                "Allow display over other apps, or the alarm only rings as a banner while you're using the phone." to
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            !getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName) ->
                "Set battery use to unrestricted, or the phone may put the app to sleep and skip the alarm." to
                    @SuppressLint("BatteryLife")
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
            DoNotDisturb.blocksAlarms(this) ->
                "Do Not Disturb is set to block alarms, so it would silence this one too. Let alarms through." to
                    Intent(Settings.ACTION_ZEN_MODE_PRIORITY_SETTINGS)
            else -> null
        }
        if (problem == null) {
            fixButton.visibility = Button.GONE
        } else {
            fixButton.visibility = Button.VISIBLE
            fixButton.text = "Fix: " + problem.first
            fixButton.setOnClickListener {
                try {
                    startActivity(problem.second)
                } catch (_: ActivityNotFoundException) {
                    // Some phones leave out a settings page (Do Not Disturb's, on some brands).
                    startActivity(Intent(Settings.ACTION_SETTINGS))
                }
            }
        }
        val snoozedUntil = AlarmScheduler.snoozedUntil(this)
        if (snoozedUntil > System.currentTimeMillis()) {
            status.text = "Snoozed until " + DateFormat.format("HH:mm", snoozedUntil)
        } else if (status.text.isNullOrEmpty() || status.text.startsWith("Snoozed") || !AlarmScheduler.isEnabled(this)) {
            status.text = if (AlarmScheduler.isEnabled(this)) {
                "Alarm on: every day at %02d:%02d".format(AlarmScheduler.hour(this), AlarmScheduler.minute(this))
            } else {
                "Alarm off"
            }
        }
    }
}
