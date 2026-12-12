package com.ytalarm.ytdlp

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.bouncycastle.openpgp.PGPCompressedData
import org.bouncycastle.openpgp.PGPPublicKeyRingCollection
import org.bouncycastle.openpgp.PGPSignature
import org.bouncycastle.openpgp.PGPSignatureList
import org.bouncycastle.openpgp.PGPUtil
import org.bouncycastle.openpgp.bc.BcPGPObjectFactory
import org.bouncycastle.openpgp.operator.bc.BcKeyFingerprintCalculator
import org.bouncycastle.openpgp.operator.bc.BcPGPContentVerifierBuilderProvider
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import com.ytalarm.IoDispatcher
import com.ytalarm.alarmlog.AlarmLog
import com.ytalarm.alarmlog.LogKind
import com.ytalarm.YtDlpStatusStore
import com.ytalarm.WallClock
import com.ytalarm.videos.YtDlpChannel
import com.ytalarm.videos.YtDlpUpdates
import com.ytalarm.R
import com.ytalarm.BuildConfig
import androidx.hilt.work.HiltWorker
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

/**
 * What Settings shows about yt-dlp: the installed [version] and its [channel], when it was [updatedAt] and
 * [checkedAt] (0 for never), and why the last check didn't install an update ([problem], null if it went fine).
 */
data class YtDlpStatus(val version: String, val channel: String, val updatedAt: Long, val checkedAt: Long, val problem: String?)

/**
 * Installs newer yt-dlp releases into youtubedl-android's folder, in place of the library's own updater,
 * which checks nothing. An update is installed only if all of this holds:
 * 1. Its release (GitHub's latest for the channel) is newer than the installed yt-dlp: never backwards.
 * 2. Its `SHA2-256SUMS` carries a valid signature by yt-dlp's signing key, built into the app
 *    (`res/raw/ytdlp_signing_key.asc`), whose fingerprint is exactly [YtDlpSignature.FINGERPRINT].
 * 3. The downloaded `yt-dlp` has the SHA-256 that file lists for it.
 * 4. The version inside it is the release's name. The signature covers the checksums but not the
 *    release name, so this stops an older signed release being passed off as a newer one.
 * Otherwise nothing changes, and Settings shows why ([YtDlpStatus.problem]).
 *
 * Runs only with the phone unlocked: the library's folder is in normal storage. If yt-dlp changes its
 * signing key, updates stop until an app update brings the new key.
 *
 * Each check is logged (AlarmLog's YTDLP line): what it found, and whether the weekly check or a download asked.
 */
@Singleton
class YtDlpUpdater @Inject constructor(
    @ApplicationContext context: Context,
    private val clock: WallClock,
    @param:IoDispatcher private val io: CoroutineDispatcher,
    private val http: Http,
    private val signature: SignatureCheck,
    private val log: AlarmLog,
    /** The status's file ([openStore]), from StoresModule. internal: tests set up a status through it. */
    @param:YtDlpStatusStore internal val store: DataStore<Preferences>,
) : YtDlpUpdates {
    private val c = context.applicationContext

    /** Whether `SHA2-256SUMS` ([sums]) carries a valid signature ([sig]) by yt-dlp's key; tests fake it. */
    fun interface SignatureCheck {
        fun verify(sums: ByteArray, sig: ByteArray): Boolean

        /** The real check, with the key built into the app (YtDlpSignature). */
        class Real @Inject constructor(@param:ApplicationContext private val c: Context) : SignatureCheck {
            override fun verify(sums: ByteArray, sig: ByteArray) =
                c.resources.openRawResource(R.raw.ytdlp_signing_key).use { YtDlpSignature.verify(sums, sig, it) }
        }
    }

    /** Fetches what the updater needs; tests fake it. */
    interface Http {
        fun get(url: String): ByteArray
        fun download(url: String, out: File)

        object Real : Http {
            private fun open(url: String): HttpURLConnection {
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 20_000
                conn.readTimeout = 60_000
                conn.setRequestProperty("User-Agent", "yt-alarm")
                if (url.startsWith("https://api.github.com/")) conn.setRequestProperty("Accept", "application/vnd.github+json")
                if (conn.responseCode != 200) {
                    conn.disconnect()
                    throw IOException("HTTP ${conn.responseCode} from ${URL(url).host}")
                }
                return conn
            }

            override fun get(url: String): ByteArray {
                val conn = open(url)
                try {
                    // readNBytes needs Android 13.
                    val out = java.io.ByteArrayOutputStream()
                    conn.inputStream.use { input ->
                        val buf = ByteArray(8192)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            if (out.size() > MAX_SMALL) throw IOException("too large")
                        }
                    }
                    return out.toByteArray()
                } finally {
                    conn.disconnect()
                }
            }

            override fun download(url: String, out: File) {
                val conn = open(url)
                try {
                    conn.inputStream.use { input -> out.outputStream().use { input.copyTo(it) } }
                } finally {
                    conn.disconnect()
                }
            }

            private const val MAX_SMALL = 1 shl 20
        }
    }

    /** An update that was found but failed a check. */
    class Unverified(message: String) : Exception(message)

    override suspend fun installed(): String = status.first().version

    // On IO: the checks fetch and read files, and the weekly check calls this from Dispatchers.Default.
    override suspend fun update(channel: YtDlpChannel): Boolean = check(channel, BY_DOWNLOAD)

    /** As [update]; [by] says who asked, for the log: [BY_WEEKLY] or [BY_DOWNLOAD]. */
    suspend fun check(channel: YtDlpChannel, by: String): Boolean = withContext(io) {
        updating.withLock { tryInstall(channel, by) }
    }

    private suspend fun tryInstall(channel: YtDlpChannel, by: String): Boolean {
        val problem = try {
            val before = installed()
            val installedNow = install(channel)
            val line = mutableListOf<Pair<String, Any>>("by" to by, "channel" to channel.name.lowercase())
            line += "result" to if (installedNow) "installed" else "up to date"
            line += "version" to installed()
            if (installedNow) line += "before" to before
            log.add(LogKind.YTDLP, null, *line.toTypedArray())
            return installedNow
        } catch (e: CancellationException) {
            throw e // the job was stopped: nothing wrong with yt-dlp
        } catch (e: Unverified) {
            "Update couldn't be verified: ${e.message}"
        } catch (e: IOException) {
            "Couldn't check for an update: ${e.message}"
        } catch (e: Exception) {
            "Update failed: ${e.message ?: e.javaClass.simpleName}"
        }
        record(problem)
        log.add(LogKind.YTDLP, null, "by" to by, "channel" to channel.name.lowercase(), "result" to "problem", "problem" to problem)
        return false
    }

    private suspend fun install(channel: YtDlpChannel): Boolean {
        val release = JSONObject(String(http.get(apiUrl(channel))))
        val name = release.getString("tag_name")
        if (YtDlpRules.ytDlpVersion(name) == null) throw Unverified("unexpected release name \"$name\"")
        val assets = release.getJSONArray("assets").let { a ->
            (0 until a.length()).associate { a.getJSONObject(it).let { o -> o.getString("name") to o.getString("browser_download_url") } }
        }
        fun asset(n: String) = assets[n] ?: throw Unverified("the release has no $n")

        if (!YtDlpRules.isNewerYtDlp(name, installed())) {
            record(problem = null)
            return false
        }
        val sums = http.get(asset(SUMS))
        val sig = http.get(asset("$SUMS.sig"))
        if (!signature.verify(sums, sig)) throw Unverified("the signature doesn't match yt-dlp's key")
        val expected = YtDlpRules.checksumOf(String(sums), BIN) ?: throw Unverified("no checksum for $BIN")

        val dir = libraryDir(c).apply { mkdirs() }
        val tmp = File(dir, "$BIN.download")
        try {
            http.download(asset(BIN), tmp)
            if (sha256(tmp) != expected) throw Unverified("the download's checksum is wrong")
            val inside = versionInside(tmp)
            if (inside != name) throw Unverified("the download is version ${inside ?: "unknown"}, not $name")
            // A rename replaces the old copy in one step, so yt-dlp is never half-written.
            if (!tmp.renameTo(File(dir, BIN))) throw IOException("couldn't replace yt-dlp")
        } finally {
            tmp.delete()
        }
        // edit returns once the file is written, as commit() did.
        store.edit {
            it[VERSION] = name
            it[CHANNEL] = channel.name.lowercase()
            it[UPDATED] = clock.now()
            it[CHECKED] = clock.now()
            it.remove(PROBLEM)
        }
        return true
    }

    private suspend fun record(problem: String?) {
        store.edit {
            it[CHECKED] = clock.now()
            if (problem == null) it.remove(PROBLEM) else it[PROBLEM] = problem
        }
    }

    /** One update at a time: the weekly check and the downloads' own updates may run together. */
    private val updating = Mutex()

    /** The status now, then again each time it changes: an update, a check, a problem. */
    val status: Flow<YtDlpStatus> get() = store.data.map {
        YtDlpStatus(
            // The bundled one, unless one was installed here.
            version = it[VERSION] ?: BUNDLED,
            channel = it[CHANNEL] ?: "stable",
            updatedAt = it[UPDATED] ?: 0,
            checkedAt = it[CHECKED] ?: 0,
            problem = it[PROBLEM],
        )
    }.distinctUntilChanged()
        // On IO, never the collector's thread: see AlarmSettingsRepository.read for why.
        .flowOn(io)

    /**
     * Before the library starts: an app update may bundle a newer yt-dlp than the one installed here.
     * Deleting the installed copy makes the library put the bundled one back. The version is read from the
     * file itself: a copy the library installed from an older app's bundle has no record here.
     */
    suspend fun dropIfOlderThanBundled() {
        val file = File(libraryDir(c), BIN)
        if (!file.exists()) return
        val installed = versionInside(file) ?: return // unreadable: leave it to the library
        if (!YtDlpRules.isNewerYtDlp(BUNDLED, installed)) return
        file.delete()
        log.add(LogKind.YTDLP, null, "result" to "bundled", "version" to BUNDLED, "before" to installed)
        store.edit {
            it.remove(VERSION)
            it.remove(CHANNEL)
            it.remove(UPDATED)
        }
    }

    /** Checks weekly for a stable release (YtDlpCheckWorker). Only while unlocked: see Downloads. */
    fun scheduleWeekly() {
        val request = PeriodicWorkRequestBuilder<YtDlpCheckWorker>(1, TimeUnit.DAYS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(c).enqueueUniquePeriodicWork(WEEKLY, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    companion object {
        /**
         * The yt-dlp the app bundles, as its `res/raw/ytdlp` in place of youtubedl-android's own: pinned in
         * app/ytdlp.properties (scripts/update-bundled-ytdlp.sh).
         */
        const val BUNDLED = BuildConfig.YTDLP_BUNDLED
        const val WEEK_MS = 7 * 24 * 3600_000L
        /** Who asked for a check, in the log's YTDLP line. */
        const val BY_WEEKLY = "weekly"
        const val BY_DOWNLOAD = "download"
        private const val BIN = "yt-dlp"
        private const val SUMS = "SHA2-256SUMS"
        internal val VERSION = stringPreferencesKey("version")
        private val CHANNEL = stringPreferencesKey("channel")
        private val UPDATED = longPreferencesKey("updated")
        private val CHECKED = longPreferencesKey("checked")
        private val PROBLEM = stringPreferencesKey("problem")
        private const val NAME = "ytdlp"
        private const val WEEKLY = "ytdlp-update"

        /**
         * Makes the status's file, for StoresModule: one per app, as DataStore allows only one per file. In normal
         * storage like the library's folder that it describes. Opened on the first read, not when it's made.
         */
        internal fun openStore(context: Context): DataStore<Preferences> = PreferenceDataStoreFactory.create(
            // Losing the status only costs its line in Settings, and the next check rebuilds most of it.
            corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
            produceFile = { context.applicationContext.preferencesDataStoreFile(NAME) },
        )

        fun apiUrl(channel: YtDlpChannel) = when (channel) {
            YtDlpChannel.STABLE -> "https://api.github.com/repos/yt-dlp/yt-dlp/releases/latest"
            YtDlpChannel.NIGHTLY -> "https://api.github.com/repos/yt-dlp/yt-dlp-nightly-builds/releases/latest"
        }

        /** youtubedl-android's yt-dlp folder. Depends on its internals: check it with each library upgrade. */
        fun libraryDir(c: Context) =
            File(c.applicationContext.noBackupFilesDir, "${YoutubeDL.baseName}/${YoutubeDL.ytdlpDirName}")

        internal fun sha256(f: File): String = f.inputStream().use { input ->
            val md = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
            md.digest().joinToString("") { "%02x".format(it) }
        }

        /**
         * The `__version__` in yt-dlp's `yt_dlp/version.py`. yt-dlp is a zip with a `#!` line of Python
         * before it, and Android's ZipFile can't open that (the JVM's can), so this skips the line and
         * reads the zip's entries in order.
         */
        internal fun versionInside(f: File): String? = try {
            f.inputStream().buffered().use { input ->
                input.mark(2)
                if (input.read() == '#'.code && input.read() == '!'.code) {
                    while (true) {
                        val b = input.read()
                        if (b < 0 || b == '\n'.code) break
                    }
                } else {
                    input.reset()
                }
                val zip = ZipInputStream(input)
                var text: String? = null
                while (true) {
                    val e = zip.nextEntry ?: break
                    if (e.name == "yt_dlp/version.py") {
                        text = String(zip.readBytes())
                        break
                    }
                }
                text?.let { Regex("""^__version__\s*=\s*['"]([^'"]+)['"]""", RegexOption.MULTILINE).find(it)?.groupValues?.get(1) }
            }
        } catch (_: Exception) {
            null
        }
    }
}

/**
 * Runs daily but checks GitHub only once a week: a periodic job's own interval would restart from each
 * reschedule (an app update), so the last check time decides.
 */
@HiltWorker
class YtDlpCheckWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val updater: YtDlpUpdater,
    private val clock: WallClock,
    private val log: AlarmLog,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val since = clock.now() - updater.status.first().checkedAt
        if (since >= YtDlpUpdater.WEEK_MS) {
            updater.check(YtDlpChannel.STABLE, YtDlpUpdater.BY_WEEKLY)
        } else {
            // That the job runs at all is worth seeing: it has never been seen on a phone.
            log.add(LogKind.YTDLP, null, "by" to YtDlpUpdater.BY_WEEKLY, "result" to "skipped", "checkedDaysAgo" to since / (24 * 3600_000L))
        }
        return Result.success()
    }
}

/** Checking yt-dlp's OpenPGP signature on its `SHA2-256SUMS`. No Android code, so plain tests run it. */
object YtDlpSignature {
    /** yt-dlp's signing key (yt-dlp's `public.key`): RSA, no expiry. */
    const val FINGERPRINT = "AC0CBBE6848D6A873464AF4E57CF65933B5A7581"

    /**
     * Whether [signature] (a detached signature, binary or armored) is a valid signature of [data] by the
     * key in [publicKey], and that key's fingerprint is [fingerprint].
     */
    fun verify(data: ByteArray, signature: ByteArray, publicKey: InputStream, fingerprint: String = FINGERPRINT): Boolean =
        try {
            val keys = PGPPublicKeyRingCollection(PGPUtil.getDecoderStream(publicKey), BcKeyFingerprintCalculator())
            var obj = BcPGPObjectFactory(PGPUtil.getDecoderStream(signature.inputStream())).nextObject()
            if (obj is PGPCompressedData) obj = BcPGPObjectFactory(obj.dataStream).nextObject()
            val list = obj as? PGPSignatureList
            if (list == null || list.size() != 1) {
                false
            } else {
                val sig = list[0]
                val key = keys.getPublicKey(sig.keyID)
                if (key == null || key.hasRevocation() || sig.signatureType != PGPSignature.BINARY_DOCUMENT ||
                    key.fingerprint.joinToString("") { "%02X".format(it) } != fingerprint.uppercase()
                ) {
                    false
                } else {
                    sig.init(BcPGPContentVerifierBuilderProvider(), key)
                    sig.update(data)
                    sig.verify()
                }
            }
        } catch (_: Exception) {
            false
        }
}
