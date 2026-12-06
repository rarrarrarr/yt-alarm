package com.ytalarm

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.NumberPicker
import android.widget.Switch
import android.widget.TextView
import java.io.File

/**
 * The app's look, as in the mockups (docs/offline-video-plan.md has the link): colours and the pieces
 * every screen builds from. Plain framework views: the app has no Material library. The window colours
 * and the dialogs' accent are in res/values/themes.xml.
 */
object Ui {
    val BACKGROUND = Color.parseColor("#141317")
    val SURFACE = Color.parseColor("#211F26")
    val SURFACE_HIGH = Color.parseColor("#2B2930")
    val PLACEHOLDER = Color.parseColor("#36343B")
    val TEXT = Color.parseColor("#E7E1E6")
    val TEXT_DIM = Color.parseColor("#CAC4CF")
    val OUTLINE = Color.parseColor("#938F99")
    val OUTLINE_DIM = Color.parseColor("#49454F")
    val ACCENT = Color.parseColor("#FFB4A8")
    val ON_ACCENT = Color.parseColor("#2D1512")
    /** A chosen item's background (the picked Quality, the wake-up video in the picker). */
    val ACCENT_CONTAINER = Color.parseColor("#4A3A37")
    val ON_ACCENT_CONTAINER = Color.parseColor("#FFDAD4")
    val OK = Color.parseColor("#8CD9C3")
    val ERROR = Color.parseColor("#FFB4AB")

    fun dp(c: Context, v: Int) = (v * c.resources.displayMetrics.density).toInt()

    fun rounded(c: Context, color: Int, radiusDp: Int, strokeColor: Int? = null) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(c, radiusDp).toFloat()
        if (strokeColor != null) setStroke(dp(c, 1), strokeColor)
    }

    fun text(c: Context, s: CharSequence = "", sizeSp: Float = 15f, color: Int = TEXT, bold: Boolean = false) =
        TextView(c).apply {
            text = s
            textSize = sizeSp
            setTextColor(color)
            if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }

    /** One line, cut short with "…". */
    fun TextView.oneLine() = apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    /** [shape] with a ripple when pressed, clipped to the shape. */
    fun pressable(shape: GradientDrawable): RippleDrawable =
        RippleDrawable(ColorStateList.valueOf(Color.argb(40, 255, 255, 255)), shape, shape)

    /** A pill button: filled with the accent, or outlined. Fully rounded at any [heightDp]. */
    fun pill(c: Context, label: String, filled: Boolean, heightDp: Int = 44, sizeSp: Float = 15f) = Button(c).apply {
        text = label
        isAllCaps = false
        textSize = sizeSp
        stateListAnimator = null
        if (filled) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(if (filled) ON_ACCENT else TEXT)
        background = pressable(rounded(c, if (filled) ACCENT else Color.TRANSPARENT, heightDp / 2, if (filled) null else OUTLINE))
        minHeight = dp(c, heightDp)
        minimumHeight = dp(c, heightDp)
        setPadding(dp(c, 18), 0, dp(c, 18), 0)
    }

    /** A borderless text button in the accent colour, at least 44 dp tall. */
    fun textButton(c: Context, label: String, sizeSp: Float = 14f) = Button(c).apply {
        text = label
        isAllCaps = false
        textSize = sizeSp
        stateListAnimator = null
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(ACCENT)
        background = pressable(rounded(c, Color.TRANSPARENT, 22))
        minHeight = dp(c, 44)
        minimumHeight = dp(c, 44)
    }

    /** One of the mockups' stroke icons (res/drawable), in [color]. Decoration: screen readers skip it. */
    fun icon(c: Context, res: Int, color: Int, sizeDp: Int = 18) = ImageView(c).apply {
        setImageResource(res)
        imageTintList = ColorStateList.valueOf(color)
        layoutParams = LinearLayout.LayoutParams(dp(c, sizeDp), dp(c, sizeDp))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** A screen's title bar, 64 dp: the title, after a back arrow that closes [back] if given. */
    fun topBar(a: Activity, title: String, back: Boolean = false): View = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(a, 64)
        setPadding(dp(a, if (back) 8 else 20), 0, dp(a, 20), 0)
        if (back) {
            addView(ImageButton(a).apply {
                setImageResource(R.drawable.ic_back)
                imageTintList = ColorStateList.valueOf(TEXT)
                background = pressable(rounded(a, Color.TRANSPARENT, 24))
                contentDescription = "Back"
                setOnClickListener { a.finish() }
            }, LinearLayout.LayoutParams(dp(a, 48), dp(a, 48)).apply { marginEnd = dp(a, 8) })
        }
        addView(text(a, title, 22f, bold = true).apply { isFocusable = true; isAccessibilityHeading = true })
    }

    /** A section's heading in the accent colour, as Settings' "Offline video". */
    fun sectionHeader(c: Context, title: String) = text(c, title, 14f, ACCENT, bold = true).apply {
        isAccessibilityHeading = true
    }

    /** A thin line between sections. */
    fun divider(c: Context) = View(c).apply { setBackgroundColor(PLACEHOLDER) }

    /**
     * A setting with a switch: its label, an optional line under it ([about], which can be changed),
     * and the switch on the right. Tapping anywhere on the row flips it.
     */
    class SwitchRow(c: Context, label: String, about: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
        val switch = Switch(c).apply {
            isChecked = checked
            contentDescription = label
            thumbTintList = accentTint(c)
            trackTintList = accentTint(c)
            setOnCheckedChangeListener { _, on -> onChange(on) }
        }
        val about: TextView = text(c, about ?: "", 13f, TEXT_DIM).apply {
            setLineSpacing(0f, 1.15f)
            visibility = if (about == null) View.GONE else View.VISIBLE
        }
        val view: View = row(
            c, 16,
            column(c, 2, text(c, label, 16f), this.about).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            },
            switch,
        ).apply {
            minimumHeight = dp(c, 52)
            setPadding(0, dp(c, 4), 0, dp(c, 4))
            setOnClickListener { switch.toggle() }
        }
    }

    /** A setting shown as its value on the right, as "Snooze length  8 min"; tapping it calls [onClick]. */
    class ValueRow(c: Context, label: String, onClick: () -> Unit) {
        val value: TextView = text(c, "", 16f, TEXT_DIM)
        val view: View = row(
            c, 16,
            text(c, label, 16f).apply { layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f) },
            value,
        ).apply {
            minimumHeight = dp(c, 52)
            background = pressable(rounded(c, Color.TRANSPARENT, 8))
            setOnClickListener { onClick() }
        }
    }

    /**
     * Asks for a whole number from [min] to [max] in a dialog with a number wheel, as Settings' snooze
     * length and steps. [onSet] gets the number when OK is pressed.
     */
    fun askNumber(a: Activity, title: String, unit: String, min: Int, max: Int, current: Int, onSet: (Int) -> Unit) {
        val picker = NumberPicker(a).apply {
            minValue = min
            maxValue = max
            value = current.coerceIn(min, max)
            wrapSelectorWheel = false
        }
        val box = row(a, 12, picker, text(a, unit, 16f, TEXT_DIM)).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(a, 12), 0, 0)
        }
        AlertDialog.Builder(a)
            .setTitle(title)
            .setView(box)
            .setPositiveButton("OK") { _, _ -> onSet(picker.value) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** The video's saved thumbnail with rounded corners, or a grey box until there is one. */
    fun thumbnail(c: Context, id: String, widthDp: Int, heightDp: Int): ImageView = ImageView(c).apply {
        layoutParams = LinearLayout.LayoutParams(dp(c, widthDp), dp(c, heightDp))
        scaleType = ImageView.ScaleType.CENTER_CROP
        background = rounded(c, PLACEHOLDER, 6)
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) =
                outline.setRoundRect(0, 0, view.width, view.height, dp(c, 6).toFloat())
        }
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        val f = File(VideoFiles.dir(c, id), VideoFiles.THUMB)
        if (f.length() > 0) BitmapFactory.decodeFile(f.path)?.let { setImageBitmap(it) }
    }

    /** The video's title, or its link until the download has found the title. */
    fun title(e: VideoLibrary.Entry) = e.title ?: "youtu.be/${e.id}"

    /** "Channel · 3:42", with whichever parts are known. */
    fun byline(e: VideoLibrary.Entry) = listOfNotNull(e.channel, e.lengthSeconds?.let(Rules::duration)).joinToString(" · ")

    /** The state of one video for a list row: its length and size once saved, else how saving is going. */
    fun state(e: VideoLibrary.Entry, saving: Boolean): String = when {
        !saving -> e.lengthSeconds?.let(Rules::duration) ?: "Streams from YouTube"
        e.state == VideoLibrary.State.SAVED ->
            listOfNotNull(e.lengthSeconds?.let(Rules::duration), Rules.size(e.bytes)).joinToString(" · ")
        e.state == VideoLibrary.State.FAILED -> "Couldn't save it"
        else -> Downloads.progress[e.id]?.let { "Saving… $it%" } ?: "Waiting to save"
    }

    /** A row of [children] laid out side by side, centred vertically. */
    fun row(c: Context, gapDp: Int, vararg children: View) = LinearLayout(c).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        children.forEachIndexed { i, v ->
            val lp = (v.layoutParams as? LinearLayout.LayoutParams)
                ?: LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            if (i > 0) lp.marginStart = dp(c, gapDp)
            addView(v, lp)
        }
    }

    /** A column of [children], each as wide as the column. */
    fun column(c: Context, gapDp: Int, vararg children: View) = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        children.forEachIndexed { i, v ->
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            if (i > 0) lp.topMargin = dp(c, gapDp)
            addView(v, lp)
        }
    }

    /** Tints a framework Switch, RadioButton or CheckBox in the accent colour. */
    fun accentTint(c: Context): ColorStateList = ColorStateList(
        arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
        intArrayOf(ACCENT, OUTLINE),
    )
}
