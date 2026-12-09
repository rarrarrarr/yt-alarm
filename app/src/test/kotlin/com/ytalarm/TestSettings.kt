package com.ytalarm

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runners.model.Statement
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.robolectric.Shadows.shadowOf
import kotlin.random.Random
import com.ytalarm.settings.AlarmSettings
import com.ytalarm.settings.AlarmSettingsRepository

/**
 * Hilt for a Robolectric test (@HiltAndroidTest): its components, then the test's @Inject fields, before any
 * @Before runs (JUnit doesn't order those). As the class's first rule: `@get:Rule(order = 0) val hilt = hiltFor(this)`.
 */
fun hiltFor(test: Any): TestRule {
    val hilt = HiltAndroidRule(test)
    return RuleChain.outerRule(hilt).around { base, _ ->
        object : Statement() {
            override fun evaluate() {
                hilt.inject()
                base.evaluate()
            }
        }
    }
}

/** Changes the alarm settings directly, as no screen can (a snooze whose time has come), by their saved names. */
fun AlarmSettingsRepository.editSaved(changes: (MutablePreferences) -> Unit) {
    runBlocking { store.edit { changes(it) } }
}

/** The alarm settings as saved, to check what the app's own functions don't show (a key gone). */
fun AlarmSettingsRepository.saved(): Preferences = runBlocking { store.data.first() }

/**
 * Waits for AppWork's work (a receiver's, a ring starting) to finish, running the main thread's messages
 * meanwhile: the work runs on the main thread, between DataStore's reads and writes on IO.
 */
fun awaitAppWork() = awaitMain("AppWork") { appWork().job.children.any { it.isActive } }

/** The test's AppWork: Hilt makes a new one for each test. */
private fun appWork(): AppWork = entryPoint().appWork()

/** The test's app objects, made again by Hilt for each test. */
private fun entryPoint(): AppEntryPoint =
    EntryPointAccessors.fromApplication(ApplicationProvider.getApplicationContext<Context>(), AppEntryPoint::class.java)

/**
 * Runs the main thread's messages until [busy] is false, for up to about 5 s. Counted in sleeps, not by the
 * clock: Robolectric holds System.currentTimeMillis still.
 */
private fun awaitMain(what: String, busy: () -> Boolean) {
    val main = shadowOf(Looper.getMainLooper())
    var left = 5_000
    while (busy()) {
        if (left-- == 0) {
            // So the tests after this one needn't wait for it too: a new test gets a new scope, but the old
            // one's work would still run on the main thread. A test without Hilt has no AppWork to cancel.
            runCatching { appWork() }.getOrNull()?.job?.children?.forEach { it.cancel() }
            error("$what still running after 5 s")
        }
        main.idle()
        Thread.sleep(1)
    }
    main.idle()
}

/**
 * A whole ring's choice of video, for tests on the main thread with nothing to wait on: startRing, then
 * ringEnded as STOP does, so the next call is a new ring rather than this one resumed.
 */
fun AlarmSettingsRepository.startRingNow(random: Random = Random.Default) = runBlocking {
    startRing(random).also { ringEnded() }
}

/**
 * The alarm settings, once the reads and writes under way are done (a screen's button saves in the background):
 * AlarmSettingsRepository.current.
 */
fun AlarmSettingsRepository.now(): AlarmSettings {
    awaitSettings()
    return runBlocking { current() }
}

/** Waits for the settings' reads and writes under way (SettingsIo.busy), running the main thread's messages. */
fun awaitSettings() = awaitMain("A settings read or write") { entryPoint().settingsIo().busy > 0 }

/** For Compose tests: idle only once none of the settings is being read or written, on IO, off Compose's watch. */
fun settingsIdling() = object : androidx.compose.ui.test.IdlingResource {
    override val isIdleNow get() = entryPoint().settingsIo().busy == 0
}
