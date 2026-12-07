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
 * meanwhile: the work runs on the main thread, between DataStore's reads and writes on IO.
 */
fun awaitAppWork() = awaitMain("AppWork") { AppWork.job.children.any { it.isActive } }

/**
 * Runs the main thread's messages until [busy] is false, for up to about 5 s. Counted in sleeps, not by the
 * clock: Robolectric holds System.currentTimeMillis still.
 */
private fun awaitMain(what: String, busy: () -> Boolean) {
    val main = shadowOf(Looper.getMainLooper())
    var left = 5_000
    while (busy()) {
        if (left-- == 0) {
            AppWork.job.children.forEach { it.cancel() } // so the tests after this one needn't wait for it too
            error("$what still running after 5 s")
        }
        main.idle()
        Thread.sleep(1)
    }
    main.idle()
}

/** AlarmScheduler.startRing, for tests on the main thread with nothing to wait on. */
fun startRingNow(c: Context, random: Random = Random.Default) = runBlocking { AlarmScheduler.startRing(c, random) }

/**
 * The alarm settings, once the reads and writes under way are done (a screen's button saves in the background):
 * AlarmScheduler.settings.
 */
fun settingsNow(c: Context): AlarmSettings {
    awaitSettings(c)
    return runBlocking { AlarmScheduler.settings(c) }
}

/** Waits for [c]'s settings' reads and writes under way (Stores.busy), running the main thread's messages. */
fun awaitSettings(c: Context) = awaitMain("A settings read or write") { Stores.busy(c) > 0 }

/** For Compose tests: idle only once none of [c]'s settings is being read or written, on IO, off Compose's watch. */
fun settingsIdling(c: Context) = object : androidx.compose.ui.test.IdlingResource {
    override val isIdleNow get() = Stores.busy(c) == 0
}
