package com.ytalarm

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.text.format.DateFormat
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import com.ytalarm.VideoLibrary.State
import com.ytalarm.VideoViews.dp
import com.ytalarm.VideoViews.oneLine

/**
 * Settings' Offline video section, as in the mockups: save videos on the phone, quality, Wi-Fi only,
 * the saved videos with their delete buttons (Rules.canDelete decides which), and the yt-dlp line.
 * With saving off, the rest is hidden; the files stay.
 */
class OfflineSettings(private val a: Activity) {
    private val details = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
    private val list = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        background = VideoViews.rounded(a, VideoViews.SURFACE, 16)
        setPadding(dp(a, 12), dp(a, 4), dp(a, 4), dp(a, 4))
    }
    private val total = VideoViews.text(a, sizeSp = 13f, color = VideoViews.TEXT_DIM)
    private val ytDlp = VideoViews.text(a, sizeSp = 12f, color = VideoViews.TEXT_DIM).apply { setLineSpacing(0f, 1.3f) }
    private val qualities = listOf(360, 720, 1080)
    private val qualityButtons = qualities.map { Button(a) }
    private var shown: String? = null

    val view: View = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        val save = switch(
            "Save videos on the phone",
            "No internet needed at ring time, no ads, and they play right after a restart.",
            AlarmScheduler.saveVideos(a),
        ) { on ->
            AlarmScheduler.setSaveVideos(a, on)
            if (on) Downloads.queueAll(a) else Downloads.cancelAll(a)
            update(force = true)
        }
        val wifi = switch("Download on Wi-Fi only", null, AlarmScheduler.wifiOnly(a)) { on ->
            AlarmScheduler.setWifiOnly(a, on)
            Downloads.requeue(a)
        }
        val quality = VideoViews.row(
            a, 12,
            VideoViews.text(a, "Quality", 16f).apply { layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f) },
            LinearLayout(a).apply {
                contentDescription = "Quality"
                background = VideoViews.rounded(a, Color.TRANSPARENT, 20, VideoViews.OUTLINE)
                qualityButtons.forEachIndexed { i, b ->
                    b.text = "${qualities[i]}p"
                    b.isAllCaps = false
                    b.textSize = 14f
                    b.stateListAnimator = null
                    b.minWidth = dp(a, 70)
                    b.minimumWidth = dp(a, 70)
                    b.setOnClickListener {
                        AlarmScheduler.setQuality(a, qualities[i])
                        showQuality()
                    }
                    addView(b, LinearLayout.LayoutParams(WRAP_CONTENT, dp(a, 44)))
                }
            },
        )
        val note = VideoViews.text(a, "Quality applies to videos saved from now on.", 12f, VideoViews.TEXT_DIM)
        val savedHeader = VideoViews.row(
            a, 8,
            VideoViews.text(a, "Saved videos", 16f).apply { layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f) },
            total,
        )
        listOf(quality to 10, note to 4, wifi to 8, savedHeader to 14, list to 6).forEach { (v, gap) ->
            details.addView(v, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(a, gap) })
        }
        val header = VideoViews.text(a, "Offline video", 14f, VideoViews.ACCENT, bold = true)
        listOf(header to 0, save to 8, details to 0, ytDlp to 14).forEach { (v, gap) ->
            addView(v, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(a, gap) })
        }
        showQuality()
    }

    private fun switch(label: String, about: String?, checked: Boolean, onChange: (Boolean) -> Unit): View {
        val s = Switch(a).apply {
            isChecked = checked
            contentDescription = label
            thumbTintList = VideoViews.accentTint(a)
            trackTintList = VideoViews.accentTint(a)
            setOnCheckedChangeListener { _, on -> onChange(on) }
        }
        val words = VideoViews.column(
            a, 2,
            *listOfNotNull(VideoViews.text(a, label, 16f), about?.let { VideoViews.text(a, it, 13f, VideoViews.TEXT_DIM) }).toTypedArray(),
        ).apply { layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f) }
        return VideoViews.row(a, 16, words, s).apply {
            minimumHeight = dp(a, 52)
            setOnClickListener { s.toggle() }
        }
    }

    private fun showQuality() {
        val q = AlarmScheduler.quality(a)
        qualityButtons.forEachIndexed { i, b ->
            val on = qualities[i] == q
            b.setTextColor(if (on) Color.parseColor("#FFDAD4") else VideoViews.TEXT)
            b.background = VideoViews.rounded(a, if (on) Color.parseColor("#4A3A37") else Color.TRANSPARENT, 20)
            b.isSelected = on
            b.contentDescription = "${qualities[i]}p" + if (on) ", chosen" else ""
        }
    }

    /** Redraws the list and the yt-dlp line; each second from Settings, only when something changed. */
    fun update(force: Boolean = false) {
        val save = AlarmScheduler.saveVideos(a)
        val entries = VideoLibrary.all(a)
        val now = listOf(
            save, entries, AlarmScheduler.wakeVideo(a), AlarmScheduler.shuffle(a), AlarmScheduler.shuffleExcluded(a),
            entries.map { Downloads.progress[it.id] }, YtDlpUpdater.checkedAt(a), YtDlpUpdater.problem(a),
        ).toString()
        if (!force && now == shown) return
        shown = now

        ytDlp.text = ytDlpStatus()
        details.visibility = if (save) View.VISIBLE else View.GONE
        if (!save) return
        val saved = entries.filter { it.state == State.SAVED }
        total.text = "${saved.size} ${if (saved.size == 1) "video" else "videos"} · ${Rules.size(saved.sumOf { it.bytes })}"
        val shuffle = AlarmScheduler.shuffle(a)
        val wake = AlarmScheduler.wakeVideo(a)
        list.removeAllViews()
        for (e in entries) {
            val sub = if (e.state == State.SAVED) {
                listOfNotNull(e.lengthSeconds?.let(Rules::duration), Rules.size(e.bytes), DateFormat.format("d MMM", e.savedAt))
                    .joinToString(" · ")
            } else if (e.state == State.FAILED) {
                "Couldn't save it: ${e.error ?: "the download failed"}"
            } else {
                VideoViews.state(e, true)
            }
            val words = VideoViews.column(
                a, 2,
                VideoViews.text(a, VideoViews.title(e), 15f).oneLine(),
                VideoViews.text(a, sub, 12f, if (e.state == State.FAILED) VideoViews.ERROR else VideoViews.TEXT_DIM).apply { maxLines = 2 },
            ).apply { layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f) }
            val parts = mutableListOf<View>(VideoViews.thumbnail(a, e.id, 56, 32), words)
            if (!shuffle && e.id == wake) parts += badge()
            if (e.state == State.FAILED) {
                parts += VideoViews.textButton(a, "Try again").apply {
                    setOnClickListener {
                        Downloads.retry(a, e.id)
                        update(force = true)
                    }
                }
            }
            if (AlarmScheduler.canDelete(a, e.id)) parts += deleteButton(e)
            list.addView(
                VideoViews.row(a, 12, *parts.toTypedArray()).apply { minimumHeight = dp(a, 56) },
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT),
            )
        }
    }

    private fun badge(): TextView = VideoViews.text(a, "Alarm", 12f, VideoViews.ON_ACCENT, bold = true).apply {
        background = VideoViews.rounded(a, VideoViews.ACCENT, 10)
        setPadding(dp(a, 10), dp(a, 3), dp(a, 10), dp(a, 3))
        contentDescription = "The wake-up video"
    }

    private fun deleteButton(e: VideoLibrary.Entry) = ImageButton(a).apply {
        setImageResource(android.R.drawable.ic_menu_delete)
        setColorFilter(VideoViews.TEXT_DIM)
        setBackgroundColor(Color.TRANSPARENT)
        contentDescription = "Delete ${VideoViews.title(e)}"
        layoutParams = LinearLayout.LayoutParams(dp(a, 44), dp(a, 44))
        setOnClickListener {
            AlertDialog.Builder(a)
                .setTitle("Delete this video?")
                .setMessage("${VideoViews.title(e)}\n\nIts files are removed from the phone. You can add it again later.")
                .setPositiveButton("Delete") { _, _ ->
                    Downloads.delete(a, e.id)
                    update(force = true)
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    /** The yt-dlp that saves videos: its version, when it was updated and checked, and any problem. */
    private fun ytDlpStatus(): String {
        fun date(ms: Long) = DateFormat.format("d MMM yyyy", ms)
        val lines = mutableListOf("yt-dlp ${YtDlpUpdater.installedVersion(a)} (${YtDlpUpdater.installedChannel(a)})")
        val updated = YtDlpUpdater.updatedAt(a)
        lines += if (updated > 0) "Updated ${date(updated)}" else "The version that came with the app"
        val checked = YtDlpUpdater.checkedAt(a)
        lines += if (checked > 0) "Last checked for updates ${date(checked)}" else "Not checked for updates yet"
        YtDlpUpdater.problem(a)?.let { lines += it }
        lines += "Updates come from yt-dlp's GitHub releases and are installed only with yt-dlp's signature. " +
            "If yt-dlp changes its signing key, updates stop until the app is updated."
        return lines.joinToString("\n")
    }
}
