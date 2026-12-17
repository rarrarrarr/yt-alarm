package com.ytalarm.alarmlog

import android.content.Context
import android.os.UserManager
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import com.ytalarm.AppIo
import com.ytalarm.WallClock

/** What a log line is about. Stored by name: rename one and the lines already written read as unknown. */
enum class LogKind { SET, FIRED, LATE, RESUMED, DROPPED, BANNER, RANG, TONE, SOUND, VOLUME, STOPPED, BOOT, YTDLP, CRASH, EXIT, WARN, TAP }

/**
 * One line of the log. [ring] ties the lines about one alarm together (docs/alarm-log-plan.md, "The ring ID").
 * [detail] holds the kind's own fields: strings, numbers (kept as Long or Double) and booleans.
 */
data class LogEntry(
    val at: Long,
    val kind: LogKind,
    val ring: String? = null,
    val detail: Map<String, Any> = emptyMap(),
)

/**
 * A log, on the phone only, of what each alarm did (docs/alarm-log-plan.md): one JSON object per line in
 * device-protected storage, so the alarm can log before the first unlock after a reboot. The newest [KEEP]
 * lines are kept. Callers only [add], read [recent] and collect [changes]: none sees the file, so it can move
 * to Room later without them.
 *
 * A copy goes to the app's folder in shared storage after each write, for adb to read ([copy]).
 *
 * Never in the alarm's way: nothing is read from disk until first used (it may be made before the first
 * unlock), writes run on the IO dispatcher, and a write that fails is dropped.
 */
@Singleton
class AlarmLog @Inject constructor(
    @ApplicationContext context: Context,
    private val clock: WallClock,
    private val io: AppIo,
) {
    private val c = context.applicationContext
    private val mutex = Mutex()

    /** Where the file is read and written: one at a time, in the order asked, so lines keep the order they're added. */
    private val inOrder = io.inOrder()

    /** The lines in the file, once counted: the first write counts them, later ones add one. */
    private var lines = -1

    private val changed = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Sends after each line is written. */
    val changes: Flow<Unit> = changed.asSharedFlow()

    /** The file, in device-protected storage. internal: tests check where it is. */
    internal val file: File get() = File(c.createDeviceProtectedStorageContext().filesDir, FILE)

    /**
     * The copy adb can read, as a release build's own files can't be: `adb shell cat
     * /sdcard/Android/data/com.ytalarm/files/alarm-log.jsonl`. The whole file again after each write, so a copy
     * that fell behind catches up. That folder only exists once the phone has been unlocked since it started: until
     * then the copy waits, and the first line after the unlock (the "Phone restarted" from BOOT_COMPLETED, which
     * comes after it) brings it up to date. Null if shared storage isn't there. internal: tests check it.
     */
    internal val copy: File? get() = c.getExternalFilesDir(null)?.let { File(it, FILE) }

    /** Adds a line for now. Never throws: a line that can't be written is dropped. */
    suspend fun add(kind: LogKind, ring: String? = null, vararg detail: Pair<String, Any>) {
        val entry = LogEntry(clock.now(), kind, ring, detail.toMap())
        try {
            io.run(inOrder) { mutex.withLock { append(entry) } }
            changed.tryEmit(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "log line dropped", e)
        }
    }

    /**
     * A WARN line: [what] failed with [e], and the app carried on without it. [what] is one of the names
     * LogText puts in words ("ring screen", "video list"...).
     */
    suspend fun warn(what: String, e: Throwable, ring: String? = null) = add(LogKind.WARN, ring, *warnDetail(what, e))

    /** The lines, oldest first. Lines that don't parse (a write cut off by the process ending) are skipped. */
    suspend fun recent(): List<LogEntry> = io.run(inOrder) {
        mutex.withLock {
            try {
                if (file.exists()) file.readLines().mapNotNull(::parse) else emptyList()
            } catch (e: Exception) {
                Log.w(TAG, "log unreadable", e)
                emptyList()
            }
        }
    }

    private fun append(entry: LogEntry) {
        val f = file
        f.parentFile?.mkdirs()
        if (lines < 0) lines = if (f.exists()) f.readLines().size else 0
        f.appendText(toJson(entry) + "\n")
        lines++
        if (lines > TRIM_AT) trim(f)
        copyOut(f)
    }

    /** Writes [copy], through a new file and a rename. A copy that fails only costs the copy, never the line. */
    private fun copyOut(f: File) {
        if (c.getSystemService(UserManager::class.java)?.isUserUnlocked != true) return
        try {
            val to = copy ?: return
            val tmp = File(to.parentFile, "$FILE.tmp")
            f.copyTo(tmp, overwrite = true)
            if (!tmp.renameTo(to)) tmp.delete()
        } catch (e: Exception) {
            Log.w(TAG, "adb copy not written", e)
        }
    }

    /** Keeps the newest [KEEP] lines. Through a new file and a rename, so the log is never half-written. */
    private fun trim(f: File) {
        val kept = f.readLines().takeLast(KEEP)
        val tmp = File(f.parentFile, "$FILE.tmp")
        tmp.writeText(kept.joinToString("") { it + "\n" })
        if (!tmp.renameTo(f)) {
            tmp.delete()
            return // stays long; the next line tries again
        }
        lines = kept.size
    }

    companion object {
        const val KEEP = 500
        const val TRIM_AT = 600
        private const val FILE = "alarm-log.jsonl"
        private const val TAG = "AlarmLog"

        /** The format's version, on every line, so lines from an older app still read after a change. */
        private const val VERSION = 1

        private val OWN_KEYS = setOf("v", "at", "kind", "ring")

        private const val MESSAGE_CHARS = 300

        /** A WARN line's fields: what failed, the exception's class, its message cut short, [where] and [via]. */
        internal fun warnDetail(what: String, e: Throwable): Array<Pair<String, Any>> = listOfNotNull(
            "what" to what,
            "exception" to e.javaClass.name,
            e.message?.let { "message" to it.take(MESSAGE_CHARS) },
            where(e)?.let { "where" to it },
            via(e).takeIf { it.isNotEmpty() }?.let { "via" to it.joinToString(VIA_SEPARATOR) },
        ).toTypedArray()

        /**
         * The app's own frames that led to [where], nearest first, at most [VIA_FRAMES]: which caller made the
         * same call (VideoLibrary.read from the ring, or from the main screen). Without Kotlin's `access$` bridges.
         */
        internal fun via(e: Throwable): List<String> {
            val frames = e.stackTrace.map { it.toString() }
            val own = frames.filter { it.startsWith(APP_PACKAGE) && "access$" !in it }
            val callers = if (own.firstOrNull() == where(e)) own.drop(1) else own
            return callers.take(VIA_FRAMES)
        }

        /** Whether the app's own code is anywhere on [e]'s stack: it made the call, rather than only the phone. */
        internal fun isOurs(e: Throwable) = e.stackTrace.any { it.className.startsWith(APP_PACKAGE) }

        const val VIA_SEPARATOR = " ← "
        private const val VIA_FRAMES = 3

        /**
         * The stack frame [e] is about: the first in the app's own code, or else the first outside StrictMode and
         * the Java and Android runtimes, where a library's own call shows. Null for an exception without a stack.
         */
        internal fun where(e: Throwable): String? {
            val frames = e.stackTrace.map { it.toString() }
            return frames.firstOrNull { it.startsWith(APP_PACKAGE) }
                ?: frames.firstOrNull { f -> RUNTIME.none { f.startsWith(it) } }
                ?: frames.firstOrNull()
        }

        private const val APP_PACKAGE = "com.ytalarm."
        private val RUNTIME = listOf("android.os.StrictMode", "dalvik.", "libcore.", "java.", "javax.", "sun.", "jdk.")

        internal fun toJson(e: LogEntry): String {
            val o = JSONObject().put("v", VERSION).put("at", e.at).put("kind", e.kind.name)
            if (e.ring != null) o.put("ring", e.ring)
            for ((k, v) in e.detail) if (k !in OWN_KEYS) o.put(k, v)
            return o.toString()
        }

        /** The line's entry, or null if it isn't one: not JSON, or a kind this version doesn't know. */
        internal fun parse(line: String): LogEntry? {
            if (line.isBlank()) return null
            return try {
                val o = JSONObject(line)
                val kind = LogKind.entries.firstOrNull { it.name == o.getString("kind") } ?: return null
                val detail = o.keys().asSequence().filter { it !in OWN_KEYS }.associateWith { k ->
                    when (val v = o.get(k)) {
                        is Int -> v.toLong()
                        is Float -> v.toDouble()
                        else -> v
                    }
                }
                LogEntry(o.getLong("at"), kind, o.optString("ring").takeIf { o.has("ring") }, detail)
            } catch (_: Exception) {
                null
            }
        }
    }
}
