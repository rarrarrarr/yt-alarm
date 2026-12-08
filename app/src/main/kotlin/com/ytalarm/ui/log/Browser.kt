package com.ytalarm.ui.log

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.net.toUri

/**
 * Opens [url] in the phone's web browser, never in an app that claims the site's links. The report's link
 * (IssueReport) opens GitHub's new-issue page with its title and body filled in, which a browser keeps; the GitHub
 * app takes GitHub links where it's installed, and may not. The browser is the default one, or else the first
 * installed; with none, any app that takes the link. The manifest's <queries> lets the app see browsers.
 */
object Browser {
    fun open(c: Context, url: String) {
        val view = Intent(Intent.ACTION_VIEW, url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        browser(c)?.let { view.setPackage(it) }
        try {
            c.startActivity(view)
        } catch (_: Exception) {
            // Nothing can open it.
        }
    }

    /** The package of the default browser, or else of the first one installed; null if there's none. */
    internal fun browser(c: Context): String? {
        val pm = c.packageManager
        // A web address no app claims, so only browsers answer it.
        val web = Intent(Intent.ACTION_VIEW, "https://example.com/".toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
        val default = pm.resolveActivity(web, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        // "android" is the chooser, when no browser has been made the default.
        if (default != null && default != "android") return default
        return pm.queryIntentActivities(web, 0).firstOrNull()?.activityInfo?.packageName
    }
}
