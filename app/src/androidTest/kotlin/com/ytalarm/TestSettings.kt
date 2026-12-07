package com.ytalarm

import android.content.Context
import kotlinx.coroutines.runBlocking

/** The alarm settings, read now (AlarmScheduler.settings). */
fun settingsNow(c: Context): AlarmSettings = runBlocking { AlarmScheduler.settings(c) }
