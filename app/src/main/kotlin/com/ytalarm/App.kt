package com.ytalarm

import android.app.Application
import androidx.work.Configuration

/**
 * Starts WorkManager on demand, the first time Downloads uses it, rather than with the app (the
 * manifest turns its automatic start off). The process may start before the phone's first unlock
 * after a restart, to ring the alarm, and WorkManager can't open its records then.
 */
class App : Application(), Configuration.Provider {
    override val workManagerConfiguration: Configuration get() = Configuration.Builder().build()
}
