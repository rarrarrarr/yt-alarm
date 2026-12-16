package com.ytalarm.pair

import android.app.Activity
import android.app.Application
import android.app.KeyguardManager
import android.content.Intent
import android.os.Looper
import android.os.SystemClock
import androidx.activity.ComponentActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.io.IOException
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Driving NFC while armed: reader mode on and off in random stretches, card only when locked, and never cutting a
 * link mid-exchange. The radio is a fake that records its calls on Robolectric's clock.
 */
@RunWith(org.robolectric.RobolectricTestRunner::class)
class TapsTest {
    private val app: Application = RuntimeEnvironment.getApplication()

    private class FakeRadio(override val canQuietCard: Boolean = true) : NfcRadio {
        override var support = TapSupport.READY
        val calls = mutableListOf<Pair<String, Long>>()
        var onCard: ((CardLink) -> Unit)? = null
        private fun record(name: String) {
            calls += name to SystemClock.elapsedRealtime()
        }
        override fun readerOn(host: Activity, onCard: (CardLink) -> Unit) {
            this.onCard = onCard
            record("reader on")
        }
        override fun readerOff(host: Activity) = record("reader off")
        override fun quietCard(host: Activity) = record("quiet card")
        override fun pollingBack(host: Activity) = record("polling back")
        override fun dispatch(host: Activity, on: Boolean) = record(if (on) "dispatch on" else "dispatch off")
        fun names() = calls.map { it.first }
        fun last() = calls.last().first
    }

    private val radio = FakeRadio()
    private val taps = Taps(app, radio, Dispatchers.Unconfined)
    private val main = CoroutineScope(Dispatchers.Main)
    private val host: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    @After fun stop() = main.cancel()

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun drive(locked: Boolean = false): Job = main.launch { taps.drive(host, locked) }.also { pass(0) }

    /** Lets time pass until the loop has just turned reader mode off: a card stretch. */
    private fun untilCard() {
        while (radio.calls.lastOrNull()?.first != "quiet card") pass(1)
    }

    private fun armed() = Armed.Receive("Me", PairingKeys.generate())

    @Test fun unlockedAlternatesInRandomStretches() {
        drive()
        pass(5_000)
        val names = radio.names()
        assertEquals("reader on", names.first())
        // reader on, reader off, quiet card, polling back, reader on, ...
        val cycle = listOf("reader on", "reader off", "quiet card", "polling back")
        names.forEachIndexed { i, name -> assertEquals("call $i", cycle[i % 4], name) }
        assertTrue("${names.size} calls in 5 s", names.size in 5_000 / 300 * 2..5_000 / 100 * 2)
        val ons = radio.calls.filter { it.first == "reader on" }.map { it.second }
        val offs = radio.calls.filter { it.first == "reader off" }.map { it.second }
        ons.zip(offs).forEach { (on, off) -> assertTrue("on for ${off - on} ms", off - on in 100..300) }
        offs.zip(ons.drop(1)).forEach { (off, on) -> assertTrue("off for ${on - off} ms", on - off in 100..300) }
    }

    @Test fun olderPhonesAlternateWithoutTurningPollingOff() {
        val older = FakeRadio(canQuietCard = false)
        val t = Taps(app, older, Dispatchers.Unconfined)
        main.launch { t.drive(host, false) }
        pass(2_000)
        assertEquals(setOf("reader on", "reader off"), older.names().toSet())
    }

    @Test fun lockedIsCardOnly() {
        val job = drive(locked = true)
        pass(5_000)
        assertEquals(listOf("quiet card"), radio.names())
        job.cancel()
        pass(0)
        assertEquals(listOf("quiet card", "polling back"), radio.names())
    }

    @Test fun stoppingTurnsReaderModeOff() {
        val job = drive()
        pass(50) // in the first reader stretch
        job.cancel()
        pass(0)
        assertEquals(listOf("reader on", "reader off"), radio.names())
    }

    @Test fun aCardExchangeKeepsReaderModeOffUntilTheLinkEnds() {
        drive()
        untilCard()
        taps.cardCommand(Apdu.SELECT)
        val busyFrom = SystemClock.elapsedRealtime()
        pass(1_000)
        assertEquals("still a card mid-exchange", "quiet card", radio.last())
        taps.cardDeactivated()
        pass(WAIT)
        assertEquals("polling back", radio.calls[radio.calls.size - 2].first)
        assertEquals("reader on", radio.last())
        assertTrue(radio.calls.last().second - busyFrom >= 1_000)
    }

    @Test fun aCardExchangeThatNeverEndsHoldsTheLoopOnlySoLong() {
        drive()
        untilCard()
        taps.cardCommand(Apdu.SELECT)
        val busyFrom = SystemClock.elapsedRealtime()
        pass(Taps.CARD_BUSY_MS + WAIT)
        assertEquals("reader on", radio.last())
        assertTrue(radio.calls.last().second - busyFrom >= Taps.CARD_BUSY_MS)
    }

    @Test fun stoppingMidCardExchangeWaitsForTheLinkToEnd() {
        val job = drive()
        untilCard()
        taps.cardCommand(Apdu.SELECT)
        job.cancel()
        pass(500)
        assertEquals("NFC left alone mid-exchange", "quiet card", radio.last())
        taps.cardDeactivated()
        pass(WAIT)
        assertEquals("polling back", radio.last())
    }

    @Test fun aReadKeepsReaderModeOnUntilItEnds() {
        taps.arm(Armed.Tap(TapBench.pairedPhones().first, Action.STOP, null, ByteArray(0)))
        drive()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        // A card found in the first reader stretch, whose exchange takes a while (on a binder thread, as NFC calls back).
        val reading = Thread {
            radio.onCard!!(
                CardLink {
                    entered.countDown()
                    release.await(5, TimeUnit.SECONDS)
                    throw IOException("gone")
                },
            )
        }.apply { start() }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        pass(1_000)
        assertEquals("reader mode stays on mid-read", listOf("reader on"), radio.names())
        release.countDown()
        reading.join()
        pass(WAIT)
        assertEquals("reader off", radio.names()[1])
    }

    @Test fun aReadRunsTheExchangeAndReportsIt() {
        val outcomes = mutableListOf<TapOutcome>()
        main.launch { taps.outcomes.collect { outcomes += it } }
        taps.arm(armed())
        drive()
        val other = TapCard({ Armed.Send("Other", PairingKeys.generate(), TapBench.alarm(10)) }, {}, { 0L })
        radio.onCard!!(CardLink(other::process))
        pass(0)
        val paired = outcomes.single() as TapOutcome.Paired
        assertEquals("Other", paired.pair.name)
        assertArrayEquals(TapBench.alarm(10), paired.alarm)
    }

    @Test fun aReadWhileDisarmedDoesNothing() {
        drive()
        var sent = 0
        radio.onCard!!(CardLink { sent++; ByteArray(0) })
        assertEquals(0, sent)
    }

    @Test fun theCardAnswersAsArmed() {
        assertArrayEquals(byteArrayOf(TapProtocol.VERSION.toByte(), Mode.NONE.code.toByte()), Apdu.body(taps.cardCommand(Apdu.SELECT)))
        taps.cardDeactivated()
        taps.arm(armed())
        assertArrayEquals(byteArrayOf(TapProtocol.VERSION.toByte(), Mode.RECEIVE.code.toByte()), Apdu.body(taps.cardCommand(Apdu.SELECT)))
        taps.cardDeactivated()
        taps.disarm()
        assertArrayEquals(byteArrayOf(TapProtocol.VERSION.toByte(), Mode.NONE.code.toByte()), Apdu.body(taps.cardCommand(Apdu.SELECT)))
    }

    @Test fun anAttachedScreenDrivesOnlyWhileArmedAndResumed() {
        val screen = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        taps.attach(screen.get())
        pass(1_000)
        assertEquals("not armed: no NFC calls", emptyList<String>(), radio.names())

        taps.arm(armed())
        pass(1_000)
        assertEquals(listOf("dispatch on", "reader on"), radio.names().take(2))

        taps.disarm()
        pass(WAIT)
        assertEquals("dispatch off", radio.last())
        val before = radio.calls.size
        pass(1_000)
        assertEquals(before, radio.calls.size)

        taps.arm(armed())
        pass(1_000)
        screen.pause()
        pass(WAIT)
        assertEquals("dispatch off", radio.names().last { it.startsWith("dispatch") })
        assertFalse(radio.names().takeLast(2).contains("reader on"))
        val paused = radio.calls.size
        pass(1_000)
        assertEquals("nothing while paused", paused, radio.calls.size)
    }

    @Test fun anAttachedScreenGoesCardOnlyWhenLocked() {
        val screen = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        taps.attach(screen.get())
        taps.arm(armed())
        pass(1_000)
        assertFalse(taps.locked.value)

        shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
        app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        pass(WAIT)
        assertTrue(taps.locked.value)
        val locked = radio.calls.size
        pass(2_000)
        assertEquals("quiet card", radio.last())
        assertFalse("no reading while locked", radio.names().drop(locked).contains("reader on"))

        shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(false)
        app.sendBroadcast(Intent(Intent.ACTION_USER_PRESENT))
        pass(1_000)
        assertFalse(taps.locked.value)
        assertTrue(radio.names().drop(locked).contains("reader on"))
        screen.pause()
    }

    @Test fun withoutNfcAScreenDoesNothing() {
        radio.support = TapSupport.NONE
        val screen = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        taps.attach(screen.get())
        taps.arm(armed())
        pass(1_000)
        assertEquals(emptyList<String>(), radio.names())
        screen.pause()
    }

    private companion object {
        /** Enough for the loop to notice a change: its waits poll every 20 ms. */
        const val WAIT = 50L
    }
}
