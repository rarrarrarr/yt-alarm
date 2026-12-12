package com.ytalarm

import android.app.AlarmManager
import android.content.Intent
import android.media.AudioManager
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.ZoneId
import java.util.regex.Pattern
import com.ytalarm.alarm.AlarmRules
import com.ytalarm.settings.AlarmSettings
import com.ytalarm.ui.main.MainActivity
import com.ytalarm.ui.ring.RingActivity

/**
 * The alarm on a real device or emulator: a real alarm fires through AlarmManager, the ring screen
 * loads the YouTube video over the network, and the tests press Home, open the notification shade,
 * and change Do Not Disturb and the time zone with shell commands.
 *
 *     ./gradlew connectedDebugAndroidTest
 *
 * Needs internet. Uses only the test alarm, never the daily one, except timeZoneChangeMovesDailyAlarm,
 * which puts your daily alarm back afterwards. Do Not Disturb and the time zone are put back even
 * when a test fails. It does grant the app "Display over other apps" and notifications (DeviceTest).
 */
@RunWith(AndroidJUnit4::class)
class RingingDeviceTest : DeviceTest() {
    private var originalZone: String? = null

    @After fun restoreZone() {
        originalZone?.let { shell("cmd alarm set-timezone $it") }
    }

    /** Whether Recent apps lists a task whose first screen is [screen]. */
    private fun cardInRecents(screen: Class<*>): Boolean =
        shell("dumpsys activity recents").lines().any { "realActivity={$pkg/${screen.name}}" in it }

    private fun ringCardInRecents() = cardInRecents(RingActivity::class.java)

    /** Runs [script] in the ring screen's streaming page and returns its result, as JSON. */
    private fun js(script: String): String {
        val done = CountDownLatch(1)
        var result = ""
        onMain {
            val screen = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                .single { it is RingActivity }
            fun find(v: View): WebView? = v as? WebView ?: (v as? ViewGroup)?.let { g ->
                (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) }
            }
            find(screen.window.decorView)!!.evaluateJavascript(script) { result = it; done.countDown() }
        }
        assertTrue("the page didn't answer", done.await(10, TimeUnit.SECONDS))
        return result
    }

    private val videoTime get() = onMain { alarmRing.videoTime }

    // --- tests ---

    @Test fun alarmOpensRingScreenAndVideoPlays() {
        ring()
        waitUntil("video playing", 45_000) { videoAdvances() }
        assertTrue("tone still on while the video plays", !tonePlaying)
    }

    // A link with t=30s: it plays from 0:30, and at its end goes back to 0:30, not 0:00.
    @Test fun streamedVideoStartsAtItsStartAndLoopsBackThere() {
        val start = 30
        runBlocking { library.setStart(AlarmSettings.DEFAULT_VIDEO, start) }
        try {
            ring()
            waitUntil("video playing", 45_000) { videoAdvances() }
            assertTrue("playing at ${videoTime} s, before its start", videoTime >= start)
            val length = js("player.getDuration()").toDouble()
            assertTrue("the video is only $length s long", length > start + 20)
            // Near its end, then wait for it to come round.
            js("player.seekTo(${length - 4}, true)")
            waitUntil("near the end", 10_000) { videoTime > length - 6 }
            waitUntil("back at its start", 30_000) { videoTime in start.toDouble()..start + 10.0 }
            assertTrue("tone on while the video plays", !tonePlaying)
        } finally {
            runBlocking { library.setStart(AlarmSettings.DEFAULT_VIDEO, null) }
        }
    }

    // Seen on the emulator before the fix: back from Home the video stayed paused.
    @Test fun homeRingsToneAndComingBackResumesVideo() {
        ring()
        waitUntil("video playing", 45_000) { videoAdvances() }
        device.pressHome()
        // The tone starts in RingActivity.onStop, which Android calls once the launcher reports it's idle, or after
        // a ~10 s timeout: 0.6-1 s on the OnePlus, but on a busy emulator it took over 5 s (one run in three failed
        // at 5 s). Nothing is silent meanwhile: the video plays on until onStop pauses it. Hence 12 s.
        waitUntil("tone after Home", 12_000) { tonePlaying }
        openApp()
        assertTrue("ring screen didn't come back", device.wait(Until.hasObject(By.text("STOP")), 10_000))
        waitUntil("video playing again", 30_000) { videoAdvances() }
        waitUntil("tone off once the video plays", 5_000) { !tonePlaying }
    }

    // After Home, Recent apps has a card for the ring screen that leads back to it; STOP removes the card.
    // The app's own card stays: seen before the fix, the ring screen's card replaced it.
    @Test fun recentAppsCardLeadsBackToRingScreenUntilStop() {
        openApp()
        waitUntil("app's card in Recent apps", 5_000) { cardInRecents(MainActivity::class.java) }
        ring()
        device.pressHome()
        assertTrue("ring screen has no Recent apps card", ringCardInRecents())
        device.pressRecentApps()
        device.waitForIdle()
        // Overview centers the task used last: the ring screen's. A tap before Overview's animation ends is
        // lost (on a busy emulator it can take well over 1 s), so tap again until the ring screen is back.
        val back = (1..4).any {
            Thread.sleep(1000)
            device.click(device.displayWidth / 2, device.displayHeight / 2)
            device.wait(Until.hasObject(By.text("STOP")), 4_000)
        }
        assertTrue("ring screen didn't come back from Recent apps", back)
        device.findObject(By.text("STOP")).click()
        waitUntil("alarm stopped", 5_000) { !ringing }
        waitUntil("ring screen's card gone from Recent apps", 5_000) { !ringCardInRecents() }
        assertTrue("app's card gone from Recent apps", cardInRecents(MainActivity::class.java))
    }

    // A card left from an alarm that ended (the app was killed) opens a ring screen that closes at once.
    @Test fun ringScreenFromRecentsClosesWhenNothingRings() {
        context.startActivity(
            Intent(context, RingActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY),
        )
        assertTrue("ring screen opened with nothing ringing", !device.wait(Until.hasObject(By.text("STOP")), 3_000))
        assertTrue("alarm started", !ringing)
        waitUntil("card gone from Recent apps", 5_000) { !ringCardInRecents() }
    }

    // A video that doesn't exist: YouTube's player waits without reporting an error, so the stall check
    // starts the tone, and the screen says why rather than staying black.
    @Test fun missingVideoSaysWhyToneRings() {
        val missing = "Zq9_nOtReAl" // well formed, but no video has it
        runBlocking { settings.setVideo(missing) }
        try {
            ring()
            assertTrue(
                "no message on the ring screen",
                device.wait(Until.hasObject(By.textContains("alarm tone is playing")), AlarmRules.STALL_MS + 15_000),
            )
            assertTrue("tone not playing", tonePlaying)
        } finally {
            runBlocking { library.remove(missing) }
        }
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

    @Test fun snoozeButtonEndsAlarmAndRingsAgainLater() {
        ring()
        val minutes = settings.now().snoozeMinutes
        val before = System.currentTimeMillis()
        device.findObject(By.text(Pattern.compile("snooze $minutes min", Pattern.CASE_INSENSITIVE))).click()
        waitUntil("alarm stopped", 5_000) { !ringing }
        assertTrue("ring screen still showing", device.wait(Until.gone(By.text("STOP")), 5_000))
        val at = settings.now().snoozedUntil
        assertTrue("snoozed until $at", at >= before + minutes * 60_000L && at < before + minutes * 60_000L + 30_000)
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
        val enabled = settings.now().enabled
        val hour = settings.now().hour
        val minute = settings.now().minute
        originalZone = shell("getprop persist.sys.timezone").trim()
        try {
            runBlocking { scheduler.enable(7, 0) }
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
                    AlarmRules.nextRing(7, 0, System.currentTimeMillis(), ZoneId.of(zone))
            }
        } finally {
            if (enabled) runBlocking { scheduler.enable(hour, minute) } else runBlocking { scheduler.disable() }
        }
    }
}
