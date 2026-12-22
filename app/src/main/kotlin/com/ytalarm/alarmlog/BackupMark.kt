package com.ytalarm.alarmlog

import android.content.Context
import android.os.Process
import java.io.File

/**
 * The last backup of the app (SettingsBackupAgent): the process it ran in, and when, in epoch millis. Android
 * kills that process once the backup is done, even with the app in front or ringing, and records only a signal.
 * This tells [CrashLog.logExits] what it was. One small file in device-protected storage, written over each time,
 * so backups that interrupt nothing leave no line in the log. Not in the backup itself (data_extraction_rules.xml).
 */
data class BackupMark(val pid: Int, val at: Long) {
    companion object {
        internal fun file(c: Context) = File(c.createDeviceProtectedStorageContext().filesDir, "last-backup")

        /** Called as a backup starts, in the process Android is about to kill. Never fails the backup. */
        fun write(c: Context, mark: BackupMark = BackupMark(Process.myPid(), System.currentTimeMillis())) {
            runCatching { file(c).writeText("${mark.pid} ${mark.at}") }
        }

        /** Null if there was no backup yet, or the file can't be read. */
        fun read(c: Context): BackupMark? = runCatching {
            val (pid, at) = file(c).readText().split(' ')
            BackupMark(pid.toInt(), at.toLong())
        }.getOrNull()
    }
}
