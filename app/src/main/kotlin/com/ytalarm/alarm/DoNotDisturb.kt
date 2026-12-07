package com.ytalarm.alarm

import android.app.NotificationManager
import android.app.NotificationManager.Policy
import android.content.Context

/**
 * Do Not Disturb treats the two sounds separately: the video is media, the fallback tone is an alarm.
 * Both are let through by default. Reading the settings needs no permission (only changing them does).
 */
object DoNotDisturb {
    /** Whether Do Not Disturb, as it is right now, silences the video. Then the alarm tone has to play. */
    fun blocksMediaNow(c: Context): Boolean {
        val nm = c.getSystemService(NotificationManager::class.java)
        return blocksMedia(nm.currentInterruptionFilter, nm.notificationPolicy?.priorityCategories)
    }

    /**
     * blocksMediaNow from the raw settings, for tests. The policy can be null (it is in Robolectric);
     * reading it unchecked would crash the watchdog and stop the alarm. Unknown counts as blocked:
     * the tone plays, which is the safe side.
     */
    fun blocksMedia(filter: Int, priorityCategories: Int?) = when (filter) {
        NotificationManager.INTERRUPTION_FILTER_NONE -> true // total silence
        NotificationManager.INTERRUPTION_FILTER_PRIORITY ->
            priorityCategories == null || priorityCategories and Policy.PRIORITY_CATEGORY_MEDIA == 0
        else -> false // off, or "alarms only", which still lets media play
    }

    /**
     * Whether Do Not Disturb would silence the alarm tone, like it would the stock Clock app. Checked at
     * setup, when Do Not Disturb is usually off, so this looks at its settings rather than whether it's on.
     */
    fun blocksAlarms(c: Context): Boolean {
        val nm = c.getSystemService(NotificationManager::class.java)
        return blocksAlarms(nm.currentInterruptionFilter, nm.notificationPolicy?.priorityCategories)
    }

    /** blocksAlarms from the raw settings, for tests. With the policy unknown, only total silence counts: no false warning. */
    fun blocksAlarms(filter: Int, priorityCategories: Int?) =
        filter == NotificationManager.INTERRUPTION_FILTER_NONE ||
            (priorityCategories != null && priorityCategories and Policy.PRIORITY_CATEGORY_ALARMS == 0)
}
