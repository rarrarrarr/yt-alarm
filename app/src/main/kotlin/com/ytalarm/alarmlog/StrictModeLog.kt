package com.ytalarm.alarmlog

import android.os.Build
import android.os.StrictMode
import com.ytalarm.AppWork
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Debug builds only (App.onCreate): StrictMode's reports of disk and network work on the main thread, and of the
 * leaks it can see, go to logcat and to the alarm log as WARN lines, once per kind, place and callers. A test
 * ring on a phone then leaves a list to read on it, without a cable. A violation never crashes the app.
 *
 * Each report is also kept, the newest [KEEP], for the device tests: they fail a test during which one had the
 * app's own code on its stack ([Report.ours]; DeviceTest). A violation with none of it is the phone's own, passed
 * back through a system call (OxygenOS reads a file when the process makes its first view), and only logged.
 */
@Singleton
class StrictModeLog @Inject constructor(
    private val log: AlarmLog,
    private val appWork: AppWork,
) {
    /** One violation: its kind (DiskReadViolation...), AlarmLog's where and via, and whether the app's code is on its stack. */
    data class Report(val kind: String, val where: String?, val via: List<String>, val ours: Boolean) {
        override fun toString() =
            "$kind at $where" + if (via.isEmpty()) "" else ", from " + via.joinToString(AlarmLog.VIA_SEPARATOR)
    }

    // "DiskReadViolation at VideoLibrary.read(...) from VideoLibrary.list(...) ← ...": each logged once a process.
    private val seen = ConcurrentHashMap.newKeySet<String>()

    // Every report, not once per place: each device test looks at its own.
    private val kept = ConcurrentLinkedQueue<Report>()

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
        val r = Report(v.javaClass.simpleName, AlarmLog.where(v), AlarmLog.via(v), AlarmLog.isOurs(v))
        kept.add(r)
        while (kept.size > KEEP) kept.poll()
        // By its callers too: the same read from the ring and from the main screen are two things to fix.
        if (!seen.add(r.toString())) return
        appWork.launch { log.warn(WHAT, v) }
    }

    /**
     * The reports kept since the last call, oldest first, and forgets them. Waits for the ones StrictMode has
     * already handed over but this hasn't taken in yet. For the device tests.
     */
    fun drain(): List<Report> {
        reports.submit {}.get()
        return generateSequence { kept.poll() }.toList()
    }

    companion object {
        const val WHAT = "strict mode"
        private const val KEEP = 100
    }
}
