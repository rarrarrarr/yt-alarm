package com.ytalarm

import android.content.Context
import androidx.compose.ui.graphics.toArgb

/**
 * Palette's colours (Theme.kt) as colour ints, and dp, for the ring screen while it's still made of Views.
 * This file goes when the ring screen moves to Compose (docs/compose-plan.md, phase 4).
 */
object Ui {
    val SURFACE = Palette.Surface.toArgb()
    val TEXT = Palette.Text.toArgb()
    val TEXT_DIM = Palette.TextDim.toArgb()
    val OUTLINE = Palette.Outline.toArgb()
    val OUTLINE_DIM = Palette.OutlineDim.toArgb()
    val ACCENT = Palette.Accent.toArgb()
    val ON_ACCENT = Palette.OnAccent.toArgb()

    fun dp(c: Context, v: Int) = (v * c.resources.displayMetrics.density).toInt()
}
