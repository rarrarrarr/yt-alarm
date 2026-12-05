package com.ytalarm

import android.app.AlarmManager
import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.ZoneId
import java.util.regex.Pattern

/**
 * The alarm on a real device or emulator: a real alarm fires through AlarmManager, the ring screen
 * loads the YouTube video over the network, and the tests press Home, open the notification shade,
 * and change Do Not Disturb and the time zone with shell commands.
 *
 *     ./gradlew connectedDebugAndroidTest
 *
 * Needs internet. Uses only the test alarm, never the daily one, except timeZoneChangeMovesDailyAlarm,
 * which puts your daily alarm back afterwards. Do Not Disturb and the time zone are put back in
 * [restore] even when a test fails. It does grant the app "Display over other apps" and notifications.
 */
@RunWith(AndroidJUnit4::class)
class RingingDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val audio = context.getSystemService(AudioManager::class.java)
    private val pkg = context.packageName

    private var originalZone: String? = null
    private var alarmVolume = 0

    @Before fun setUp() {
        shell("pm grant $pkg android.permission.POST_NOTIFICATIONS")
        // Lets the ring screen open while the phone is in use, as the app asks you to allow.
        shell("appops set $pkg SYSTEM_ALERT_WINDOW allow")
        shell("appops set $pkg USE_FULL_SCREEN_INTENT allow")
        device.wakeUp()
        shell("wm dismiss-keyguard")
        alarmVolume = audio.getStreamVolume(AudioManager.STREAM_ALARM)
        stopAlarm()
        device.pressHome()
    }

    @After fun restore() {
        stopAlarm()
        shell("cmd notification set_dnd off")
        originalZone?.let { shell("cmd alarm set-timezone $it") }
        audio.setStreamVolume(AudioManager.STREAM_ALARM, alarmVolume, 0)
        device.pressHome()
    }

    // --- helpers ---

    private fun shell(command: String): String = device.executeShellCommand(command)

    /** Reads the app's state on its main thread, where AlarmService keeps it. */
    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private val ringing get() = onMain { AlarmService.instance != null }
    private val tonePlaying get() = onMain { AlarmService.instance?.tonePlaying == true }

    private fun stopAlarm() = onMain { AlarmService.stop(context) }

    private fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < end) {
            if (condition()) return
            Thread.sleep(250)
        }
        fail("timed out after ${timeoutMs / 1000} s waiting for: $what")
    }

    /** Whether the video's position moves over the next 2.5 s: really playing, not just loaded or paused. */
    private fun videoAdvances(): Boolean {
        val before = onMain { AlarmService.videoTime }
        Thread.sleep(2500)
        return onMain { AlarmService.videoTime } > before + 1
    }

    /** Fires the test alarm in 2 s and waits for the ring screen. */
    private fun ring() {
        AlarmScheduler.testIn(context, 2)
        assertTrue("ring screen didn't appear", device.wait(Until.hasObject(By.text("STOP")), 20_000))
        waitUntil("alarm service running", 5_000) { ringing }
    }

    /** Opens the app the way its icon does. */
    private fun openApp() {
        shell("am start -n $pkg/.MainActivity")
    }

    // --- tests ---

    @Test fun alarmOpensRingScreenAndVideoPlays() {
        ring()
        waitUntil("video playing", 45_000) { videoAdvances() }
        assertTrue("tone still on while the video plays", !tonePlaying)
    }

    // Seen on the emulator before the fix: back from Home the video stayed paused.
    @Test fun homeRingsToneAndComingBackResumesVideo() {
        ring()
        waitUntil("video playing", 45_000) { videoAdvances() }
        device.pressHome()
        waitUntil("tone after Home", 5_000) { tonePlaying }
        openApp()
        assertTrue("ring screen didn't come back", device.wait(Until.hasObject(By.text("STOP")), 10_000))
        waitUntil("video playing again", 30_000) { videoAdvances() }
        waitUntil("tone off once the video plays", 5_000) { !tonePlaying }
    }

    @Test fun stopButtonEndsAlarmAndRestoresVolume() {
        audio.setStreamVolume(AudioManager.STREAM_ALARM, 1, 0)
        ring()
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_ALARM)
        val raised = audio.getStreamVolume(AudioManager.STREAM_ALARM)
        assertTrue("alarm volume $raised of $max while ringing", raised * 5 >= max * 4)
        device.findObject(By.text("STOP")).click()
        waitUntil("alarm stopped", 5_000) { !ringing }
        assertTrue("ring screen still showing", device.wait(Until.gone(By.text("STOP")), 5_000))
        assertEquals(1, audio.getStreamVolume(AudioManager.STREAM_ALARM))
    }

    @Test fun notificationStopActionEndsAlarm() {
        ring()
        device.pressHome()
        device.openNotification()
        val stop = device.wait(Until.findObject(By.text(Pattern.compile("stop", Pattern.CASE_INSENSITIVE))), 5_000)
            ?: error("no Stop action in the notification shade")
        stop.click()
        waitUntil("alarm stopped", 5_000) { !ringing }
        assertTrue(!tonePlaying)
    }

    @Test fun doNotDisturbSilencingMediaRingsTone() {
        ring()
        waitUntil("video playing", 45_000) { videoAdvances() }
        shell("cmd notification set_dnd on") // total silence: media is blocked
        waitUntil("tone with Do Not Disturb on", 5_000) { tonePlaying }
    }

    @Test fun timeZoneChangeMovesDailyAlarm() {
        val enabled = AlarmScheduler.isEnabled(context)
        val hour = AlarmScheduler.hour(context)
        val minute = AlarmScheduler.minute(context)
        originalZone = shell("getprop persist.sys.timezone").trim()
        try {
            AlarmScheduler.enable(context, 7, 0)
            val alarms = context.getSystemService(AlarmManager::class.java)
            // The next alarm is the phone's, across all apps: another app's earlier alarm hides ours.
            assumeTrue(
                "another app's alarm comes first",
                alarms.nextAlarmClock?.showIntent?.creatorPackage == pkg,
            )
            val zone = if (originalZone == "Asia/Tokyo") "America/New_York" else "Asia/Tokyo"
            shell("cmd alarm set-timezone $zone")
            // BootReceiver gets TIMEZONE_CHANGED and sets the alarm for 7:00 in the new zone.
            waitUntil("alarm moved to 7:00 in $zone", 10_000) {
                alarms.nextAlarmClock?.triggerTime ==
                    Rules.nextRing(7, 0, System.currentTimeMillis(), ZoneId.of(zone))
            }
        } finally {
            if (enabled) AlarmScheduler.enable(context, hour, minute) else AlarmScheduler.disable(context)
        }
    }
}
