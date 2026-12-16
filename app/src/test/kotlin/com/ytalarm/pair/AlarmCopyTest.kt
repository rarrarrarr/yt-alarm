package com.ytalarm.pair

import android.app.Application
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import com.ytalarm.alarm.AlarmScheduler
import com.ytalarm.hiltFor
import com.ytalarm.now
import com.ytalarm.settings.AlarmSettings
import com.ytalarm.settings.AlarmSettingsRepository
import com.ytalarm.videos.VideoFiles
import com.ytalarm.videos.VideoLibrary
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.time.DayOfWeek
import javax.inject.Inject

/** Copying an alarm: what this phone sends, and what taking another phone's does here. */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
class AlarmCopyTest {
    @get:Rule(order = 0) val hilt = hiltFor(this)
    @Inject lateinit var copy: AlarmCopy
    @Inject lateinit var settings: AlarmSettingsRepository
    @Inject lateinit var library: VideoLibrary
    @Inject lateinit var scheduler: AlarmScheduler
    private val app: Application = RuntimeEnvironment.getApplication()
    private val weekdays = DayOfWeek.entries.take(5).toSet()

    // apply queues downloads.
    @Before fun startWorkManager() = WorkManagerTestInitHelper.initializeTestWorkManager(app)

    /** Video [id] in the list and saved, as a finished download leaves it. */
    private fun saved(id: String) = runBlocking {
        library.add(id)
        val dir = VideoFiles.dir(app, id).apply { mkdirs() }
        File(dir, VideoFiles.VIDEO).writeBytes(ByteArray(10))
        library.update(library.get(id)!!)
    }

    private fun queued(id: String) =
        WorkManager.getInstance(app).getWorkInfosForUniqueWork("download-$id").get().isNotEmpty()

    private val sent = SharedAlarm(
        enabled = true,
        hour = 6,
        minute = 30,
        days = weekdays,
        wakeVideo = SharedVideo("aaaaaaaaaaa", 15),
        shuffle = true,
        shuffleList = listOf(SharedVideo("bbbbbbbbbbb", null), SharedVideo("ccccccccccc", 90)),
        snoozeMinutes = 9,
        walkToStop = true,
        walkSteps = 12,
        walkEscape = true,
        walkToSnooze = true,
        walkToTap = true,
    )

    @Test fun sendsTheAlarmAndTheShufflePool() = runBlocking {
        scheduler.enable(6, 30, weekdays)
        settings.setSnoozeMinutes(9)
        settings.setWalkToStop(true)
        settings.setShuffle(true)
        saved("bbbbbbbbbbb")
        saved("ccccccccccc")
        saved("ddddddddddd")
        library.setStart("ccccccccccc", 90)
        assertTrue(settings.setInShuffle("ddddddddddd", false))
        library.add("eeeeeeeeeee") // not saved yet: not in the pool

        val a = copy.current()
        assertTrue(a.enabled)
        assertEquals(6 to 30, a.hour to a.minute)
        assertEquals(weekdays, a.days)
        assertEquals(9, a.snoozeMinutes)
        assertTrue(a.walkToStop)
        assertEquals(SharedVideo(AlarmSettings.DEFAULT_VIDEO, null), a.wakeVideo)
        assertEquals(listOf(SharedVideo("bbbbbbbbbbb", null), SharedVideo("ccccccccccc", 90)), a.shuffleList)
        assertEquals(a, SharedAlarm.decode(a.encode()))
    }

    @Test fun shuffleOffSendsNoList() = runBlocking {
        saved("bbbbbbbbbbb")
        assertEquals(emptyList<SharedVideo>(), copy.current().shuffleList)
    }

    @Test fun takesTheAlarmAndKeepsThisPhonesOwnSettings() = runBlocking {
        settings.setVolumeFloor(50)
        settings.setVibrate(false)
        settings.setWifiOnly(false)
        saved("xxxxxxxxxxx") // this phone's own video: kept, out of the shuffle
        saved("bbbbbbbbbbb") // one it has already: in the shuffle, no download

        copy.apply(sent)
        val s = settings.now()
        assertTrue(s.enabled)
        assertEquals(6 to 30, s.hour to s.minute)
        assertEquals(weekdays, s.days)
        assertEquals("aaaaaaaaaaa", s.wakeVideo)
        assertTrue(s.shuffle)
        assertEquals(9, s.snoozeMinutes)
        assertTrue(s.walkToStop && s.walkEscape && s.walkToSnooze && s.walkToTap)
        assertEquals(12, s.walkSteps)
        assertEquals("kept", Triple(50, false, false), Triple(s.volumeFloor, s.vibrate, s.wifiOnly))

        val ids = library.all().map { it.id }.toSet()
        assertTrue(ids.containsAll(listOf("aaaaaaaaaaa", "bbbbbbbbbbb", "ccccccccccc", "xxxxxxxxxxx")))
        assertEquals(ids - setOf("bbbbbbbbbbb", "ccccccccccc"), s.shuffleExcluded)
        assertEquals(15, library.get("aaaaaaaaaaa")!!.startSeconds)
        assertEquals(90, library.get("ccccccccccc")!!.startSeconds)
        assertTrue(queued("aaaaaaaaaaa") && queued("ccccccccccc"))
        assertFalse("saved already", queued("bbbbbbbbbbb"))
        assertTrue("the alarm is set", scheduler.scheduleNext() > 0)
    }

    @Test fun eachSentVideoJoinsTheShuffleOnceSaved() = runBlocking {
        saved("xxxxxxxxxxx")
        copy.apply(sent)
        assertEquals(emptyList<String>(), library.savedIds().filterNot { it in settings.now().shuffleExcluded })
        saved("ccccccccccc")
        assertEquals(listOf("ccccccccccc"), library.savedIds().filterNot { it in settings.now().shuffleExcluded })
    }

    @Test fun anAlarmThatIsOffIsTakenOff() = runBlocking {
        scheduler.enable(8, 0)
        copy.apply(sent.copy(enabled = false, hour = 5, minute = 15))
        val s = settings.now()
        assertFalse(s.enabled)
        assertEquals(5 to 15, s.hour to s.minute)
    }

    @Test fun shuffleOffKeepsThisPhonesShuffle() = runBlocking {
        saved("xxxxxxxxxxx")
        saved("yyyyyyyyyyy")
        settings.setShuffle(true)
        assertTrue(settings.setInShuffle("xxxxxxxxxxx", false))
        copy.apply(sent.copy(shuffle = false, shuffleList = emptyList()))
        val s = settings.now()
        assertFalse(s.shuffle)
        assertEquals(setOf("xxxxxxxxxxx"), s.shuffleExcluded)
        assertEquals("aaaaaaaaaaa", s.wakeVideo)
    }
}
