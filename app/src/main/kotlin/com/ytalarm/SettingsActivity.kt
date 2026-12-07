package com.ytalarm

import android.os.Bundle
import dagger.hilt.android.AndroidEntryPoint
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.ytalarm.ui.YtAlarmTheme
import com.ytalarm.ui.settings.SettingsScreen

/** The app's preferences. Each one is saved as soon as it changes. */
@AndroidEntryPoint
class SettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { YtAlarmTheme { SettingsScreen(onBack = ::finish) } }
    }

    companion object {
        const val MAX_SNOOZE_MINUTES = 60
        const val MAX_WALK_STEPS = 50
    }
}
