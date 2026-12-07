package com.ytalarm.videos

/** How a video is described on screen: in the video card, the picker and Settings' saved videos. */
object VideoText {
    /** The video's title, or its link until the download has found the title. */
    fun title(e: VideoLibrary.Entry) = e.title ?: "youtu.be/${e.id}"

    /** "Channel · 3:42", with whichever parts are known. */
    fun byline(e: VideoLibrary.Entry) = listOfNotNull(e.channel, e.lengthSeconds?.let(::duration)).joinToString(" · ")

    /**
     * The state of one video for a list row: its length and size once saved, else how saving is going.
     * [progress] is the download's percentage, if it's downloading (Downloads.progress).
     */
    fun state(e: VideoLibrary.Entry, saving: Boolean, progress: Int? = null): String = when {
        !saving -> e.lengthSeconds?.let(::duration) ?: "Streams from YouTube"
        e.state == VideoLibrary.State.SAVED ->
            listOfNotNull(e.lengthSeconds?.let(::duration), size(e.bytes)).joinToString(" · ")
        e.state == VideoLibrary.State.FAILED -> "Couldn't save it"
        else -> progress?.let { "Saving… $it%" } ?: "Waiting to save"
    }

    /** A video's length as the player shows it: 3:42, or 1:02:03. */
    fun duration(seconds: Int): String {
        val h = seconds / 3600
        val m = seconds / 60 % 60
        val s = seconds % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    /** A size in whole megabytes (1 MB = 1,000,000 bytes, as Android's storage settings count): "48 MB", "1.2 GB". */
    fun size(bytes: Long): String = when {
        bytes >= 1_000_000_000 -> "%.1f GB".format(bytes / 1e9)
        else -> "${maxOf(1, Math.round(bytes / 1e6))} MB"
    }
}
