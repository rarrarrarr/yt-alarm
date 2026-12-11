package com.ytalarm.alarm

import com.ytalarm.alarm.AlarmRules.PLAYING
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoProgressTest {
    @Test fun playingAndMoved() = assertTrue(AlarmRules.isProgress(PLAYING, 12.5, 11.5))
    @Test fun playingButStuck() = assertFalse(AlarmRules.isProgress(PLAYING, 12.5, 12.5))
    @Test fun firstReport() = assertTrue(AlarmRules.isProgress(PLAYING, 0.0, -1.0))
    @Test fun pausedButMoved() = assertFalse(AlarmRules.isProgress(2, 12.5, 11.5)) // YT.PlayerState.PAUSED
    @Test fun buffering() = assertFalse(AlarmRules.isProgress(3, 12.5, 11.5)) // YT.PlayerState.BUFFERING
}
