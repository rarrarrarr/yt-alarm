package com.ytalarm

import android.app.KeyguardManager
import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import kotlinx.coroutines.runBlocking
import leakcanary.DetectLeaksAfterTestSuccess
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import com.ytalarm.settings.AlarmSettings
import com.ytalarm.ui.main.MainActivity

/**
 * Shared setup and helpers for the device tests. Before each test: the app's permissions granted,
 * the screen on and unlocked, nothing ringing, walk to stop off, and "Save videos on the phone" off, so
 * the video streams in the ring screen as the tests expect (SavedVideoDeviceTest turns it back on), and the
 * wake-up video is the app's default.
 * After: nothing ringing or snoozed, Do Not Disturb off, the alarm volume, walk to stop, saving
 * videos and the wake-up video (and video list) as they were, and your daily alarm set (if it's on).
 * Then, if the test passed, a check for memory leaks (LeakCanary): a ring screen, service or view still held after
 * it was destroyed fails the test, with the chain of references that holds it. And one for StrictMode
 * (FailOnStrictMode): disk or network work on the main thread from the app's own code fails it too.
 */
abstract class DeviceTest {
    protected val instrumentation = InstrumentationRegistry.getInstrumentation()
    protected val context: Context = instrumentation.targetContext
    protected val device: UiDevice = UiDevice.getInstance(instrumentation)
    protected val audio: AudioManager = context.getSystemService(AudioManager::class.java)
    protected val pkg: String = context.packageName

    private var alarmVolume = 0
    private var walkToStop = false
    private var saveVideos = true
    private var wakeVideo = AlarmSettings.DEFAULT_VIDEO
    private var defaultInList = true

    // Both wrap @Before and @After, so they check once the test has stopped the ring and gone home.
    @get:Rule(order = 0) val leaks = DetectLeaksAfterTestSuccess()
    @get:Rule(order = 1) val strictMode = FailOnStrictMode()

    @Before fun baseSetUp() {
        shell("pm grant $pkg android.permission.POST_NOTIFICATIONS")
        // Lets the ring screen open while the phone is in use, as the app asks you to allow.
        allowOverlay(true)
        shell("appops set $pkg USE_FULL_SCREEN_INTENT allow")
        unlock()
        alarmVolume = audio.getStreamVolume(AudioManager.STREAM_ALARM)
        // The tests press STOP right away; walk to stop (if you've turned it on) would keep it off.
        walkToStop = settings.now().walkToStop
        runBlocking { settings.setWalkToStop(false) }
        saveVideos = settings.now().saveVideos
        runBlocking { settings.setSaveVideos(false) }
        // A video known to play: the one set may not (scripts/release-smoke-test.sh leaves one that doesn't exist).
        wakeVideo = settings.now().wakeVideo
        defaultInList = runBlocking { library.get(AlarmSettings.DEFAULT_VIDEO) } != null
        runBlocking { settings.setVideo(AlarmSettings.DEFAULT_VIDEO) }
        stopAlarm()
        device.pressHome()
    }

    @After fun baseRestore() {
        stopAlarm()
        // A test that snoozes would otherwise ring again minutes later.
        runBlocking { scheduler.cancelSnooze() }
        shell("cmd notification set_dnd off")
        audio.setStreamVolume(AudioManager.STREAM_ALARM, alarmVolume, 0)
        runBlocking { settings.setWalkToStop(walkToStop) }
        runBlocking { settings.setVideo(wakeVideo) }
        if (!defaultInList) runBlocking { library.remove(AlarmSettings.DEFAULT_VIDEO) }
        runBlocking { settings.setSaveVideos(saveVideos) }
        allowOverlay(true)
        // Each test run starts by force-stopping the app, and a force-stop can cancel its alarms
        // (on the emulator's Android 16 they come back, on older versions maybe not): set your
        // daily alarm again so a test run never leaves it off.
        if (settings.now().enabled) runBlocking { scheduler.scheduleNext() }
        device.pressHome()
    }

    protected fun shell(command: String): String = device.executeShellCommand(command)

    protected val keyguard: KeyguardManager = context.getSystemService(KeyguardManager::class.java)

    /**
     * Wakes the screen and dismisses a lock screen without a PIN. UiAutomator can't see the ring
     * screen through a lock screen left showing, so this waits until it's really gone: up to 10 s, as
     * on a busy emulator its exit animation alone has taken 5.
     */
    protected fun unlock() {
        device.wakeUp()
        repeat(20) {
            if (!keyguard.isKeyguardLocked) return
            if (keyguard.isDeviceSecure) fail("the device is locked: unlock it before running the tests")
            shell("wm dismiss-keyguard")
            Thread.sleep(500)
        }
        fail("couldn't dismiss the lock screen")
    }

    /** "Display over other apps": with it the app opens the ring screen itself, without it the full-screen notification does. */
    protected fun allowOverlay(allow: Boolean) {
        shell("appops set $pkg SYSTEM_ALERT_WINDOW ${if (allow) "allow" else "deny"}")
    }

    /** Runs [block] on the app's main thread, where the ring keeps its state (Ringing). */
    protected fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    protected val ringing get() = onMain { alarmRing.current != null }
    protected val tonePlaying get() = onMain { alarmRing.current?.tonePlaying == true }

    protected fun stopAlarm() = onMain { alarmRing.stop() }

    protected fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < end) {
            if (condition()) return
            Thread.sleep(250)
        }
        fail("timed out after ${timeoutMs / 1000} s waiting for: $what")
    }

    /** Whether the video's position moves over the next 2.5 s: really playing, not just loaded or paused. */
    protected fun videoAdvances(): Boolean {
        val before = onMain { alarmRing.videoTime }
        Thread.sleep(2500)
        return onMain { alarmRing.videoTime } > before + 1
    }

    /** Fires the test alarm in [seconds] and waits for the ring screen. */
    protected fun ring(seconds: Int = 2) {
        runBlocking { scheduler.testIn(seconds) }
        assertTrue("ring screen didn't appear", device.wait(Until.hasObject(By.text("STOP")), 20_000L + seconds * 1000))
        // Started, with its settings read and video chosen (RingControl.ready): STOP works from then on.
        waitUntil("alarm service running", 5_000) { onMain { alarmRing.current?.ready == true } }
    }

    /** Opens the app the way its icon does. */
    protected fun openApp() {
        shell("am start -n $pkg/${MainActivity::class.java.name}")
    }
}
