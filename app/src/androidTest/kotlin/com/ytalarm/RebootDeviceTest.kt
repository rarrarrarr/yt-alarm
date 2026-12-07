package com.ytalarm

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalTime
import java.time.ZoneId

/**
 * After a reboot Android has forgotten every alarm; BootReceiver must set the daily one again.
 * A test can't reboot the device it runs on, so this is two halves with a reboot in between,
 * run by scripts/reboot-test.sh:
 *
 *     scripts/reboot-test.sh
 *
 * In a normal test run (no "reboot" argument) both halves are skipped. The daily alarm is set to
 * 6:30 for the test, or with the "ringInMinutes" argument to a few minutes ahead so the script can
 * watch it ring; your own setting is saved first and put back in the second half.
 */
@RunWith(AndroidJUnit4::class)
class RebootDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val phase = InstrumentationRegistry.getArguments().getString("reboot")
    private val saved = context.getSharedPreferences("device-test", Context.MODE_PRIVATE)

    private fun shell(command: String): String =
        androidx.test.uiautomator.UiDevice.getInstance(instrumentation).executeShellCommand(command)

    /** When Android will fire this app's alarms (epoch millis), from `dumpsys alarm`. */
    private fun scheduledAlarms(): Set<Long> =
        Regex("""origWhen (\d+) whenElapsed -?\d+ ${Regex.escape(context.packageName)}\}""")
            .findAll(shell("dumpsys alarm")).map { it.groupValues[1].toLong() }.toSet()

    private fun expected() = Rules.nextRing(
        saved.getInt("testHour", HOUR), saved.getInt("testMinute", MINUTE),
        System.currentTimeMillis(), ZoneId.systemDefault(),
    )

    @Test fun beforeReboot() {
        assumeTrue("run by scripts/reboot-test.sh", phase == "before")
        saved.edit()
            .putBoolean("enabled", settingsNow(context).enabled)
            .putInt("hour", settingsNow(context).hour)
            .putInt("minute", settingsNow(context).minute)
            .commit()
        // A few minutes ahead (rounded up to a whole minute), or 6:30.
        val ahead = InstrumentationRegistry.getArguments().getString("ringInMinutes")?.toLong()
        val at = if (ahead == null) {
            LocalTime.of(HOUR, MINUTE)
        } else {
            LocalTime.now().plusMinutes(ahead + 1).withSecond(0).withNano(0)
        }
        saved.edit().putInt("testHour", at.hour).putInt("testMinute", at.minute).commit()
        runBlocking { AlarmScheduler.enable(context, at.hour, at.minute) }
        assertTrue("alarm not set before the reboot", expected() in scheduledAlarms())
        // For the script: what should play when it rings before the first unlock. am instrument prints
        // this as "INSTRUMENTATION_STATUS: expect=video".
        instrumentation.sendStatus(0, android.os.Bundle().apply {
            putString("expect", if (runBlocking { AlarmScheduler.savedVideoWillPlay(context) }) "video" else "tone")
        })
    }

    @Test fun afterReboot() {
        assumeTrue("run by scripts/reboot-test.sh", phase == "after")
        try {
            // BOOT_COMPLETED can arrive a little after boot finishes.
            val end = System.currentTimeMillis() + 60_000
            while (expected() !in scheduledAlarms() && System.currentTimeMillis() < end) Thread.sleep(1000)
            assertTrue(
                "daily alarm not set again after the reboot (scheduled: ${scheduledAlarms()}, expected ${expected()})",
                expected() in scheduledAlarms(),
            )
        } finally {
            if (saved.contains("enabled")) {
                val hour = saved.getInt("hour", 7)
                val minute = saved.getInt("minute", 0)
                if (saved.getBoolean("enabled", false)) {
                    runBlocking { AlarmScheduler.enable(context, hour, minute) }
                } else {
                    // Put back the time too: enable() saved 6:30 over it.
                    runBlocking { AlarmScheduler.enable(context, hour, minute) }
                    runBlocking { AlarmScheduler.disable(context) }
                }
                saved.edit().clear().commit()
            }
        }
    }

    private companion object {
        const val HOUR = 6
        const val MINUTE = 30
    }
}
