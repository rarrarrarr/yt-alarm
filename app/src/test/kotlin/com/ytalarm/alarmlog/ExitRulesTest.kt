package com.ytalarm.alarmlog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExitRulesTest {
    @Test fun crashesFreezesAndStopsAlwaysCount() {
        for (r in listOf("crash", "native crash", "anr", "initialization failure", "user requested", "permission change", "excessive resource usage")) {
            assertTrue(r, ExitRules.worthLogging(r, busy = false))
        }
    }

    // Android ends idle background processes for memory all the time: news only while ringing or in front.
    @Test fun lowMemoryOnlyWhileBusy() {
        assertFalse(ExitRules.worthLogging("low memory", busy = false))
        assertTrue(ExitRules.worthLogging("low memory", busy = true))
    }

    @Test fun ownExitsAndUpdatesNever() {
        for (r in listOf("exit self", "package updated", "package state change", "reason 99")) {
            assertFalse(r, ExitRules.worthLogging(r, busy = true))
        }
    }

    @Test fun importance() {
        assertEquals("foreground", ExitRules.importanceName(100))
        assertEquals("foreground service", ExitRules.importanceName(125))
        assertEquals("cached", ExitRules.importanceName(400))
        assertTrue(ExitRules.busy(125))
        assertFalse(ExitRules.busy(200))
    }

    @Test fun endedByBackup() {
        val backup = BackupMark(pid = 7, at = 1_000)
        assertTrue(ExitRules.endedByBackup("signaled", 7, 1_100, backup))
        assertFalse("no backup yet", ExitRules.endedByBackup("signaled", 7, 1_100, null))
        assertFalse("another process", ExitRules.endedByBackup("signaled", 8, 1_100, backup))
        assertFalse("before the backup", ExitRules.endedByBackup("signaled", 7, 900, backup))
        assertFalse("long after it", ExitRules.endedByBackup("signaled", 7, 1_000 + 3_600_000, backup))
        assertFalse("a crash is a crash", ExitRules.endedByBackup("crash", 7, 1_100, backup))
    }

    // A death mid-ring belongs to the ring under way: begun (RANG) and not yet stopped.
    @Test fun ringingAt() {
        val log = listOf(
            LogEntry(100, LogKind.RANG, "r1"),
            LogEntry(200, LogKind.STOPPED, "r1"),
            LogEntry(300, LogKind.RANG, "r2"),
        )
        assertNull("before any ring", ExitRules.ringingAt(log, 50))
        assertEquals("r1", ExitRules.ringingAt(log, 150))
        assertNull("after r1 stopped", ExitRules.ringingAt(log, 250))
        assertEquals("r2", ExitRules.ringingAt(log, 400))
    }

    // A ring cut off by a death has no STOPPED line: its EXIT line ends it, so a later death isn't tied to it.
    @Test fun ringEndedByADeathIsOver() {
        val log = listOf(
            LogEntry(100, LogKind.RANG, "r1"),
            LogEntry(900, LogKind.EXIT, "r1", mapOf("exitAt" to 150L)),
        )
        assertEquals("r1", ExitRules.ringingAt(log, 150))
        assertNull(ExitRules.ringingAt(log, 200))
    }

    @Test fun anrMainThreadTop() {
        val trace = """
            ----- pid 123 at 2026-12-09 -----
            "Signal Catcher" daemon prio=10 tid=2 Runnable
              at not.this.One(One.java:1)

            "main" prio=5 tid=1 Sleeping
              | group="main" sCount=1
              at java.lang.Thread.sleep(Native method)
              at com.ytalarm.ui.main.MainActivity.onResume(MainActivity.kt:42)
              at android.app.Activity.performResume(Activity.java:1)

            "other" prio=5 tid=3
              at not.this.Two(Two.java:2)
        """.trimIndent()
        assertEquals(
            "at java.lang.Thread.sleep(Native method)\nat com.ytalarm.ui.main.MainActivity.onResume(MainActivity.kt:42)\n" +
                "at android.app.Activity.performResume(Activity.java:1)",
            ExitRules.mainThreadTop(trace.lineSequence()),
        )
        assertEquals(1, ExitRules.mainThreadTop(trace.lineSequence(), frames = 1)!!.lines().size)
        assertNull(ExitRules.mainThreadTop(sequenceOf("no threads here")))
    }
}
