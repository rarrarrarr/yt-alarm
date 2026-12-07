package com.ytalarm

import android.app.Application
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The Settings screen (SettingsScreen and OfflineSettings), in Robolectric. */
@RunWith(RobolectricTestRunner::class)
class SettingsScreenTest {
    @get:Rule val compose = createComposeRule()
    private val app: Context = ApplicationProvider.getApplicationContext()

    @Before fun setUp() {
        // Saving on and off, Try again and Delete queue or cancel downloads.
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        // Compose's idling waits for the settings' reads and writes too, which run on IO.
        compose.registerIdlingResource(settingsIdling(app))
    }

    // Re-reads on the main thread (not IO), so that Compose's idling waits for them.
    private fun show() {
        val vm = SettingsViewModel(app as Application, io = Dispatchers.Main)
        compose.setContent { YtAlarmTheme { SettingsScreen(onBack = {}, vm = vm) } }
    }

    @Test fun walkToStopShowsItsSettingsWhileOn() {
        show()
        compose.onNodeWithText("Steps").assertDoesNotExist()

        compose.onNodeWithText("Walk to stop").performClick()
        assertTrue(settingsNow(app).walkToStop)
        compose.onNodeWithText("On · ${settingsNow(app).walkSteps} steps").assertIsDisplayed()
        compose.onNodeWithText("Steps").assertIsDisplayed()
        compose.onNodeWithText("Snooze needs walking too").assertExists()
        // Robolectric has no step detector.
        compose.onNodeWithText("This phone has no step sensor", substring = true).assertExists()

        compose.onNodeWithText("Walk to stop").performClick()
        assertFalse(settingsNow(app).walkToStop)
        compose.onNodeWithText("Steps").assertDoesNotExist()
    }

    @Test fun snoozeLengthOpensTheWheel() {
        show()
        compose.onNodeWithText("${settingsNow(app).snoozeMinutes} min").performClick()
        compose.onNodeWithText("OK").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("OK").assertDoesNotExist()
    }

    @Test fun savingOffHidesTheRestAndKeepsTheSetting() {
        show()
        compose.onNodeWithText("Quality").assertExists()
        compose.onNodeWithText("Save videos on the phone").performScrollTo().performClick()
        assertFalse(settingsNow(app).saveVideos)
        compose.onNodeWithText("Quality").assertDoesNotExist()
        compose.onNodeWithText("Saved videos").assertDoesNotExist()
    }

    @Test fun qualityIsSaved() {
        show()
        compose.onNodeWithText("1080p").performScrollTo().performClick()
        assertEquals(1080, settingsNow(app).quality)
    }

    @Test fun deletingAVideoAsksFirstAndTheAlarmVideoCantBeDeleted() {
        runBlocking { AlarmScheduler.setVideo(app, "aaaaaaaaaaa") }
        VideoLibrary.add(app, "bbbbbbbbbbb")
        show()
        compose.onNodeWithText("Alarm").assertExists()
        compose.onNodeWithContentDescription("Delete youtu.be/aaaaaaaaaaa").assertDoesNotExist()

        compose.onNodeWithContentDescription("Delete youtu.be/bbbbbbbbbbb").performScrollTo().performClick()
        compose.onNodeWithText("Delete this video?").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        assertNotNull(VideoLibrary.get(app, "bbbbbbbbbbb"))

        compose.onNodeWithContentDescription("Delete youtu.be/bbbbbbbbbbb").performScrollTo().performClick()
        compose.onNodeWithText("Delete").performClick()
        awaitSettings(app)
        assertNull(VideoLibrary.get(app, "bbbbbbbbbbb"))
        compose.onNodeWithText("youtu.be/bbbbbbbbbbb").assertDoesNotExist()
    }

    @Test fun failedVideoShowsWhyAndTriesAgain() {
        runBlocking { AlarmScheduler.setVideo(app, "aaaaaaaaaaa") }
        VideoLibrary.update(app, VideoLibrary.get(app, "aaaaaaaaaaa")!!.copy(state = VideoLibrary.State.FAILED, error = "Video unavailable"))
        show()
        compose.onNodeWithText("Couldn't save it: Video unavailable").assertExists()
        compose.onNodeWithText("Try again").performScrollTo().performClick()
        assertEquals(VideoLibrary.State.SAVING, VideoLibrary.get(app, "aaaaaaaaaaa")!!.state)
        compose.onNodeWithText("Try again").assertDoesNotExist()
    }
}
