package com.ytalarm.settings

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import com.ytalarm.IoDispatcher

/**
 * Runs the alarm settings' reads and writes on [io], and the alarm log's (AlarmLog), and counts those under way until their callers have resumed
 * ([busy]), for tests to wait on (awaitSettings, settingsIdling): the reads run on IO, which neither Robolectric's
 * looper nor Compose's idling sees. One per app (@Singleton), so a new one in each test: a test that ends mid-read
 * never resumes (Robolectric drops the main thread's waiting messages), and mustn't hold up the next.
 */
@Singleton
class SettingsIo @Inject constructor(@param:IoDispatcher private val io: CoroutineDispatcher) {
    private val count = AtomicInteger()

    /** How many reads and writes are under way. */
    val busy: Int get() = count.get()

    /** Runs [block], a read or write of the settings or the log, on [io], counted in [busy]. */
    suspend fun <T> run(block: suspend () -> T): T {
        count.incrementAndGet()
        try {
            return withContext(io) { block() }
        } finally {
            count.decrementAndGet()
        }
    }
}
