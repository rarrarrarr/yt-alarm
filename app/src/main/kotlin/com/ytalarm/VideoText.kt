package com.ytalarm

/** How a video is described on screen: in the video card, the picker and Settings' saved videos. */
object VideoText {
    /** The video's title, or its link until the download has found the title. */
    fun title(e: VideoLibrary.Entry) = e.title ?: "youtu.be/${e.id}"

    /** "Channel · 3:42", with whichever parts are known. */
    fun byline(e: VideoLibrary.Entry) = listOfNotNull(e.channel, e.lengthSeconds?.let(Rules::duration)).joinToString(" · ")

    /**
     * The state of one video for a list row: its length and size once saved, else how saving is going.
     * [progress] is the download's percentage, if it's downloading (Downloads.progress).
     */
    fun state(e: VideoLibrary.Entry, saving: Boolean, progress: Int? = Downloads.progress[e.id]): String = when {
        !saving -> e.lengthSeconds?.let(Rules::duration) ?: "Streams from YouTube"
        e.state == VideoLibrary.State.SAVED ->
            listOfNotNull(e.lengthSeconds?.let(Rules::duration), Rules.size(e.bytes)).joinToString(" · ")
        e.state == VideoLibrary.State.FAILED -> "Couldn't save it"
        else -> progress?.let { "Saving… $it%" } ?: "Waiting to save"
    }
}
