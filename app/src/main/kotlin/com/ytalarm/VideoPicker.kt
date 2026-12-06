package com.ytalarm

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The sheet that **Change** on the main screen opens, as in the mockups: paste a link to add a video,
 * the Shuffle switch, and the saved videos, with radio buttons (shuffle off: which one wakes you) or
 * checkboxes (shuffle on: which ones it picks from). Videos not saved yet show but can't be picked.
 * With "Save videos on the phone" off there's no shuffle, and any video can be picked: it streams.
 * [tick] is the main screen's once-a-second refresh, for download progress.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VideoPicker(tick: Long, onClose: () -> Unit) {
    val c = LocalContext.current
    var changed by remember { mutableIntStateOf(0) }
    val s = remember(tick, changed) { PickerState.read(c) }
    var link by rememberSaveable { mutableStateOf("") }
    var linkError by rememberSaveable { mutableStateOf(false) }

    fun add() {
        val id = Rules.parseVideoId(link)
        if (id == null) {
            linkError = true
            return
        }
        // With shuffle on it joins the shuffle once saved; otherwise it's the new wake-up video.
        if (s.shuffle) VideoLibrary.add(c, id) else AlarmScheduler.setVideo(c, id)
        Downloads.queueAll(c)
        link = ""
        changed++
    }

    // Open all the way, not half: the list is at the bottom. Swiping down closes it.
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        // The mockup's #211F26 (M3's default sheet colour is one step darker).
        containerColor = Palette.Surface,
    ) {
        Column(Modifier.verticalScroll(rememberScrollState()).imePadding().padding(start = 20.dp, end = 20.dp, bottom = 20.dp)) {
            Text("Wake-up video", fontSize = 22.sp)
            Text("Add a video", Modifier.padding(top = 14.dp), color = Palette.TextDim, fontSize = 13.sp)
            Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LinkField(link, error = linkError, onChange = { link = it; linkError = false }, onDone = ::add, Modifier.weight(1f))
                Pill("Add", filled = true, onClick = ::add, height = 48.dp)
            }
            if (linkError) {
                Text("That doesn't look like a YouTube link", Modifier.padding(top = 6.dp), color = Palette.Error, fontSize = 12.sp)
            }
            Text(
                when {
                    !s.save -> "It becomes the wake-up video."
                    s.shuffle -> "It's saved on the phone and joins the shuffle."
                    else -> "It's saved on the phone and becomes the wake-up video."
                },
                Modifier.padding(top = 6.dp), color = Palette.TextDim, fontSize = 12.sp,
            )
            if (s.save) {
                ShuffleRow(s.shuffle, onChange = { AlarmScheduler.setShuffle(c, it); changed++ }, Modifier.padding(top = 14.dp))
            }
            Text(
                when {
                    s.shuffle -> "In the shuffle: ${s.pool.size} of ${s.savedIds.size} saved"
                    s.save -> "Saved on this phone"
                    else -> "Your videos"
                },
                Modifier.padding(top = 14.dp), color = Palette.TextDim, fontSize = 13.sp,
            )
            Column(Modifier.padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (e in s.entries) {
                    val pickable = !s.save || e.state == VideoLibrary.State.SAVED
                    PickerRow(
                        e, VideoText.state(e, s.save, s.progress[e.id]), pickable, s.shuffle,
                        checked = if (s.shuffle) pickable && e.id !in s.excluded else e.id == s.wake,
                        onPick = {
                            if (s.shuffle) {
                                if (!AlarmScheduler.setInShuffle(c, e.id, e.id in s.excluded)) {
                                    Toast.makeText(c, "One saved video has to stay in the shuffle.", Toast.LENGTH_SHORT).show()
                                }
                            } else {
                                AlarmScheduler.setVideo(c, e.id)
                            }
                            changed++
                        },
                    )
                }
            }
            Text(
                if (s.save) "Delete saved videos in Settings." else "Saving videos on the phone is off in Settings, so the alarm streams the video.",
                Modifier.fillMaxWidth().padding(top = 10.dp), color = Palette.TextDim, fontSize = 12.sp, textAlign = TextAlign.Center,
            )
        }
    }
}

/** The link to add: one line, 48 dp tall, as in the mockups (M3's text field is 56). */
@Composable
private fun LinkField(value: String, error: Boolean, onChange: (String) -> Unit, onDone: () -> Unit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(8.dp)
    BasicTextField(
        value, onChange,
        modifier.height(48.dp)
            .background(Palette.Field, shape)
            .border(1.dp, if (error) Palette.Error else Palette.OutlineDim, shape)
            .semantics {
                contentDescription = "Add a video"
                if (error) error("That doesn't look like a YouTube link")
            },
        singleLine = true,
        textStyle = TextStyle(color = Palette.Text, fontSize = 15.sp),
        cursorBrush = SolidColor(Palette.Accent),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        decorationBox = { field ->
            Box(Modifier.padding(horizontal = 14.dp), contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) Text("Paste a YouTube link", color = Palette.TextDim, fontSize = 15.sp)
                field()
            }
        },
    )
}

/** Shuffle on or off; tapping anywhere on the row flips it. */
@Composable
private fun ShuffleRow(on: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Palette.SurfaceHigh)
            .toggleable(value = on, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AppIcon(R.drawable.ic_shuffle, Palette.Text, size = 22.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("Shuffle", fontSize = 16.sp)
            Text("A different saved video each morning", color = Palette.TextDim, fontSize = 12.sp)
        }
        Switch(on, onCheckedChange = null, Modifier.padding(start = 4.dp))
    }
}

/**
 * One video: a radio button (shuffle off) or a checkbox (shuffle on). The chosen wake-up video's row is in
 * the accent container colour, not the thumbnails' grey, or a thumbnail not loaded yet would vanish into it.
 */
@Composable
private fun PickerRow(
    e: VideoLibrary.Entry,
    state: String,
    pickable: Boolean,
    shuffle: Boolean,
    checked: Boolean,
    onPick: () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    val pick = if (shuffle) {
        Modifier.toggleable(value = checked, enabled = pickable, role = Role.Checkbox) { onPick() }
    } else {
        Modifier.selectable(selected = checked, enabled = pickable, role = Role.RadioButton, onClick = onPick)
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).clip(shape)
            .then(if (!shuffle && checked) Modifier.background(Palette.AccentContainer) else Modifier)
            .then(pick)
            .padding(start = 8.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Thumbnail(e.id, 72.dp, 40.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                VideoText.title(e), color = if (pickable) Palette.Text else Palette.TextDim, fontSize = 15.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(state, color = Palette.TextDim, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        // The row handles the tap; a screen reader reads the row as one radio button or checkbox.
        if (shuffle) Checkbox(checked, onCheckedChange = null, enabled = pickable)
        else RadioButton(checked, onClick = null, enabled = pickable)
    }
}

/** What the sheet shows, read in one go. */
private data class PickerState(
    val save: Boolean,
    val shuffle: Boolean,
    val entries: List<VideoLibrary.Entry>,
    val savedIds: List<String>,
    val excluded: Set<String>,
    val pool: List<String>,
    val wake: String,
    val progress: Map<String, Int?>,
) {
    companion object {
        fun read(c: Context): PickerState {
            val save = AlarmScheduler.saveVideos(c)
            val entries = VideoLibrary.all(c)
            val saved = entries.filter { it.state == VideoLibrary.State.SAVED }.map { it.id }
            val excluded = AlarmScheduler.shuffleExcluded(c)
            return PickerState(
                save = save,
                shuffle = save && AlarmScheduler.shuffle(c),
                entries = entries,
                savedIds = saved,
                excluded = excluded,
                pool = Rules.shufflePool(saved, excluded),
                wake = AlarmScheduler.wakeVideo(c),
                progress = entries.associate { it.id to Downloads.progress[it.id] },
            )
        }
    }
}
