package com.ytalarm

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Qualifier
import javax.inject.Singleton
import com.ytalarm.settings.AlarmSettingsRepository
import com.ytalarm.videos.VideoLibrary
import com.ytalarm.ytdlp.YtDlpUpdater

/** The alarm settings' file (AlarmSettingsRepository). */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class AlarmSettingsStore

/** The yt-dlp status's file (YtDlpUpdater). */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class YtDlpStatusStore

/**
 * The settings files (Preferences DataStores). DataStore refuses two instances on one file in a process, so each
 * is a @Singleton: one per app, and in tests one per test, since Hilt makes the app's objects again for each.
 * Tests that build a repository by hand pass it the injected one. Making a store opens nothing, so this is safe
 * before the phone's first unlock.
 */
@Module
@InstallIn(SingletonComponent::class)
object StoresModule {
    @Provides @Singleton @AlarmSettingsStore
    fun alarmSettings(@ApplicationContext c: Context, library: VideoLibrary): DataStore<Preferences> =
        AlarmSettingsRepository.Store.open(c, library)

    @Provides @Singleton @YtDlpStatusStore
    fun ytDlpStatus(@ApplicationContext c: Context): DataStore<Preferences> = YtDlpUpdater.openStore(c)
}
