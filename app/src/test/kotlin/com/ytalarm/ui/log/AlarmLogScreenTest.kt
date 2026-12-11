package com.ytalarm.ui.log

import com.ytalarm.settings.SettingsIo
import android.app.Application
import android.content.ClipboardManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import com.ytalarm.WallClock
import com.ytalarm.alarmlog.AlarmLog
import com.ytalarm.alarmlog.IssueReport
import com.ytalarm.alarmlog.LogKind
import com.ytalarm.ui.YtAlarmTheme

/** The "Recent alarms" screen, in Robolectric, over a real log file. */
@RunWith(RobolectricTestRunner::class)
class AlarmLogScreenTest {
    @get:Rule val compose = createComposeRule()
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val zone = ZoneId.of("America/Chicago")
    private var now = LocalDateTime.of(2026, 12, 8, 6, 45).atZone(zone).toInstant().toEpochMilli()

    // Unconfined: the log's reads and writes run inline, so Compose's idling has nothing to miss.
    private val log = AlarmLog(app, WallClock { now }, SettingsIo(Dispatchers.Unconfined))

    private fun add(kind: LogKind, vararg detail: Pair<String, Any>) = runBlocking { log.add(kind, "0123456789", *detail) }

    /** The links Report an issue opened. */
    private val opened = mutableListOf<String>()

    private fun show() {
        val vm = AlarmLogViewModel(log)
        compose.setContent { YtAlarmTheme { AlarmLogScreen(onBack = {}, vm = vm, zone = zone, openUrl = { opened += it }) } }
    }

    private fun addFor(ring: String, kind: LogKind, vararg detail: Pair<String, Any>) = runBlocking { log.add(kind, ring, *detail) }

    @Test fun reportOpensTheNewIssuePage() {
        add(LogKind.FIRED, "alarm" to "daily")
        show()
        compose.onNodeWithText("Report an issue").performClick()
        val url = opened.single()
        assertTrue(url, url.startsWith(IssueReport.NEW_ISSUE + "?title=Alarm%20problem&body="))
        assertTrue(url, url.contains("Alarm%20went%20off"))
    }

    /** Tapping a line chooses its alarm: the report takes only that alarm's lines. Tapping again lets go. */
    @Test fun tappingALineReportsThatAlarm() {
        addFor("aaaaaaaa-1", LogKind.FIRED, "alarm" to "daily")
        now += 60_000
        addFor("bbbbbbbb-2", LogKind.FIRED, "alarm" to "snooze")
        show()
        compose.onNodeWithText("Alarm went off").performClick()
        compose.onNodeWithText("Report this alarm").performClick()
        val url = opened.single()
        assertTrue(url, url.contains("title=Alarm%20problem%3A%20ring%20aaaaaaaa"))
        assertFalse(url, url.contains("Snooze%20went%20off"))
        compose.onNodeWithText("Alarm went off").performClick()
        compose.onNodeWithText("Report an issue").assertIsDisplayed()
    }

    @Test fun emptySaysSo() {
        show()
        compose.onNodeWithText("Nothing yet", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Copy").assertDoesNotExist()
    }

    @Test fun showsTheLinesUnderTheirDay() {
        add(LogKind.FIRED, "alarm" to "daily")
        now += 17_000
        add(LogKind.STOPPED, "how" to "stop", "rangMs" to 17_000L)
        show()
        compose.onNodeWithText("Tue 8 Dec 2026").assertIsDisplayed()
        compose.onNodeWithText("Alarm went off").assertIsDisplayed()
        compose.onNodeWithText("Stopped with STOP after 17 s").assertIsDisplayed()
        compose.onNodeWithText("06:45:17").assertIsDisplayed()
    }

    /** A line added while the screen is open shows at once (AlarmLog.changes). */
    @Test fun newLinesShowAtOnce() {
        show()
        add(LogKind.BOOT, "broadcast" to "boot")
        compose.onNodeWithText("Phone restarted").assertIsDisplayed()
    }

    @Test fun copyPutsTheLogOnTheClipboard() {
        add(LogKind.RANG, "video" to "2N0ShfOOEq4", "source" to "saved")
        show()
        compose.onNodeWithText("Copy").performClick()
        compose.onNodeWithText("Copied").assertIsDisplayed()
        val clip = app.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString()
        assertTrue(clip, clip.contains("06:45:00  Rang: saved video 2N0ShfOOEq4  [01234567]"))
        assertTrue(clip, clip.startsWith("YT Alarm "))
    }
}
