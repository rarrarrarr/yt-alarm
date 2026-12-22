package com.ytalarm.settings

import android.app.backup.BackupAgent
import android.app.backup.BackupDataInput
import android.app.backup.BackupDataOutput
import android.app.backup.FullBackupDataOutput
import android.content.Context
import android.os.ParcelFileDescriptor
import com.ytalarm.alarmlog.BackupMark
import java.io.File

/**
 * Backups are Android's Auto Backup, of the files res/xml/data_extraction_rules.xml names (the settings and the
 * video list). This agent only leaves two marks: that a restore happened, so that the settings' first read forgets
 * what belonged to the old phone (AlarmSettingsRepository's ForgetOtherPhone), and that a backup ran, as Android
 * kills the app after one (BackupMark). Android runs it in the app's process if there is one, else in a bare one
 * without the app's own Application or Hilt. Its name is in the manifest: don't move or rename it.
 */
class SettingsBackupAgent : BackupAgent() {
    // Key/value backup isn't used (fullBackupOnly in the manifest): Auto Backup copies the files instead.
    override fun onBackup(oldState: ParcelFileDescriptor?, data: BackupDataOutput?, newState: ParcelFileDescriptor?) {}
    override fun onRestore(data: BackupDataInput?, appVersionCode: Int, newState: ParcelFileDescriptor?) {}

    override fun onFullBackup(data: FullBackupDataOutput?) {
        BackupMark.write(this)
        super.onFullBackup(data)
    }

    override fun onRestoreFinished() {
        Restored.mark(this)
    }
}

/** The mark a restore leaves ([SettingsBackupAgent]), in device-protected storage next to the settings. */
internal object Restored {
    fun file(c: Context) = File(c.createDeviceProtectedStorageContext().filesDir, "restored")

    fun mark(c: Context) {
        runCatching { file(c).createNewFile() }
    }
}
