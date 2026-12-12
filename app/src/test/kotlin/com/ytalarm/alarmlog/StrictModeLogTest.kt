package com.ytalarm.alarmlog

import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import com.ytalarm.awaitAppWork
import com.ytalarm.hiltFor

/** StrictMode's reports into the alarm log (StrictModeLog), with made-up violations: Android hides Violation's. */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
class StrictModeLogTest {
    @get:Rule val hilt = hiltFor(this)
    @Inject lateinit var strict: StrictModeLog
    @Inject lateinit var log: AlarmLog

    private fun warns() = runBlocking { log.recent() }.filter { it.kind == LogKind.WARN }

    /**
     * A violation-like throwable whose stack starts in a library, then goes through VideoLibrary.[appFrame], called
     * from [caller] through an `access$` bridge, which isn't named.
     */
    private fun violation(appFrame: String, caller: String = "ready") = IllegalStateException().apply {
        stackTrace = arrayOf(
            StackTraceElement("android.os.StrictMode\$AndroidBlockGuardPolicy", "onReadFromDisk", "StrictMode.java", 1),
            StackTraceElement("java.io.File", "exists", "File.java", 2),
            StackTraceElement("com.ytalarm.videos.VideoLibrary", appFrame, "VideoLibrary.kt", 3),
            StackTraceElement("com.ytalarm.alarm.AlarmService", caller, "AlarmService.kt", 4),
            StackTraceElement("com.ytalarm.alarm.AlarmService", "access\$$caller", "AlarmService.kt", 5),
            StackTraceElement("android.os.Handler", "dispatchMessage", "Handler.java", 6),
        )
    }

    @Test fun eachPlaceAndCallerIsLoggedOnce() {
        strict.report(violation("read"))
        strict.report(violation("read"))
        strict.report(violation("write"))
        strict.report(violation("read", caller = "begin"))
        awaitAppWork()
        val w = warns().map { "${it.detail["where"]} from ${it.detail["via"]}" }.sorted()
        assertEquals(
            listOf(
                "com.ytalarm.videos.VideoLibrary.read(VideoLibrary.kt:3) from com.ytalarm.alarm.AlarmService.begin(AlarmService.kt:4)",
                "com.ytalarm.videos.VideoLibrary.read(VideoLibrary.kt:3) from com.ytalarm.alarm.AlarmService.ready(AlarmService.kt:4)",
                "com.ytalarm.videos.VideoLibrary.write(VideoLibrary.kt:3) from com.ytalarm.alarm.AlarmService.ready(AlarmService.kt:4)",
            ),
            w,
        )
    }

    /** Every report is kept for the device tests, also those logged once already; drain empties it. */
    @Test fun drainGivesEveryReportOnce() {
        strict.report(violation("read"))
        strict.report(violation("read"))
        val phones = IllegalStateException().apply {
            stackTrace = arrayOf(
                StackTraceElement("com.android.server.hans.binderproxy.OplusBinderProxyManager", "isAlivePid", "OplusBinderProxyManager.java", 282),
                StackTraceElement("android.os.Binder", "execTransact", "Binder.java", 1268),
            )
        }
        strict.report(phones)
        val kept = strict.drain()
        assertEquals(listOf(true, true, false), kept.map { it.ours })
        assertEquals("com.ytalarm.videos.VideoLibrary.read(VideoLibrary.kt:3)", kept.first().where)
        assertEquals(emptyList<StrictModeLog.Report>(), strict.drain())
        awaitAppWork()
    }

    @Test fun libraryOnlyStackNamesTheLibrary() {
        val v = IllegalStateException().apply {
            stackTrace = arrayOf(
                StackTraceElement("android.os.StrictMode\$AndroidBlockGuardPolicy", "onReadFromDisk", "StrictMode.java", 1),
                StackTraceElement("java.io.File", "exists", "File.java", 2),
                StackTraceElement("org.chromium.WebViewChromium", "init", "WebViewChromium.java", 3),
            )
        }
        val where = AlarmLog.where(v)
        assertTrue(where, where!!.startsWith("org.chromium.WebViewChromium.init"))
    }
}
