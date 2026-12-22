package com.ytalarm.alarmlog

import android.content.Context
import android.os.Process
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.ytalarm.IoDispatcher
import com.ytalarm.alarm.Ringing
import com.ytalarm.settings.AlarmSettingsRepository

/**
 * Crashes and process deaths in the alarm log (docs/modern-standards-plan.md, step 2), from two sources, as each
 * misses what the other sees:
 * - [install]: a Java/Kotlin crash as it happens, with its stack, as a CRASH line.
 * - [logExits]: on the next start, Android's record of how the last processes ended (ProcessExits), as EXIT lines:
 *   native crashes, freezes (ANR), low memory, force stops, which no code in the dying process can report.
 * Local only, like the rest of the log.
 */
@Singleton
class CrashLog @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val log: AlarmLog,
    private val settings: AlarmSettingsRepository,
    private val exits: ProcessExits,
    // Lazy: made only when a crash needs its ring ID, not with the app.
    private val ringing: Lazy<Ringing>,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    /**
     * Writes a CRASH line for any uncaught exception, then hands it on to the handler before (Android's, which
     * says the app stopped and ends the process).
     */
    fun install() {
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            try {
                record(thread, e)
            } catch (_: Throwable) {
                // Never hide the crash behind one while logging it.
            } finally {
                before?.uncaughtException(thread, e)
            }
        }
    }

    /**
     * The CRASH line, written before the process ends: blocking, on the crashing thread, for at most 2 s. The pid
     * lets [logExits] recognize the same death in Android's records.
     */
    internal fun record(thread: Thread, e: Throwable) {
        val ring = runCatching { ringing.get().current?.ringId }.getOrNull()
        val frames = e.stackTrace.map { it.toString() }
        val detail = mutableListOf<Pair<String, Any>>(
            "exception" to e.javaClass.name,
            "thread" to thread.name,
            "pid" to Process.myPid(),
            "stack" to frames.take(STACK_FRAMES).joinToString("\n"),
        )
        e.message?.let { detail += "message" to it.take(MESSAGE_CHARS) }
        (frames.firstOrNull { it.startsWith(APP_PACKAGE) } ?: frames.firstOrNull())?.let { detail += "where" to it }
        rootCause(e)?.let { detail += "cause" to (it.javaClass.name + (it.message?.let { m -> ": " + m.take(MESSAGE_CHARS) } ?: "")) }
        runBlocking { withTimeoutOrNull(2_000) { log.add(LogKind.CRASH, ring, *detail.toTypedArray()) } }
    }

    /**
     * Logs the app's process deaths Android recorded since the last call, those ExitRules finds worth it, oldest
     * first. The first call ever only notes where the records stand, rather than logging a backlog of old
     * deaths (an install's or a test run's). A crash the handler already logged isn't logged again.
     */
    suspend fun logExits() {
        val all = withContext(io) { exits.history() }
        val until = settings.exitsLoggedUntil()
        val newest = all.maxOfOrNull { it.at } ?: 0L
        if (until == null) {
            settings.saveExitsLoggedUntil(newest)
            return
        }
        val fresh = all.filter { it.at > until }.sortedBy { it.at }
        if (fresh.isEmpty()) return
        // The log as it stands, plus each EXIT logged below: a ring the first death ended isn't the next one's.
        val entries = log.recent().toMutableList()
        val crashes = entries.filter { it.kind == LogKind.CRASH }
        val backup = withContext(io) { BackupMark.read(context) }
        for (x in fresh) {
            if (!ExitRules.worthLogging(x.reason, ExitRules.busy(x.importance))) continue
            if (x.reason == "crash" && crashes.any { it.detail["pid"] == x.pid.toLong() && kotlin.math.abs(it.at - x.at) < SAME_DEATH_MS }) continue
            val detail = mutableListOf<Pair<String, Any>>(
                "reason" to x.reason,
                "importance" to ExitRules.importanceName(x.importance),
                "exitAt" to x.at,
                "pid" to x.pid,
            )
            if (ExitRules.endedByBackup(x.reason, x.pid, x.at, backup)) detail += "by" to "backup"
            x.description?.let { detail += "description" to it.take(MESSAGE_CHARS) }
            x.trace?.let { detail += "trace" to it }
            val ring = ExitRules.ringingAt(entries, x.at)
            log.add(LogKind.EXIT, ring, *detail.toTypedArray())
            entries += LogEntry(x.at, LogKind.EXIT, ring, mapOf("exitAt" to x.at))
        }
        settings.saveExitsLoggedUntil(maxOf(newest, until))
    }

    private fun rootCause(e: Throwable): Throwable? {
        var c = e.cause ?: return null
        while (c.cause != null && c.cause !== c) c = c.cause!!
        return c
    }

    private companion object {
        const val APP_PACKAGE = "com.ytalarm."
        const val STACK_FRAMES = 8
        const val MESSAGE_CHARS = 300
        // A CRASH line and Android's record of the same death are written moments apart.
        const val SAME_DEATH_MS = 60_000L
    }
}
