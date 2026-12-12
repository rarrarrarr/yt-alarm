package com.ytalarm

import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.ytalarm.alarmlog.StrictModeLog
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * Fails a test that passed if, while it ran (setup and cleanup included), StrictMode reported a violation with the
 * app's own code on its stack (StrictModeLog.Report.ours): disk or network work on the main thread, or a leak
 * StrictMode sees. The message names where and who called it. A violation with none of the app's code is the
 * phone's own, passed back through a system call (OxygenOS reads a file when the app's process makes its first view): it's only
 * written to logcat, under this class's name, and kept in [notOurs]. StrictModeDeviceTest checks both.
 *
 * Something unavoidable that turns up later goes in [ALLOWED], with why. Leaks are reported when the garbage
 * collector finds them, so one can surface in the test after the one that caused it.
 */
class FailOnStrictMode : TestRule {
    /** The phone's own violations during the last test, for StrictModeDeviceTest. */
    var notOurs: List<StrictModeLog.Report> = emptyList()
        private set

    override fun apply(base: Statement, description: Description) = object : Statement() {
        override fun evaluate() {
            reports() // the earlier tests'
            base.evaluate() // a failing test throws here, and its own failure is the one to see
            val reports = reports()
            notOurs = reports.filterNot { it.ours }
            notOurs.forEach { Log.i(TAG, "${description.methodName ?: description.displayName}: not the app's: $it") }
            val ours = reports.filter { it.ours && ALLOWED.none { allowed -> allowed(it) } }.distinct()
            if (ours.isNotEmpty()) {
                throw AssertionError(
                    "StrictMode: ${ours.size} violation(s) in the app's code:\n" + ours.joinToString("\n") { "  $it" },
                )
            }
        }
    }

    /**
     * The reports so far. Android hands a main-thread violation over only once the main thread has run a message it
     * posts after it (to time it): running one more there first lets those through.
     */
    private fun reports(): List<StrictModeLog.Report> {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {}
        return strictModeLog.drain()
    }

    companion object {
        private const val TAG = "FailOnStrictMode"

        /** Violations of the app's own that can't be helped, each with why. None so far. */
        private val ALLOWED: List<(StrictModeLog.Report) -> Boolean> = emptyList()
    }
}
