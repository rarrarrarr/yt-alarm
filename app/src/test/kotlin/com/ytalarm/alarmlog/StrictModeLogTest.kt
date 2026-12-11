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

    /** A violation-like throwable whose stack starts in a library, then goes through [appFrame]. */
    private fun violation(appFrame: String) = IllegalStateException().apply {
        stackTrace = arrayOf(
            StackTraceElement("android.os.StrictMode\$AndroidBlockGuardPolicy", "onReadFromDisk", "StrictMode.java", 1),
            StackTraceElement("java.io.File", "exists", "File.java", 2),
            StackTraceElement("com.ytalarm.videos.VideoLibrary", appFrame, "VideoLibrary.kt", 3),
        )
    }

    @Test fun eachPlaceIsLoggedOnce() {
        strict.report(violation("read"))
        strict.report(violation("read"))
        strict.report(violation("write"))
        awaitAppWork()
        val w = warns()
        assertEquals(listOf("strict mode", "strict mode"), w.map { it.detail["what"] })
        assertEquals(
            listOf("com.ytalarm.videos.VideoLibrary.read(VideoLibrary.kt:3)", "com.ytalarm.videos.VideoLibrary.write(VideoLibrary.kt:3)"),
            w.map { it.detail["where"] }.sortedBy { it.toString() },
        )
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
