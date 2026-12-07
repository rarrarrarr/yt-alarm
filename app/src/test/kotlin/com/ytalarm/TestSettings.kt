package com.ytalarm

import android.content.Context
import android.os.Looper
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.robolectric.Shadows.shadowOf
import kotlin.random.Random

/** Changes the alarm settings directly, as no screen can (a snooze whose time has come), by their saved names. */
fun editAlarmSettings(c: Context, changes: (MutablePreferences) -> Unit) {
    runBlocking { AlarmScheduler.store(c).edit { changes(it) } }
}

/** The alarm settings as saved, to check what the app's own functions don't show (a key gone). */
fun alarmSettings(c: Context): Preferences = runBlocking { AlarmScheduler.store(c).data.first() }

/** The old SharedPreferences file in device-protected storage, as the versions before DataStore kept it. */
fun oldAlarmFile(c: Context) = c.createDeviceProtectedStorageContext().getSharedPreferences("alarm", Context.MODE_PRIVATE)

/**
 * Waits for AppWork's work (a receiver's, a ring starting) to finish, running the main thread's messages
 * meanwhile: the work runs on the main thread, between DataStore's reads and writes on its own.
 */
fun awaitAppWork(timeoutMs: Long = 5_000) {
    val main = shadowOf(Looper.getMainLooper())
    val end = System.currentTimeMillis() + timeoutMs
    while (AppWork.job.children.any { it.isActive }) {
        check(System.currentTimeMillis() < end) { "AppWork still running after $timeoutMs ms" }
        main.idle()
        Thread.sleep(1)
    }
    main.idle()
}

/** AlarmScheduler.startRing, for tests on the main thread with nothing to wait on. */
fun startRingNow(c: Context, random: Random = Random.Default) = runBlocking { AlarmScheduler.startRing(c, random) }
