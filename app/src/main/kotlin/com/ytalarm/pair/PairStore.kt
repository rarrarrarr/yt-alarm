package com.ytalarm.pair

import android.content.Context
import com.ytalarm.AppIo
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The paired [phone] (its name and the key the two share), and [synced]: the alarm as the two last shared it, the one
 * sent or got. Shuffle picks from its list on both phones (SharedShuffle). Null for a pair saved before it was kept.
 * [theirHash]: the other phone's alarm as its last tap said (SharedAlarm.syncHash, in hex); null until a tap since
 * pairing (PairSync).
 */
data class Pairing(val phone: PairedPhone, val synced: SharedAlarm?, val theirHash: String? = null)

/**
 * The phone this one is paired with, and the alarm they share. An interface so the key can move to the Android
 * Keystore later (docs/two-phone-plan.md says when) without its callers changing.
 */
interface PairStore {
    /** Goes up with each change, so screens know to read again. */
    val changes: StateFlow<Long>

    /** The pairing, or null when there's none. */
    suspend fun get(): Pairing?

    /** Pairs with [phone], sharing [synced], in place of any earlier pairing. */
    suspend fun save(phone: PairedPhone, synced: SharedAlarm)

    /** The other phone's alarm hash, from a tap (PairSync), kept with the pairing until it's replaced. */
    suspend fun saveTheirHash(hash: String)

    suspend fun forget()
}

/**
 * [PairStore] as a plain file, `pair/phone.json` in device-protected storage: an alarm can ring before the first
 * unlock after a reboot, and its tap needs the key. Other apps can't read it. Never backed up: the backup rules
 * (res/xml) name only the settings and the video list, so a restored or new phone pairs again. Nothing is read
 * while it's made.
 */
@Singleton
class FilePairStore @Inject constructor(
    @param:ApplicationContext context: Context,
    private val io: AppIo,
) : PairStore {
    private val c = context.applicationContext
    private val lock = Any()
    private val version = MutableStateFlow(0L)

    override val changes: StateFlow<Long> = version.asStateFlow()

    private fun file() = File(c.createDeviceProtectedStorageContext().filesDir, "pair/$FILE")

    override suspend fun get(): Pairing? = io.run {
        synchronized(lock) {
            val f = file()
            if (!f.exists()) return@synchronized null
            // Unreadable (shouldn't happen: it's written whole, through a rename): as if not paired.
            runCatching {
                val o = JSONObject(f.readText())
                val synced = o.optString("synced").takeIf { it.isNotEmpty() }?.let { SharedAlarm.decode(base64.decode(it)) }
                val their = o.optString("their").takeIf { it.isNotEmpty() }
                Pairing(PairedPhone(o.getString("name"), base64.decode(o.getString("key"))), synced, their)
            }.getOrNull()
        }
    }

    override suspend fun save(phone: PairedPhone, synced: SharedAlarm): Unit = io.run {
        synchronized(lock) {
            write(
                JSONObject()
                    .put("name", phone.name)
                    .put("key", Base64.getEncoder().encodeToString(phone.key))
                    .put("synced", Base64.getEncoder().encodeToString(synced.encode())),
            )
        }
    }

    override suspend fun saveTheirHash(hash: String): Unit = io.run {
        synchronized(lock) {
            val f = file()
            if (!f.exists()) return@synchronized
            val o = runCatching { JSONObject(f.readText()) }.getOrNull() ?: return@synchronized
            if (o.optString("their") == hash) return@synchronized
            write(o.put("their", hash))
        }
    }

    /** Writes [o] whole, through a rename, so a reader never sees half of it. Under [lock]. */
    private fun write(o: JSONObject) {
        val f = file()
        f.parentFile!!.mkdirs()
        val tmp = File(f.parentFile, "$FILE.tmp")
        tmp.writeText(o.toString())
        if (!tmp.renameTo(f)) {
            f.delete()
            tmp.renameTo(f)
        }
        version.value++
    }

    override suspend fun forget(): Unit = io.run {
        synchronized(lock) {
            file().delete()
            version.value++
        }
    }

    private companion object {
        const val FILE = "phone.json"
        val base64: Base64.Decoder = Base64.getDecoder()
    }
}

/** Where the pair is kept. A module of its own so tests can replace just this (@UninstallModules, @BindValue). */
@Module
@InstallIn(SingletonComponent::class)
abstract class PairModule {
    @Binds
    abstract fun store(real: FilePairStore): PairStore
}
