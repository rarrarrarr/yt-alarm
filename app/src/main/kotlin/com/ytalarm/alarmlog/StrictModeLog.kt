package com.ytalarm.alarmlog

import android.os.Build
import android.os.StrictMode
import com.ytalarm.AppWork
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Debug builds only (App.onCreate): StrictMode's reports of disk and network work on the main thread, and of the
 * leaks it can see, go to logcat and to the alarm log as WARN lines, once per kind, place and callers. A test
 * ring on a phone then leaves a list to read on it, without a cable. A violation never crashes the app; that
 * can come once the ring path is clean of them.
 */
@Singleton
class StrictModeLog @Inject constructor(
    private val log: AlarmLog,
    private val appWork: AppWork,
) {
    // "DiskReadViolation at VideoLibrary.read(...) from VideoLibrary.all(...) ← ...": each logged once a process.
    private val seen = ConcurrentHashMap.newKeySet<String>()

    // StrictMode calls the listener here, off the thread that broke the rule.
    private val reports = Executors.newSingleThreadExecutor { Thread(it, "StrictModeLog").apply { isDaemon = true } }

    fun install() {
        StrictMode.setThreadPolicy(
            StrictMode.ThreadPolicy.Builder()
                .detectDiskReads()
                .detectDiskWrites()
                .detectNetwork()
                .penaltyLog()
                .penaltyListener(reports) { report(it) }
                .build(),
        )
        StrictMode.setVmPolicy(
            StrictMode.VmPolicy.Builder()
                .detectLeakedClosableObjects()
                .detectLeakedSqlLiteObjects()
                .detectLeakedRegistrationObjects()
                .apply { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) detectUnsafeIntentLaunch() }
                // Not detectActivityLeaks (LeakCanary's job) nor detectNonSdkApiUsage (WebView and yt-dlp flood it).
                .penaltyLog()
                .penaltyListener(reports) { report(it) }
                .build(),
        )
    }

    /** A Throwable rather than a Violation, whose constructors Android hides: tests pass their own. */
    internal fun report(v: Throwable) {
        // By its callers too: the same read from the ring and from the main screen are two things to fix.
        val key = v.javaClass.simpleName + " at " + AlarmLog.where(v) + " from " + AlarmLog.via(v).joinToString(AlarmLog.VIA_SEPARATOR)
        if (!seen.add(key)) return
        appWork.launch { log.warn(WHAT, v) }
    }

    companion object {
        const val WHAT = "strict mode"
    }
}
