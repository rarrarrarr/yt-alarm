package com.ytalarm

import android.app.Application
import android.content.BroadcastReceiver
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import dagger.hilt.android.HiltAndroidApp
import com.ytalarm.alarmlog.CrashLog
import com.ytalarm.alarmlog.StrictModeLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The app, and Hilt's root (@HiltAndroidApp): what's injected lives as long as it does. Making it touches no
 * storage, so the process can start before the phone's first unlock after a restart, to ring the alarm.
 *
 * Starts WorkManager on demand, the first time Downloads uses it, rather than with the app (the manifest turns
 * its automatic start off): WorkManager can't open its records before the first unlock. Hilt makes the workers
 * (@HiltWorker), with what they need injected.
 */
@HiltAndroidApp
class App : Application(), Configuration.Provider {
    @Inject lateinit var workerFactory: HiltWorkerFactory
    @Inject lateinit var crashLog: CrashLog
    @Inject lateinit var appWork: AppWork
    @Inject lateinit var strictModeLog: StrictModeLog

    override fun onCreate() {
        super.onCreate() // Hilt injects here
        // Debug builds: main-thread disk and network work, and leaks, into logcat and the alarm log.
        if (BuildConfig.DEBUG) strictModeLog.install()
        // Crashes from now on, and how the last processes ended, into the alarm log.
        crashLog.install()
        appWork.launch { crashLog.logExits() }
    }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setWorkerFactory(workerFactory).build()
}

/**
 * Work that outlives the call that starts it: a receiver's, after onReceive returns, and the start of a ring.
 * It runs on the main thread, as it did when it ran inside that call, and suspends while the settings are read
 * or written. Tests wait for it to finish (awaitAppWork). Its scope comes from [AppScopeModule]: Hilt makes a
 * new one for each test.
 */
@Singleton
class AppWork @Inject constructor(@param:ApplicationScope private val scope: CoroutineScope) {

    /** For tests: the work still running is this job's children. */
    internal val job: Job get() = scope.coroutineContext[Job]!!

    /**
     * Runs [block]. From a receiver, pass its goAsync(): Android then keeps the process alive until [block] ends
     * (about 10 s at most). It's null when a test calls onReceive directly.
     */
    fun launch(pending: BroadcastReceiver.PendingResult? = null, block: suspend CoroutineScope.() -> Unit): Job =
        scope.launch {
            try {
                block()
            } finally {
                pending?.finish()
            }
        }
}
