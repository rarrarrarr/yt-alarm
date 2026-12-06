package com.ytalarm

import android.annotation.SuppressLint
import android.content.SharedPreferences

/**
 * Changes settings and saves them before returning: commit, not apply. The process can end right after a
 * setting changes (an alarm firing, a reboot), and apply() once lost the alarm time that way. Use this rather
 * than KTX's edit { }, whose default is apply().
 */
@SuppressLint("UseKtx") // this is the replacement for KTX's edit { }
inline fun SharedPreferences.save(changes: SharedPreferences.Editor.() -> Unit) {
    edit().apply(changes).commit()
}
