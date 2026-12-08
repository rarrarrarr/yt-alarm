package com.ytalarm

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Opens each settings file (a Preferences DataStore) once. DataStore refuses two instances on one file in a
 * process, so each is kept here, by name. By Application, too: the app has one, but Robolectric gives each
 * test a new one with its own folders, and an earlier test's ViewModels, never cleared, may still be reading.
 */
internal object Stores {
    private val open = mutableMapOf<Pair<Context, String>, DataStore<Preferences>>()

    /** The DataStore called [name], made by [make] (given the application context) the first time. */
    fun get(c: Context, name: String, make: (app: Context) -> DataStore<Preferences>): DataStore<Preferences> {
        val app = c.applicationContext
        return synchronized(open) { open.getOrPut(app to name) { make(app) } }
    }

    private val busy = ConcurrentHashMap<Context, AtomicInteger>()

    /**
     * How many reads and writes ([onIo]) are under way, until their callers have resumed: tests wait for none
     * (settingsIdling, awaitSettings). By Application, as the stores: a test that ends mid-read never resumes
     * (Robolectric drops the main thread's waiting messages), and mustn't hold up the next.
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
