package com.ytalarm.pair

import com.ytalarm.hiltFor
import com.ytalarm.now
import com.ytalarm.settings.AlarmSettingsRepository
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.inject.Inject

/** Whether the paired phones' alarms still match the one they last shared (PairSync). */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
class PairSyncTest {
    @get:Rule(order = 0) val hilt = hiltFor(this)
    @Inject lateinit var sync: PairSync
    @Inject lateinit var pairs: PairStore
    @Inject lateinit var settings: AlarmSettingsRepository
    private val phone = PairedPhone("Galaxy", ByteArray(PairCrypto.KEY) { it.toByte() })

    /** Paired, sharing this phone's alarm as it is now, with a shuffle list it doesn't have. */
    private fun pair() = runBlocking {
        val mine = SharedAlarm.of(settings.now())
        pairs.save(phone, mine.copy(shuffleList = listOf(SharedVideo("bbbbbbbbbbb", 30))))
        mine
    }

    /** The other phone's alarm, as a tap would say, with [change] made to the shared one. */
    private fun theyHave(change: (SharedAlarm) -> SharedAlarm) = runBlocking {
        sync.heard(change(pairs.get()!!.synced!!).syncHash())
    }

    @Test fun notPairedIsNothing() = runBlocking {
        assertNull(sync.status())
    }

    @Test fun pairedBeforeTheSyncedAlarmWasKeptIsNothing() = runBlocking {
        // Step 3's builds kept no synced alarm.
        pairs.save(phone, SharedAlarm.of(settings.now()))
        java.io.File(
            org.robolectric.RuntimeEnvironment.getApplication().createDeviceProtectedStorageContext().filesDir,
            "pair/phone.json",
        ).writeText("""{"name":"Galaxy","key":"${java.util.Base64.getEncoder().encodeToString(phone.key)}"}""")
        assertNull(sync.status())
    }

    @Test fun justPairedIsSyncedWhateverTheShuffleList() = runBlocking {
        pair()
        assertEquals(SyncStatus.SYNCED, sync.status())
    }

    @Test fun changingThisAlarmUnsyncsIt() = runBlocking {
        pair()
        settings.setSnoozeMinutes(3)
        assertEquals(SyncStatus.MINE_CHANGED, sync.status())
    }

    @Test fun aTapSayingTheOtherChangedUnsyncsIt() = runBlocking {
        pair()
        theyHave { it.copy(hour = 5) }
        assertEquals(SyncStatus.THEIRS_CHANGED, sync.status())
    }

    @Test fun bothChanged() = runBlocking {
        pair()
        settings.setSnoozeMinutes(3)
        theyHave { it.copy(hour = 5) }
        assertEquals(SyncStatus.BOTH_CHANGED, sync.status())
    }

    @Test fun bothChangedTheSameWayIsSynced() = runBlocking {
        pair()
        settings.setSnoozeMinutes(3)
        theyHave { it.copy(snoozeMinutes = 3) }
        assertEquals(SyncStatus.SYNCED, sync.status())
    }

    @Test fun aTapSayingTheOtherIsUnchangedIsSynced() = runBlocking {
        pair()
        theyHave { it }
        assertEquals(SyncStatus.SYNCED, sync.status())
    }

    @Test fun aTapWithNoHashChangesNothing() = runBlocking {
        pair()
        sync.heard(ByteArray(0))
        assertNull(pairs.get()!!.theirHash)
    }

    @Test fun startTimesDontCount() = runBlocking {
        val a = pair()
        assertEquals(
            a.syncHash().toList(),
            a.copy(wakeVideo = SharedVideo(a.wakeVideo.id, 90), shuffleList = listOf(SharedVideo("ccccccccccc", null))).syncHash().toList(),
        )
        assertFalse(a.syncHash().contentEquals(a.copy(walkToTap = !a.walkToTap).syncHash()))
    }
}
