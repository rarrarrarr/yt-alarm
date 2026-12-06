package com.ytalarm

import android.content.Context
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Icon
import com.ytalarm.VideoLibrary.State

private val qualities = listOf(360, 720, 1080)

/**
 * Settings' Offline video section, as in the mockups: save videos on the phone, quality, Wi-Fi only,
 * the saved videos with their delete buttons (Rules.canDelete decides which), and the yt-dlp line.
 * With saving off, the rest is hidden; the files stay. [tick] is Settings' once-a-second refresh, for
 * download progress.
 */
@Composable
fun OfflineSettings(tick: Long) {
    val c = LocalContext.current
    // Bumped when something changes here, so it shows at once rather than at the next tick.
    var changed by remember { mutableIntStateOf(0) }
    val s = remember(tick, changed) { OfflineState.read(c) }
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }

    Column {
        SectionHeader("Offline video")
        SwitchRow(
            "Save videos on the phone",
            "No internet needed at ring time, no ads, and they play right after a restart.",
            s.save,
            onChange = { on ->
                AlarmScheduler.setSaveVideos(c, on)
                if (on) Downloads.queueAll(c) else Downloads.cancelAll(c)
                changed++
            },
            Modifier.padding(top = 8.dp),
        )
        if (s.save) {
            QualityRow(s.quality, onPick = { AlarmScheduler.setQuality(c, it); changed++ }, Modifier.padding(top = 10.dp))
            Text("Quality applies to videos saved from now on.", Modifier.padding(top = 4.dp), color = Palette.TextDim, fontSize = 12.sp)
            SwitchRow("Download on Wi-Fi only", null, s.wifiOnly, onChange = {
                AlarmScheduler.setWifiOnly(c, it)
                Downloads.requeue(c)
                changed++
            }, Modifier.padding(top = 8.dp))
            Row(Modifier.fillMaxWidth().padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Saved videos", Modifier.weight(1f), fontSize = 16.sp)
                val saved = s.entries.filter { it.state == State.SAVED }
                Text(
                    "${saved.size} ${if (saved.size == 1) "video" else "videos"} · ${Rules.size(saved.sumOf { it.bytes })}",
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
                            progress = s.progress[e.id],
                            isAlarm = !s.shuffle && e.id == s.wake,
                            canDelete = e.id in s.deletable,
                            onRetry = { Downloads.retry(c, e.id); changed++ },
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
                    Downloads.delete(c, toDelete.id)
                    deleting = null
                    changed++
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
        State.SAVED -> listOfNotNull(e.lengthSeconds?.let(Rules::duration), Rules.size(e.bytes), DateFormat.format("d MMM", e.savedAt))
            .joinToString(" · ")
        State.FAILED -> "Couldn't save it: ${e.error ?: "the download failed"}"
        State.SAVING -> VideoText.state(e, saving = true, progress = progress)
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Thumbnail(e.id, 56.dp, 32.dp)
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
private data class OfflineState(
    val save: Boolean,
    val quality: Int,
    val wifiOnly: Boolean,
    val entries: List<VideoLibrary.Entry>,
    val progress: Map<String, Int?>,
    val wake: String,
    val shuffle: Boolean,
    val deletable: Set<String>,
    val ytDlp: String,
) {
    companion object {
        fun read(c: Context): OfflineState {
            val entries = VideoLibrary.all(c)
            val ids = entries.map { it.id }
            val saved = entries.filter { it.state == State.SAVED }.map { it.id }
            val wake = AlarmScheduler.wakeVideo(c)
            val shuffle = AlarmScheduler.shuffle(c)
            val excluded = AlarmScheduler.shuffleExcluded(c)
            return OfflineState(
                save = AlarmScheduler.saveVideos(c),
                quality = AlarmScheduler.quality(c).takeIf { it in qualities } ?: 720,
                wifiOnly = AlarmScheduler.wifiOnly(c),
                entries = entries,
                progress = entries.associate { it.id to Downloads.progress[it.id] },
                wake = wake,
                shuffle = shuffle,
                // As AlarmScheduler.canDelete, from the list read once here (it reads the list again for each video).
                deletable = ids.filter { Rules.canDelete(it, ids, saved, wake, shuffle, excluded) }.toSet(),
                ytDlp = ytDlpStatus(c),
            )
        }
    }
}

/** The yt-dlp that saves videos: its version, when it was updated and checked, and any problem. */
private fun ytDlpStatus(c: Context): String {
    fun date(ms: Long) = DateFormat.format("d MMM yyyy", ms)
    val lines = mutableListOf("yt-dlp ${YtDlpUpdater.installedVersion(c)} (${YtDlpUpdater.installedChannel(c)})")
    val updated = YtDlpUpdater.updatedAt(c)
    lines += if (updated > 0) "Updated ${date(updated)}" else "The version that came with the app"
    val checked = YtDlpUpdater.checkedAt(c)
    lines += if (checked > 0) "Last checked for updates ${date(checked)}" else "Not checked for updates yet"
    YtDlpUpdater.problem(c)?.let { lines += it }
    lines += "Updates come from yt-dlp's GitHub releases and are installed only with yt-dlp's signature. " +
        "If yt-dlp changes its signing key, updates stop until the app is updated."
    return lines.joinToString("\n")
}
