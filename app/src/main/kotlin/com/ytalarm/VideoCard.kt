package com.ytalarm

import android.content.Context
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ytalarm.VideoLibrary.State

/**
 * The main screen's wake-up video card, as in the mockups: the video (or Shuffle), whether it's saved
 * on the phone, saving with a percentage, or failed with **Try again**, and **Change**, which opens the
 * picker. [tick] changes when it should read the video list and settings again.
 */
@Composable
fun VideoCard(tick: Long, modifier: Modifier = Modifier) {
    val c = LocalContext.current
    var picking by rememberSaveable { mutableStateOf(false) }
    // Bumped by Try again and when the picker closes, so the card shows the change at once.
    var changed by remember { mutableIntStateOf(0) }
    val s = remember(tick, changed) { CardState.read(c) }

    Column(
        modifier.fillMaxWidth().background(Palette.Surface, RoundedCornerShape(16.dp))
            .padding(start = 14.dp, top = 2.dp, end = 14.dp, bottom = 14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Wake-up video", Modifier.weight(1f), color = Palette.TextDim, fontSize = 13.sp)
            AccentTextButton("Change", onClick = { picking = true }, iconAfter = R.drawable.ic_chevron)
        }
        if (s.shuffle) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ShuffleStack()
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Shuffle", fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Text(
                        when (s.pool.size) {
                            0 -> "Nothing saved yet: until a video is saved, the alarm streams ${VideoText.title(s.wake)}"
                            1 -> "Only 1 saved video in it so far"
                            else -> "A different one each morning, from ${s.pool.size} videos"
                        },
                        color = Palette.TextDim, fontSize = 13.sp,
                    )
                }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Thumbnail(s.wake.id, 96.dp, 54.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(VideoText.title(s.wake), fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(VideoText.byline(s.wake), color = Palette.TextDim, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Column(Modifier.padding(top = 10.dp)) { CardStatus(s, onRetry = {
            s.failed.forEach { Downloads.retry(c, it.id) }
            changed++
        }) }
    }

    if (picking) {
        VideoPicker(tick, onClose = {
            picking = false
            changed++
        })
    }
}

/** Under the video: saved, saving (with a bar), failed (with Try again), or streaming because saving is off. */
@Composable
private fun CardStatus(s: CardState, onRetry: () -> Unit) {
    if (!s.save) {
        Note("Streams from YouTube. Saving videos on the phone is off in Settings.")
        return
    }
    when {
        s.failed.isNotEmpty() -> {
            val what = if (s.failed.size == 1) "Couldn't save ${if (s.shuffle) VideoText.title(s.failed[0]) else "the video"}"
            else "Couldn't save ${s.failed.size} videos"
            StatusLine(R.drawable.ic_warning, "$what: ${s.failed[0].error ?: "the download failed"}", Palette.Error)
            Note(
                if (s.shuffle) "The shuffle uses the videos that are saved." else
                    "The alarm still works: it streams the video, and plays the tone if that fails too.",
                Modifier.padding(top = 8.dp),
            )
            Pill("Try again", filled = false, onClick = onRetry, Modifier.padding(top = 10.dp))
        }
        s.saving.isNotEmpty() -> {
            val e = s.saving[0]
            val percent = s.progress[e.id]
            val what = if (s.shuffle) VideoText.title(e) else "for offline play"
            StatusLine(
                R.drawable.ic_download,
                if (percent != null) "Saving $what… $percent%"
                else "Waiting to save $what" + if (s.wifiOnly) " (on Wi-Fi)" else "",
                Palette.Text,
            )
            if (percent != null) {
                LinearProgressIndicator(
                    progress = { percent / 100f },
                    Modifier.fillMaxWidth().padding(top = 6.dp),
                    color = Palette.Accent, trackColor = Palette.Placeholder, strokeCap = StrokeCap.Butt,
                    gapSize = 0.dp, drawStopIndicator = {},
                )
            }
            Note(
                if (s.shuffle) "It joins the shuffle once it's saved." else "Until it's saved, the alarm streams the video.",
                Modifier.padding(top = 8.dp),
            )
        }
        s.shuffle -> StatusLine(
            R.drawable.ic_check_circle,
            if (s.pool.isEmpty()) "No saved videos in the shuffle"
            else "All ${s.pool.size} saved for offline · ${Rules.size(s.saved.filter { it.id in s.pool }.sumOf { it.bytes })}",
            Palette.Ok,
        )
        else -> StatusLine(
            R.drawable.ic_check_circle,
            listOfNotNull("Saved for offline", s.wake.quality?.let { "${it}p" }, Rules.size(s.wake.bytes)).joinToString(" · "),
            Palette.Ok,
        )
    }
}

@Composable
private fun StatusLine(@DrawableRes icon: Int, text: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AppIcon(icon, color)
        Text(text, Modifier.weight(1f), color = color, fontSize = 14.sp)
    }
}

@Composable
private fun Note(text: String, modifier: Modifier = Modifier) = Text(text, modifier, color = Palette.TextDim, fontSize = 13.sp)

/** Shuffle's picture, as in the mockups: three video cards stacked, the shuffle icon on the front one. */
@Composable
private fun ShuffleStack() {
    Box(Modifier.size(96.dp, 54.dp)) {
        StackCard(16.dp, 0.dp, Palette.SurfaceHigh)
        StackCard(8.dp, 7.dp, Palette.Placeholder)
        StackCard(0.dp, 14.dp, Color(0xFF403E45)) { AppIcon(R.drawable.ic_shuffle, Palette.Text, size = 20.dp) }
    }
}

@Composable
private fun StackCard(x: Dp, y: Dp, color: Color, content: @Composable () -> Unit = {}) {
    val shape = RoundedCornerShape(6.dp)
    Box(
        Modifier.offset(x, y).size(72.dp, 40.dp).background(color, shape).border(1.dp, Palette.OutlineDim, shape),
        contentAlignment = Alignment.Center,
    ) { content() }
}

/** What the card shows, read in one go. */
private data class CardState(
    val save: Boolean,
    val shuffle: Boolean,
    val wifiOnly: Boolean,
    /** The wake-up video (also what a shuffle with nothing saved streams). */
    val wake: VideoLibrary.Entry,
    val saved: List<VideoLibrary.Entry>,
    val pool: List<String>,
    /**
     * Of the videos the alarm uses (shuffle: those it picks from, or will once saved; otherwise the one
     * video), the ones that failed to save, and the ones saving.
     */
    val failed: List<VideoLibrary.Entry>,
    val saving: List<VideoLibrary.Entry>,
    val progress: Map<String, Int?>,
) {
    companion object {
        fun read(c: Context): CardState {
            val save = AlarmScheduler.saveVideos(c)
            val shuffle = save && AlarmScheduler.shuffle(c)
            val entries = VideoLibrary.all(c)
            val wakeId = AlarmScheduler.wakeVideo(c)
            val excluded = AlarmScheduler.shuffleExcluded(c)
            val saved = entries.filter { it.state == State.SAVED }
            val wake = entries.find { it.id == wakeId } ?: VideoLibrary.Entry(wakeId)
            val watched = if (shuffle) entries.filter { it.id !in excluded } else listOf(wake)
            return CardState(
                save = save,
                shuffle = shuffle,
                wifiOnly = AlarmScheduler.wifiOnly(c),
                wake = wake,
                saved = saved,
                pool = Rules.shufflePool(saved.map { it.id }, excluded),
                failed = watched.filter { it.state == State.FAILED },
                saving = watched.filter { it.state == State.SAVING },
                progress = entries.associate { it.id to Downloads.progress[it.id] },
            )
        }
    }
}
