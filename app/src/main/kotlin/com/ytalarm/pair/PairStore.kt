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
 * The phone this one is paired with, and the key they share. An interface so the key can move to the Android
 * Keystore later (docs/two-phone-plan.md says when) without its callers changing.
 */
interface PairStore {
    /** Goes up with each change, so screens know to read again. */
    val changes: StateFlow<Long>

    /** The paired phone, or null when there's none. */
    suspend fun get(): PairedPhone?

    /** Pairs with [pair], in place of any earlier one. */
    suspend fun save(pair: PairedPhone)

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

    override suspend fun get(): PairedPhone? = io.run {
        synchronized(lock) {
            val f = file()
            if (!f.exists()) return@synchronized null
            // Unreadable (shouldn't happen: it's written whole, through a rename): as if not paired.
            runCatching {
                val o = JSONObject(f.readText())
                PairedPhone(o.getString("name"), Base64.getDecoder().decode(o.getString("key")))
            }.getOrNull()
        }
    }

    override suspend fun save(pair: PairedPhone): Unit = io.run {
        synchronized(lock) {
            val f = file()
            f.parentFile!!.mkdirs()
            val tmp = File(f.parentFile, "$FILE.tmp")
            tmp.writeText(JSONObject().put("name", pair.name).put("key", Base64.getEncoder().encodeToString(pair.key)).toString())
            if (!tmp.renameTo(f)) {
                f.delete()
                tmp.renameTo(f)
            }
            version.value++
        }
    }

    override suspend fun forget(): Unit = io.run {
        synchronized(lock) {
            file().delete()
            version.value++
        }
    }

    private companion object {
        const val FILE = "phone.json"
    }
}

/** Where the pair is kept. A module of its own so tests can replace just this (@UninstallModules, @BindValue). */
@Module
@InstallIn(SingletonComponent::class)
abstract class PairModule {
    @Binds
    abstract fun store(real: FilePairStore): PairStore
}
