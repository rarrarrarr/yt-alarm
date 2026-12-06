package com.ytalarm

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.CheckBox
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.Switch
import android.widget.Toast
import com.ytalarm.Ui.dp
import com.ytalarm.Ui.oneLine

/**
 * The sheet that **Change** on the main screen opens, as in the mockups: paste a link to add a video,
 * the Shuffle switch, and the saved videos, with radio buttons (shuffle off: which one wakes you) or
 * checkboxes (shuffle on: which ones it picks from). Videos not saved yet show but can't be picked.
 * With "Save videos on the phone" off there's no shuffle, and any video can be picked: it streams.
 */
class VideoPicker(private val a: Activity, private val onClose: () -> Unit) {
    private val dialog = Dialog(a)
    private val handler = Handler(Looper.getMainLooper())
    private val list = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
    private val listLabel = Ui.text(a, sizeSp = 13f, color = Ui.TEXT_DIM)
    private val addHelp = Ui.text(a, sizeSp = 12f, color = Ui.TEXT_DIM)
    private val shuffle = Switch(a).apply {
        thumbTintList = Ui.accentTint(a)
        trackTintList = Ui.accentTint(a)
        contentDescription = "Shuffle"
    }
    private val tick = object : Runnable {
        override fun run() {
            fill()
            handler.postDelayed(this, 1000)
        }
    }

    fun show() {
        val link = EditText(a).apply {
            hint = "Paste a YouTube link"
            setSingleLine()
            inputType = InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_DONE
            textSize = 15f
            setTextColor(Ui.TEXT)
            setHintTextColor(Ui.TEXT_DIM)
            background = Ui.rounded(a, Color.parseColor("#1D1B20"), 8, Ui.OUTLINE_DIM)
            setPadding(dp(a, 14), 0, dp(a, 14), 0)
            layoutParams = LinearLayout.LayoutParams(0, dp(a, 48), 1f)
            id = android.view.View.generateViewId()
        }
        val add = Ui.pill(a, "Add", filled = true, heightDp = 48).apply {
            setOnClickListener { add(link) }
        }
        link.setOnEditorActionListener { _, _, _ -> add(link); true }
        shuffle.setOnCheckedChangeListener { _, on ->
            AlarmScheduler.setShuffle(a, on)
            fill(force = true)
        }

        val handle = android.view.View(a).apply {
            background = Ui.rounded(a, Ui.OUTLINE, 2)
            layoutParams = LinearLayout.LayoutParams(dp(a, 32), dp(a, 4)).apply { gravity = Gravity.CENTER_HORIZONTAL }
        }
        val shuffleRow = Ui.row(
            a, 12,
            Ui.icon(a, R.drawable.ic_shuffle, Ui.TEXT, 22),
            Ui.column(
                a, 2,
                Ui.text(a, "Shuffle", 16f),
                Ui.text(a, "A different saved video each morning", 12f, Ui.TEXT_DIM),
            ).apply { layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f) },
            shuffle.apply { layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(a, 4) } },
        ).apply {
            background = Ui.rounded(a, Ui.SURFACE_HIGH, 12)
            setPadding(dp(a, 12), dp(a, 10), dp(a, 12), dp(a, 10))
            visibility = if (AlarmScheduler.saveVideos(a)) android.view.View.VISIBLE else android.view.View.GONE
        }
        val content = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(a, 20), dp(a, 10), dp(a, 20), dp(a, 20))
            addView(handle)
            val title = Ui.text(a, "Wake-up video", 22f)
            val addLabel = Ui.text(a, "Add a video", 13f, Ui.TEXT_DIM).apply { labelFor = link.id }
            val footer = Ui.text(a, if (AlarmScheduler.saveVideos(a)) "Delete saved videos in Settings." else "Saving videos on the phone is off in Settings, so the alarm streams the video.", 12f, Ui.TEXT_DIM).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
            listOf(
                title to 14, addLabel to 14, Ui.row(a, 8, link, add) to 6, addHelp to 6,
                shuffleRow to 14, listLabel to 14, list to 6, footer to 10,
            ).forEach { (v, gap) ->
                addView(v, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(a, gap) })
            }
        }

        // A Dialog has an empty title bar unless told not to.
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        dialog.setContentView(ScrollView(a).apply {
            defaultFocusHighlightEnabled = false
            addView(content)
        })
        dialog.window?.apply {
            setGravity(Gravity.BOTTOM)
            setLayout(MATCH_PARENT, WRAP_CONTENT)
            setBackgroundDrawable(GradientDrawable().apply {
                setColor(Ui.SURFACE)
                val r = dp(a, 28).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            })
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        dialog.setOnDismissListener {
            handler.removeCallbacks(tick)
            onClose()
        }
        handler.post(tick)
        dialog.show()
    }

    private fun shuffling() = AlarmScheduler.saveVideos(a) && AlarmScheduler.shuffle(a)

    private fun add(link: EditText) {
        val id = Rules.parseVideoId(link.text.toString())
        if (id == null) {
            link.error = "That doesn't look like a YouTube link"
            return
        }
        // With shuffle on it joins the shuffle once saved; otherwise it's the new wake-up video.
        if (shuffling()) VideoLibrary.add(a, id) else AlarmScheduler.setVideo(a, id)
        Downloads.queueAll(a)
        link.text = null
        fill(force = true)
    }

    // What the list last showed, so the once-a-second refresh rebuilds it only when something changed.
    private var shown: String? = null

    /** Rebuilds the list from the video list and the settings; each second, for download progress. */
    private fun fill(force: Boolean = false) {
        val save = AlarmScheduler.saveVideos(a)
        val shuffleOn = shuffling()
        if (shuffle.isChecked != shuffleOn) shuffle.isChecked = shuffleOn
        val entries = VideoLibrary.all(a)
        val saved = entries.filter { it.state == VideoLibrary.State.SAVED }.map { it.id }
        val excluded = AlarmScheduler.shuffleExcluded(a)
        val wake = AlarmScheduler.wakeVideo(a)
        val now = listOf(save, shuffleOn, entries, excluded, wake, entries.map { Downloads.progress[it.id] }).toString()
        if (!force && now == shown) return
        shown = now
        addHelp.text = when {
            !save -> "It becomes the wake-up video."
            shuffleOn -> "It's saved on the phone and joins the shuffle."
            else -> "It's saved on the phone and becomes the wake-up video."
        }
        listLabel.text = when {
            shuffleOn -> "In the shuffle: ${Rules.shufflePool(saved, excluded).size} of ${saved.size} saved"
            save -> "Saved on this phone"
            else -> "Your videos"
        }
        list.removeAllViews()
        for (e in entries) {
            val pickable = !save || e.state == VideoLibrary.State.SAVED
            val box: CompoundButton = if (shuffleOn) CheckBox(a) else RadioButton(a)
            box.buttonTintList = Ui.accentTint(a)
            box.isChecked = if (shuffleOn) pickable && e.id !in excluded else e.id == wake
            box.isEnabled = pickable
            box.contentDescription = Ui.title(e)
            val choose = {
                if (shuffleOn) {
                    // From the settings, not the box: a CheckBox has already flipped itself when this runs.
                    if (!AlarmScheduler.setInShuffle(a, e.id, e.id in excluded)) {
                        Toast.makeText(a, "One saved video has to stay in the shuffle.", Toast.LENGTH_SHORT).show()
                    }
                } else {
                    AlarmScheduler.setVideo(a, e.id)
                }
                fill(force = true)
            }
            box.setOnClickListener { choose() }
            val words = Ui.column(
                a, 2,
                Ui.text(a, Ui.title(e), 15f, if (pickable) Ui.TEXT else Ui.TEXT_DIM).oneLine(),
                Ui.text(a, Ui.state(e, save), 12f, Ui.TEXT_DIM).oneLine(),
            ).apply { layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f) }
            val row = Ui.row(a, 12, Ui.thumbnail(a, e.id, 72, 40), words, box).apply {
                minimumHeight = dp(a, 60)
                setPadding(dp(a, 8), 0, dp(a, 4), 0)
                // Not the thumbnails' grey, or a thumbnail not loaded yet would vanish into it.
                background = if (!shuffleOn && box.isChecked) Ui.rounded(a, Ui.ACCENT_CONTAINER, 12) else null
                if (pickable) setOnClickListener { choose() }
            }
            list.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(a, 4) })
        }
    }
}
