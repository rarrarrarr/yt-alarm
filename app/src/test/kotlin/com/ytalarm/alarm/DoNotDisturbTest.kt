package com.ytalarm.alarm

import android.app.NotificationManager.INTERRUPTION_FILTER_ALARMS
import android.app.NotificationManager.INTERRUPTION_FILTER_ALL
import android.app.NotificationManager.INTERRUPTION_FILTER_NONE
import android.app.NotificationManager.INTERRUPTION_FILTER_PRIORITY
import android.app.NotificationManager.Policy.PRIORITY_CATEGORY_ALARMS
import android.app.NotificationManager.Policy.PRIORITY_CATEGORY_MEDIA
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DoNotDisturbTest {
    private val all = PRIORITY_CATEGORY_ALARMS or PRIORITY_CATEGORY_MEDIA

    @Test fun offAllowsMedia() = assertFalse(DoNotDisturb.blocksMedia(INTERRUPTION_FILTER_ALL, 0))
    @Test fun totalSilenceBlocksMedia() = assertTrue(DoNotDisturb.blocksMedia(INTERRUPTION_FILTER_NONE, all))
    @Test fun alarmsOnlyAllowsMedia() = assertFalse(DoNotDisturb.blocksMedia(INTERRUPTION_FILTER_ALARMS, 0))
    @Test fun priorityWithMedia() = assertFalse(DoNotDisturb.blocksMedia(INTERRUPTION_FILTER_PRIORITY, all))
    @Test fun priorityWithoutMedia() =
        assertTrue(DoNotDisturb.blocksMedia(INTERRUPTION_FILTER_PRIORITY, PRIORITY_CATEGORY_ALARMS))

    @Test fun priorityPolicyUnknownBlocksMedia() = assertTrue(DoNotDisturb.blocksMedia(INTERRUPTION_FILTER_PRIORITY, null))
    @Test fun offPolicyUnknownAllowsMedia() = assertFalse(DoNotDisturb.blocksMedia(INTERRUPTION_FILTER_ALL, null))

    @Test fun alarmsAllowed() = assertFalse(DoNotDisturb.blocksAlarms(INTERRUPTION_FILTER_ALL, all))
    @Test fun alarmsNotInPriorityList() = assertTrue(DoNotDisturb.blocksAlarms(INTERRUPTION_FILTER_ALL, PRIORITY_CATEGORY_MEDIA))
    @Test fun alarmsPolicyUnknownNoWarning() = assertFalse(DoNotDisturb.blocksAlarms(INTERRUPTION_FILTER_ALL, null))
    @Test fun totalSilenceBlocksAlarms() = assertTrue(DoNotDisturb.blocksAlarms(INTERRUPTION_FILTER_NONE, all))
}
