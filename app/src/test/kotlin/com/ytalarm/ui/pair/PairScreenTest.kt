package com.ytalarm.ui.pair

import android.app.Application
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.work.testing.WorkManagerTestInitHelper
import com.ytalarm.alarm.AlarmScheduler
import com.ytalarm.hiltFor
import com.ytalarm.ioIdling
import com.ytalarm.now
import com.ytalarm.pair.AlarmCopy
import com.ytalarm.pair.Armed
import com.ytalarm.pair.CardLink
import com.ytalarm.pair.FakeRadio
import com.ytalarm.pair.Mode
import com.ytalarm.pair.NfcModule
import com.ytalarm.pair.NfcRadio
import com.ytalarm.pair.PairStore
import com.ytalarm.pair.PairSync
import com.ytalarm.pair.RingBeacon
import com.ytalarm.pair.PairedPhone
import com.ytalarm.pair.PairingKeys
import com.ytalarm.pair.SharedAlarm
import com.ytalarm.pair.SharedVideo
import com.ytalarm.pair.SyncStatus
import com.ytalarm.pair.TapOutcome
import com.ytalarm.pair.TapReader
import com.ytalarm.pair.TapSupport
import com.ytalarm.pair.Taps
import com.ytalarm.settings.AlarmSettingsRepository
import com.ytalarm.ui.YtAlarmTheme
import com.ytalarm.videos.Downloads
import com.ytalarm.videos.VideoLibrary
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.android.testing.UninstallModules
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.DayOfWeek
import javax.inject.Inject

/**
 * The Two phones screen, paired for real: the other phone is a TapReader reading this one's card (Taps), as when
 * this phone ends up the card. (Its reader side is the same exchange, from the other end: TapTest, PairingTest.)
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
@UninstallModules(NfcModule::class)
class PairScreenTest {
    @get:Rule(order = 0) val hilt = hiltFor(this)
    private val radio = FakeRadio()
    @BindValue @JvmField val nfc: NfcRadio = radio
    @Inject lateinit var settings: AlarmSettingsRepository
    @Inject lateinit var library: VideoLibrary
    @Inject lateinit var downloads: Downloads
    @Inject lateinit var taps: Taps
    @Inject lateinit var pairs: PairStore
    @Inject lateinit var beacon: RingBeacon
    @Inject lateinit var sync: PairSync
    @Inject lateinit var copy: AlarmCopy
    @Inject lateinit var scheduler: AlarmScheduler
    @get:Rule(order = 1) val compose = createComposeRule()
    private val app: Application = RuntimeEnvironment.getApplication()

    @Before fun setUp() {
        // Getting an alarm queues its videos' downloads.
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        compose.registerIdlingResource(ioIdling())
    }

    // Reads on the main thread (not IO), so that Compose's idling waits for them.
    private fun show() {
        val vm = PairViewModel(app, Dispatchers.Main, settings, library, downloads, taps, pairs, copy, beacon, sync)
        compose.setContent { YtAlarmTheme { PairScreen(onBack = {}, vm = vm) } }
    }

    /** The other phone, armed as [armed], touches this one and reads it; this phone answers as a card. */
    private fun otherPhoneReads(armed: Armed): TapOutcome {
        val outcome = TapReader.exchange(armed, CardLink(taps::cardCommand))
        taps.cardDeactivated()
        compose.waitForIdle()
        return outcome
    }

    /** Clicks [text], scrolled into view on the screen (a dialog's buttons don't scroll). */
    private fun click(text: String) {
        val node = compose.onNodeWithText(text)
        runCatching { node.performScrollTo() }
        node.performClick()
    }

    private fun shows(text: String, substring: Boolean = false) {
        compose.waitUntil(5_000) {
            runCatching { compose.onNodeWithText(text, substring = substring).assertExists() }.isSuccess
        }
    }

    private val sent = SharedAlarm(
        enabled = true, hour = 6, minute = 30, days = DayOfWeek.entries.take(5).toSet(),
        wakeVideo = SharedVideo("aaaaaaaaaaa", null), shuffle = true,
        shuffleList = listOf(SharedVideo("bbbbbbbbbbb", null), SharedVideo("ccccccccccc", null)),
        snoozeMinutes = 9, walkToStop = false, walkSteps = 6, walkEscape = false, walkToSnooze = false,
    )

    @Test fun getsAnAlarmAfterAsking() {
        show()
        click("Get an alarm")
        shows("Replace your alarm?")
        click("Get alarm")
        shows("Hold the backs of the phones together")
        assertEquals(Mode.RECEIVE, taps.armed.value?.mode)

        val reader = otherPhoneReads(Armed.Send("Pixel", PairingKeys.generate(), sent.encode())) as TapOutcome.Paired
        shows("Paired with Pixel. Its alarm is yours now: weekdays at 06:30.")
        shows("Saving its videos: 0 of 3.")
        shows("Paired with Pixel")
        assertNull("disarmed once paired", taps.armed.value)
        val s = settings.now()
        assertEquals(6 to 30, s.hour to s.minute)
        assertEquals("aaaaaaaaaaa", s.wakeVideo)
        val pairing = runBlocking { pairs.get() }!!
        assertEquals("Pixel", pairing.phone.name)
        assertArrayEquals(reader.pair.key, pairing.phone.key)
        assertEquals("the alarm got is what the two share", sent, pairing.synced)
        assertEquals(SyncStatus.SYNCED, runBlocking { sync.status() })
        compose.onNodeWithText("Send my alarm").assertExists()
    }

    @Test fun cancellingTheQuestionGetsNothing() {
        show()
        click("Get an alarm")
        click("Cancel")
        assertNull(taps.armed.value)
        compose.onNodeWithText("Get an alarm").assertExists()
    }

    @Test fun sendsMyAlarm() {
        runBlocking { scheduler.enable(7, 15) }
        show()
        click("Send my alarm")
        shows("Hold the backs of the phones together")
        val reader = otherPhoneReads(Armed.Receive("Galaxy", PairingKeys.generate())) as TapOutcome.Paired
        shows("Paired with Galaxy, and it has your alarm now.")
        val got = SharedAlarm.decode(reader.alarm!!)!!
        assertEquals(7 to 15, got.hour to got.minute)
        assertEquals(runBlocking { copy.current() }, got)
        val pairing = runBlocking { pairs.get() }!!
        assertArrayEquals(reader.pair.key, pairing.phone.key)
        assertEquals("the alarm sent is what the two share", got, pairing.synced)
        assertEquals(SyncStatus.SYNCED, runBlocking { sync.status() })
    }

    @Test fun bothSendingSaysWhatToDo() {
        show()
        click("Send my alarm")
        shows("Hold the backs of the phones together")
        assertEquals(TapOutcome.Mismatch(Mode.SEND, Mode.SEND), otherPhoneReads(Armed.Send("Pixel", PairingKeys.generate(), sent.encode())))
        shows("Both phones are set to send. Choose Get an alarm on the other one.")
        assertEquals("still armed, to try again", Mode.SEND, taps.armed.value?.mode)
    }

    @Test fun cancelDisarms() {
        show()
        click("Send my alarm")
        shows("Hold the backs of the phones together")
        click("Cancel")
        shows("Send my alarm")
        assertNull(taps.armed.value)
    }

    @Test fun forgetsThePairedPhone() {
        runBlocking { pairs.save(PairedPhone("Galaxy", ByteArray(32)), sent) }
        show()
        shows("Paired with Galaxy")
        click("Forget")
        shows("Not paired")
        assertNull(runBlocking { pairs.get() })
    }

    @Test fun nfcOffSaysSo() {
        radio.support = TapSupport.OFF
        show()
        shows("NFC is off.")
        compose.onNodeWithText("Turn on NFC").assertExists()
        compose.onNodeWithText("Send my alarm").assertDoesNotExist()
    }

    @Test fun nothingWithoutNfc() {
        radio.support = TapSupport.NONE
        show()
        shows("This phone has no NFC, so it can't pair by touch.")
        assertTrue(compose.onAllNodesWithTextCount("Get an alarm") == 0)
    }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithTextCount(text: String) =
        onAllNodes(androidx.compose.ui.test.hasText(text)).fetchSemanticsNodes().size
}
