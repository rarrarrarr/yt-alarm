package com.ytalarm

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences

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
}
