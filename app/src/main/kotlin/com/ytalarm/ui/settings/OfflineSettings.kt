package com.ytalarm.ui.settings

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Icon
import com.ytalarm.videos.VideoLibrary.State
import com.ytalarm.settings.AlarmSettings
import com.ytalarm.ui.SectionHeader
import com.ytalarm.ui.SwitchRow
import com.ytalarm.ui.AccentTextButton
import com.ytalarm.ui.AlarmBadge
import com.ytalarm.ui.Thumbnail
import com.ytalarm.ui.Palette
import com.ytalarm.videos.VideoLibrary
import com.ytalarm.videos.VideoRules
import com.ytalarm.videos.VideoText
import com.ytalarm.ytdlp.YtDlpStatus
import com.ytalarm.R

private val qualities = listOf(360, 720, 1080)

/**
 * Settings' Offline video section, as in the mockups: save videos on the phone, quality, Wi-Fi only,
 * the saved videos with their delete buttons (VideoRules.canDelete decides which), and the yt-dlp line.
 * With saving off, the rest is hidden; the files stay. [s] and [progress] come from SettingsViewModel.
 */
@Composable
fun OfflineSettings(
    s: OfflineState,
    progress: Map<String, Int>,
    onSave: (Boolean) -> Unit,
    onQuality: (Int) -> Unit,
    onWifiOnly: (Boolean) -> Unit,
    onRetry: (String) -> Unit,
    onDelete: (String) -> Unit,
) {
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }

    Column {
        SectionHeader("Offline video")
        SwitchRow(
            "Save videos on the phone",
            "No internet needed at ring time, no ads, and they play right after a restart.",
            s.save,
            onChange = onSave,
            Modifier.padding(top = 8.dp),
        )
        if (s.save) {
            QualityRow(s.quality, onPick = onQuality, Modifier.padding(top = 10.dp))
            Text("Quality applies to videos saved from now on.", Modifier.padding(top = 4.dp), color = Palette.TextDim, fontSize = 12.sp)
            SwitchRow("Download on Wi-Fi only", null, s.wifiOnly, onChange = onWifiOnly, Modifier.padding(top = 8.dp))
            Row(Modifier.fillMaxWidth().padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Saved videos", Modifier.weight(1f), fontSize = 16.sp)
                val saved = s.entries.filter { it.state == State.SAVED }
                Text(
                    "${saved.size} ${if (saved.size == 1) "video" else "videos"} · ${VideoText.size(saved.sumOf { it.bytes })}",
                    color = Palette.TextDim, fontSize = 13.sp,
                )
            }
            if (s.entries.isNotEmpty()) {
                Column(
                    Modifier.fillMaxWidth().padding(top = 6.dp)
                        .background(Palette.Surface, RoundedCornerShape(16.dp))
                        .padding(start = 12.dp, top = 4.dp, end = 4.dp, bottom = 4.dp),
                ) {
                    for (e in s.entries) {
                        SavedVideoRow(
                            e,
                            progress = progress[e.id],
                            isAlarm = !s.shuffle && e.id == s.wake,
                            canDelete = e.id in s.deletable,
                            onRetry = { onRetry(e.id) },
                            onDelete = { deleting = e.id },
                        )
                    }
                }
            }
        }
        Text(s.ytDlp, Modifier.padding(top = 14.dp), color = Palette.TextDim, fontSize = 12.sp, lineHeight = 12.sp * 1.5f)
    }

    val toDelete = deleting?.let { id -> s.entries.find { it.id == id } }
    if (toDelete != null) {
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete this video?") },
            text = { Text("${VideoText.title(toDelete)}\n\nIts files are removed from the phone. You can add it again later.") },
            confirmButton = {
                TextButton({
                    onDelete(toDelete.id)
                    deleting = null
                }) { Text("Delete") }
            },
            dismissButton = { TextButton({ deleting = null }) { Text("Cancel") } },
        )
    }
}

/** Material 3's segmented buttons: one is always chosen, in the accent container colour, without M3's tick. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QualityRow(quality: Int, onPick: (Int) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Quality", Modifier.weight(1f), fontSize = 16.sp)
        SingleChoiceSegmentedButtonRow(Modifier.semantics { contentDescription = "Quality" }) {
            qualities.forEachIndexed { i, q ->
                SegmentedButton(
                    selected = q == quality,
                    onClick = { onPick(q) },
                    shape = SegmentedButtonDefaults.itemShape(i, qualities.size),
                    modifier = Modifier.widthIn(min = 70.dp).heightIn(min = 44.dp),
                    colors = SegmentedButtonDefaults.colors(
                        inactiveContentColor = Palette.Text,
                        activeBorderColor = Palette.Outline,
                        inactiveBorderColor = Palette.Outline,
                    ),
                    icon = {},
                ) { Text("${q}p", fontSize = 14.sp, fontWeight = FontWeight.Medium) }
            }
        }
    }
}

/** One saved (or saving, or failed) video: thumbnail, title, what state it's in, and its buttons. */
@Composable
private fun SavedVideoRow(
    e: VideoLibrary.Entry,
    progress: Int?,
    isAlarm: Boolean,
    canDelete: Boolean,
    onRetry: () -> Unit,
    onDelete: () -> Unit,
) {
    val sub = when (e.state) {
        State.SAVED -> listOfNotNull(e.lengthSeconds?.let(VideoText::duration), VideoText.size(e.bytes), DateFormat.format("d MMM", e.savedAt))
            .joinToString(" · ")
        State.FAILED -> "Couldn't save it: ${e.error ?: "the download failed"}"
        State.SAVING -> VideoText.state(e, saving = true, progress = progress)
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Thumbnail(e, 56.dp, 32.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(VideoText.title(e), fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                sub, color = if (e.state == State.FAILED) Palette.Error else Palette.TextDim, fontSize = 12.sp,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        if (isAlarm) AlarmBadge()
        if (e.state == State.FAILED) AccentTextButton("Try again", onClick = onRetry)
        if (canDelete) {
            IconButton(onClick = onDelete, Modifier.size(44.dp)) {
                Icon(painterResource(R.drawable.ic_delete), contentDescription = "Delete ${VideoText.title(e)}", tint = Palette.TextDim)
            }
        }
    }
}

/** What the section shows, read from the settings, the video list and the downloads in one go. */
data class OfflineState(
    val save: Boolean,
    val quality: Int,
    val wifiOnly: Boolean,
    val entries: List<VideoLibrary.Entry>,
    val wake: String,
    val shuffle: Boolean,
    val deletable: Set<String>,
    val ytDlp: String,
) {
    companion object {
        /** From the settings [s], the video list [entries] (VideoLibrary.all) and the yt-dlp status. */
        fun from(s: AlarmSettings, entries: List<VideoLibrary.Entry>, ytDlp: YtDlpStatus): OfflineState {
            val ids = entries.map { it.id }
            val saved = entries.filter { it.state == State.SAVED }.map { it.id }
            val wake = s.wakeVideo
            val shuffle = s.shuffle
            val excluded = s.shuffleExcluded
            return OfflineState(
                save = s.saveVideos,
                quality = s.quality.takeIf { it in qualities } ?: 720,
                wifiOnly = s.wifiOnly,
                entries = entries,
                wake = wake,
                shuffle = shuffle,
                // As AlarmSettingsRepository.canDelete, from the list read once here (it reads the list again for each video).
                deletable = ids.filter { VideoRules.canDelete(it, ids, saved, wake, shuffle, excluded) }.toSet(),
                ytDlp = ytDlpText(ytDlp),
            )
        }
    }
}

/** The yt-dlp that saves videos: its version, when it was updated and checked, and any problem. */
private fun ytDlpText(s: YtDlpStatus): String {
    fun date(ms: Long) = DateFormat.format("d MMM yyyy", ms)
    val lines = mutableListOf("yt-dlp ${s.version} (${s.channel})")
    lines += if (s.updatedAt > 0) "Updated ${date(s.updatedAt)}" else "The version that came with the app"
    lines += if (s.checkedAt > 0) "Last checked for updates ${date(s.checkedAt)}" else "Not checked for updates yet"
    s.problem?.let { lines += it }
    lines += "Updates come from yt-dlp's GitHub releases and are installed only with yt-dlp's signature. " +
        "If yt-dlp changes its signing key, updates stop until the app is updated."
    return lines.joinToString("\n")
}
