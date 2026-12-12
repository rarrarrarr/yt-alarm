package com.ytalarm

import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import com.ytalarm.alarm.AlarmScheduler
import com.ytalarm.alarm.Ringing
import com.ytalarm.alarmlog.StrictModeLog
import com.ytalarm.settings.AlarmSettingsRepository
import com.ytalarm.settings.SettingsIo
import com.ytalarm.videos.VideoLibrary

/**
 * The app's objects, for code Hilt doesn't make: composables (Thumbnail's read, through settingsIo), the device
 * tests (androidTest), which run inside the real app and set it up through these, and the Robolectric tests'
 * waits (awaitAppWork, awaitSettings). Here in the app because only the
 * app's own code goes into its component.
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface AppEntryPoint {
    fun settings(): AlarmSettingsRepository
    fun scheduler(): AlarmScheduler
    fun library(): VideoLibrary
    fun ringing(): Ringing
    fun appWork(): AppWork
    fun settingsIo(): SettingsIo
    fun strictModeLog(): StrictModeLog
}
