package com.ytalarm

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import javax.inject.Qualifier

/** The dispatcher for blocking work (files, the network). Injected, so tests can run it on the main thread. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class IoDispatcher

/** The time now, in epoch millis. Injected, so tests can move it. */
fun interface WallClock {
    fun now(): Long
}

/**
 * What Hilt can't make from a class's own @Inject constructor: interfaces, and classes whose constructors have
 * test-only parameters. Tests that build a class by hand pass fakes instead.
 */
@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    @Provides @IoDispatcher
    fun io(): CoroutineDispatcher = Dispatchers.IO

    @Provides
    fun clock(): WallClock = WallClock(System::currentTimeMillis)

    /** A new one per download job. */
    @Provides
    fun downloader(@ApplicationContext c: Context): Downloader = YtDlpDownloader(c)

    @Provides
    fun ytDlpUpdates(@ApplicationContext c: Context): YtDlpUpdates = YtDlpUpdater(c)
}
