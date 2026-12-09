package com.ytalarm.ui.log

import android.app.Application
import android.content.Intent
import android.content.ComponentName
import android.content.IntentFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** The report's link goes to a browser, not to an app that claims GitHub links (Browser). */
@RunWith(RobolectricTestRunner::class)
class BrowserTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val url = "https://github.com/rarrarrarr/yt-alarm/issues/new?title=x"

    /** Installs an app that opens web addresses: a browser. */
    private fun installBrowser(pkg: String) {
        val main = ComponentName(pkg, "$pkg.Main")
        // What a browser declares in its manifest: it views https links.
        val web = IntentFilter(Intent.ACTION_VIEW).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
            addCategory(Intent.CATEGORY_BROWSABLE)
            addDataScheme("https")
        }
        shadowOf(app.packageManager).run {
            addActivityIfNotPresent(main)
            addIntentFilterForActivity(main, web)
        }
    }

    @Test fun opensInTheBrowser() {
        installBrowser("com.example.browser")
        Browser.open(app, url)
        val started = shadowOf(app).nextStartedActivity
        assertEquals("com.example.browser", started.`package`)
        assertEquals(url, started.dataString)
    }

    /** With no browser, any app that takes the link gets it. */
    @Test fun noBrowserLeavesItOpen() {
        assertNull(Browser.browser(app))
        Browser.open(app, url)
        assertNull(shadowOf(app).nextStartedActivity.`package`)
    }
}
