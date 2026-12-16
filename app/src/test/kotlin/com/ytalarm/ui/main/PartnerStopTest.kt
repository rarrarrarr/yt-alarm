package com.ytalarm.ui.main

import android.os.Looper
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.ytalarm.hiltFor
import com.ytalarm.now
import com.ytalarm.pair.Action
import com.ytalarm.pair.Armed
import com.ytalarm.pair.BleModule
import com.ytalarm.pair.BleRadio
import com.ytalarm.pair.CardLink
import com.ytalarm.pair.FakeBle
import com.ytalarm.pair.FakeRadio
import com.ytalarm.pair.NfcModule
import com.ytalarm.pair.NfcRadio
import com.ytalarm.pair.PairStore
import com.ytalarm.pair.PairSync
import com.ytalarm.pair.RingBeacon
import com.ytalarm.pair.PairedPhone
import com.ytalarm.pair.PairingKeys
import com.ytalarm.pair.SharedAlarm
import com.ytalarm.pair.SharedVideo
import com.ytalarm.pair.TapOutcome
import com.ytalarm.pair.TapReader
import com.ytalarm.pair.RingToken
import com.ytalarm.pair.TapSupport
import com.ytalarm.pair.Taps
import com.ytalarm.settings.AlarmSettingsRepository
import com.ytalarm.ui.YtAlarmTheme
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.android.testing.UninstallModules
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.DayOfWeek
import java.time.Duration
import javax.inject.Inject
import kotlin.random.Random

/**
 * "Stop Galaxy's alarm" on the main screen of a phone that isn't ringing. The other phone, ringing, is a TapReader
 * reading this one's card (Taps), as when this phone ends up the card.
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
@UninstallModules(NfcModule::class, BleModule::class)
class PartnerStopTest {
    @get:Rule(order = 0) val hilt = hiltFor(this)
    private val radio = FakeRadio()
    @BindValue @JvmField val nfc: NfcRadio = radio
    private val ble = FakeBle()
    @BindValue @JvmField val bluetooth: BleRadio = ble
    @Inject lateinit var taps: Taps
    @Inject lateinit var pairs: PairStore
    @Inject lateinit var settings: AlarmSettingsRepository
    @Inject lateinit var beacon: RingBeacon
    @Inject lateinit var sync: PairSync
    @get:Rule(order = 1) val compose = createComposeRule()
    private val paired = PairedPhone("Galaxy", Random.nextBytes(32))
    private lateinit var vm: PartnerStopViewModel

    private val synced = SharedAlarm(
        enabled = true, hour = 7, minute = 0, days = DayOfWeek.entries.toSet(),
        wakeVideo = SharedVideo("aaaaaaaaaaa", null), shuffle = false, shuffleList = emptyList(),
        snoozeMinutes = 8, walkToStop = false, walkSteps = 6, walkEscape = false, walkToSnooze = false,
    )

    private fun show(pair: Boolean = true) {
        // Sharing this phone's alarm as it is: synced.
        if (pair) runBlocking { pairs.save(paired, SharedAlarm.of(settings.now())) }
        vm = PartnerStopViewModel(taps, pairs, beacon, sync)
        compose.setContent { YtAlarmTheme { PartnerStop(vm = vm) } }
        compose.waitForIdle()
    }

    /** The other phone touches this one and reads it, armed as [armed]: by default, paired and ringing. */
    private fun otherPhoneReads(
        armed: Armed = Armed.Tap(paired, Action.STOP, "their-ring", ByteArray(0)),
    ): TapOutcome {
        val outcome = TapReader.exchange(armed, CardLink(taps::cardCommand))
        taps.cardDeactivated()
        compose.waitForIdle()
        return outcome
    }

    private fun shows(text: String) = compose.onNodeWithText(text).assertExists()

    /** Waits for [text]: the sync status is read on IO, which Compose's idling doesn't wait for. */
    private fun comesUp(text: String) = compose.waitUntil(5_000) {
        runCatching { compose.onNodeWithText(text).assertExists() }.isSuccess
    }

    @Test fun notPairedShowsNothing() {
        show(pair = false)
        compose.onNodeWithText("alarm", substring = true).assertDoesNotExist()
    }

    @Test fun withoutNfcShowsNothing() {
        radio.support = TapSupport.NONE
        show()
        compose.onNodeWithText("Stop Galaxy's alarm").assertDoesNotExist()
    }

    @Test fun stopsTheOtherPhonesAlarm() {
        show()
        compose.onNodeWithText("Stop Galaxy's alarm").performClick()
        shows("Touch the backs of the phones together to stop Galaxy's alarm.")
        val armed = taps.armed.value as Armed.Tap
        assertNull("not ringing", armed.ringId)

        val tap = otherPhoneReads() as TapOutcome.Tapped
        assertEquals(Action.STOP, tap.action)
        shows("Stopped Galaxy's alarm.")
        assertNull("disarmed", taps.armed.value)
        assertTrue("screen on for the repeat window", vm.state.value.keepScreenOn)
        shows("Stop Galaxy's alarm")

        // The other phone missed the last answer and touches again: answered as before.
        assertTrue(otherPhoneReads() is TapOutcome.Tapped)
        shows("Stopped Galaxy's alarm.")
    }

    @Test fun theOtherPhoneHavingChosenSnoozeSnoozes() {
        show()
        compose.onNodeWithText("Stop Galaxy's alarm").performClick()
        otherPhoneReads(Armed.Tap(paired, Action.SNOOZE, "their-ring", ByteArray(0)))
        shows("Snoozed Galaxy's alarm.")
    }

    @Test fun theOtherPhoneNotRingingSaysSo() {
        show()
        compose.onNodeWithText("Stop Galaxy's alarm").performClick()
        otherPhoneReads(Armed.Tap(paired, Action.STOP, null, ByteArray(0)))
        shows("Galaxy isn't ringing.")
        assertTrue("still waiting", taps.armed.value is Armed.Tap)
    }

    @Test fun theOtherPhonePairingSaysSo() {
        show()
        compose.onNodeWithText("Stop Galaxy's alarm").performClick()
        otherPhoneReads(Armed.Send("Pixel", PairingKeys.generate(), synced.encode()))
        shows("The other phone is pairing, not ringing.")
    }

    @Test fun saysWhenThisAlarmChangedSincePairing() {
        show()
        compose.onNodeWithText("Not synced", substring = true).assertDoesNotExist()
        runBlocking { settings.setSnoozeMinutes(settings.now().snoozeMinutes + 1) }
        compose.waitForIdle()
        comesUp("Not synced: you changed this alarm. Update Galaxy from Settings › Two phones.")
    }

    @Test fun aTapCarriesThisAlarmAndSaysWhenTheOthersChanged() {
        show()
        compose.onNodeWithText("Stop Galaxy's alarm").performClick()
        val mine = SharedAlarm.of(settings.now())
        val their = mine.copy(hour = (mine.hour + 1) % 24).syncHash()
        val tap = otherPhoneReads(Armed.Tap(paired, Action.STOP, "their-ring", their)) as TapOutcome.Tapped
        assertEquals(mine.syncHash().toList(), tap.theirAlarmHash.toList())
        compose.waitForIdle()
        comesUp("Not synced: Galaxy's alarm changed. Get it from Settings › Two phones.")
    }

    @Test fun cancelDisarms() {
        show()
        compose.onNodeWithText("Stop Galaxy's alarm").performClick()
        compose.onNodeWithText("Cancel").performClick()
        assertNull(taps.armed.value)
        shows("Stop Galaxy's alarm")
    }

    @Test fun givesUpAfterAMinute() {
        show()
        compose.onNodeWithText("Stop Galaxy's alarm").performClick()
        compose.mainClock.autoAdvance = false
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(PartnerStopViewModel.ARM_MS))
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertNull(taps.armed.value)
        shows("Stop Galaxy's alarm")
    }

    // --- hearing the other phone ring (RingBeacon) ---

    @Test fun listensWhileShown() {
        show()
        assertTrue(ble.scanning)
        assertNull("listens without advertising", ble.advertised)
    }

    @Test fun hearingTheOtherPhoneRingArmsByItselfUntilItStops() {
        show()
        ble.hear(RingToken.make(paired.key, System.currentTimeMillis(), byteArrayOf(9, 9, 9, 9)))
        compose.waitForIdle()
        assertTrue(taps.armed.value is Armed.Tap)
        shows("Galaxy's alarm is ringing. Touch the backs of the phones together to stop it.")
        assertTrue(vm.state.value.keepScreenOn)

        // Not heard for a while: it rang out, or was stopped another way.
        compose.mainClock.autoAdvance = false
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(RingBeacon.LOST_MS))
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertNull(taps.armed.value)
        shows("Stop Galaxy's alarm")
    }

    @Test fun anotherPairsRingingIsIgnored() {
        show()
        ble.hear(RingToken.make(Random.nextBytes(32), System.currentTimeMillis(), byteArrayOf(9, 9, 9, 9)))
        compose.waitForIdle()
        assertNull(taps.armed.value)
    }

    @Test fun neverDisarmsAnotherScreensArming() {
        show()
        compose.onNodeWithText("Stop Galaxy's alarm").performClick()
        // A ring starts meanwhile and arms the phone its own way.
        val ring = Armed.Tap(paired, Action.STOP, "my-ring", ByteArray(0))
        taps.arm(ring)
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(ring, taps.armed.value)
    }
}
