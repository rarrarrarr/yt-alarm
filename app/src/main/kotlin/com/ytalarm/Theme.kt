package com.ytalarm

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

/**
 * The mockups' colours (docs/offline-video-plan.md has the link). The Compose theme is built from them, and so
 * are Ui.kt's colours for the screens still made of Views. res/values/themes.xml repeats them for those
 * screens' Material Components widgets until they move to Compose (docs/compose-plan.md).
 */
object Palette {
    val Background = Color(0xFF141317)
    val Surface = Color(0xFF211F26)
    val SurfaceHigh = Color(0xFF2B2930)
    val Placeholder = Color(0xFF36343B)
    val Text = Color(0xFFE7E1E6)
    val TextDim = Color(0xFFCAC4CF)
    val Outline = Color(0xFF938F99)
    val OutlineDim = Color(0xFF49454F)
    val Accent = Color(0xFFFFB4A8)
    val OnAccent = Color(0xFF2D1512)
    /** A chosen item's background (the picked Quality, the wake-up video in the picker). */
    val AccentContainer = Color(0xFF4A3A37)
    val OnAccentContainer = Color(0xFFFFDAD4)
    val Ok = Color(0xFF8CD9C3)
    val Error = Color(0xFFFFB4AB)
    /** The link field's fill in the video picker. */
    val Field = Color(0xFF1D1B20)
}

/**
 * Material 3's dark scheme in the mockups' colours. Fixed, not dynamic colour: the wallpaper would replace the
 * salmon accent. Tertiary is the accent container too, so M3's highlights (the time picker's AM/PM) aren't purple.
 */
private val scheme = darkColorScheme(
    primary = Palette.Accent,
    onPrimary = Palette.OnAccent,
    primaryContainer = Palette.AccentContainer,
    onPrimaryContainer = Palette.OnAccentContainer,
    secondaryContainer = Palette.AccentContainer,
    onSecondaryContainer = Palette.OnAccentContainer,
    tertiaryContainer = Palette.AccentContainer,
    onTertiaryContainer = Palette.OnAccentContainer,
    error = Palette.Error,
    background = Palette.Background,
    onBackground = Palette.Text,
    surface = Palette.Background,
    onSurface = Palette.Text,
    onSurfaceVariant = Palette.TextDim,
    surfaceContainerLowest = Color(0xFF0F0D13),
    surfaceContainerLow = Palette.Field,
    surfaceContainer = Palette.Surface,
    surfaceContainerHigh = Palette.SurfaceHigh,
    surfaceContainerHighest = Palette.Placeholder,
    outline = Palette.Outline,
    outlineVariant = Palette.OutlineDim,
)

/**
 * M3's type scale without its extra letter spacing and fixed line heights, so text sits as it did in the View
 * screens (which used neither). Screens set their sizes where they use them, as the mockups give them.
 */
private val typography = Typography().let { t ->
    fun TextStyle.plain() = copy(letterSpacing = 0.sp, lineHeight = TextUnit.Unspecified)
    Typography(
        displayLarge = t.displayLarge.plain(), displayMedium = t.displayMedium.plain(), displaySmall = t.displaySmall.plain(),
        headlineLarge = t.headlineLarge.plain(), headlineMedium = t.headlineMedium.plain(), headlineSmall = t.headlineSmall.plain(),
        titleLarge = t.titleLarge.plain(), titleMedium = t.titleMedium.plain(), titleSmall = t.titleSmall.plain(),
        bodyLarge = t.bodyLarge.plain(), bodyMedium = t.bodyMedium.plain(), bodySmall = t.bodySmall.plain(),
        labelLarge = t.labelLarge.plain(), labelMedium = t.labelMedium.plain(), labelSmall = t.labelSmall.plain(),
    )
}

/** The app's Material 3 theme. Text and icons are light by default, on any screen, without a Surface around them. */
@Composable
fun YtAlarmTheme(content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = scheme, typography = typography) {
        CompositionLocalProvider(LocalContentColor provides Palette.Text, content = content)
    }
