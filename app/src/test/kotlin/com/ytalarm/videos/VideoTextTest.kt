package com.ytalarm.videos

import com.ytalarm.videos.VideoLibrary.Entry
import com.ytalarm.videos.VideoLibrary.State
import org.junit.Assert.assertEquals
import org.junit.Test

/** How videos are described in the card, the picker and Settings. */
class VideoTextTest {
    private val full = Entry("abc", title = "Sunrise", channel = "Birds", lengthSeconds = 222, bytes = 45_000_000, state = State.SAVED)

    @Test fun titleIsTheLinkUntilKnown() {
        assertEquals("Sunrise", VideoText.title(full))
        assertEquals("youtu.be/abc", VideoText.title(Entry("abc")))
    }

    @Test fun bylineHasWhicheverPartsAreKnown() {
        assertEquals("Birds · 3:42", VideoText.byline(full))
        assertEquals("3:42", VideoText.byline(full.copy(channel = null)))
        assertEquals("", VideoText.byline(Entry("abc")))
    }

    @Test fun stateWhileStreaming() {
        assertEquals("3:42", VideoText.state(full, saving = false))
        assertEquals("Streams from YouTube", VideoText.state(Entry("abc"), saving = false))
    }

    @Test fun stateWhileSaving() {
        assertEquals("3:42 · 45 MB", VideoText.state(full, saving = true))
        assertEquals("Couldn't save it", VideoText.state(full.copy(state = State.FAILED), saving = true))
        assertEquals("Saving… 40%", VideoText.state(Entry("abc"), saving = true, progress = 40))
        assertEquals("Waiting to save", VideoText.state(Entry("abc"), saving = true, progress = null))
    }

    @Test fun startTimeShows() {
        val late = full.copy(startSeconds = 57)
        assertEquals("Birds · 3:42 · starts at 0:57", VideoText.byline(late))
        assertEquals("3:42 · 45 MB · starts at 0:57", VideoText.state(late, saving = true))
        assertEquals("Streams from YouTube · starts at 0:57", VideoText.state(Entry("abc", startSeconds = 57), saving = false))
        assertEquals("past the end: not shown", "Birds · 3:42", VideoText.byline(full.copy(startSeconds = 300)))
    }

    @Test fun durations() {
        assertEquals("0:05", VideoText.duration(5))
        assertEquals("3:42", VideoText.duration(222))
        assertEquals("1:02:03", VideoText.duration(3723))
    }

    @Test fun sizes() {
        assertEquals("1 MB", VideoText.size(1))
        assertEquals("48 MB", VideoText.size(48_400_000))
        assertEquals("33 MB", VideoText.size(33_152_106))
        assertEquals("1.2 GB", VideoText.size(1_200_000_000))
    }
}
