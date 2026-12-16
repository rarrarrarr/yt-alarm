package com.ytalarm.ui.settings

import org.robolectric.annotation.Config
import javax.inject.Inject
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.android.testing.HiltAndroidTest
import android.app.Application
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import com.ytalarm.settings.AlarmSettingsRepository
import com.ytalarm.ui.YtAlarmTheme
import com.ytalarm.videos.Downloads
import com.ytalarm.videos.VideoLibrary
import com.ytalarm.ytdlp.YtDlpUpdater
import com.ytalarm.hiltFor
import com.ytalarm.now
import com.ytalarm.awaitIo
import com.ytalarm.ioIdling

/** The Settings screen (SettingsScreen and OfflineSettings), in Robolectric. */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
class SettingsScreenTest {
    @get:Rule(order = 0) val hilt = hiltFor(this)
    @Inject lateinit var settings: AlarmSettingsRepository
    @Inject lateinit var library: VideoLibrary
    @Inject lateinit var downloads: Downloads
    @Inject lateinit var ytDlp: YtDlpUpdater
    @Inject lateinit var taps: com.ytalarm.pair.Taps
    @Inject lateinit var pairs: com.ytalarm.pair.PairStore
    @get:Rule(order = 1) val compose = createComposeRule()
    private val app: Context = ApplicationProvider.getApplicationContext()

    @Before fun setUp() {
        // Saving on and off, Try again and Delete queue or cancel downloads.
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        // Compose's idling waits for the settings' reads and writes too, which run on IO.
        compose.registerIdlingResource(ioIdling())
    }

    private var logOpened = 0

    // Re-reads on the main thread (not IO), so that Compose's idling waits for them.
    private fun show() {
        val vm = SettingsViewModel(app as Application, Dispatchers.Main, settings, library, downloads, ytDlp, taps, pairs)
        compose.setContent { YtAlarmTheme { SettingsScreen(onBack = {}, vm = vm, openLog = { logOpened++ }) } }
    }

    @Test fun recentAlarmsOpensTheLog() {
        show()
        compose.onNodeWithText("Recent alarms").performScrollTo().performClick()
        assertEquals(1, logOpened)
    }

    @Test fun raiseVolumeOnByDefaultWithItsMinimum() {
        show()
        compose.onNodeWithText("To at least 80% while ringing").assertIsDisplayed()
        compose.onNodeWithContentDescription("Lowest volume").performSemanticsAction(SemanticsActions.SetProgress) { it(50f) }
        assertEquals(50, settings.now().volumeFloor)
        compose.onNodeWithText("To at least 50% while ringing").assertIsDisplayed()

        compose.onNodeWithText("Raise the volume").performClick()
        assertFalse(settings.now().raiseVolume)
        compose.onNodeWithContentDescription("Lowest volume").assertDoesNotExist()
    }

    @Test fun vibrateOnByDefault() {
        show()
        compose.onNodeWithText("While ringing").assertIsDisplayed()
        compose.onNodeWithText("Vibrate").performClick()
        assertFalse(settings.now().vibrate)
        compose.onNodeWithText("Vibrate").assertIsDisplayed()
    }

    @Test fun walkToStopShowsItsSettingsWhileOn() {
        show()
        compose.onNodeWithText("Steps").assertDoesNotExist()

        compose.onNodeWithText("Walk to stop").performClick()
        assertTrue(settings.now().walkToStop)
        compose.onNodeWithText("On · ${settings.now().walkSteps} steps").assertIsDisplayed()
        compose.onNodeWithText("Steps").assertIsDisplayed()
        compose.onNodeWithText("Snooze needs walking too").assertExists()
        // Robolectric has no step detector.
        compose.onNodeWithText("This phone has no step sensor", substring = true).assertExists()

        compose.onNodeWithText("Walk to stop").performClick()
        assertFalse(settings.now().walkToStop)
        compose.onNodeWithText("Steps").assertDoesNotExist()
    }

    @Test fun snoozeLengthOpensTheWheel() {
        show()
        compose.onNodeWithText("${settings.now().snoozeMinutes} min").performClick()
        compose.onNodeWithText("OK").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("OK").assertDoesNotExist()
    }

    @Test fun savingOffHidesTheRestAndKeepsTheSetting() {
        show()
        compose.onNodeWithText("Quality").assertExists()
        compose.onNodeWithText("Save videos on the phone").performScrollTo().performClick()
        assertFalse(settings.now().saveVideos)
        compose.onNodeWithText("Quality").assertDoesNotExist()
        compose.onNodeWithText("Saved videos").assertDoesNotExist()
    }

    @Test fun qualityIsSaved() {
        show()
        compose.onNodeWithText("1080p").performScrollTo().performClick()
        assertEquals(1080, settings.now().quality)
    }

    @Test fun deletingAVideoAsksFirstAndTheAlarmVideoCantBeDeleted() {
        runBlocking { settings.setVideo("aaaaaaaaaaa") }
        runBlocking { library.add("bbbbbbbbbbb") }
        show()
        compose.onNodeWithText("Alarm").assertExists()
        compose.onNodeWithContentDescription("Delete youtu.be/aaaaaaaaaaa").assertDoesNotExist()

        compose.onNodeWithContentDescription("Delete youtu.be/bbbbbbbbbbb").performScrollTo().performClick()
        compose.onNodeWithText("Delete this video?").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        assertNotNull(runBlocking { library.get("bbbbbbbbbbb") })

        compose.onNodeWithContentDescription("Delete youtu.be/bbbbbbbbbbb").performScrollTo().performClick()
        compose.onNodeWithText("Delete").performClick()
        awaitIo()
        assertNull(runBlocking { library.get("bbbbbbbbbbb") })
        compose.onNodeWithText("youtu.be/bbbbbbbbbbb").assertDoesNotExist()
    }

    @Test fun failedVideoShowsWhyAndTriesAgain() {
        runBlocking { settings.setVideo("aaaaaaaaaaa") }
        runBlocking { library.update(library.get("aaaaaaaaaaa")!!.copy(state = VideoLibrary.State.FAILED, error = "Video unavailable")) }
        show()
        compose.onNodeWithText("Couldn't save it: Video unavailable").assertExists()
        compose.onNodeWithText("Try again").performScrollTo().performClick()
        awaitIo()
        assertEquals(VideoLibrary.State.SAVING, runBlocking { library.get("aaaaaaaaaaa") }!!.state)
        compose.onNodeWithText("Try again").assertDoesNotExist()
    }
}
