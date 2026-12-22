package com.ytalarm.alarmlog

/**
 * Which of the app's past process deaths (Android's exit records, ProcessExits) get an EXIT line in the alarm
 * log, and the words to keep from them. No Android calls, so plain unit tests check them (ExitRulesTest).
 */
object ExitRules {
    /**
     * Whether an exit for [reason] (ProcessExits' names) is worth a line. [busy]: the process was in front or
     * running a foreground service (ringing, downloading) when it died. Crashes, freezes and being stopped are
     * always news; Android ending a process for memory or the like only when it was doing something, as it ends
     * idle background processes all the time. The app ending itself and app updates are left out (an update
     * has its own BOOT line).
     */
    fun worthLogging(reason: String, busy: Boolean): Boolean = when (reason) {
        "crash", "native crash", "anr", "initialization failure", "user requested", "permission change",
        "excessive resource usage" -> true
        "low memory", "signaled", "other", "dependency died", "user stopped", "freezer" -> busy
        else -> false // "exit self", "package updated", "package state change", and any newer reason
    }

    /**
     * ActivityManager's importance number in words. Lower is more important: in front 100, a foreground service
     * 125, then visible, perceptible, a service, and cached (idle in the background).
     */
    fun importanceName(importance: Int): String = when {
        importance <= 100 -> "foreground"
        importance <= 125 -> "foreground service"
        importance <= 200 -> "visible"
        importance <= 230 -> "perceptible"
        importance <= 300 -> "service"
        else -> "cached"
    }

    /** Whether the process was doing something when it died ([worthLogging]'s busy). */
    fun busy(importance: Int) = importance <= 125

    /**
     * Whether Android's backup ended the process [pid], which died at [at] for [reason]: [backup], the last one, ran
     * in that same process just before. Android records only that it was killed. The time is checked too, as pids
     * are used again.
     */
    fun endedByBackup(reason: String, pid: Int, at: Long, backup: BackupMark?): Boolean =
        backup != null && (reason == "signaled" || reason == "other") && backup.pid == pid &&
            at - backup.at in 0..BACKUP_MS

    // From a backup starting to Android killing the process: 0.1 s on the OnePlus 8, more on a slow connection.
    private const val BACKUP_MS = 60_000L

    /**
     * The ring under way at [at], from the log's lines ([entries], oldest first): the last ring that began (RANG)
     * by then and hadn't ended before it, with STOP or Snooze (STOPPED) or with the process (an EXIT line for it,
     * by its time of death, exitAt). So a death mid-ring is tied to its ring. Not from Android's per-process summary
     * (setProcessStateSummary): WebView, in the same process, writes its own there.
     */
    fun ringingAt(entries: List<LogEntry>, at: Long): String? {
        val rang = entries.lastOrNull { it.kind == LogKind.RANG && it.at <= at } ?: return null
        val ended = entries.any {
            it.ring == rang.ring && when (it.kind) {
                LogKind.STOPPED -> it.at in rang.at..at
                LogKind.EXIT -> ((it.detail["exitAt"] as? Number)?.toLong() ?: it.at) in rang.at until at
                else -> false
            }
        }
        return rang.ring.takeUnless { ended }
    }

    /**
     * The main thread's top [frames] frames from an ANR's trace (the format of /data/anr): where it was stuck.
     * Null if the trace has no main thread. Reads only as far as it needs: traces run to megabytes.
     */
    fun mainThreadTop(lines: Sequence<String>, frames: Int = 6): String? {
        var inMain = false
        val top = mutableListOf<String>()
        for (line in lines) {
            if (!inMain) {
                if (line.startsWith("\"main\"")) inMain = true
                continue
            }
            if (line.isBlank()) break
            val l = line.trim()
            if (l.startsWith("at ") || l.startsWith("native: ")) top += l
            if (top.size == frames) break
        }
        return top.takeIf { it.isNotEmpty() }?.joinToString("\n")
    }
}
