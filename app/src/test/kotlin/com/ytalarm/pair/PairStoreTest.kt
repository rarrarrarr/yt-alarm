package com.ytalarm.pair

import android.app.Application
import com.ytalarm.hiltFor
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import javax.inject.Inject

/** Where the pair is kept: device-protected storage, never in a backup. */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
class PairStoreTest {
    @get:Rule(order = 0) val hilt = hiltFor(this)
    @Inject lateinit var pairs: PairStore
    private val app: Application = RuntimeEnvironment.getApplication()
    private val file = File(app.createDeviceProtectedStorageContext().filesDir, "pair/phone.json")
    private val phone = PairedPhone("Pixel", ByteArray(PairCrypto.KEY) { it.toByte() })
    private val synced = SharedAlarm(
        enabled = true, hour = 6, minute = 30, days = setOf(java.time.DayOfWeek.MONDAY),
        wakeVideo = SharedVideo("aaaaaaaaaaa", null), shuffle = true,
        shuffleList = listOf(SharedVideo("bbbbbbbbbbb", 5), SharedVideo("ccccccccccc", null)),
        snoozeMinutes = 9, walkToStop = false, walkSteps = 6, walkEscape = false, walkToSnooze = false,
    )

    @Test fun savesReadsAndForgets() = runBlocking {
        assertNull(pairs.get())
        pairs.save(phone, synced)
        assertEquals(Pairing(phone, synced), pairs.get())
        assertTrue("in device-protected storage", file.exists())
        val other = PairedPhone("Galaxy", ByteArray(PairCrypto.KEY) { 7 })
        pairs.save(other, synced.copy(shuffle = false, shuffleList = emptyList()))
        assertEquals(Pairing(other, synced.copy(shuffle = false, shuffleList = emptyList())), pairs.get())
        pairs.forget()
        assertNull(pairs.get())
        assertFalse(file.exists())
    }

    @Test fun keepsTheOtherPhonesHashUntilPairedAgain() = runBlocking {
        pairs.saveTheirHash("00ff") // not paired: nothing to keep it with
        assertNull(pairs.get())
        pairs.save(phone, synced)
        pairs.saveTheirHash("00ff")
        assertEquals(Pairing(phone, synced, "00ff"), pairs.get())
        pairs.save(phone, synced)
        assertNull("pairing again forgets it", pairs.get()!!.theirHash)
    }

    @Test fun eachChangeIsAnnounced() = runBlocking {
        val before = pairs.changes.value
        pairs.save(phone, synced)
        pairs.forget()
        assertEquals(before + 2, pairs.changes.value)
    }

    @Test fun aPairSavedBeforeTheSyncedAlarmWasKeptStillReads() = runBlocking {
        // As step 3's builds wrote it.
        file.parentFile!!.mkdirs()
        file.writeText("""{"name":"Pixel","key":"${java.util.Base64.getEncoder().encodeToString(phone.key)}"}""")
        assertEquals(Pairing(phone, null), pairs.get())
    }

    @Test fun anUnreadableFileIsNoPair() = runBlocking {
        file.parentFile!!.mkdirs()
        file.writeText("{ not json")
        assertNull(pairs.get())
    }

    @Test fun neverBackedUp() {
        for (rules in listOf(com.ytalarm.R.xml.backup_rules, com.ytalarm.R.xml.data_extraction_rules)) {
            val text = app.resources.getXml(rules).use { xml ->
                buildString {
                    while (xml.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                        if (xml.eventType == org.xmlpull.v1.XmlPullParser.START_TAG) {
                            append(xml.name).append(' ')
                            (0 until xml.attributeCount).forEach { append(xml.getAttributeValue(it)).append(' ') }
                        }
                    }
                }
            }
            assertFalse(text, text.contains("pair"))
            assertTrue("backups only take what they include", text.contains("include"))
        }
    }
}
