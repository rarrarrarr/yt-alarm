package com.ytalarm.settings

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A restore from a backup (SettingsBackupAgent marks it): the settings' first read keeps the settings and forgets
 * what the old phone's alarms were doing.
 */
@RunWith(RobolectricTestRunner::class)
class RestoreTest {
    private val c: Context = ApplicationProvider.getApplicationContext()
    private val forget = AlarmSettingsRepository.ForgetOtherPhone(c)

    // As a phone leaves them: settings, plus a ring cut off, a snooze, a test alarm and the daily alarm's due time.
    private val settings = arrayOf(
        booleanPreferencesKey("enabled") to true,
        intPreferencesKey("hour") to 6,
        intPreferencesKey("minute") to 45,
        stringPreferencesKey("wake_video") to "aaaaaaaaaaa",
        intPreferencesKey("snooze_minutes") to 10,
        booleanPreferencesKey("walk_to_stop") to true,
        stringPreferencesKey("last_played") to "aaaaaaaaaaa",
    )
    private val otherPhone = arrayOf(
        longPreferencesKey("ringing_since") to 1L,
        stringPreferencesKey("ringing_video") to "bbbbbbbbbbb",
        stringPreferencesKey("ring_id") to "r1",
        stringSetPreferencesKey("raised_volumes") to setOf("3:2:12"),
        stringPreferencesKey("replay_video") to "bbbbbbbbbbb",
        longPreferencesKey("snooze_until") to 2L,
        stringPreferencesKey("snooze_video") to "bbbbbbbbbbb",
        stringPreferencesKey("snooze_ring") to "r2",
        longPreferencesKey("test_due") to 3L,
        stringPreferencesKey("test_ring") to "r3",
        longPreferencesKey("daily_due") to 4L,
        stringPreferencesKey("daily_ring") to "r4",
    )

    private fun saved() = mutablePreferencesOf(*settings, *otherPhone)

    @Test fun withoutARestoreNothingIsForgotten() = runBlocking {
        Restored.file(c).delete()
        assertFalse(forget.shouldMigrate(saved()))
    }

    @Test fun restoreKeepsSettingsAndForgetsTheOldPhonesAlarms() = runBlocking {
        Restored.mark(c)
        val p = saved()
        assertTrue(forget.shouldMigrate(p))
        assertEquals(preferencesOf(*settings), forget.migrate(p))
        forget.cleanUp()
        assertFalse("the mark is removed", Restored.file(c).exists())
    }
}
