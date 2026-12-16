package com.ytalarm.pair

import com.ytalarm.settings.AlarmSettingsRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import javax.inject.Inject
import javax.inject.Singleton

/** Whether the paired phones' alarms still match the one they last shared (PairSync). */
enum class SyncStatus {
    SYNCED,

    /** This phone's alarm changed since. */
    MINE_CHANGED,

    /** The other phone's did, as its last tap said. */
    THEIRS_CHANGED,

    /** Both did, differently. */
    BOTH_CHANGED,
}

/**
 * Keeping the two alarms the same (docs/two-phone-plan.md, step 9). With no network, a phone learns of the other's
 * changes only from a tap: each tap carries each phone's [localHash], and the other's is kept with the pairing
 * ([heard]). Updating is pairing again, on the Two phones screen: sending or getting the alarm replaces the synced
 * one on both, and forgets the hash heard.
 */
@Singleton
class PairSync @Inject constructor(
    private val settings: AlarmSettingsRepository,
    private val pairs: PairStore,
) {
    /** When [status] may have changed: a setting, or the pairing (a tap heard). */
    val changes: Flow<Unit> = merge(settings.changes, pairs.changes.drop(1).map {})

    /** This phone's alarm, hashed as a tap sends it (SharedAlarm.syncHash). Reads only the settings. */
    suspend fun localHash(): ByteArray = SharedAlarm.of(settings.current()).syncHash()

    /** A tap said the other phone's alarm hashes to [theirs] (empty from a phone that sends none). */
    suspend fun heard(theirs: ByteArray) {
        if (theirs.isEmpty() || pairs.get() == null) return
        pairs.saveTheirHash(theirs.toHex())
    }

    /** Null when not paired, or paired by a build that didn't keep the synced alarm. */
    suspend fun status(): SyncStatus? {
        val p = pairs.get() ?: return null
        val base = (p.synced ?: return null).syncHash().toHex()
        val mine = localHash().toHex()
        val theirs = p.theirHash
        // Both changed the same way: they match each other, so nothing to do.
        if (theirs == mine) return SyncStatus.SYNCED
        val mineChanged = mine != base
        val theirsChanged = theirs != null && theirs != base
        return when {
            mineChanged && theirsChanged -> SyncStatus.BOTH_CHANGED
            mineChanged -> SyncStatus.MINE_CHANGED
            theirsChanged -> SyncStatus.THEIRS_CHANGED
            else -> SyncStatus.SYNCED
        }
    }

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
}
