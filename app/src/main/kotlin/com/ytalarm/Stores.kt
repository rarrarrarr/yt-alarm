package com.ytalarm

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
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

/** Counts the settings' reads and writes under way, for tests to wait on (docs/app-scope-plan.md, step 3). */
internal object Stores {
    private val busy = ConcurrentHashMap<Context, AtomicInteger>()

    /**
     * How many reads and writes ([onIo]) are under way, until their callers have resumed: tests wait for none
     * (settingsIdling, awaitSettings). By Application, a new one in each test: a test that ends mid-read never
     * resumes (Robolectric drops the main thread's waiting messages), and mustn't hold up the next.
     */
    fun busy(c: Context): Int = busy[c.applicationContext]?.get() ?: 0

    /** Runs [block], a read or write of [c]'s settings, on [io] (the injected IoDispatcher), counted in [busy]. */
    suspend fun <T> onIo(c: Context, io: CoroutineDispatcher, block: suspend () -> T): T {
        val count = busy.getOrPut(c.applicationContext) { AtomicInteger() }
        count.incrementAndGet()
        try {
            return withContext(io) { block() }
        } finally {
            count.decrementAndGet()
        }
    }
}
