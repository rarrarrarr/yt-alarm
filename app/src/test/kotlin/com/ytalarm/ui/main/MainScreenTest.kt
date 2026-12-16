package com.ytalarm.ui.main

import org.robolectric.annotation.Config
import javax.inject.Inject
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.android.testing.HiltAndroidTest
import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlinx.coroutines.Dispatchers
import java.io.File
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Locale
import com.ytalarm.alarm.AlarmRules
import com.ytalarm.alarm.AlarmScheduler
import com.ytalarm.settings.AlarmSettingsRepository
import com.ytalarm.ui.THUMBNAIL_TAG
import com.ytalarm.ui.YtAlarmTheme
import com.ytalarm.videos.Downloads
import com.ytalarm.videos.VideoFiles
import com.ytalarm.videos.VideoLibrary
import com.ytalarm.hiltFor
import com.ytalarm.saved
import com.ytalarm.now
import com.ytalarm.pair.PairStore
import com.ytalarm.pair.PairSync
import com.ytalarm.pair.RingBeacon
import com.ytalarm.pair.Taps
import com.ytalarm.awaitIo
import com.ytalarm.ioIdling

/** The main screen, its wake-up video card and the picker sheet, in Robolectric. */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
class MainScreenTest {
    @get:Rule(order = 0) val hilt = hiltFor(this)
    @Inject lateinit var settings: AlarmSettingsRepository
    @Inject lateinit var scheduler: AlarmScheduler
    @Inject lateinit var library: VideoLibrary
    @Inject lateinit var downloads: Downloads
    @Inject lateinit var taps: Taps
    @Inject lateinit var pairs: PairStore
    @Inject lateinit var beacon: RingBeacon
    @Inject lateinit var sync: PairSync
    @get:Rule(order = 1) val compose = createComposeRule()
    private val app: Context = ApplicationProvider.getApplicationContext()

    @Before fun setUp() {
        // Adding a video, Try again and Set alarm queue downloads.
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        // Compose's idling waits for the settings' reads and writes too, which run on IO.
        compose.registerIdlingResource(ioIdling())
    }

    // Re-reads on the main thread (not IO), so that Compose's idling waits for them.
    private fun show() {
        val vm = MainViewModel(app as Application, SavedStateHandle(), System::currentTimeMillis, Dispatchers.Main, settings, scheduler, library, downloads)
        val partner = PartnerStopViewModel(taps, pairs, beacon, sync)
        compose.setContent { YtAlarmTheme { MainScreen(openSettings = {}, vm = vm, partner = partner) } }
    }

    @Test fun setAlarmTurnOffAndTest() {
        show()
        compose.onNodeWithText("Alarm off").assertExists()

        compose.onNodeWithText("Set alarm").performScrollTo().performClick()
        assertTrue(settings.now().enabled)
        compose.onNodeWithText("Alarm set for", substring = true).assertExists()

        compose.onNodeWithText("Turn off").performScrollTo().performClick()
        assertFalse(settings.now().enabled)
        compose.onNodeWithText("Alarm off").assertExists()

        compose.onNodeWithText("Test in 10 s").performScrollTo().performClick()
        compose.onNodeWithText("Test alarm in 10 seconds", substring = true).assertExists()
    }

    @Test fun daysTappedAreSetWithSetAlarm() {
        runBlocking { scheduler.enable(6, 45) }
        show()
        compose.onNodeWithText("Every day").assertExists()
        compose.onNodeWithContentDescription("Saturday").assertIsOn().performClick()
        compose.onNodeWithContentDescription("Sunday").performClick()
        compose.onNodeWithContentDescription("Saturday").assertIsOff()
        compose.onNodeWithText("Weekdays").assertExists()
        compose.onNodeWithText(" · Not set yet").assertExists()
        // Not saved until Set alarm, as a time picked isn't.
        assertEquals(AlarmRules.EVERY_DAY, settings.now().days)

        compose.onNodeWithText("Set alarm").performScrollTo().performClick()
        assertEquals(DayOfWeek.entries.toSet() - DayOfWeek.SATURDAY - DayOfWeek.SUNDAY, settings.now().days)
        compose.onNodeWithText(" · Not set yet").assertDoesNotExist()
    }

    @Test fun noDaysPickedTurnsSetAlarmOff() {
        show()
        DayOfWeek.entries.forEach { compose.onNodeWithContentDescription(it.getDisplayName(TextStyle.FULL, Locale.US)).performClick() }
        compose.onNodeWithText("No days picked").assertExists()
        compose.onNodeWithText("Set alarm").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText("Pick at least one day", substring = true).assertExists()
        assertFalse(settings.now().enabled)
    }

    @Test fun testMessageGoesOnceTheTestAlarmHasRung() {
        runBlocking { scheduler.enable(6, 45) }
        var clock = System.currentTimeMillis()
        val vm = MainViewModel(app as Application, SavedStateHandle(), { clock }, Dispatchers.Main, settings, scheduler, library, downloads)
        val partner = PartnerStopViewModel(taps, pairs, beacon, sync)
        compose.setContent { YtAlarmTheme { MainScreen(openSettings = {}, vm = vm, partner = partner) } }

        compose.onNodeWithText("Test in 10 s").performScrollTo().performClick()
        compose.onNodeWithText("Test alarm in 10 seconds", substring = true).assertExists()
        // Back from the ring screen after STOP, the test alarm's time gone by.
        clock += 11_000
        compose.runOnIdle { vm.onResume() }
        compose.onNodeWithText("Alarm on: every day at 06:45").assertExists()
    }

    @Test fun showsChangesMadeElsewhereAtOnce() {
        runBlocking { scheduler.enable(6, 45) }
        show()
        compose.onNodeWithText("Alarm on: every day at 06:45").assertExists()
        // As the ring screen's Snooze does, while this screen is open behind it.
        runBlocking { scheduler.snooze() }
        compose.onNodeWithText("Snoozed until", substring = true).assertExists()
        // A download failing, written from the download's own thread.
        val id = settings.now().wakeVideo
        Thread {
            runBlocking { library.add(id) }
            runBlocking { library.update(library.get(id)!!.copy(state = VideoLibrary.State.FAILED, error = "Video unavailable")) }
        }.apply { start(); join() }
        compose.onNodeWithText("Couldn't save the video: Video unavailable").assertExists()
    }

    /**
     * With another screen in front (Settings) nothing collects the state, yet a change made there is read at once:
     * coming back shows it from the first frame, never the old state first.
     */
    @Test fun changesAreReadWhileAnotherScreenIsInFront() {
        val vm = MainViewModel(app as Application, SavedStateHandle(), System::currentTimeMillis, Dispatchers.Main, settings, scheduler, library, downloads)
        assertFalse(vm.state.value.alarm.enabled)
        runBlocking { scheduler.enable(6, 45) }
        // The re-read the change starts runs on the main thread, then reads on IO: idle until both are done.
        compose.waitForIdle()
        assertTrue(vm.state.value.alarm.enabled)
        assertEquals(6, vm.state.value.hour)
    }

    @Test fun cardShowsTheThumbnailOnceTheVideoIsSaved() {
        val id = settings.now().wakeVideo
        runBlocking { library.add(id) }
        show()
        compose.onNodeWithTag(THUMBNAIL_TAG).assertDoesNotExist()
        // The download finishing: files moved into place, then the list updated (as Downloads.save).
        val dir = VideoFiles.dir(app, id).apply { mkdirs() }
        File(dir, VideoFiles.VIDEO).writeBytes(ByteArray(10))
        File(dir, VideoFiles.THUMB).outputStream().use {
            Bitmap.createBitmap(16, 9, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 90, it)
        }
        runBlocking { library.update(library.get(id)!!) }
        // The thumbnail is read through AppIo, which ioIdling waits for: no polling.
        compose.waitForIdle()
        compose.onNodeWithTag(THUMBNAIL_TAG).assertExists()
    }

    @Test fun clockShowsTheAlarmTimeAndOpensThePicker() {
        runBlocking { scheduler.enable(6, 45) }
        show()
        // The phone's 12- or 24-hour style: Robolectric's is 12-hour.
        val clock = compose.onNodeWithContentDescription("Alarm time 6:45 AM. Tap to change the time")
        clock.assertIsDisplayed()
        compose.onNodeWithText("Alarm on: every day at 06:45").assertExists()

        clock.performClick()
        compose.onNodeWithText("Alarm time").assertIsDisplayed()
        compose.onNodeWithContentDescription("Type the time").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Alarm time").assertDoesNotExist()
    }

    @Test fun cardSaysWhenSavingIsOff() {
        runBlocking { settings.setSaveVideos(false) }
        show()
        compose.onNodeWithText("Streams from YouTube. Saving videos on the phone is off in Settings.").assertExists()
    }

    @Test fun cardShowsAFailedSaveAndTriesAgain() {
        val id = settings.now().wakeVideo
        runBlocking { library.add(id) }
        runBlocking { library.update(library.get(id)!!.copy(state = VideoLibrary.State.FAILED, error = "Video unavailable")) }
        show()
        compose.onNodeWithText("Couldn't save the video: Video unavailable").assertExists()

        compose.onNodeWithText("Try again").performScrollTo().performClick()
        awaitIo()
        assertEquals(VideoLibrary.State.SAVING, runBlocking { library.get(id) }!!.state)
        compose.onNodeWithText("Waiting to save for offline play (on Wi-Fi)").assertExists()
    }

    @Test fun pickerAddsAVideoAndRefusesWhatIsntALink() {
        show()
        compose.onNodeWithText("Change").performClick()
        compose.onNodeWithText("Add a video").assertIsDisplayed()

        compose.onNodeWithContentDescription("Add a video").performTextInput("not a link")
        compose.onNodeWithText("Add").performClick()
        compose.onNodeWithText("That doesn't look like a YouTube link").assertExists()

        compose.onNodeWithContentDescription("Add a video").performTextInput("https://youtu.be/abcdefghijk")
        compose.onNodeWithText("Add").performClick()
        compose.onNodeWithText("That doesn't look like a YouTube link").assertDoesNotExist()
        // Shuffle off: it's the new wake-up video, waiting to be saved, so it can't be picked yet.
        assertEquals("abcdefghijk", settings.now().wakeVideo)
        compose.onNode(hasText("youtu.be/abcdefghijk") and hasText("Waiting to save")).assertIsNotEnabled()
        // The card behind the sheet shows it at once too: it follows the video list, not a timer.
        compose.onAllNodesWithText("youtu.be/abcdefghijk").assertCountEquals(2)
    }

    @Test fun pickerChoosesAnyVideoWhenSavingIsOff() {
        runBlocking { settings.setSaveVideos(false) }
        runBlocking { settings.setVideo("aaaaaaaaaaa") }
        runBlocking { library.add("bbbbbbbbbbb") }
        show()
        compose.onNodeWithText("Change").performClick()
        compose.onNodeWithText("Your videos").assertExists()
        compose.onNodeWithText("Shuffle").assertDoesNotExist()

        compose.onNodeWithText("youtu.be/bbbbbbbbbbb").performScrollTo().performClick()
        assertEquals("bbbbbbbbbbb", settings.now().wakeVideo)
        // The picker's row (the card behind the sheet now shows the same title).
        compose.onNode(hasText("youtu.be/bbbbbbbbbbb") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected))
            .assertIsSelected()
    }

    @Test fun pickerWontPickAVideoNotSavedYet() {
        runBlocking { settings.setVideo("aaaaaaaaaaa") }
        runBlocking { library.add("bbbbbbbbbbb") }
        show()
        compose.onNodeWithText("Change").performClick()
        compose.onNodeWithText("Saved on this phone").assertExists()
        compose.onNodeWithText("youtu.be/bbbbbbbbbbb").assertIsNotEnabled()
    }

    @Test fun pickerTurnsShuffleOn() {
        show()
        compose.onNodeWithText("Change").performClick()
        compose.onNodeWithText("A different saved video each morning").performClick()
        assertTrue(settings.now().shuffle)
        compose.onNodeWithText("In the shuffle", substring = true).assertExists()
    }
}
