package com.ytalarm

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.format.DateFormat
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.timepicker.MaterialTimePicker
import com.google.android.material.timepicker.TimeFormat

class MainActivity : AppCompatActivity() {
    private lateinit var status: TextView
    private lateinit var problem: View
    private lateinit var problemText: TextView
    private lateinit var fixButton: Button
    private lateinit var videoCard: VideoCard
    private lateinit var clock: TextView
    private lateinit var amPm: TextView
    private lateinit var clockHint: TextView
    // The time shown, which Set alarm uses: the alarm's own until another is picked.
    private var hour = 0
    private var minute = 0
    private val handler = Handler(Looper.getMainLooper())
    // Each second while showing: the card's download percentage.
    private val updateVideoCard = object : Runnable {
        override fun run() {
            videoCard.update()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        hour = savedInstanceState?.getInt("hour") ?: AlarmScheduler.hour(this)
        minute = savedInstanceState?.getInt("minute") ?: AlarmScheduler.minute(this)

        // The time, large, as in the mockups; tapping it opens the time picker.
        clock = Ui.text(this, "", 64f).apply { letterSpacing = -0.02f; includeFontPadding = false }
        amPm = Ui.text(this, "", 22f, Ui.TEXT_DIM)
        clockHint = Ui.text(this, "", 14f, Ui.TEXT_DIM)
        val time = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, Ui.dp(this@MainActivity, 4), 0, Ui.dp(this@MainActivity, 8))
            background = Ui.pressable(Ui.rounded(this@MainActivity, Color.TRANSPARENT, 16))
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                addView(clock)
                addView(amPm, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                    marginStart = Ui.dp(this@MainActivity, 8)
                    bottomMargin = Ui.dp(this@MainActivity, 8)
                })
            })
            addView(clockHint, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = Ui.dp(this@MainActivity, 2) })
            setOnClickListener { pickTime() }
        }
        // A time picker left open when the screen rotated comes back without its listener.
        (supportFragmentManager.findFragmentByTag(TIME_PICKER) as? MaterialTimePicker)?.let(::listen)

        videoCard = VideoCard(this)
        status = Ui.text(this, "", 16f).apply { gravity = Gravity.CENTER_HORIZONTAL }

        // The one permission problem that would stop the alarm working, with Fix (refresh fills it in).
        problemText = Ui.text(this, "", 14f, Ui.ERROR).apply {
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        }
        fixButton = Ui.pill(this, "Fix", filled = false, heightDp = 40, sizeSp = 14f)
        problem = Ui.column(
            this, 10,
            Ui.row(this, 8, Ui.icon(this, R.drawable.ic_warning, Ui.ERROR), problemText),
            fixButton,
        ).apply {
            background = Ui.rounded(this@MainActivity, Ui.SURFACE, 16)
            setPadding(Ui.dp(this@MainActivity, 14), Ui.dp(this@MainActivity, 14), Ui.dp(this@MainActivity, 14), Ui.dp(this@MainActivity, 14))
            (fixButton.layoutParams as LinearLayout.LayoutParams).width = WRAP_CONTENT
        }

        val set = Ui.pill(this, "Set alarm (daily)", filled = true, heightDp = 52, sizeSp = 16f).apply {
            setOnClickListener {
                val at = AlarmScheduler.enable(this@MainActivity, hour, minute)
                if (at > 0) status.text = "Alarm set for " + DateFormat.format("EEE HH:mm", at)
                refresh()
            }
        }
        val off = Ui.pill(this, "Turn off", filled = false, heightDp = 48).apply {
            setOnClickListener { AlarmScheduler.disable(this@MainActivity); refresh() }
        }
        val test = Ui.pill(this, "Test in 10 s", filled = false, heightDp = 48).apply {
            setOnClickListener {
                AlarmScheduler.testIn(this@MainActivity, 10)
                status.text = "Test alarm in 10 seconds. Lock the screen, or open a video and leave it playing."
            }
        }
        val settings = Ui.textButton(this, "Settings", 15f).apply {
            minHeight = Ui.dp(this@MainActivity, 48)
            setOnClickListener { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }
        }
        val offTest = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(off, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(test, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = Ui.dp(this@MainActivity, 10) })
        }

        setContentView(ScrollView(this).apply {
            fitsSystemWindows = true
            // Opened without a touch first (keyboard, adb), it takes focus and greys the whole screen.
            defaultFocusHighlightEnabled = false
            addView(Ui.column(
                this@MainActivity, 0,
                Ui.topBar(this@MainActivity, "YT Alarm"),
                LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(Ui.dp(this@MainActivity, 20), 0, Ui.dp(this@MainActivity, 20), Ui.dp(this@MainActivity, 20))
                    listOf(time to 0, problem to 16, videoCard.view to 16, set to 16, offTest to 10, settings to 10, status to 6)
                        .forEach { (v, gap) ->
                            addView(v, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = Ui.dp(this@MainActivity, gap) })
                        }
                },
            ))
        })
        showTime()

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("hour", hour)
        outState.putInt("minute", minute)
    }

    /** Material 3's time picker, on the clock face, in the phone's 12- or 24-hour style. */
    private fun pickTime() {
        val picker = MaterialTimePicker.Builder()
            .setTimeFormat(if (DateFormat.is24HourFormat(this)) TimeFormat.CLOCK_24H else TimeFormat.CLOCK_12H)
            .setHour(hour)
            .setMinute(minute)
            .setTitleText("Alarm time")
            .build()
        listen(picker)
        picker.show(supportFragmentManager, TIME_PICKER)
    }

    private fun listen(picker: MaterialTimePicker) = picker.addOnPositiveButtonClickListener {
        hour = picker.hour
        minute = picker.minute
        showTime()
    }

    /** The time shown, in the phone's 12- or 24-hour style, and whether it differs from the alarm that's on. */
    private fun showTime() {
        val h24 = DateFormat.is24HourFormat(this)
        clock.text = if (h24) "%02d:%02d".format(hour, minute) else "%d:%02d".format((hour + 11) % 12 + 1, minute)
        amPm.text = if (h24) "" else if (hour < 12) "AM" else "PM"
        amPm.visibility = if (h24) View.GONE else View.VISIBLE
        val pending = AlarmScheduler.isEnabled(this) &&
            (hour != AlarmScheduler.hour(this) || minute != AlarmScheduler.minute(this))
        clockHint.text = if (pending) "Not set yet: tap Set alarm to use this time" else "Tap to change the time"
        clockHint.setTextColor(if (pending) Ui.ACCENT else Ui.TEXT_DIM)
        clock.contentDescription = "Alarm time " + clock.text + " " + amPm.text + ". " + clockHint.text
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
        handler.post(updateVideoCard)
    }

    override fun onPause() {
        handler.removeCallbacks(updateVideoCard)
        super.onPause()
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
            this.problem.visibility = View.GONE
        } else {
            this.problem.visibility = View.VISIBLE
            problemText.text = problem.first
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
        showTime()
    }

    private companion object {
        const val TIME_PICKER = "time"
    }
}
