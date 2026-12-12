package com.ytalarm

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import com.ytalarm.settings.AlarmSettings
import com.ytalarm.videos.VideoFiles
import com.ytalarm.videos.VideoLibrary

/**
 * The taps that change the video list, made in the app's screens: adding a link, picking a video, the shuffle, deleting
 * and trying a failed save again. Each reads or writes the list, and DeviceTest's StrictMode check fails the test if
 * one does that on the main thread.
 *
 * Two made-up saved videos (a `video.mp4` in each folder is all it takes) and airplane mode, so the downloads these
 * taps queue for made-up ids wait instead of running; they find nothing to do once the videos are removed after.
 * Puts back airplane mode, the wake-up video and shuffle, and removes the made-up videos.
 */
@RunWith(AndroidJUnit4::class)
class VideoListDeviceTest : DeviceTest() {
    // 11 characters, like a YouTube id.
    private val saved = listOf("ytalarmtst1", "ytalarmtst2")
    private val added = "ytalarmtst3"
    private var wake = AlarmSettings.DEFAULT_VIDEO
    private var shuffle = false

    @Before fun addVideos() {
        wake = settings.now().wakeVideo
        shuffle = settings.now().shuffle
        shell("cmd connectivity airplane-mode enable")
        saved.forEach { File(VideoFiles.dir(context, it).apply { mkdirs() }, VideoFiles.VIDEO).writeBytes(ByteArray(16)) }
        runBlocking { settings.setSaveVideos(true) }
        runBlocking { settings.setShuffle(false) }
        runBlocking { settings.setVideo(saved[0]) }
    }

    // Runs before DeviceTest's @After, which puts "Save videos" back.
    @After fun removeVideos() {
        device.pressHome()
        runBlocking { settings.setVideo(wake) }
        (saved + added).forEach { runBlocking { settings.setInShuffle(it, true) } }
        runBlocking { settings.setShuffle(shuffle) }
        (saved + added).forEach { runBlocking { library.remove(it) } }
        shell("cmd connectivity airplane-mode disable")
    }

    private fun find(what: BySelector, name: String): UiObject2 =
        device.wait(Until.findObject(what), 10_000) ?: throw AssertionError("$name not on screen")

    private fun openMainScreen() {
        openApp()
        find(By.text("Test in 10 s"), "main screen")
    }

    private fun entry(id: String) = runBlocking { library.get(id) }

    @Test fun pickerAddsPicksAndShuffles() {
        openMainScreen()
        find(By.text("Change"), "Change").click()

        find(By.clazz("android.widget.EditText"), "the link field").text = "https://youtu.be/$added?t=5"
        find(By.text("Add"), "Add").click()
        waitUntil("the added video to be the wake-up video", 10_000) { settings.now().wakeVideo == added }
        assertEquals(5, entry(added)?.startSeconds)

        find(By.text("youtu.be/${saved[1]}"), "the second saved video").click()
        waitUntil("the picked video to be the wake-up video", 10_000) { settings.now().wakeVideo == saved[1] }

        find(By.text("A different saved video each morning"), "Shuffle").click()
        waitUntil("shuffle on", 10_000) { settings.now().shuffle }
        find(By.text("youtu.be/${saved[0]}"), "the first saved video").click()
        waitUntil("the first video out of the shuffle", 10_000) { saved[0] in settings.now().shuffleExcluded }
        find(By.text("youtu.be/${saved[0]}"), "the first saved video").click()
        waitUntil("the first video back in the shuffle", 10_000) { saved[0] !in settings.now().shuffleExcluded }
    }

    @Test fun settingsDeletesAVideo() {
        openMainScreen()
        find(By.text("Settings"), "Settings").click()
        val delete = By.desc("Delete youtu.be/${saved[1]}")
        find(By.scrollable(true), "the settings list").scrollUntil(Direction.DOWN, Until.findObject(delete))
        find(delete, "the second video's delete button").click()
        find(By.text("Delete"), "the dialog's Delete").click()
        waitUntil("the video deleted", 10_000) { entry(saved[1]) == null }
    }

    @Test fun mainScreenTriesAFailedSaveAgain() {
        runBlocking { settings.setVideo(added) }
        runBlocking { library.update(entry(added)!!.copy(state = VideoLibrary.State.FAILED, error = "Video unavailable")) }
        openMainScreen()
        find(By.text("Try again"), "Try again").click()
        waitUntil("the video back to saving", 10_000) { entry(added)?.state == VideoLibrary.State.SAVING }
    }
}
