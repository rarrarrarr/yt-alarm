package com.ytalarm.pair

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.ytalarm.WallClock
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Whether this phone can tell its partner it's ringing over Bluetooth LE: [NONE] before Android 12 (scanning would need
 * the location permission) or without Bluetooth LE, [NEEDS_PERMISSION] until "Nearby devices" is allowed, [OFF] with
 * Bluetooth off.
 */
enum class BleSupport { NONE, NEEDS_PERMISSION, OFF, READY }

/** The Bluetooth LE calls the ring beacon makes. Behind an interface so tests can fake them (Robolectric can't). */
interface BleRadio {
    val support: BleSupport

    /** Advertises [data] as manufacturer data ([RingToken.MANUFACTURER]), in place of anything advertised before. */
    fun advertise(data: ByteArray)

    fun stopAdvertise()

    /** Scans for manufacturer data that starts with [prefix]; each is handed to [onData] on the main thread. */
    fun scan(prefix: ByteArray, onData: (ByteArray) -> Unit)

    fun stopScan()

    companion object {
        /**
         * The runtime permissions it needs ("Nearby devices"), Android 12+. InlinedApi: only asked for, and checked,
         * where support isn't NONE, which is Android 12+.
         */
        @SuppressLint("InlinedApi")
        val PERMISSIONS = arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE)
    }
}

/**
 * The token a ringing phone advertises: [MAGIC], [VERSION], a random nonce for the ring, and an HMAC over the nonce and
 * the minute, with the pair key. Only the partner can make or recognize it, it changes every minute so it can't be
 * followed for long, and a phone knows its own by the nonce. The minute is the wall clock's: phones a little apart
 * still match, as the minutes before and after count too.
 */
internal object RingToken {
    /** Bluetooth SIG's ID for tests and internal use: the token isn't any company's format. */
    const val MANUFACTURER = 0xFFFF
    private val MAGIC = byteArrayOf('Y'.code.toByte(), 'A'.code.toByte())
    private const val VERSION = 1
    const val NONCE = 4
    private const val MAC = 8
    const val BUCKET_MS = 60_000L

    /** What every token starts with, for the scan filter. */
    val prefix: ByteArray = MAGIC + VERSION.toByte()

    fun make(key: ByteArray, now: Long, nonce: ByteArray): ByteArray = prefix + nonce + mac(key, Math.floorDiv(now, BUCKET_MS), nonce)

    /** Whether [data] is the partner's token (made with [key], not with [ownNonce]) at [now], give or take a minute. */
    fun isPartners(key: ByteArray, data: ByteArray, now: Long, ownNonce: ByteArray): Boolean {
        if (data.size != prefix.size + NONCE + MAC || !data.copyOf(prefix.size).contentEquals(prefix)) return false
        val nonce = data.copyOfRange(prefix.size, prefix.size + NONCE)
        if (nonce.contentEquals(ownNonce)) return false
        val mac = data.copyOfRange(prefix.size + NONCE, data.size)
        val bucket = Math.floorDiv(now, BUCKET_MS)
        return (bucket - 1..bucket + 1).any { PairCrypto.same(mac, mac(key, it, nonce)) }
    }

    private fun mac(key: ByteArray, bucket: Long, nonce: ByteArray): ByteArray {
        val b = ByteArray(8) { (bucket shr (56 - 8 * it)).toByte() }
        return PairCrypto.proof(key, "ringing", b, nonce).copyOf(MAC)
    }
}

/**
 * Paired phones telling each other they ring, over Bluetooth LE (docs/two-phone-plan.md, step 8). While this phone
 * rings ([ring]) it advertises its token and scans for its partner's; while the main screen is up ([watch]) it only
 * scans. [partnerRinging] is true from the first token heard until none has been for [LOST_MS]: tokens do go missing,
 * and one missed mustn't flip the ring's rules back and forth. Main thread only. Making it reads nothing.
 */
@Singleton
class RingBeacon @Inject constructor(
    private val radio: BleRadio,
    private val clock: WallClock,
) {
    private val handler = Handler(Looper.getMainLooper())
    private val _partnerRinging = MutableStateFlow(false)

    /** Whether the partner is ringing, as last heard. */
    val partnerRinging: StateFlow<Boolean> = _partnerRinging.asStateFlow()

    val support: BleSupport get() = radio.support

    private var ringKey: ByteArray? = null
    private var watchKey: ByteArray? = null
    private var watchers = 0
    private var nonce = ByteArray(RingToken.NONCE)
    private var scanning = false
    private var lastHeard = 0L
    private var onChange: () -> Unit = {}

    /** This phone rings, paired with [key]: advertises, and scans. [onChange]: [partnerRinging] changed. */
    fun ring(key: ByteArray, onChange: () -> Unit) {
        endRing()
        if (radio.support != BleSupport.READY) return
        ringKey = key
        this.onChange = onChange
        nonce = PairCrypto.nonce().copyOf(RingToken.NONCE)
        advertise.run()
        updateScan()
    }

    /** The ring ended. */
    fun endRing() {
        if (ringKey == null) return
        ringKey = null
        onChange = {}
        handler.removeCallbacks(advertise)
        radio.stopAdvertise()
        updateScan()
    }

    /** The main screen is up, paired with [key]: scans, without advertising. Undone by [unwatch]. */
    fun watch(key: ByteArray) {
        watchKey = key
        watchers++
        if (radio.support == BleSupport.READY) updateScan()
    }

    fun unwatch() {
        if (watchers == 0) return
        if (--watchers == 0) watchKey = null
        updateScan()
    }

    // Again each minute, as the token changes.
    private val advertise = object : Runnable {
        override fun run() {
            val key = ringKey ?: return
            val now = clock.now()
            radio.advertise(RingToken.make(key, now, nonce))
            handler.postDelayed(this, RingToken.BUCKET_MS - Math.floorMod(now, RingToken.BUCKET_MS) + 50)
        }
    }

    private fun updateScan() {
        val want = ringKey != null || watchKey != null
        if (want && !scanning) {
            scanning = true
            radio.scan(RingToken.prefix, ::heard)
        } else if (!want && scanning) {
            scanning = false
            radio.stopScan()
            handler.removeCallbacks(lost)
            set(false)
        }
    }

    private fun heard(data: ByteArray) {
        val now = clock.now()
        val ours = listOfNotNull(ringKey, watchKey).any { RingToken.isPartners(it, data, now, nonce) }
        if (!ours) return
        lastHeard = SystemClock.elapsedRealtime()
        if (!_partnerRinging.value) {
            set(true)
            handler.postDelayed(lost, LOST_MS)
        }
    }

    private val lost = object : Runnable {
        override fun run() {
            val unheard = SystemClock.elapsedRealtime() - lastHeard
            if (unheard >= LOST_MS) set(false) else handler.postDelayed(this, LOST_MS - unheard)
        }
    }

    private fun set(ringing: Boolean) {
        if (_partnerRinging.value == ringing) return
        _partnerRinging.value = ringing
        onChange()
    }

    internal companion object {
        /** How long without a token before the partner counts as no longer ringing. */
        const val LOST_MS = 10_000L
    }
}

/** [BleRadio] on Android's Bluetooth LE. Every call is checked against [support], and any refusal is only logged. */
class AndroidBleRadio @Inject constructor(@param:ApplicationContext private val context: Context) : BleRadio {
    /** Not read while Hilt makes this: the phone may be locked. */
    private val adapter: BluetoothAdapter? by lazy { context.getSystemService(BluetoothManager::class.java)?.adapter }

    override val support: BleSupport
        get() {
            val a = adapter
            return when {
                Build.VERSION.SDK_INT < Build.VERSION_CODES.S || a == null ||
                    !context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE) -> BleSupport.NONE
                BleRadio.PERMISSIONS.any { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED } ->
                    BleSupport.NEEDS_PERMISSION
                !a.isEnabled -> BleSupport.OFF
                else -> BleSupport.READY
            }
        }

    private val advertised = object : AdvertiseCallback() {
        override fun onStartFailure(errorCode: Int) {
            Log.w(TAG, "advertising failed: $errorCode")
        }
    }

    private var onData: (ByteArray) -> Unit = {}

    private val scanned = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            result.scanRecord?.getManufacturerSpecificData(RingToken.MANUFACTURER)?.let { onData(it) }
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>) = results.forEach { onScanResult(0, it) }

        override fun onScanFailed(errorCode: Int) {
            Log.w(TAG, "scan failed: $errorCode")
        }
    }

    @SuppressLint("MissingPermission") // support says READY only with the permissions granted
    override fun advertise(data: ByteArray) {
        if (support != BleSupport.READY) return
        guard("advertise") {
            val advertiser = adapter?.bluetoothLeAdvertiser ?: return@guard
            advertiser.stopAdvertising(advertised)
            advertiser.startAdvertising(
                AdvertiseSettings.Builder()
                    .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                    .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
                    .setConnectable(false)
                    .build(),
                AdvertiseData.Builder().addManufacturerData(RingToken.MANUFACTURER, data).build(),
                advertised,
            )
        }
    }

    @SuppressLint("MissingPermission")
    override fun stopAdvertise() {
        if (support != BleSupport.READY) return
        guard("stop advertising") { adapter?.bluetoothLeAdvertiser?.stopAdvertising(advertised) }
    }

    @SuppressLint("MissingPermission")
    override fun scan(prefix: ByteArray, onData: (ByteArray) -> Unit) {
        if (support != BleSupport.READY) return
        this.onData = onData
        guard("scan") {
            // A filter, so the scan carries on with the screen off.
            val filter = ScanFilter.Builder()
                .setManufacturerData(RingToken.MANUFACTURER, prefix, ByteArray(prefix.size) { -1 })
                .build()
            val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
            adapter?.bluetoothLeScanner?.startScan(listOf(filter), settings, scanned)
        }
    }

    @SuppressLint("MissingPermission")
    override fun stopScan() {
        onData = {}
        if (support != BleSupport.READY) return
        guard("stop scanning") { adapter?.bluetoothLeScanner?.stopScan(scanned) }
    }

    private fun guard(name: String, block: () -> Unit) {
        try {
            block()
        } catch (e: RuntimeException) {
            // Bluetooth turned off meanwhile, or the permission taken away: as if the partner weren't seen.
            Log.w(TAG, "$name failed", e)
        }
    }

    private companion object {
        const val TAG = "RingBeacon"
    }
}

/** The Bluetooth LE radio. A module of its own so tests can replace it (@UninstallModules, @BindValue). */
@Module
@InstallIn(SingletonComponent::class)
abstract class BleModule {
    @Binds
    abstract fun radio(real: AndroidBleRadio): BleRadio
}
