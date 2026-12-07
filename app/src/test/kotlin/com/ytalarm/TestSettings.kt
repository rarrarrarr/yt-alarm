package com.ytalarm

import android.content.Context
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

/** Changes the alarm settings directly, as no screen can (a snooze whose time has come), by their saved names. */
fun editAlarmSettings(c: Context, changes: (MutablePreferences) -> Unit) {
    runBlocking { AlarmScheduler.store(c).edit { changes(it) } }
}

/** The alarm settings as saved, to check what the app's own functions don't show (a key gone). */
fun alarmSettings(c: Context): Preferences = runBlocking { AlarmScheduler.store(c).data.first() }

/** The old SharedPreferences file in device-protected storage, as the versions before DataStore kept it. */
fun oldAlarmFile(c: Context) = c.createDeviceProtectedStorageContext().getSharedPreferences("alarm", Context.MODE_PRIVATE)
