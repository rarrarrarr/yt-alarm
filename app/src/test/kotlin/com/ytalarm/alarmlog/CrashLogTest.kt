package com.ytalarm.alarmlog

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.android.testing.UninstallModules
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import com.ytalarm.hiltFor

/** Crashes and process deaths into the alarm log, with Android's exit records faked. */
@HiltAndroidTest
@UninstallModules(ProcessExitsModule::class)
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
class CrashLogTest {
    @get:Rule val hilt = hiltFor(this)

    private class FakeExits : ProcessExits {
        val exits = mutableListOf<ProcessExit>()
        override fun history() = exits.toList()
    }

    @BindValue @JvmField val fake: ProcessExits = FakeExits()
    private val exits get() = fake as FakeExits
    @Inject lateinit var crashLog: CrashLog
    @Inject lateinit var log: AlarmLog

    private val handlerBefore = Thread.getDefaultUncaughtExceptionHandler()

    @After fun putBackHandler() = Thread.setDefaultUncaughtExceptionHandler(handlerBefore)

    private fun lines(kind: LogKind) = runBlocking { log.recent() }.filter { it.kind == kind }

    private fun exit(at: Long, reason: String, importance: Int = 400, pid: Int = 7, trace: String? = null) =
        ProcessExit(pid, at, reason, importance, "Android's words", trace)

    private fun logExits() = runBlocking { crashLog.logExits() }

    @Test fun crashIsLoggedThenHandedOn() {
        var handedOn: Throwable? = null
        Thread.setDefaultUncaughtExceptionHandler { _, e -> handedOn = e }
        crashLog.install()
        val e = IllegalStateException("boom", RuntimeException("root"))
        Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread.currentThread(), e)
        assertSame(e, handedOn)
        val d = lines(LogKind.CRASH).single().detail
        assertEquals("java.lang.IllegalStateException", d["exception"])
        assertEquals("boom", d["message"])
        assertEquals("java.lang.RuntimeException: root", d["cause"])
        assertTrue(d["where"].toString(), d["where"].toString().startsWith("com.ytalarm.alarmlog.CrashLogTest"))
        assertEquals(android.os.Process.myPid().toLong(), d["pid"])
    }

    // The first look only notes where Android's records stand: no backlog of old deaths.
    @Test fun firstLookLogsNothingThenNewExitsAreLogged() {
        exits.exits += exit(1_000, "crash")
        logExits()
        assertEquals(emptyList<LogEntry>(), lines(LogKind.EXIT))
        exits.exits += exit(2_000, "anr", trace = "at com.ytalarm.X.y(X.kt:1)")
        logExits()
        val d = lines(LogKind.EXIT).single().detail
        assertEquals("anr", d["reason"])
        assertEquals(2_000L, d["exitAt"])
        assertEquals("at com.ytalarm.X.y(X.kt:1)", d["trace"])
        logExits()
        assertEquals("each exit once", 1, lines(LogKind.EXIT).size)
    }

    @Test fun lowMemoryOnlyWhileRinging() {
        logExits()
        runBlocking { log.add(LogKind.RANG, "r1", "video" to "aaaaaaaaaaa") }
        val rang = lines(LogKind.RANG).single().at
        exits.exits += exit(rang - 1, "low memory", importance = 400)
        exits.exits += exit(rang + 1, "low memory", importance = 125)
        logExits()
        val line = lines(LogKind.EXIT).single()
        assertEquals("r1", line.ring)
        assertEquals("foreground service", line.detail["importance"])
    }

    // Two deaths read at the same start: only the first was mid-ring.
    @Test fun onlyTheDeathThatCutTheRingCarriesIt() {
        logExits()
        runBlocking { log.add(LogKind.RANG, "r1", "video" to "aaaaaaaaaaa") }
        val rang = lines(LogKind.RANG).single().at
        exits.exits += exit(rang + 1, "user requested", importance = 125)
        exits.exits += exit(rang + 2, "user requested")
        logExits()
        assertEquals(listOf("r1", null), lines(LogKind.EXIT).map { it.ring })
    }

    // Android records a backup's kill only as a signal: the mark the backup left says what it was.
    @Test fun aBackupsKillIsNamed() {
        val c = ApplicationProvider.getApplicationContext<Context>()
        logExits()
        BackupMark.write(c, BackupMark(pid = 7, at = 1_000))
        exits.exits += exit(1_100, "signaled", importance = 100, pid = 7)
        exits.exits += exit(1_200, "signaled", importance = 100, pid = 8)
        logExits()
        assertEquals(listOf("backup", null), lines(LogKind.EXIT).map { it.detail["by"] })
    }

    // Backups with the app closed are most of them: they mustn't fill the log.
    @Test fun aBackupWithTheAppClosedLogsNothing() {
        logExits()
        BackupMark.write(ApplicationProvider.getApplicationContext(), BackupMark(pid = 7, at = 1_000))
        exits.exits += exit(1_100, "signaled", importance = 300, pid = 7)
        logExits()
        assertEquals(emptyList<LogEntry>(), lines(LogKind.EXIT))
    }

    @Test fun aDamagedBackupMarkIsIgnored() {
        val c = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("none yet", null, BackupMark.read(c))
        BackupMark.file(c).writeText("7")
        assertEquals(null, BackupMark.read(c))
    }

    @Test fun crashAlreadyLoggedIsNotLoggedAgain() {
        logExits()
        Thread.setDefaultUncaughtExceptionHandler { _, _ -> }
        crashLog.install()
        Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread.currentThread(), IllegalStateException())
        val crashAt = lines(LogKind.CRASH).single().at
        exits.exits += exit(crashAt, "crash", pid = android.os.Process.myPid())
        exits.exits += exit(crashAt + 1, "native crash", pid = 99)
        logExits()
        assertEquals(listOf("native crash"), lines(LogKind.EXIT).map { it.detail["reason"] })
    }
}
