package com.ytalarm.nfctest

import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.content.Intent
import android.content.pm.PackageManager
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private var adapter: NfcAdapter? = null
    private var driver: Job? = null
    private val nfcState = mutableStateOf("")

    private val readerCallback = NfcAdapter.ReaderCallback { tag -> Reader.exchange(applicationContext, tag, "reader") }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        adapter = NfcAdapter.getDefaultAdapter(this)
        // Like the ring screen: shows over the lock screen and keeps the screen on.
        setShowWhenLocked(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                Surface(Modifier.fillMaxSize()) {
                    LabScreen(nfcState.value, ::unlock) { startActivity(Intent(Settings.ACTION_NFC_SETTINGS)) }
                }
            }
        }
    }

    /** Reads the lock state again whenever it may have changed: screen off/on, or the user unlocking. */
    private val lockWatcher = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = checkLock()
    }

    private fun checkLock() {
        val now = getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
        if (Lab.locked.value != now) Lab.log(if (now) "phone locked: this phone can't read now" else "phone unlocked")
        Lab.locked.value = now
    }

    private fun unlock() {
        getSystemService(KeyguardManager::class.java)?.requestDismissKeyguard(this, null)
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        ContextCompat.registerReceiver(this, lockWatcher, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        checkLock()
    }

    override fun onStop() {
        unregisterReceiver(lockWatcher)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        checkLock()
        val a = adapter
        nfcState.value = when {
            a == null -> "This phone has no NFC."
            !packageManager.hasSystemFeature(PackageManager.FEATURE_NFC_HOST_CARD_EMULATION) -> "This phone can't emulate a card (no HCE)."
            !a.isEnabled -> "NFC is off."
            else -> ""
        }
        if (a == null) return
        // Always on while in front: reads from Android's own polling loop come here instead of to other apps.
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, javaClass).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_MUTABLE,
        )
        a.enableForegroundDispatch(this, pi, null, null)
        driver = lifecycleScope.launch {
            combine(Lab.armed, Lab.mode, Lab.timing, Lab.quietCard, ::Setup).collectLatest { setup ->
                try {
                    if (setup.armed) drive(a, setup.mode, setup.timing, setup.quiet && canQuiet && setup.mode in Lab.QUIET_MODES)
                } finally {
                    // Leave NFC alone until a card exchange in progress ends (CardService clears cardBusyUntil when
                    // the link goes) or times out: changing it now cuts the link before our last answer goes out.
                    withContext(NonCancellable) {
                        while (SystemClock.elapsedRealtime() < Lab.cardBusyUntil) delay(20)
                    }
                    a.disableReaderMode(this@MainActivity)
                    if (pollingIsOff) pollingBack(a)
                }
            }
        }
    }

    override fun onPause() {
        driver?.cancel()
        adapter?.let {
            it.disableReaderMode(this)
            it.disableForegroundDispatch(this)
        }
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val tag = IntentCompat.getParcelableExtra(intent, NfcAdapter.EXTRA_TAG, Tag::class.java) ?: return
        if (Lab.mode.value == Mode.CARD) {
            Lab.log("default polling read something; ignored on Card")
            return
        }
        lifecycleScope.launch(Dispatchers.IO) { Reader.exchange(applicationContext, tag, "reader (default polling)") }
    }

    private data class Setup(val armed: Boolean, val mode: Mode, val timing: Timing, val quiet: Boolean)

    /** [quiet]: polling off whenever this phone is only a card (Lab.quietCard). */
    private suspend fun drive(a: NfcAdapter, mode: Mode, timing: Timing, quiet: Boolean) {
        when (mode) {
            Mode.READER -> {
                readerOn(a)
                awaitCancellation()
            }
            Mode.DEFAULT -> awaitCancellation()
            Mode.CARD -> {
                if (quiet) pollingOff(a)
                awaitCancellation()
            }
            Mode.ALTERNATE -> while (true) {
                if (pollingIsOff) pollingBack(a)
                readerOn(a)
                delay(timing.range.random())
                while (Lab.readerBusy) delay(20)
                readerOff(a)
                if (quiet) pollingOff(a)
                delay(timing.range.random())
                while (SystemClock.elapsedRealtime() < Lab.cardBusyUntil) delay(20)
            }
        }
    }

    private fun readerOn(a: NfcAdapter) = Lab.timed("reader on") { a.enableReaderMode(this, readerCallback, READER_FLAGS, null) }

    private fun readerOff(a: NfcAdapter) = Lab.timed("reader off") { a.disableReaderMode(this) }

    private val canQuiet = Build.VERSION.SDK_INT >= 35
    private var pollingIsOff = false

    /** Android 15+: stop polling, keep listening (answering as a card). */
    private fun pollingOff(a: NfcAdapter) {
        if (Build.VERSION.SDK_INT < 35) return
        try {
            Lab.timed("polling off") { a.setDiscoveryTechnology(this, NfcAdapter.FLAG_READER_DISABLE, NfcAdapter.FLAG_LISTEN_KEEP) }
            pollingIsOff = true
        } catch (e: Exception) {
            Lab.log("polling off failed: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun pollingBack(a: NfcAdapter) {
        if (Build.VERSION.SDK_INT < 35) return
        pollingIsOff = false
        try {
            Lab.timed("polling back") { a.resetDiscoveryTechnology(this) }
        } catch (e: Exception) {
            Lab.log("polling back failed: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private companion object {
        const val READER_FLAGS = NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or
            NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK or NfcAdapter.FLAG_READER_NO_PLATFORM_SOUNDS
    }
}

@Composable
private fun LabScreen(nfcProblem: String, unlock: () -> Unit, openNfcSettings: () -> Unit) {
    val armed by Lab.armed.collectAsStateWithLifecycle()
    val mode by Lab.mode.collectAsStateWithLifecycle()
    val timing by Lab.timing.collectAsStateWithLifecycle()
    val result by Lab.result.collectAsStateWithLifecycle()
    val log by Lab.log.collectAsStateWithLifecycle()

    // One scrolling list, controls first: in landscape the log scrolls up under them instead of having no room.
    LazyColumn(
        Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Text(
                "NFC test · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(top = 12.dp),
            )
        }
        item {
            val locked by Lab.locked.collectAsStateWithLifecycle()
            if (locked) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Locked (shown over the lock screen): this phone can't read, only answer as a card.",
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = unlock) { Text("Unlock") }
                }
            } else {
                Text("Unlocked: this phone can read and answer.", style = MaterialTheme.typography.bodySmall)
            }
        }
        if (nfcProblem.isNotEmpty()) item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(nfcProblem, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
                TextButton(onClick = openNfcSettings) { Text("NFC settings") }
            }
        }
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Mode.entries.forEach { m ->
                    FilterChip(selected = mode == m, onClick = { Lab.mode.value = m }, label = { Text(m.label) }, enabled = !armed)
                }
            }
        }
        item { Text(mode.help, style = MaterialTheme.typography.bodySmall) }
        if (mode in Lab.QUIET_MODES) item {
            val quiet by Lab.quietCard.collectAsStateWithLifecycle()
            val supported = Build.VERSION.SDK_INT >= 35
            FilterChip(
                selected = quiet && supported,
                onClick = { Lab.quietCard.value = !quiet },
                label = { Text(if (supported) "No polling while a card" else "No polling while a card (needs Android 15)") },
                enabled = !armed && supported,
            )
        }
        if (mode == Mode.ALTERNATE) item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Timing.entries.forEach { t ->
                    FilterChip(selected = timing == t, onClick = { Lab.timing.value = t }, label = { Text(t.label) }, enabled = !armed)
                }
            }
        }
        item {
            Button(
                onClick = { if (armed) Lab.disarm("by hand") else Lab.arm() },
                modifier = Modifier.fillMaxWidth().height(64.dp),
                colors = if (armed) ButtonDefaults.buttonColors(containerColor = Color(0xFFE65100)) else ButtonDefaults.buttonColors(),
            ) {
                Text(if (armed) "ARMED: touch the phones together (tap to disarm)" else "Arm", fontSize = 18.sp)
            }
        }
        result?.let {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF2E7D32), contentColor = Color.White)) {
                    Text(it, modifier = Modifier.padding(12.dp), fontSize = 16.sp)
                }
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Log (newest first)", style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.weight(1f))
                TextButton(onClick = Lab::clearLog) { Text("Clear") }
            }
        }
        items(log) { Text(it, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 14.sp) }
    }
}
