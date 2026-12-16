package com.ytalarm.pair

import android.app.Application
import android.app.KeyguardManager
import android.content.Intent
import android.os.Looper
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import com.ytalarm.alarm.AlarmService
import com.ytalarm.alarm.Ringing
import com.ytalarm.alarm.WalkToStop
import com.ytalarm.alarmlog.AlarmLog
import com.ytalarm.alarmlog.LogKind
import com.ytalarm.awaitAppWork
import com.ytalarm.hiltFor
import com.ytalarm.now
import com.ytalarm.settings.AlarmSettingsRepository
import com.ytalarm.ui.ring.RingActivity
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.android.testing.UninstallModules
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.time.Duration
import javax.inject.Inject
import kotlin.random.Random

/**
 * Stopping a ring by tapping the paired phone (TapStop): the ring arms the phone, and the other phone is a TapReader
 * reading this one's card (Taps), as when this phone ends up the card. The ring screen is the real one.
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
@UninstallModules(NfcModule::class, BleModule::class)
class TapStopTest {
    @get:Rule(order = 0) val hilt = hiltFor(this)
    private val radio = FakeRadio()
    @BindValue @JvmField val nfc: NfcRadio = radio
    private val ble = FakeBle()
    @BindValue @JvmField val bluetooth: BleRadio = ble
    @Inject lateinit var settings: AlarmSettingsRepository
    @Inject lateinit var ringing: Ringing
    @Inject lateinit var walk: WalkToStop
    @Inject lateinit var taps: Taps
    @Inject lateinit var pairs: PairStore
    @Inject lateinit var log: AlarmLog
    @Inject lateinit var sync: PairSync
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    private val app: Application = RuntimeEnvironment.getApplication()
    private var screen: ActivityController<RingActivity>? = null
    private val paired = PairedPhone("Galaxy", Random.nextBytes(32))

    private val sensors = app.getSystemService(android.hardware.SensorManager::class.java)

    // Walk to stop needs a sensor to ask for steps.
    @Before fun giveAccelerometer() = shadowOf(sensors).addSensor(
        org.robolectric.shadows.SensorBuilder.newBuilder().setType(android.hardware.Sensor.TYPE_ACCELEROMETER).build(),
    )

    @After fun cleanUp() {
        ringing.current?.stopAlarm()
        awaitAppWork()
        screen?.let { if (!it.get().isDestroyed) it.pause().stop().destroy() }
    }

    private val synced = SharedAlarm(
        enabled = true, hour = 7, minute = 0, days = java.time.DayOfWeek.entries.toSet(),
        wakeVideo = SharedVideo("aaaaaaaaaaa", null), shuffle = false, shuffleList = emptyList(),
        snoozeMinutes = 8, walkToStop = false, walkSteps = 6, walkEscape = false, walkToSnooze = false,
    )

    private fun pair() = runBlocking { pairs.save(paired, synced) }

    private fun ring(): AlarmService {
        val service = Robolectric.buildService(AlarmService::class.java, Intent(app, AlarmService::class.java))
            .create().startCommand(0, 1)
        awaitAppWork()
        return service.get()
    }

    private fun openScreen(): RingActivity {
        screen = Robolectric.buildActivity(RingActivity::class.java, AlarmService.ringIntent(app)).setup()
        shadowOf(Looper.getMainLooper()).idle()
        return screen!!.get()
    }

    /** The other phone, paired with this one, touches it and reads it; this phone answers as a card. */
    private fun otherPhoneTaps(
        pair: PairedPhone = paired,
        action: Action = Action.STOP,
        hash: ByteArray = ByteArray(0),
    ): TapOutcome {
        val outcome = TapReader.exchange(Armed.Tap(pair, action, "their-ring", hash), CardLink(taps::cardCommand))
        taps.cardDeactivated()
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
        return outcome
    }

    private fun shows(text: String) = compose.onNode(hasText(text, substring = true)).assertExists()

    private fun stoppedHow(): Any? {
        awaitAppWork()
        return runBlocking { log.recent() }.single { it.kind == LogKind.STOPPED }.detail["how"]
    }

    @Test fun notPairedIsNotArmed() {
        ring()
        openScreen()
        assertNull(taps.armed.value)
        compose.onNode(hasText("touch", substring = true)).assertDoesNotExist()
    }

    @Test fun aTapStopsTheRingAndTheScreenStaysUpAWhile() {
        pair()
        val s = ring()
        val ringScreen = openScreen()
        val armed = taps.armed.value as Armed.Tap
        assertEquals(paired, armed.pair)
        assertEquals(s.ringId, armed.ringId)
        shows("Or touch the backs of the phones together")

        assertTrue(otherPhoneTaps() is TapOutcome.Tapped)
        assertNull(ringing.current)
        assertEquals("tap", stoppedHow())
        assertNull("disarmed", taps.armed.value)
        assertTrue(ringing.tapWindow)
        assertFalse(ringScreen.isFinishing)
        shows("Stopped by touching the phones")

        // The other phone missed the last answer and touches again: the card answers it as before.
        val again = otherPhoneTaps() as TapOutcome.Tapped
        assertEquals(Action.STOP, again.action)

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(TapProtocol.REPEAT_MS))
        assertFalse(ringing.tapWindow)
        assertTrue(ringScreen.isFinishing)
    }

    @Test fun closeEndsTheScreenEarly() {
        pair()
        ring()
        val ringScreen = openScreen()
        otherPhoneTaps()
        compose.onNode(hasText("Close") and hasClickAction()).performClick()
        assertTrue(ringScreen.isFinishing)
    }

    @Test fun anotherPairsTapDoesNothing() {
        pair()
        val s = ring()
        openScreen()
        assertEquals(TapOutcome.NotPaired, otherPhoneTaps(PairedPhone("Stranger", Random.nextBytes(32))))
        assertSame(s, ringing.current)
    }

    @Test fun aTapStopsWithStepsLeft() {
        runBlocking { settings.setWalkToStop(true) }
        pair()
        ring()
        openScreen()
        assertFalse(ringing.stopAllowed)
        otherPhoneTaps()
        assertNull(ringing.current)
        assertEquals("tap", stoppedHow())
    }

    @Test fun tappingNeedsWalkingTooWaitsForTheSteps() {
        runBlocking {
            settings.setWalkToStop(true)
            settings.setWalkSteps(2)
            settings.setWalkToTap(true)
        }
        pair()
        val s = ring()
        openScreen()
        otherPhoneTaps()
        assertSame("still ringing", s, ringing.current)
        shows("Phones touched. The alarm stops once you've walked the steps.")
        walk.stepTaken()
        assertNotNull(ringing.current)
        walk.stepTaken()
        assertNull(ringing.current)
        assertEquals("tap", stoppedHow())
    }

    private fun click(text: String) = compose.onNode(hasText(text) and hasClickAction()).performClick()

    /** Snoozed: nothing rings, and the alarm comes again after the snooze length. */
    private fun assertSnoozed() {
        awaitAppWork()
        assertNull(ringing.current)
        assertTrue(settings.now().snoozedUntil > System.currentTimeMillis() + 7 * 60_000)
    }

    // --- snoozing ---

    @Test fun snoozeChoosesWhatTheTapDoesAndBothSnooze() {
        pair()
        val s = ring()
        openScreen()
        click("Snooze 8 min")
        assertSame("still ringing", s, ringing.current)
        assertEquals(Action.SNOOZE, (taps.armed.value as Armed.Tap).action)
        shows("Touch the backs of the phones together to snooze both for 8 min.")

        val tap = otherPhoneTaps() as TapOutcome.Tapped
        assertEquals("the other phone, which chose stop, snoozes too", Action.SNOOZE, tap.action)
        assertSnoozed()
        assertEquals("tap snooze", stoppedHow())
        assertTrue(ringing.tapWindow)
        shows("Snoozed by touching the phones")
    }

    @Test fun theOtherPhoneChoosingSnoozeSnoozesThisOne() {
        pair()
        ring()
        openScreen()
        otherPhoneTaps(action = Action.SNOOZE)
        assertSnoozed()
        assertEquals("tap snooze", stoppedHow())
    }

    @Test fun justThisPhoneSnoozesAlone() {
        pair()
        ring()
        openScreen()
        click("Snooze 8 min")
        click("Just this phone")
        assertSnoozed()
        assertEquals("snooze", stoppedHow())
        assertFalse(ringing.tapWindow)
    }

    @Test fun aSnoozeTapWaitsForTheStepsWhenTappingNeedsThem() {
        runBlocking {
            settings.setWalkToStop(true)
            settings.setWalkSteps(1)
            settings.setWalkToTap(true)
        }
        pair()
        val s = ring()
        openScreen()
        otherPhoneTaps(action = Action.SNOOZE)
        assertSame("still ringing", s, ringing.current)
        shows("Phones touched. The alarm snoozes once you've walked the steps.")
        assertFalse("a snooze tap doesn't allow STOP", ringing.stopAllowed)
        walk.stepTaken()
        assertSnoozed()
    }

    // --- the other phone ringing too (RingBeacon) ---

    /** The scan hears the paired phone ringing. */
    private fun partnerRings() {
        ble.hear(RingToken.make(paired.key, System.currentTimeMillis(), byteArrayOf(9, 9, 9, 9)))
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }

    private fun pass(ms: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        compose.waitForIdle()
    }

    @Test fun aPairedRingAdvertisesAndScans() {
        pair()
        val s = ring()
        val token = ble.advertised!!
        assertTrue("the partner knows it", RingToken.isPartners(paired.key, token, System.currentTimeMillis(), byteArrayOf(9, 9, 9, 9)))
        assertTrue(ble.scanning)
        s.stopAlarm()
        assertNull(ble.advertised)
        assertFalse(ble.scanning)
    }

    @Test fun notPairedNeitherAdvertisesNorScans() {
        ring()
        assertNull(ble.advertised)
        assertFalse(ble.scanning)
    }

    @Test fun withThePartnerRingingOnlyATapStops() {
        pair()
        val s = ring()
        openScreen()
        assertTrue("not heard yet: STOP works", ringing.stopAllowed)
        partnerRings()
        assertTrue(ringing.tapNeeded)
        assertFalse(ringing.stopAllowed)
        assertFalse("the notification's Snooze too", ringing.snoozeAloneAllowed)
        compose.onNode(hasText("Touch the phones") and hasClickAction()).assertExists()
        shows("The other phone is ringing too. Touch the backs of the phones together to stop both.")

        // Snooze still chooses snooze for the tap, but no longer snoozes this phone alone.
        click("Snooze 8 min")
        click("Just this phone")
        assertSame("still ringing", s, ringing.current)

        otherPhoneTaps()
        assertSnoozed()
    }

    @Test fun ownAdvertIsntThePartner() {
        pair()
        ring()
        ble.hear(ble.advertised!!)
        assertFalse(ringing.tapNeeded)
    }

    @Test fun thePartnerUnheardForTenSecondsLetsStopWorkAgain() {
        pair()
        ring()
        openScreen()
        partnerRings()
        pass(RingBeacon.LOST_MS - 1_000)
        partnerRings() // one advert missed, then heard again
        pass(RingBeacon.LOST_MS - 1_000)
        assertFalse(ringing.stopAllowed)
        pass(2_000)
        assertTrue(ringing.stopAllowed)
        shows("STOP")
    }

    @Test fun withNfcOffTheTapIsntNeeded() {
        pair()
        ring()
        openScreen()
        radio.support = TapSupport.OFF
        partnerRings()
        assertFalse(ringing.tapNeeded)
        assertTrue(ringing.stopAllowed)
    }

    // --- keeping the alarms the same (PairSync) ---

    @Test fun eachTapComparesTheAlarms() {
        // Paired with this phone's alarm as it is: synced.
        val mine = SharedAlarm.of(settings.now())
        runBlocking { pairs.save(paired, mine) }
        ring()
        val armed = taps.armed.value as Armed.Tap
        assertEquals("this phone's alarm, for the other to compare", mine.syncHash().toList(), armed.alarmHash.toList())

        // The other phone's hour changed since.
        val tap = otherPhoneTaps(hash = mine.copy(hour = (mine.hour + 1) % 24).syncHash()) as TapOutcome.Tapped
        assertEquals(mine.syncHash().toList(), tap.theirAlarmHash.toList())
        awaitAppWork()
        assertEquals(SyncStatus.THEIRS_CHANGED, runBlocking { sync.status() })
    }

    @Test fun eachTapIsLoggedWithBothRings() {
        pair()
        val s = ring()
        openScreen()
        otherPhoneTaps()
        awaitAppWork()
        val tap = runBlocking { log.recent() }.single { it.kind == LogKind.TAP }
        assertEquals("under this phone's ring", s.ringId, tap.ring)
        assertEquals("tapped", tap.detail["result"])
        assertEquals("card", tap.detail["role"])
        assertEquals("their-ring", tap.detail["theirRing"])
        assertEquals("stop", tap.detail["action"])
        assertTrue(tap.detail["ms"] is Long)
    }

    @Test fun lockedSaysToUnlockOne() {
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
        pair()
        ring()
        openScreen()
        shows("unlock one of them")
        compose.onNode(hasText("Unlock") and hasClickAction()).assertExists()
    }

    @Test fun withoutNfcNothingIsArmed() {
        radio.support = TapSupport.NONE
        pair()
        ring()
        openScreen()
        assertNull(taps.armed.value)
    }
}
