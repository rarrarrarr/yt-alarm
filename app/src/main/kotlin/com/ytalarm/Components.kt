package com.ytalarm

import android.graphics.BitmapFactory
import android.widget.NumberPicker
import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.withContext
import java.io.File

/*
 * The pieces every Compose screen builds from, in the mockups' look (docs/compose-plan.md).
 */

/**
 * A count that goes up when what the screens show may have changed: the video list (VideoLibrary.changes),
 * a setting (AlarmScheduler.changes, from here or from the alarm), the yt-dlp line (YtDlpUpdater.changes),
 * and each time the screen comes back, for what nothing announces (permissions changed in the phone's
 * settings). Read it as a key, to read them again. Nothing is watched while the screen is in the background.
 */
@Composable
fun changes(): Int {
    val c = LocalContext.current
    var count by remember { mutableIntStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            count++
            merge(VideoLibrary.changes.drop(1), AlarmScheduler.changes(c), YtDlpUpdater.changes(c)).collect { count++ }
        }
    }
    return count
}

/** Saving videos' progress (0 to 100) by id, from Downloads.progress, while the screen shows. */
@Composable
fun downloadProgress(): Map<String, Int> {
    val c = LocalContext.current
    val flow = remember(c) { Downloads.progress(c) }
    return flow.collectAsStateWithLifecycle(emptyMap()).value
}

/** A screen's title bar, 64 dp: the title, after a back arrow calling [onBack] if given. */
@Composable
fun TopBar(title: String, onBack: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = if (onBack != null) 8.dp else 20.dp, end = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            IconButton(onClick = onBack, Modifier.size(48.dp)) {
                Icon(painterResource(R.drawable.ic_back), contentDescription = "Back", tint = Palette.Text)
            }
            Spacer(Modifier.width(8.dp))
        }
        Text(title, fontSize = 22.sp, fontWeight = FontWeight.Medium, modifier = Modifier.semantics { heading() })
    }
}

/** A section's heading in the accent colour, as Settings' "Offline video". */
@Composable
fun SectionHeader(title: String, modifier: Modifier = Modifier) = Text(
    title, modifier.semantics { heading() },
    color = Palette.Accent, fontSize = 14.sp, fontWeight = FontWeight.Medium,
)

/** A thin line between sections. */
@Composable
fun SectionDivider(modifier: Modifier = Modifier) = HorizontalDivider(modifier, thickness = 1.dp, color = Palette.Placeholder)

/**
 * A setting with a switch: its label, an optional line under it ([about]), and the switch on the right.
 * Tapping anywhere on the row flips it; a screen reader reads the row as one switch.
 */
@Composable
fun SwitchRow(label: String, about: String?, checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 52.dp)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, fontSize = 16.sp)
            if (about != null) Text(about, color = Palette.TextDim, fontSize = 13.sp, lineHeight = 13.sp * 1.35f)
        }
        // The row handles the tap, so the switch itself doesn't (it would be read and tapped twice).
        Switch(checked = checked, onCheckedChange = null)
    }
}

/** A setting shown as its value on the right, as "Snooze length  8 min"; tapping it calls [onClick]. */
@Composable
fun ValueRow(label: String, value: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(label, Modifier.weight(1f), fontSize = 16.sp)
        Text(value, color = Palette.TextDim, fontSize = 16.sp)
    }
}

/**
 * A Material 3 button: filled with the accent, or outlined (with light words, as in the mockups, not M3's
 * accent ones). Fully rounded; [height] is its height.
 */
@Composable
fun Pill(
    label: String,
    filled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 44.dp,
    fontSize: TextUnit = 15.sp,
    enabled: Boolean = true,
) {
    val m = modifier.heightIn(min = height)
    val text = @Composable { Text(label, fontSize = fontSize, fontWeight = FontWeight.Medium) }
    if (filled) {
        Button(onClick, m, enabled = enabled, shape = CircleShape) { text() }
    } else {
        OutlinedButton(
            onClick, m, enabled = enabled, shape = CircleShape,
            colors = ButtonDefaults.outlinedButtonColors(contentColor = Palette.Text),
            border = BorderStroke(1.dp, Palette.Outline),
        ) { text() }
    }
}

/** A Material 3 text button in the accent colour, at least 44 dp tall, with an optional icon after the words. */
@Composable
fun AccentTextButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = 14.sp,
    @DrawableRes iconAfter: Int? = null,
) {
    TextButton(
        onClick, modifier.heightIn(min = 44.dp),
        contentPadding = if (iconAfter != null) PaddingValues(start = 12.dp, end = 4.dp) else ButtonDefaults.TextButtonContentPadding,
    ) {
        Text(label, fontSize = fontSize, fontWeight = FontWeight.Medium)
        if (iconAfter != null) {
            Spacer(Modifier.width(2.dp))
            AppIcon(iconAfter, Palette.Accent)
        }
    }
}

/** One of the mockups' stroke icons (res/drawable), in [color]. Decoration: screen readers skip it. */
@Composable
fun AppIcon(@DrawableRes res: Int, color: Color, modifier: Modifier = Modifier, size: Dp = 18.dp) =
    Icon(painterResource(res), contentDescription = null, modifier.size(size), tint = color)

/** The "Alarm" mark on the wake-up video in Settings' saved videos. */
@Composable
fun AlarmBadge(modifier: Modifier = Modifier) = Text(
    "Alarm",
    modifier
        .background(Palette.Accent, RoundedCornerShape(10.dp))
        .padding(horizontal = 10.dp, vertical = 3.dp)
        .semantics { this.contentDescription = "The wake-up video" },
    color = Palette.OnAccent, fontSize = 12.sp, fontWeight = FontWeight.Medium,
)

/** Marks a shown thumbnail image, for tests: it has no description (the title next to it says what it is). */
internal const val THUMBNAIL_TAG = "thumbnail"

/**
 * The video's saved thumbnail with rounded corners, or a grey box until there is one. Read off the main thread,
 * and again when the video's entry says its files changed (saved, saved again, or gone), not only when the
 * video does: a video added here has no thumbnail until its download finishes.
 */
@Composable
fun Thumbnail(video: VideoLibrary.Entry, width: Dp, height: Dp, modifier: Modifier = Modifier) {
    val id = video.id
    val context = LocalContext.current
    // Previews have no files to read: the grey box.
    val preview = LocalInspectionMode.current
    val image by produceState<ImageBitmap?>(null, id, video.thumb, video.savedAt) {
        if (preview) return@produceState
        value = withContext(Dispatchers.IO) {
            val f = File(VideoFiles.dir(context, id), VideoFiles.THUMB)
            if (f.length() > 0) BitmapFactory.decodeFile(f.path)?.asImageBitmap() else null
        }
    }
    Box(modifier.size(width, height).clip(RoundedCornerShape(6.dp)).background(Palette.Placeholder)) {
        image?.let { Image(it, contentDescription = null, Modifier.size(width, height).testTag(THUMBNAIL_TAG), contentScale = ContentScale.Crop) }
    }
}

/**
 * Asks for a whole number from [min] to [max] with Android's number wheel, in a Material 3 dialog, as Settings'
 * snooze length and steps. [onSet] gets the number when OK is pressed; [onDismiss] closes it either way.
 */
@Composable
fun NumberDialog(
    title: String,
    unit: String,
    min: Int,
    max: Int,
    current: Int,
    onSet: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    var value by rememberSaveable { mutableIntStateOf(current.coerceIn(min, max)) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Row(
                Modifier.fillMaxWidth().padding(top = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AndroidView(
                    factory = { c ->
                        NumberPicker(c).apply {
                            minValue = min
                            maxValue = max
                            wrapSelectorWheel = false
                            setOnValueChangedListener { _, _, v -> value = v }
                        }
                    },
                    update = { if (it.value != value) it.value = value },
                )
                Text(unit, color = Palette.TextDim, fontSize = 16.sp)
            }
        },
        confirmButton = { TextButton({ onSet(value); onDismiss() }) { Text("OK") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}

// Previews: open this file in Android Studio, or render them with the android CLI.

@Composable
private fun PreviewFrame(content: @Composable () -> Unit) = YtAlarmTheme {
    Surface(color = Palette.Background) { Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() } }
}

@Preview(widthDp = 400)
@Composable
private fun RowsPreview() = PreviewFrame {
    TopBar("Settings", onBack = {})
    ValueRow("Snooze length", "8 min", onClick = {})
    SwitchRow("Walk to stop", "On · 12 steps", checked = true, onChange = {})
    SwitchRow("Snooze needs walking too", null, checked = false, onChange = {})
    SectionDivider()
    SectionHeader("Offline video")
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Thumbnail(VideoLibrary.Entry("none"), 56.dp, 32.dp)
        Text("A video title", Modifier.weight(1f), fontSize = 15.sp)
        AlarmBadge()
    }
}

@Preview(widthDp = 400)
@Composable
private fun ButtonsPreview() = PreviewFrame {
    Pill("Set alarm (daily)", filled = true, onClick = {}, Modifier.fillMaxWidth(), height = 52.dp, fontSize = 16.sp)
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Pill("Turn off", filled = false, onClick = {}, Modifier.weight(1f), height = 48.dp)
        Pill("Test in 10 s", filled = false, onClick = {}, Modifier.weight(1f), height = 48.dp)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        AccentTextButton("Settings", onClick = {}, fontSize = 15.sp)
        AccentTextButton("Change", onClick = {}, iconAfter = R.drawable.ic_chevron)
        AppIcon(R.drawable.ic_warning, Palette.Error)
    }
}
