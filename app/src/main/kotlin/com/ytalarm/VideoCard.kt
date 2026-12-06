package com.ytalarm

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import com.google.android.material.button.MaterialButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import com.ytalarm.VideoLibrary.State
import com.ytalarm.Ui.dp
import com.ytalarm.Ui.oneLine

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
        background = Ui.rounded(a, Ui.SURFACE, 16)
        setPadding(dp(a, 14), dp(a, 2), dp(a, 14), dp(a, 14))
        val change = Ui.textButton(a, "Change").apply {
            setIconResource(R.drawable.ic_chevron)
            iconGravity = MaterialButton.ICON_GRAVITY_END
            iconSize = dp(a, 18)
            iconPadding = dp(a, 2)
            setPadding(dp(a, 12), 0, dp(a, 4), 0)
            setOnClickListener { VideoPicker(a) { update() }.show() }
        }
        val header = Ui.row(
            a, 8,
            Ui.text(a, "Wake-up video", 13f, Ui.TEXT_DIM).apply {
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
            val icon = shuffleStack()
            val about = when (pool.size) {
                0 -> "Nothing saved yet: until a video is saved, the alarm streams ${VideoText.title(wakeEntry)}"
                1 -> "Only 1 saved video in it so far"
                else -> "A different one each morning, from ${pool.size} videos"
            }
            content.addView(
                Ui.row(
                    a, 12, icon,
                    Ui.column(a, 2, Ui.text(a, "Shuffle", 15f, bold = true), Ui.text(a, about, 13f, Ui.TEXT_DIM))
                        .apply { layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f) },
                ),
            )
        } else {
            content.addView(
                Ui.row(
                    a, 12, Ui.thumbnail(a, wake, 96, 54),
                    Ui.column(
                        a, 2,
                        Ui.text(a, VideoText.title(wakeEntry), 15f, bold = true).apply { maxLines = 2 },
                        Ui.text(a, VideoText.byline(wakeEntry), 13f, Ui.TEXT_DIM).oneLine(),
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
                val what = if (failed.size == 1) "Couldn't save ${if (shuffle) VideoText.title(failed[0]) else "the video"}"
                else "Couldn't save ${failed.size} videos"
                state.addView(line(R.drawable.ic_warning, "$what: ${failed[0].error ?: "the download failed"}", Ui.ERROR))
                state.addView(gap(note(
                    if (shuffle) "The shuffle uses the videos that are saved." else
                        "The alarm still works: it streams the video, and plays the tone if that fails too.",
                )))
                state.addView(Ui.pill(a, "Try again", filled = false).apply {
                    setOnClickListener {
                        failed.forEach { Downloads.retry(a, it.id) }
                        update()
                    }
                }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(a, 10) })
            }
            saving.isNotEmpty() -> {
                val e = saving[0]
                val percent = Downloads.progress[e.id]
                val what = if (shuffle) VideoText.title(e) else "for offline play"
                state.addView(line(
                    R.drawable.ic_download,
                    if (percent != null) "Saving $what… $percent%"
                    else "Waiting to save $what" + if (AlarmScheduler.wifiOnly(a)) " (on Wi-Fi)" else "",
                    Ui.TEXT,
                ))
                if (percent != null) {
                    state.addView(gap(ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal).apply {
                        max = 100
                        progress = percent
                        progressTintList = ColorStateList.valueOf(Ui.ACCENT)
                        progressBackgroundTintList = ColorStateList.valueOf(Ui.PLACEHOLDER)
                    }, 6))
                }
                state.addView(gap(note(
                    if (shuffle) "It joins the shuffle once it's saved." else "Until it's saved, the alarm streams the video.",
                )))
            }
            shuffle -> state.addView(line(
                R.drawable.ic_check_circle,
                if (pool.isEmpty()) "No saved videos in the shuffle"
                else "All ${pool.size} saved for offline · ${Rules.size(saved.filter { it.id in pool }.sumOf { it.bytes })}",
                Ui.OK,
            ))
            else -> state.addView(line(
                R.drawable.ic_check_circle,
                listOfNotNull("Saved for offline", wakeEntry.quality?.let { "${it}p" }, Rules.size(wakeEntry.bytes)).joinToString(" · "),
                Ui.OK,
            ))
        }
    }

    private fun line(icon: Int, text: String, color: Int) = Ui.row(
        a, 8,
        Ui.icon(a, icon, color),
        Ui.text(a, text, 14f, color).apply { layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f) },
    )

    /** Shuffle's picture, as in the mockups: three video cards stacked, the shuffle icon on the front one. */
    private fun shuffleStack() = FrameLayout(a).apply {
        layoutParams = LinearLayout.LayoutParams(dp(a, 96), dp(a, 54))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        listOf(Triple(16, 0, Ui.SURFACE_HIGH), Triple(8, 7, Ui.PLACEHOLDER), Triple(0, 14, Color.parseColor("#403E45")))
            .forEachIndexed { i, (x, y, color) ->
                val card = FrameLayout(a).apply {
                    background = Ui.rounded(a, color, 6, Ui.OUTLINE_DIM)
                    if (i == 2) addView(Ui.icon(a, R.drawable.ic_shuffle, Ui.TEXT, 20), FrameLayout.LayoutParams(dp(a, 20), dp(a, 20), Gravity.CENTER))
                }
                addView(card, FrameLayout.LayoutParams(dp(a, 72), dp(a, 40)).apply {
                    leftMargin = dp(a, x)
                    topMargin = dp(a, y)
                })
            }
    }

    private fun note(text: String) = Ui.text(a, text, 13f, Ui.TEXT_DIM)

    private fun <T : View> gap(v: T, dpTop: Int = 8): T = v.apply {
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(a, dpTop) }
    }
}
