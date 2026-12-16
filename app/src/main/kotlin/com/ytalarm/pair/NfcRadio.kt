package com.ytalarm.pair

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.tech.IsoDep
import android.os.Build
import android.util.Log
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.IOException
import javax.inject.Inject

/** Whether this phone can tap: [NONE] without NFC or card emulation (the feature isn't shown), [OFF] with NFC off. */
enum class TapSupport { NONE, OFF, READY }

/**
 * The NFC calls a tap makes. Behind an interface so tests can watch them (Robolectric has no NFC to speak of).
 * [Taps] makes the reader and polling calls off the main thread: they take 10–30 ms, but sometimes stall for 1–2 s.
 */
interface NfcRadio {
    val support: TapSupport

    /** Android 15+: polling can be turned off while this phone is only a card (setDiscoveryTechnology). */
    val canQuietCard: Boolean

    /** Reader mode on for [host]: each card found reaches [onCard] on a binder thread, its link open, until it returns. */
    fun readerOn(host: Activity, onCard: (CardLink) -> Unit)

    fun readerOff(host: Activity)

    /** Stops polling while still answering as a card. Only when [canQuietCard]. */
    fun quietCard(host: Activity)

    /** Polling back as Android has it. Only when [canQuietCard]. */
    fun pollingBack(host: Activity)

    /**
     * Foreground dispatch on or off, on the main thread. On while a tap screen is in front, so anything Android's own
     * polling reads comes to [host] (which ignores it) instead of opening another app, or a "no app for this tag"
     * message, over the screen.
     */
    fun dispatch(host: Activity, on: Boolean)
}

class AndroidNfcRadio @Inject constructor(@param:ApplicationContext private val context: Context) : NfcRadio {
    /** Not read while Hilt makes this: the phone may be locked, and nothing here needs storage, but it costs a binder call. */
    private val adapter: NfcAdapter? by lazy { NfcAdapter.getDefaultAdapter(context) }

    override val support: TapSupport
        get() {
            val a = adapter
            return when {
                a == null || !context.packageManager.hasSystemFeature(PackageManager.FEATURE_NFC_HOST_CARD_EMULATION) ->
                    TapSupport.NONE
                !a.isEnabled -> TapSupport.OFF
                else -> TapSupport.READY
            }
        }

    override val canQuietCard get() = Build.VERSION.SDK_INT >= 35

    override fun readerOn(host: Activity, onCard: (CardLink) -> Unit) {
        adapter?.enableReaderMode(host, { tag -> open(tag, onCard) }, READER_FLAGS, null)
    }

    override fun readerOff(host: Activity) {
        adapter?.disableReaderMode(host)
    }

    override fun quietCard(host: Activity) {
        if (Build.VERSION.SDK_INT >= 35) {
            adapter?.setDiscoveryTechnology(host, NfcAdapter.FLAG_READER_DISABLE, NfcAdapter.FLAG_LISTEN_KEEP)
        }
    }

    override fun pollingBack(host: Activity) {
        if (Build.VERSION.SDK_INT >= 35) adapter?.resetDiscoveryTechnology(host)
    }

    override fun dispatch(host: Activity, on: Boolean) {
        val a = adapter ?: return
        if (!on) return a.disableForegroundDispatch(host)
        // Mutable: Android adds the tag to it. SINGLE_TOP: to the activity in front, not a new one.
        val intent = Intent(host, host.javaClass).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        a.enableForegroundDispatch(host, PendingIntent.getActivity(host, 0, intent, PendingIntent.FLAG_MUTABLE), null, null)
    }

    private fun open(tag: Tag, onCard: (CardLink) -> Unit) {
        val iso = IsoDep.get(tag) ?: return // not a card that speaks APDUs: no phone
        try {
            iso.connect()
            iso.timeout = LINK_TIMEOUT_MS
            onCard(CardLink(iso::transceive))
        } catch (e: IOException) {
            Log.i(TAG, "lost the card before the exchange: $e")
        } finally {
            runCatching { iso.close() }
        }
    }

    private companion object {
        const val TAG = "Taps"
        const val LINK_TIMEOUT_MS = 2000
        const val READER_FLAGS = NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or
            NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK or NfcAdapter.FLAG_READER_NO_PLATFORM_SOUNDS
    }
}

/** The NFC radio. A module of its own so that tests can replace just this (@UninstallModules, @BindValue). */
@Module
@InstallIn(SingletonComponent::class)
abstract class NfcModule {
    @Binds
    abstract fun radio(real: AndroidNfcRadio): NfcRadio
}
