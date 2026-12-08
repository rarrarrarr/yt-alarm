package com.ytalarm

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import javax.inject.Qualifier
import javax.inject.Singleton
import com.ytalarm.videos.Downloader
import com.ytalarm.videos.YtDlpUpdates
import com.ytalarm.videos.YtDlpDownloader
import com.ytalarm.videos.VideoPlayer
import com.ytalarm.ytdlp.YtDlpUpdater
import com.ytalarm.videos.PlayerMaker

/** The dispatcher for blocking work (files, the network). Injected, so tests can run it on the main thread. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class IoDispatcher

/** The scope of work that outlives the call that starts it ([AppWork]): as long as the app. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ApplicationScope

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
    /** A new one per download job. */
    @Provides
    fun downloader(@ApplicationContext c: Context, updater: YtDlpUpdater): Downloader = YtDlpDownloader(c, updater)

    @Provides
    fun ytDlpUpdates(updater: YtDlpUpdater): YtDlpUpdates = updater

    @Provides
    fun http(): YtDlpUpdater.Http = YtDlpUpdater.Http.Real

    @Provides
    fun signatureCheck(real: YtDlpUpdater.SignatureCheck.Real): YtDlpUpdater.SignatureCheck = real
}

/**
 * The time now. A module of its own so that tests can move it (snooze expiry, the resume window, the weekly
 * yt-dlp check): uninstall it (@UninstallModules) and bind a fake WallClock (@BindValue).
 */
@Module
@InstallIn(SingletonComponent::class)
object ClockModule {
    @Provides
    fun clock(): WallClock = WallClock(System::currentTimeMillis)
}

/** The IO dispatcher. A module of its own so that tests can replace just this, as [ClockModule]. */
@Module
@InstallIn(SingletonComponent::class)
object DispatcherModule {
    @Provides @IoDispatcher
    fun io(): CoroutineDispatcher = Dispatchers.IO
}

/**
 * [AppWork]'s scope, on the main thread. A module of its own so that tests can replace just this, as
 * [ClockModule].
 */
@Module
@InstallIn(SingletonComponent::class)
object AppScopeModule {
    @Provides @Singleton @ApplicationScope
    fun scope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
}

/**
 * The saved video's player. A module of its own so that tests can replace just this: Robolectric can't decode
 * video, so tests that ring with a saved video uninstall it (@UninstallModules) and bind a fake (@BindValue).
 */
@Module
@InstallIn(SingletonComponent::class)
object PlayerModule {
    @Provides
    fun playerMaker(): PlayerMaker = PlayerMaker(::VideoPlayer)
}
