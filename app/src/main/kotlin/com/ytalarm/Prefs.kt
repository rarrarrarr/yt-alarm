package com.ytalarm

import android.annotation.SuppressLint
import android.content.SharedPreferences
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/**
 * Changes settings and saves them before returning: commit, not apply. The process can end right after a
 * setting changes (an alarm firing, a reboot), and apply() once lost the alarm time that way. Use this rather
 * than KTX's edit { }, whose default is apply().
 */
@SuppressLint("UseKtx") // this is the replacement for KTX's edit { }
inline fun SharedPreferences.save(changes: SharedPreferences.Editor.() -> Unit) {
    edit().apply(changes).commit()
}

/**
 * Sends each time a setting here changes. Android tells only about writes through this same object in this
 * process: getSharedPreferences returns one object per file, and the whole app runs in one process. Android
 * keeps listeners weakly, so this one is held for as long as the flow is collected.
 */
fun SharedPreferences.changes(): Flow<Unit> = callbackFlow {
    val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> trySend(Unit) }
    registerOnSharedPreferenceChangeListener(listener)
    awaitClose { unregisterOnSharedPreferenceChangeListener(listener) }
}
