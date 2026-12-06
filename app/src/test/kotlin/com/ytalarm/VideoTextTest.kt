package com.ytalarm

import com.ytalarm.VideoLibrary.Entry
import com.ytalarm.VideoLibrary.State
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
}
