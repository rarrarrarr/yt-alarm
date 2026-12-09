package com.ytalarm

import kotlinx.coroutines.runBlocking
import android.app.Notification
import android.app.NotificationManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The fallback banner: when Android won't start the alarm's foreground service from the background, the alarm
 * rings with a banner that has its own sound, and tapping it opens the ring screen, which starts the service from
 * the foreground. Android is made to refuse with the START_FOREGROUND app op, and allowed again before the tap,
 * as a real refusal applies only in the background. "Display over other apps" is off, so the banner is what shows.
 */
@RunWith(AndroidJUnit4::class)
class FallbackBannerDeviceTest : DeviceTest() {
    private val notifications = context.getSystemService(NotificationManager::class.java)

    private val bannerShowing get() =
        notifications.activeNotifications.any { it.notification.flags and Notification.FLAG_INSISTENT != 0 }

    private fun allowForeground(allow: Boolean) {
        shell("appops set $pkg START_FOREGROUND ${if (allow) "default" else "deny"}")
    }

    @Before fun refuseForeground() {
        allowOverlay(false)
        allowForeground(false)
    }

    // Before DeviceTest's own @After, which stops the alarm and lets the overlay again.
    @After fun allowForegroundAgain() {
        allowForeground(true)
        device.pressBack() // the notification shade, if a failure left it open
    }

    @Test fun refusedServiceRingsBannerThatOpensTheRingScreen() {
        runBlocking { scheduler.testIn(2) }
        waitUntil("the fallback banner", 15_000) { bannerShowing }
        assertFalse("the service started although refused", ringing)

        allowForeground(true)
        device.openNotification()
        val banner = device.wait(Until.findObject(By.text("WAKE UP")), 5_000)
        assertTrue("banner not in the notification shade", banner != null)
        banner.click()
        assertTrue("ring screen didn't open", device.wait(Until.hasObject(By.text("STOP")), 10_000))
        waitUntil("the service to take over", 10_000) { ringing }
        waitUntil("the banner to go", 5_000) { !bannerShowing }

        device.findObject(By.text("STOP")).click()
        assertTrue("ring screen still showing", device.wait(Until.gone(By.text("STOP")), 5_000))
        assertFalse(ringing)
        assertFalse(bannerShowing)
    }
}
