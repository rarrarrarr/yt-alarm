package com.ytalarm.ui.log

import android.app.Application
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import androidx.core.net.toUri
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
        val web = Intent(Intent.ACTION_VIEW, "https://example.com/".toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
        val info = ResolveInfo().apply { activityInfo = ActivityInfo().apply { packageName = pkg; name = "$pkg.Main" } }
        shadowOf(app.packageManager).addResolveInfoForIntent(web, info)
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
