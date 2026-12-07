package com.ytalarm

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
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

/** The main screen, its wake-up video card and the picker sheet, in Robolectric. */
@RunWith(RobolectricTestRunner::class)
class MainScreenTest {
    @get:Rule val compose = createComposeRule()
    private val app: Context = ApplicationProvider.getApplicationContext()

    @Before fun setUp() {
        // Adding a video, Try again and Set alarm queue downloads.
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        // Compose's idling waits for the settings' reads and writes too, which run on IO.
        compose.registerIdlingResource(settingsIdling(app))
    }

    // Re-reads on the main thread (not IO), so that Compose's idling waits for them.
    private fun show() {
        val vm = MainViewModel(app as Application, SavedStateHandle(), System::currentTimeMillis, Dispatchers.Main)
        compose.setContent { YtAlarmTheme { MainScreen(openSettings = {}, vm = vm) } }
    }

    @Test fun setAlarmTurnOffAndTest() {
        show()
        compose.onNodeWithText("Alarm off").assertExists()

        compose.onNodeWithText("Set alarm (daily)").performScrollTo().performClick()
        assertTrue(settingsNow(app).enabled)
        compose.onNodeWithText("Alarm set for", substring = true).assertExists()

        compose.onNodeWithText("Turn off").performScrollTo().performClick()
        assertFalse(settingsNow(app).enabled)
        compose.onNodeWithText("Alarm off").assertExists()

        compose.onNodeWithText("Test in 10 s").performScrollTo().performClick()
        compose.onNodeWithText("Test alarm in 10 seconds", substring = true).assertExists()
    }

    @Test fun testMessageGoesOnceTheTestAlarmHasRung() {
        runBlocking { AlarmScheduler.enable(app, 6, 45) }
        var clock = System.currentTimeMillis()
        val vm = MainViewModel(app as Application, SavedStateHandle(), { clock }, Dispatchers.Main)
        compose.setContent { YtAlarmTheme { MainScreen(openSettings = {}, vm = vm) } }

        compose.onNodeWithText("Test in 10 s").performScrollTo().performClick()
        compose.onNodeWithText("Test alarm in 10 seconds", substring = true).assertExists()
        // Back from the ring screen after STOP, the test alarm's time gone by.
        clock += 11_000
        compose.runOnIdle { vm.onResume() }
        compose.onNodeWithText("Alarm on: every day at 06:45").assertExists()
    }

    @Test fun showsChangesMadeElsewhereAtOnce() {
        runBlocking { AlarmScheduler.enable(app, 6, 45) }
        show()
        compose.onNodeWithText("Alarm on: every day at 06:45").assertExists()
        // As the ring screen's Snooze does, while this screen is open behind it.
        runBlocking { AlarmScheduler.snooze(app) }
        compose.onNodeWithText("Snoozed until", substring = true).assertExists()
        // A download failing, written from the download's own thread.
        val id = settingsNow(app).wakeVideo
        Thread {
            VideoLibrary.add(app, id)
            VideoLibrary.update(app, VideoLibrary.get(app, id)!!.copy(state = VideoLibrary.State.FAILED, error = "Video unavailable"))
        }.apply { start(); join() }
        compose.onNodeWithText("Couldn't save the video: Video unavailable").assertExists()
    }

    @Test fun cardShowsTheThumbnailOnceTheVideoIsSaved() {
        val id = settingsNow(app).wakeVideo
        VideoLibrary.add(app, id)
        show()
        compose.onNodeWithTag(THUMBNAIL_TAG).assertDoesNotExist()
        // The download finishing: files moved into place, then the list updated (as Downloads.save).
        val dir = VideoFiles.dir(app, id).apply { mkdirs() }
        File(dir, VideoFiles.VIDEO).writeBytes(ByteArray(10))
        File(dir, VideoFiles.THUMB).outputStream().use {
            Bitmap.createBitmap(16, 9, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 90, it)
        }
        VideoLibrary.update(app, VideoLibrary.get(app, id)!!)
        compose.waitUntil(5_000) { compose.onAllNodesWithTag(THUMBNAIL_TAG).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun clockShowsTheAlarmTimeAndOpensThePicker() {
        runBlocking { AlarmScheduler.enable(app, 6, 45) }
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
        runBlocking { AlarmScheduler.setSaveVideos(app, false) }
        show()
        compose.onNodeWithText("Streams from YouTube. Saving videos on the phone is off in Settings.").assertExists()
    }

    @Test fun cardShowsAFailedSaveAndTriesAgain() {
        val id = settingsNow(app).wakeVideo
        VideoLibrary.add(app, id)
        VideoLibrary.update(app, VideoLibrary.get(app, id)!!.copy(state = VideoLibrary.State.FAILED, error = "Video unavailable"))
        show()
        compose.onNodeWithText("Couldn't save the video: Video unavailable").assertExists()

        compose.onNodeWithText("Try again").performScrollTo().performClick()
        assertEquals(VideoLibrary.State.SAVING, VideoLibrary.get(app, id)!!.state)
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
        assertEquals("abcdefghijk", settingsNow(app).wakeVideo)
        compose.onNode(hasText("youtu.be/abcdefghijk") and hasText("Waiting to save")).assertIsNotEnabled()
        // The card behind the sheet shows it at once too: it follows the video list, not a timer.
        compose.onAllNodesWithText("youtu.be/abcdefghijk").assertCountEquals(2)
    }

    @Test fun pickerChoosesAnyVideoWhenSavingIsOff() {
        runBlocking { AlarmScheduler.setSaveVideos(app, false) }
        runBlocking { AlarmScheduler.setVideo(app, "aaaaaaaaaaa") }
        VideoLibrary.add(app, "bbbbbbbbbbb")
        show()
        compose.onNodeWithText("Change").performClick()
        compose.onNodeWithText("Your videos").assertExists()
        compose.onNodeWithText("Shuffle").assertDoesNotExist()

        compose.onNodeWithText("youtu.be/bbbbbbbbbbb").performScrollTo().performClick()
        assertEquals("bbbbbbbbbbb", settingsNow(app).wakeVideo)
        // The picker's row (the card behind the sheet now shows the same title).
        compose.onNode(hasText("youtu.be/bbbbbbbbbbb") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected))
            .assertIsSelected()
    }

    @Test fun pickerWontPickAVideoNotSavedYet() {
        runBlocking { AlarmScheduler.setVideo(app, "aaaaaaaaaaa") }
        VideoLibrary.add(app, "bbbbbbbbbbb")
        show()
        compose.onNodeWithText("Change").performClick()
        compose.onNodeWithText("Saved on this phone").assertExists()
        compose.onNodeWithText("youtu.be/bbbbbbbbbbb").assertIsNotEnabled()
    }

    @Test fun pickerTurnsShuffleOn() {
        show()
        compose.onNodeWithText("Change").performClick()
        compose.onNodeWithText("A different saved video each morning").performClick()
        assertTrue(settingsNow(app).shuffle)
        compose.onNodeWithText("In the shuffle", substring = true).assertExists()
    }
}
