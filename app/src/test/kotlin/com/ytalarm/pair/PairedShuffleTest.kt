package com.ytalarm.pair

import androidx.datastore.preferences.core.stringPreferencesKey
import com.ytalarm.editSaved
import com.ytalarm.hiltFor
import com.ytalarm.settings.AlarmSettingsRepository
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.ZoneId
import javax.inject.Inject

/** Shuffle's pick on a paired phone, from the pairing as saved, and how a ring uses it. */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
class PairedShuffleTest {
    @get:Rule(order = 0) val hilt = hiltFor(this)
    @Inject lateinit var shuffle: PairedShuffle
    @Inject lateinit var pairs: PairStore
    @Inject lateinit var settings: AlarmSettingsRepository

    private val phone = PairedPhone("Pixel", ByteArray(PairCrypto.KEY) { it.toByte() })
    private val list = listOf("aaaaaaaaaaa", "bbbbbbbbbbb", "ccccccccccc", "ddddddddddd")
    private val weekdays = DayOfWeek.entries.take(5).toSet()
    private val synced = SharedAlarm(
        enabled = true, hour = 23, minute = 59, days = weekdays,
        wakeVideo = SharedVideo("wwwwwwwwwww", null), shuffle = true,
        shuffleList = list.map { SharedVideo(it, null) },
        snoozeMinutes = 9, walkToStop = false, walkSteps = 6, walkEscape = false, walkToSnooze = false,
    )

    private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int) =
        LocalDateTime.of(year, month, day, hour, minute).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    @Test fun notPairedPicksNothing() = runBlocking {
        assertNull(shuffle.forRing(at(2026, 12, 15, 7, 0)))
    }

    @Test fun pairedPicksByTheRingsDueDate() = runBlocking {
        pairs.save(phone, synced)
        val due = at(2026, 12, 15, 23, 59)
        val expected = SharedShuffle.pick(list, phone.key, java.time.LocalDate.of(2026, 12, 15), weekdays)
        assertEquals(expected, shuffle.forRing(due))
        assertNotNull(expected)
    }

    @Test fun shuffleOffWhenSyncedPicksNothing() = runBlocking {
        pairs.save(phone, synced.copy(shuffle = false))
        assertNull(shuffle.forRing(at(2026, 12, 15, 7, 0)))
        pairs.save(phone, synced.copy(shuffleList = emptyList()))
        assertNull(shuffle.forRing(at(2026, 12, 15, 7, 0)))
    }

    @Test fun theRingPlaysThePairedPickEvenIfItIsNotSavedHere() = runBlocking {
        settings.setShuffle(true)
        assertEquals("ccccccccccc", settings.startRing(paired = "ccccccccccc").also { settings.ringEnded() })
    }

    @Test fun withShuffleOffHereTheWakeUpVideoPlays() = runBlocking {
        settings.setShuffle(false)
        val wake = settings.current().wakeVideo
        assertEquals(wake, settings.startRing(paired = "ccccccccccc").also { settings.ringEnded() })
    }

    @Test fun aSnoozeReplaysItsVideoNotThePairedPick() = runBlocking {
        settings.setShuffle(true)
        settings.editSaved { it[stringPreferencesKey("replay_video")] = "bbbbbbbbbbb" }
        assertEquals("bbbbbbbbbbb", settings.startRing(paired = "ccccccccccc").also { settings.ringEnded() })
    }
}
