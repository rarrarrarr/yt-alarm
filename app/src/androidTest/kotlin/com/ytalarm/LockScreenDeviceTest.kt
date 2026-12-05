package com.ytalarm

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The alarm firing while the phone is asleep and locked with a PIN: the screen turns on, the ring
 * screen shows over the lock screen with the video playing, and STOP leaves the phone locked.
 *
 * The test sets a PIN itself and removes it afterwards, so it only runs on a device that has no
 * lock of its own (the emulator). On your phone it's skipped: it couldn't unlock it afterwards.
 */
@RunWith(AndroidJUnit4::class)
class LockScreenDeviceTest : DeviceTest() {
    private var lockWasDisabled = false
    private var pinSet = false

    @Before fun lockWithPin() {
        assumeFalse("the device has its own screen lock, which the test couldn't undo", keyguard.isDeviceSecure)
        lockWasDisabled = shell("locksettings get-disabled").trim() == "true"
        if (lockWasDisabled) shell("locksettings set-disabled false")
        shell("locksettings set-pin $PIN")
        pinSet = true
    }

    @After fun removePin() {
        if (!pinSet) return
        stopAlarm()
        shell("locksettings clear --old $PIN")
        // Dismiss the (now PIN-less) lock screen before turning it off: turning it off doesn't hide
        // one that's showing, and the next test couldn't see the ring screen through it.
        unlock()
        if (lockWasDisabled) shell("locksettings set-disabled true")
    }

    /** Turns the screen off and waits until the phone is locked. */
    private fun sleepAndLock() {
        device.sleep()
        waitUntil("screen off", 5_000) { !device.isScreenOn }
        waitUntil("locked", 5_000) { keyguard.isKeyguardLocked }
    }

    private fun ringsOverLockScreen() {
        sleepAndLock()
        ring(seconds = 3)
        assertTrue("screen didn't turn on", device.isScreenOn)
        assertTrue("phone was unlocked: the ring screen should show over the lock screen", keyguard.isKeyguardLocked)
        waitUntil("video playing over the lock screen", 45_000) { videoAdvances() }
        waitUntil("tone off while the video plays", 5_000) { !tonePlaying }

        device.findObject(By.text("STOP")).click()
        waitUntil("alarm stopped", 5_000) { !ringing }
        assertTrue("ring screen still showing", device.wait(Until.gone(By.text("STOP")), 5_000))
        assertTrue("STOP unlocked the phone", keyguard.isKeyguardLocked)
    }

    // With "Display over other apps", the app opens the ring screen itself.
    @Test fun ringsOverLockScreenWithOverlay() = ringsOverLockScreen()

    // Without it, the full-screen notification opens the ring screen.
    @Test fun ringsOverLockScreenFromNotification() {
        allowOverlay(false)
        ringsOverLockScreen()
    }

    private companion object {
        const val PIN = "1357"
    }
}
