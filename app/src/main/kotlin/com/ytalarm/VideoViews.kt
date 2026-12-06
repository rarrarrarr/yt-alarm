package com.ytalarm

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File

/**
 * Pieces the main screen, the video picker and Settings share to show saved videos, in the mockups'
 * colours (docs/offline-video-plan.md). Plain framework views: the app has no Material library.
 */
object VideoViews {
    val SURFACE = Color.parseColor("#211F26")
    val SURFACE_HIGH = Color.parseColor("#2B2930")
    val PLACEHOLDER = Color.parseColor("#36343B")
    val TEXT = Color.parseColor("#E7E1E6")
    val TEXT_DIM = Color.parseColor("#CAC4CF")
    val OUTLINE = Color.parseColor("#938F99")
    val ACCENT = Color.parseColor("#FFB4A8")
    val ON_ACCENT = Color.parseColor("#2D1512")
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
            if (bold) typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        }

    /** One line, cut short with "…". */
    fun TextView.oneLine() = apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    /** A pill button: filled with the accent, or outlined. */
    fun pill(c: Context, label: String, filled: Boolean) = Button(c).apply {
        text = label
        isAllCaps = false
        textSize = 15f
        stateListAnimator = null
        setTextColor(if (filled) ON_ACCENT else TEXT)
        background = rounded(c, if (filled) ACCENT else Color.TRANSPARENT, 24, if (filled) null else OUTLINE)
        minHeight = dp(c, 44)
        setPadding(dp(c, 18), 0, dp(c, 18), 0)
    }

    /** A borderless text button in the accent colour, at least 44 dp tall. */
    fun textButton(c: Context, label: String) = Button(c).apply {
        text = label
        isAllCaps = false
        textSize = 14f
        stateListAnimator = null
        setTextColor(ACCENT)
        setBackgroundColor(Color.TRANSPARENT)
        minHeight = dp(c, 44)
        minimumHeight = dp(c, 44)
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
