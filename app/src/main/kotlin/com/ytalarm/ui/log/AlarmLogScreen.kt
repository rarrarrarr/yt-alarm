package com.ytalarm.ui.log

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.ZoneId
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import com.ytalarm.BuildConfig
import com.ytalarm.alarmlog.AlarmLog
import com.ytalarm.alarmlog.IssueReport
import com.ytalarm.alarmlog.LogEntry
import com.ytalarm.alarmlog.LogText
import com.ytalarm.ui.AccentTextButton
import com.ytalarm.ui.Palette
import com.ytalarm.ui.Pill
import com.ytalarm.ui.SectionHeader
import com.ytalarm.ui.TopBar
import com.ytalarm.ui.YtAlarmTheme

/** "Recent alarms", from Settings: the alarm log (AlarmLog) in plain words. */
@AndroidEntryPoint
class AlarmLogActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { YtAlarmTheme { AlarmLogScreen(onBack = ::finish) } }
    }
}

/** The log's lines, read again each time one is added; null until the first read. */
@HiltViewModel
class AlarmLogViewModel @Inject constructor(log: AlarmLog) : ViewModel() {
    val entries: StateFlow<List<LogEntry>?> = log.changes
        .onStart { emit(Unit) }
        .map { log.recent() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
}

/**
 * The log, newest first, under a heading for each day. Copy puts all of it on the clipboard as text
 * (LogText.copy), for a bug report or a chat. Tapping a line selects its alarm (its ring ID): its lines are
 * marked, and Report an issue takes only them (IssueReport). [zone]: the times' time zone; tests fix it.
 * [openUrl]: opens the report's link; tests catch it.
 */
@Composable
fun AlarmLogScreen(
    onBack: () -> Unit,
    vm: AlarmLogViewModel = hiltViewModel(),
    zone: ZoneId = ZoneId.systemDefault(),
    openUrl: ((String) -> Unit)? = null,
) {
    val entries by vm.entries.collectAsStateWithLifecycle()
    val days = remember(entries, zone) { entries?.let { LogText.days(it, zone) } }
    val c = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val open = openUrl ?: { url -> Browser.open(c, url) }

    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        Box {
            TopBar("Recent alarms", onBack = onBack)
            if (!entries.isNullOrEmpty()) {
                AccentTextButton(
                    if (copied) "Copied" else "Copy",
                    onClick = {
                        val text = LogText.copy(entries.orEmpty(), zone, BuildConfig.VERSION_NAME)
                        c.getSystemService(ClipboardManager::class.java)
                            ?.setPrimaryClip(ClipData.newPlainText("YT Alarm log", text))
                        copied = true
                    },
                    Modifier.align(Alignment.CenterEnd).padding(end = 8.dp),
                )
            }
        }
        when {
            days == null -> {}
            days.isEmpty() -> Text(
                "Nothing yet. Each alarm adds lines here as it's set, rings and stops.",
                Modifier.padding(horizontal = 20.dp), color = Palette.TextDim, fontSize = 14.sp,
            )
            else -> {
                LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 12.dp)) {
                    for (day in days) {
                        item(key = day.date.toString()) {
                            SectionHeader(day.title, Modifier.padding(start = 8.dp, top = 16.dp, bottom = 6.dp))
                        }
                        items(day.lines) { line ->
                            LogLine(line, marked = line.ring != null && line.ring == selected) {
                                if (line.ring != null) selected = if (selected == line.ring) null else line.ring
                            }
                        }
                    }
                }
                Pill(
                    if (selected == null) "Report an issue" else "Report this alarm",
                    filled = false,
                    onClick = {
                        val device = IssueReport.Device(Build.VERSION.RELEASE, Build.VERSION.SDK_INT, Build.MANUFACTURER, Build.MODEL)
                        open(IssueReport.url(entries.orEmpty(), selected, zone, BuildConfig.VERSION_NAME, device))
                    },
                    Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                )
            }
        }
    }
}

/** A line: its time and words. [marked]: its alarm is selected. Tapping it calls [onClick]. */
@Composable
private fun LogLine(line: LogText.Line, marked: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
            .background(if (marked) Palette.SurfaceHigh else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(line.time, Modifier.width(64.dp), color = Palette.TextDim, fontSize = 13.sp)
        Text(line.text, Modifier.weight(1f), fontSize = 14.sp, lineHeight = 14.sp * 1.35f)
    }
}
