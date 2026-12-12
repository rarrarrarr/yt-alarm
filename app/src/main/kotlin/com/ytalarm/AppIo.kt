package com.ytalarm

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Runs the app's reads and writes on [io]: the alarm settings' (AlarmSettingsRepository), the alarm log's
 * (AlarmLog), the video list's (VideoLibrary), the ring's look at the saved videos' folders (AlarmService) and
 * the screens' thumbnails (Thumbnail). Counts those under way until their callers have resumed ([busy]), for tests
 * to wait on (awaitIo, ioIdling): the reads run on IO, which neither Robolectric's looper nor Compose's idling
 * sees. One per app (@Singleton), so a new one in each test: a test that ends mid-read
 * never resumes (Robolectric drops the main thread's waiting messages), and mustn't hold up the next.
 */
@Singleton
class AppIo @Inject constructor(@param:IoDispatcher private val io: CoroutineDispatcher) {
    private val count = AtomicInteger()

    /** How many reads and writes are under way. */
    val busy: Int get() = count.get()

    /**
     * [io], one block at a time, in the order they were handed over (the alarm log's lines must stay in order;
     * [io] itself is a pool that may run a later block first). Unconfined, which some tests use, already runs
     * each block at once, in the caller, and can't be limited.
     */
    fun inOrder(): CoroutineDispatcher = if (io === Dispatchers.Unconfined) io else io.limitedParallelism(1)

    /** Runs [block], a read or write, [on] [io] or a lane of it, counted in [busy]. */
    suspend fun <T> run(on: CoroutineDispatcher = io, block: suspend () -> T): T {
        count.incrementAndGet()
        try {
            return withContext(on) { block() }
        } finally {
            count.decrementAndGet()
        }
    }
}
