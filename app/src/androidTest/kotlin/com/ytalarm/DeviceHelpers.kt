package com.ytalarm

import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.runBlocking
import com.ytalarm.alarm.AlarmScheduler
import com.ytalarm.alarm.Ringing
import com.ytalarm.alarmlog.StrictModeLog
import com.ytalarm.settings.AlarmSettings
import com.ytalarm.settings.AlarmSettingsRepository
import com.ytalarm.videos.VideoLibrary

// The device tests run in the real app, so they get its objects from its own Hilt component (AppEntryPoint).
private val entry: AppEntryPoint
    get() = EntryPointAccessors.fromApplication(
        InstrumentationRegistry.getInstrumentation().targetContext.applicationContext,
        AppEntryPoint::class.java,
    )

val settings: AlarmSettingsRepository get() = entry.settings()
val scheduler: AlarmScheduler get() = entry.scheduler()
val library: VideoLibrary get() = entry.library()
/** The ringing alarm, if any (Ringing). Main thread only: read it inside DeviceTest.onMain. */
val alarmRing: Ringing get() = entry.ringing()
/** StrictMode's reports in the app (debug builds), for FailOnStrictMode. */
val strictModeLog: StrictModeLog get() = entry.strictModeLog()

/** The alarm settings, read now (AlarmSettingsRepository.current). */
fun AlarmSettingsRepository.now(): AlarmSettings = runBlocking { current() }
