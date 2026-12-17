package com.ytalarm.alarmlog

import com.ytalarm.AppIo
import android.app.Application
import android.os.UserManager
import java.io.File
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import com.ytalarm.WallClock

/** The log's file, against Robolectric's storage, with a clock that stands still unless a test moves it. */
@RunWith(RobolectricTestRunner::class)
class AlarmLogTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private var now = 1_765_090_800_000
    private val log = AlarmLog(app, WallClock { now }, AppIo(Dispatchers.IO))

    private fun add(kind: LogKind, ring: String? = null, vararg detail: Pair<String, Any>) =
        runBlocking { log.add(kind, ring, *detail) }

    private fun recent() = runBlocking { log.recent() }

    @Test fun emptyAtFirst() {
        assertEquals(emptyList<LogEntry>(), recent())
        assertFalse(log.file.exists())
    }

    @Test fun linesInOrderWithTheClocksTimes() {
        add(LogKind.SET, "r1", "alarm" to "daily", "for" to now + 60_000)
        now += 60_000
        add(LogKind.FIRED, "r1", "alarm" to "daily", "lateMs" to 0)
        now += 5_000
        add(LogKind.BOOT, null, "broadcast" to "boot", "locked" to true)
        assertEquals(
            listOf(
                LogEntry(1_765_090_800_000, LogKind.SET, "r1", mapOf("alarm" to "daily", "for" to 1_765_090_860_000)),
                LogEntry(1_765_090_860_000, LogKind.FIRED, "r1", mapOf("alarm" to "daily", "lateMs" to 0L)),
                LogEntry(1_765_090_865_000, LogKind.BOOT, null, mapOf("broadcast" to "boot", "locked" to true)),
            ),
            recent(),
        )
    }

    @Test fun oneJsonObjectPerLineWithTheFormatsVersion() {
        add(LogKind.FIRED, "r1", "alarm" to "daily", "lateMs" to 0)
        assertEquals(
            listOf("""{"v":1,"at":1765090800000,"kind":"FIRED","ring":"r1","alarm":"daily","lateMs":0}"""),
            log.file.readLines(),
        )
    }

    /** A line cut off by the process ending, or one from a newer app, mustn't hide the rest. */
    @Test fun skipsLinesThatDontParse() {
        add(LogKind.SET, "r1")
        log.file.appendText("{\"v\":1,\"at\":17650\n")
        log.file.appendText("{\"v\":2,\"at\":1,\"kind\":\"SOMETHING_NEW\"}\n")
        log.file.appendText("\n")
        now += 1
        add(LogKind.FIRED, "r1")
        assertEquals(listOf(LogKind.SET, LogKind.FIRED), recent().map { it.kind })
    }

    /** A detail can't overwrite the line's own fields. */
    @Test fun detailKeepsOffTheOwnFields() {
        add(LogKind.RANG, "r1", "at" to 5, "kind" to "x", "ring" to "r2", "video" to "2N0ShfOOEq4")
        assertEquals(listOf(LogEntry(now, LogKind.RANG, "r1", mapOf("video" to "2N0ShfOOEq4"))), recent())
    }

    @Test fun trimsToTheNewest500PastThe600th() {
        repeat(AlarmLog.TRIM_AT) { add(LogKind.TONE, null, "n" to it) }
        assertEquals(AlarmLog.TRIM_AT, log.file.readLines().size)
        add(LogKind.TONE, null, "n" to AlarmLog.TRIM_AT)
        val kept = recent()
        assertEquals(AlarmLog.KEEP, kept.size)
        assertEquals((AlarmLog.TRIM_AT + 1 - AlarmLog.KEEP..AlarmLog.TRIM_AT).map { it.toLong() }, kept.map { it.detail["n"] })
        assertFalse(File(log.file.parentFile, "alarm-log.jsonl.tmp").exists())
    }

    /** The count of lines survives a new process: it's read from the file, not started at 0. */
    @Test fun trimCountsLinesAnEarlierProcessWrote() {
        repeat(AlarmLog.TRIM_AT) { add(LogKind.TONE, null, "n" to it) }
        val again = AlarmLog(app, WallClock { now }, AppIo(Dispatchers.IO))
        runBlocking { again.add(LogKind.TONE) }
        assertEquals(AlarmLog.KEEP, log.file.readLines().size)
    }

    /** The alarm rings before the first unlock after a reboot: the log must be in device-protected storage. */
    @Test fun inDeviceStorage() {
        add(LogKind.SET)
        assertEquals(File(app.createDeviceProtectedStorageContext().filesDir, "alarm-log.jsonl"), log.file)
        assertTrue(log.file.exists())
        assertFalse(File(app.filesDir, "alarm-log.jsonl").exists())
    }

    @Test fun writesBeforeTheFirstUnlock() {
        shadowOf(app.getSystemService(UserManager::class.java)).setUserUnlocked(false)
        add(LogKind.BOOT, null, "broadcast" to "locked boot")
        assertEquals(listOf(LogKind.BOOT), recent().map { it.kind })
    }

    // The copy adb reads: the same lines, in the app's folder in shared storage.
    @Test fun copyForAdbAfterEachWrite() {
        add(LogKind.SET, "r1")
        add(LogKind.FIRED, "r1")
        assertEquals(File(app.getExternalFilesDir(null), "alarm-log.jsonl"), log.copy)
        assertEquals(log.file.readLines(), log.copy!!.readLines())
        assertFalse(File(log.copy!!.parentFile, "alarm-log.jsonl.tmp").exists())
    }

    // Shared storage isn't there before the first unlock: the copy waits, then the next line brings it up to date.
    @Test fun copyCatchesUpAfterTheUnlock() {
        val um = shadowOf(app.getSystemService(UserManager::class.java))
        um.setUserUnlocked(false)
        add(LogKind.BOOT, null, "broadcast" to "locked boot")
        add(LogKind.FIRED, "r1")
        assertFalse(log.copy!!.exists())
        um.setUserUnlocked(true)
        add(LogKind.BOOT, null, "broadcast" to "boot")
        assertEquals(3, log.copy!!.readLines().size)
    }

    @Test fun copyFollowsTheTrim() {
        repeat(AlarmLog.TRIM_AT + 1) { add(LogKind.SET, "r$it") }
        assertEquals(AlarmLog.KEEP, log.copy!!.readLines().size)
    }

    // A copy that can't be written never costs the line.
    @Test fun aFailedCopyKeepsTheLine() {
        log.copy!!.mkdirs() // a folder where the copy should be
        add(LogKind.SET, "r1")
        assertEquals(listOf("r1"), recent().map { it.ring })
    }

    /** The log must never break the alarm: a write that fails is dropped, not thrown. */
    @Test fun aFailedWriteIsDropped() {
        log.file.mkdirs() // a folder where the file should be: appending fails
        add(LogKind.SET, "r1")
        assertEquals(emptyList<LogEntry>(), recent())
    }

    @Test fun changesSendsAfterAWrite() = runBlocking {
        val sent = async(Dispatchers.Unconfined) { log.changes.first() }
        yield()
        log.add(LogKind.SET)
        sent.await()
        assertEquals(1, log.recent().size)
    }

    /**
     * Lines are written in the order they were added, even when the writes overlap: AlarmService adds "Tone on"
     * and "Tone off" from separate coroutines, and a thread pool may run the later one first. This dispatcher
     * does that every time: it runs what it was given newest first.
     */
    @Test fun overlappingWritesKeepTheirOrder() {
        val queued = ArrayDeque<Runnable>()
        val newestFirst = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) = synchronized(queued) { queued.addFirst(block) }
        }
        val log = AlarmLog(app, WallClock { now }, AppIo(newestFirst))
        runBlocking {
            val first = launch(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) { log.add(LogKind.SET, "first") }
            val second = launch(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) { log.add(LogKind.SET, "second") }
            while (!(first.isCompleted && second.isCompleted)) {
                synchronized(queued) { queued.removeFirstOrNull() }?.run() ?: yield()
            }
        }
        assertEquals(listOf("first", "second"), log.file.readLines().mapNotNull(AlarmLog::parse).map { it.ring })
    }

    @Test fun parseIgnoresJunk() {
        assertNull(AlarmLog.parse("not json"))
        assertNull(AlarmLog.parse("{\"v\":1,\"kind\":\"SET\"}")) // no time
    }
}
