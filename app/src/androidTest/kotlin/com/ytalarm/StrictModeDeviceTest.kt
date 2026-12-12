package com.ytalarm

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import java.io.File
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.model.Statement

/**
 * The StrictMode check every device test runs (FailOnStrictMode), run on purpose here: the app's own disk read on
 * the main thread fails it, and the phone's own reports don't.
 */
@RunWith(AndroidJUnit4::class)
class StrictModeDeviceTest : DeviceTest() {
    /** Runs [block] as a test under its own FailOnStrictMode; the one DeviceTest wraps this test in then sees nothing. */
    private fun checked(rule: FailOnStrictMode = FailOnStrictMode(), block: () -> Unit) =
        rule.apply(object : Statement() { override fun evaluate() = block() }, Description.EMPTY).evaluate()

    @Test fun appsOwnMainThreadDiskReadFails() {
        val e = assertThrows(AssertionError::class.java) {
            checked { onMain { File(context.filesDir, "strict-mode-check").exists() } }
        }
        // Names the call: this test's own code.
        assertTrue(e.message, e.message!!.contains("StrictModeDeviceTest"))
    }

    /**
     * Opening the app passes. On OxygenOS the app's first view connects it to the accessibility service, which reads a
     * file there, reported back to the app without its code: once per process. Run first (this class alone), this
     * test sees that report let through; after other tests in the same process there's none left to see, and it's
     * skipped rather than passed, as it proves nothing then.
     */
    @Test fun phonesOwnViolationsDontFail() {
        val rule = FailOnStrictMode()
        checked(rule) {
            openApp()
            assertTrue("main screen", device.wait(Until.hasObject(By.text("Test in 10 s")), 10_000))
        }
        assumeTrue("not OxygenOS: no report of the phone's own to see", Build.MANUFACTURER.equals("OnePlus", ignoreCase = true))
        assumeTrue("the app's first view came in an earlier test: run this class alone", rule.notOurs.isNotEmpty())
    }
}
