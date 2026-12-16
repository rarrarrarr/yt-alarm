package com.ytalarm.pair

import com.ytalarm.alarm.AlarmScheduler
import com.ytalarm.settings.AlarmSettingsRepository
import com.ytalarm.videos.Downloads
import com.ytalarm.videos.VideoLibrary
import com.ytalarm.videos.VideoRules
import javax.inject.Inject
import javax.inject.Singleton

/** Copying an alarm between paired phones: this phone's, to send ([current]), and another's, to take ([apply]). */
@Singleton
class AlarmCopy @Inject constructor(
    private val settings: AlarmSettingsRepository,
    private val library: VideoLibrary,
    private val scheduler: AlarmScheduler,
    private val downloads: Downloads,
) {
    /** This phone's alarm, as "Send my alarm" sends it. */
    suspend fun current(): SharedAlarm {
        val s = settings.current()
        val all = library.all()
        val starts = all.associate { it.id to it.startSeconds }
        val pool = if (s.shuffle) {
            VideoRules.shufflePool(all.filter { it.state == VideoLibrary.State.SAVED }.map { it.id }, s.shuffleExcluded)
                .take(SharedAlarm.MAX_SHUFFLE)
        } else {
            emptyList()
        }
        return SharedAlarm(
            enabled = s.enabled,
            hour = s.hour,
            minute = s.minute,
            days = s.days,
            wakeVideo = SharedVideo(s.wakeVideo, starts[s.wakeVideo]),
            shuffle = s.shuffle,
            shuffleList = pool.map { SharedVideo(it, starts[it]) },
            snoozeMinutes = s.snoozeMinutes,
            walkToStop = s.walkToStop,
            walkSteps = s.walkSteps,
            walkEscape = s.walkEscape,
            walkToSnooze = s.walkToSnooze,
            walkToTap = s.walkToTap,
        )
    }

    /**
     * Makes [a] this phone's alarm. Its videos join the list, starting where the other phone starts them, and are
     * queued to download under this phone's own Wi-Fi-only setting. With shuffle on, every video this phone has that
     * isn't in the sent list is left out of the shuffle (kept, not deleted), so the shuffle is the other phone's: each
     * sent video joins it the moment it's saved, as an added video does. Until one is, the wake-up video streams.
     */
    suspend fun apply(a: SharedAlarm) {
        settings.current() // the first read may add the default video: before the list is read for the exclusions
        (listOf(a.wakeVideo) + a.shuffleList).distinctBy { it.id }.forEach {
            library.add(it.id)
            library.setStart(it.id, it.startSeconds)
        }
        val excluded = if (a.shuffle) {
            val sent = a.shuffleList.map { it.id }.toSet()
            library.all().map { it.id }.filterNot { it in sent }.toSet()
        } else {
            null
        }
        settings.saveShared(a, excluded)
        if (a.enabled) scheduler.enable(a.hour, a.minute, a.days) else scheduler.disable()
        downloads.queueAll()
    }

    /** The videos [a] brings: the wake-up video and the shuffle list. */
    fun videos(a: SharedAlarm): List<String> = (listOf(a.wakeVideo) + a.shuffleList).map { it.id }.distinct()
}
