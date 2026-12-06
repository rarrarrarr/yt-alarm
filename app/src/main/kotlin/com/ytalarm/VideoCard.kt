package com.ytalarm

import android.app.Activity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ProgressBar
import com.ytalarm.VideoLibrary.State
import com.ytalarm.VideoViews.dp
import com.ytalarm.VideoViews.oneLine

/**
 * The main screen's wake-up video card, as in the mockups: the video (or Shuffle), whether it's saved
 * on the phone, saving with a percentage, or failed with **Try again**, and **Change**, which opens the
 * picker. [update] redraws it, only when something it shows has changed.
 */
class VideoCard(private val a: Activity) {
    private val content = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
    private val state = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
    private var shown: String? = null

    val view: View = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        background = VideoViews.rounded(a, VideoViews.SURFACE, 16)
        setPadding(dp(a, 14), dp(a, 2), dp(a, 14), dp(a, 14))
        val change = VideoViews.textButton(a, "Change").apply {
            setOnClickListener { VideoPicker(a) { update() }.show() }
        }
        val header = VideoViews.row(
            a, 8,
            VideoViews.text(a, "Wake-up video", 13f, VideoViews.TEXT_DIM).apply {
                layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            },
            change,
        )
        addView(header, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(content, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(state, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(a, 10) })
    }

    fun update() {
        val save = AlarmScheduler.saveVideos(a)
        val shuffle = save && AlarmScheduler.shuffle(a)
        val entries = VideoLibrary.all(a)
        val wake = AlarmScheduler.wakeVideo(a)
        val excluded = AlarmScheduler.shuffleExcluded(a)
        val now = listOf(save, shuffle, entries, wake, excluded, AlarmScheduler.wifiOnly(a), entries.map { Downloads.progress[it.id] })
            .toString()
        if (now == shown) return
        shown = now

        content.removeAllViews()
        state.removeAllViews()
        val saved = entries.filter { it.state == State.SAVED }
        val pool = Rules.shufflePool(saved.map { it.id }, excluded)
        val wakeEntry = entries.find { it.id == wake } ?: VideoLibrary.Entry(wake)

        if (shuffle) {
            val icon = VideoViews.text(a, "⇄", 24f).apply {
                gravity = android.view.Gravity.CENTER
                background = VideoViews.rounded(a, VideoViews.PLACEHOLDER, 8)
                layoutParams = LinearLayout.LayoutParams(dp(a, 96), dp(a, 54))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val about = when (pool.size) {
                0 -> "Nothing saved yet: until a video is saved, the alarm streams ${VideoViews.title(wakeEntry)}"
                1 -> "Only 1 saved video in it so far"
                else -> "A different one each morning, from ${pool.size} videos"
            }
            content.addView(
                VideoViews.row(
                    a, 12, icon,
                    VideoViews.column(a, 2, VideoViews.text(a, "Shuffle", 15f, bold = true), VideoViews.text(a, about, 13f, VideoViews.TEXT_DIM))
                        .apply { layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f) },
                ),
            )
        } else {
            content.addView(
                VideoViews.row(
                    a, 12, VideoViews.thumbnail(a, wake, 96, 54),
                    VideoViews.column(
                        a, 2,
                        VideoViews.text(a, VideoViews.title(wakeEntry), 15f, bold = true).apply { maxLines = 2 },
                        VideoViews.text(a, VideoViews.byline(wakeEntry), 13f, VideoViews.TEXT_DIM).oneLine(),
                    ).apply { layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f) },
                ),
            )
        }

        if (!save) {
            state.addView(note("Streams from YouTube. Saving videos on the phone is off in Settings."))
            return
        }
        // Shuffle: the state of all the videos it can pick from, or will once saved; otherwise the one video.
        val watched = if (shuffle) entries.filter { it.id !in excluded } else listOf(wakeEntry)
        val failed = watched.filter { it.state == State.FAILED }
        val saving = watched.filter { it.state == State.SAVING }
        when {
            failed.isNotEmpty() -> {
                val what = if (failed.size == 1) "Couldn't save ${if (shuffle) VideoViews.title(failed[0]) else "the video"}"
                else "Couldn't save ${failed.size} videos"
                state.addView(line("!", "$what: ${failed[0].error ?: "the download failed"}", VideoViews.ERROR))
                state.addView(gap(note(
                    if (shuffle) "The shuffle uses the videos that are saved." else
                        "The alarm still works: it streams the video, and plays the tone if that fails too.",
                )))
                // Marks are text characters, not emoji (which Android draws in colour).
                state.addView(VideoViews.pill(a, "Try again", filled = false).apply {
                    setOnClickListener {
                        failed.forEach { Downloads.retry(a, it.id) }
                        update()
                    }
                }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(a, 10) })
            }
            saving.isNotEmpty() -> {
                val e = saving[0]
                val percent = Downloads.progress[e.id]
                val what = if (shuffle) VideoViews.title(e) else "for offline play"
                state.addView(line(
                    "↓",
                    if (percent != null) "Saving $what… $percent%"
                    else "Waiting to save $what" + if (AlarmScheduler.wifiOnly(a)) " (on Wi-Fi)" else "",
                    VideoViews.TEXT,
                ))
                if (percent != null) {
                    state.addView(gap(ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal).apply {
                        max = 100
                        progress = percent
                        progressTintList = android.content.res.ColorStateList.valueOf(VideoViews.ACCENT)
                    }, 6))
                }
                state.addView(gap(note(
                    if (shuffle) "It joins the shuffle once it's saved." else "Until it's saved, the alarm streams the video.",
                )))
            }
            shuffle -> state.addView(line(
                "✓",
                if (pool.isEmpty()) "No saved videos in the shuffle"
                else "All ${pool.size} saved for offline · ${Rules.size(saved.filter { it.id in pool }.sumOf { it.bytes })}",
                VideoViews.OK,
            ))
            else -> state.addView(line(
                "✓",
                listOfNotNull("Saved for offline", wakeEntry.quality?.let { "${it}p" }, Rules.size(wakeEntry.bytes)).joinToString(" · "),
                VideoViews.OK,
            ))
        }
    }

    private fun line(mark: String, text: String, color: Int) = VideoViews.row(
        a, 8,
        VideoViews.text(a, mark, 15f, color).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO },
        VideoViews.text(a, text, 14f, color).apply { layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f) },
    )

    private fun note(text: String) = VideoViews.text(a, text, 13f, VideoViews.TEXT_DIM)

    private fun <T : View> gap(v: T, dpTop: Int = 8): T = v.apply {
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(a, dpTop) }
    }
}
