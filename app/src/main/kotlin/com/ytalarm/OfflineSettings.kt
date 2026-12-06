package com.ytalarm

import android.app.Activity
import android.graphics.Color
import android.text.format.DateFormat
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.ytalarm.VideoLibrary.State
import com.ytalarm.Ui.dp
import com.ytalarm.Ui.oneLine
import com.google.android.material.R as MR

/**
 * Settings' Offline video section, as in the mockups: save videos on the phone, quality, Wi-Fi only,
 * the saved videos with their delete buttons (Rules.canDelete decides which), and the yt-dlp line.
 * With saving off, the rest is hidden; the files stay.
 */
class OfflineSettings(private val a: Activity) {
    private val details = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
    private val list = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        background = Ui.rounded(a, Ui.SURFACE, 16)
        setPadding(dp(a, 12), dp(a, 4), dp(a, 4), dp(a, 4))
    }
    private val total = Ui.text(a, sizeSp = 13f, color = Ui.TEXT_DIM)
    private val ytDlp = Ui.text(a, sizeSp = 12f, color = Ui.TEXT_DIM).apply { setLineSpacing(0f, 1.3f) }
    private val qualities = listOf(360, 720, 1080)
    private var shown: String? = null

    val view: View = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        val save = Ui.SwitchRow(
            a, "Save videos on the phone",
            "No internet needed at ring time, no ads, and they play right after a restart.",
            AlarmScheduler.saveVideos(a),
        ) { on ->
            AlarmScheduler.setSaveVideos(a, on)
            if (on) Downloads.queueAll(a) else Downloads.cancelAll(a)
            update(force = true)
        }.view
        val wifi = Ui.SwitchRow(a, "Download on Wi-Fi only", null, AlarmScheduler.wifiOnly(a)) { on ->
            AlarmScheduler.setWifiOnly(a, on)
            Downloads.requeue(a)
        }.view
        val quality = Ui.row(
            a, 12,
            Ui.text(a, "Quality", 16f).apply { layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f) },
            // Material 3's segmented buttons: one is always chosen, in the accent container colour.
            MaterialButtonToggleGroup(a).apply {
                contentDescription = "Quality"
                isSingleSelection = true
                isSelectionRequired = true
                val ids = qualities.associateWith { View.generateViewId() }
                for (q in qualities) {
                    addView(MaterialButton(a, null, MR.attr.materialButtonOutlinedStyle).apply {
                        id = ids.getValue(q)
                        text = "${q}p"
                        textSize = 14f
                        insetTop = 0
                        insetBottom = 0
                        minWidth = dp(a, 70)
                        minimumWidth = dp(a, 70)
                    }, LinearLayout.LayoutParams(WRAP_CONTENT, dp(a, 44)))
                }
                check(ids[AlarmScheduler.quality(a)] ?: ids.getValue(720))
                addOnButtonCheckedListener { _, id, checked ->
                    if (checked) AlarmScheduler.setQuality(a, ids.entries.first { it.value == id }.key)
                }
            },
        )
        val note = Ui.text(a, "Quality applies to videos saved from now on.", 12f, Ui.TEXT_DIM)
        val savedHeader = Ui.row(
            a, 8,
            Ui.text(a, "Saved videos", 16f).apply { layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f) },
            total,
        )
        listOf(quality to 10, note to 4, wifi to 8, savedHeader to 14, list to 6).forEach { (v, gap) ->
            details.addView(v, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(a, gap) })
        }
        val header = Ui.sectionHeader(a, "Offline video")
        listOf(header to 0, save to 8, details to 0, ytDlp to 14).forEach { (v, gap) ->
            addView(v, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(a, gap) })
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
                VideoText.state(e, true)
            }
            val words = Ui.column(
                a, 2,
                Ui.text(a, VideoText.title(e), 15f).oneLine(),
                Ui.text(a, sub, 12f, if (e.state == State.FAILED) Ui.ERROR else Ui.TEXT_DIM).apply { maxLines = 2 },
            ).apply { layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f) }
            val parts = mutableListOf<View>(Ui.thumbnail(a, e.id, 56, 32), words)
            if (!shuffle && e.id == wake) parts += badge()
            if (e.state == State.FAILED) {
                parts += Ui.textButton(a, "Try again").apply {
                    setOnClickListener {
                        Downloads.retry(a, e.id)
                        update(force = true)
                    }
                }
            }
            if (AlarmScheduler.canDelete(a, e.id)) parts += deleteButton(e)
            list.addView(
                Ui.row(a, 12, *parts.toTypedArray()).apply { minimumHeight = dp(a, 56) },
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT),
            )
        }
    }

    private fun badge(): TextView = Ui.text(a, "Alarm", 12f, Ui.ON_ACCENT, bold = true).apply {
        background = Ui.rounded(a, Ui.ACCENT, 10)
        setPadding(dp(a, 10), dp(a, 3), dp(a, 10), dp(a, 3))
        contentDescription = "The wake-up video"
    }

    private fun deleteButton(e: VideoLibrary.Entry) = ImageButton(a).apply {
        setImageResource(R.drawable.ic_delete)
        imageTintList = android.content.res.ColorStateList.valueOf(Ui.TEXT_DIM)
        background = Ui.pressable(Ui.rounded(a, Color.TRANSPARENT, 22))
        contentDescription = "Delete ${VideoText.title(e)}"
        layoutParams = LinearLayout.LayoutParams(dp(a, 44), dp(a, 44))
        setOnClickListener {
            MaterialAlertDialogBuilder(a)
                .setTitle("Delete this video?")
                .setMessage("${VideoText.title(e)}\n\nIts files are removed from the phone. You can add it again later.")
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
