package com.ytalarm.ui.main

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.ytalarm.alarm.AlarmScheduler
import com.ytalarm.ui.YtAlarmTheme
import com.ytalarm.videos.Downloads
import com.ytalarm.AppWork
import com.ytalarm.alarm.AlarmService
import com.ytalarm.alarm.Ringing
import com.ytalarm.pair.Taps
import com.ytalarm.ui.settings.SettingsActivity

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var scheduler: AlarmScheduler
    @Inject lateinit var downloads: Downloads
    @Inject lateinit var ringing: Ringing
    @Inject lateinit var appWork: AppWork
    @Inject lateinit var taps: Taps

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Reads the paired phone while "Stop …'s alarm" has armed it (PartnerStop).
        taps.attach(this)
        setContent {
            YtAlarmTheme {
                MainScreen(openSettings = { startActivity(Intent(this, SettingsActivity::class.java)) })
            }
        }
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
        if (ringing.current != null) {
            startActivity(AlarmService.ringIntent(this))
            return
        }
        // The settings can say "on" with nothing scheduled: after a reinstall (a new app isn't sent the update
        // broadcast until it's first opened) or a force stop (which may cancel the app's alarms). Set it again,
        // and a snooze still to come.
        // In AppWork, not this screen's scope: it should finish even if the screen is left at once.
        val scheduler = scheduler
        val downloads = downloads
        appWork.launch {
            scheduler.scheduleNext()
            scheduler.restoreSnooze(ringLate = false)
            scheduler.restoreTest(ringLate = false)
            downloads.queueAll()
        }
    }
}
