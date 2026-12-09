package com.ytalarm.alarmlog

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject

/** How one of the app's processes ended, from Android's records (ProcessExits). */
data class ProcessExit(
    val pid: Int,
    /** When it ended, epoch millis. */
    val at: Long,
    /** ExitRules' names: "crash", "anr", "low memory"... */
    val reason: String,
    /** ActivityManager's importance number when it ended (ExitRules.importanceName). */
    val importance: Int,
    /** Android's own words, if any. */
    val description: String?,
    /** For an ANR: the main thread's top frames (ExitRules.mainThreadTop). */
    val trace: String?,
)

/**
 * Android's record of how the app's recent processes ended (Android 11+; empty before): crashes, native crashes,
 * freezes (ANR), low memory, force stops. Read on the next start (CrashLog.logExits), it covers what no code in
 * a dying process can report. A binding of its own ([ProcessExitsModule]), so tests feed it exits.
 */
interface ProcessExits {
    fun history(): List<ProcessExit>
}

class AndroidProcessExits @Inject constructor(@ApplicationContext context: Context) : ProcessExits {
    private val c = context.applicationContext
    private val am get() = c.getSystemService(ActivityManager::class.java)

    override fun history(): List<ProcessExit> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptyList()
        return runCatching {
            am.getHistoricalProcessExitReasons(c.packageName, 0, 0).map { e ->
                ProcessExit(
                    pid = e.pid,
                    at = e.timestamp,
                    reason = reasonName(e.reason),
                    importance = e.importance,
                    description = e.description,
                    trace = if (e.reason == ApplicationExitInfo.REASON_ANR) anrTrace(e) else null,
                )
            }
        }.getOrDefault(emptyList())
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun anrTrace(e: ApplicationExitInfo): String? = runCatching {
        e.traceInputStream?.bufferedReader()?.useLines { ExitRules.mainThreadTop(it) }
    }.getOrNull()

    @RequiresApi(Build.VERSION_CODES.R)
    private fun reasonName(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_EXIT_SELF -> "exit self"
        ApplicationExitInfo.REASON_SIGNALED -> "signaled"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "low memory"
        ApplicationExitInfo.REASON_CRASH -> "crash"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash"
        ApplicationExitInfo.REASON_ANR -> "anr"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "initialization failure"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "permission change"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "excessive resource usage"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "user requested"
        ApplicationExitInfo.REASON_USER_STOPPED -> "user stopped"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "dependency died"
        ApplicationExitInfo.REASON_OTHER -> "other"
        else -> when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && reason == ApplicationExitInfo.REASON_FREEZER -> "freezer"
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && reason == ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "package updated"
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && reason == ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE -> "package state change"
            else -> "reason $reason"
        }
    }
}

/** [ProcessExits]. A module of its own so that tests can replace just this (@UninstallModules, @BindValue). */
@Module
@InstallIn(SingletonComponent::class)
object ProcessExitsModule {
    @Provides
    fun processExits(real: AndroidProcessExits): ProcessExits = real
}
