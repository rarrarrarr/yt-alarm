package com.ytalarm

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.runBlocking

/**
 * Sends when what the screens show may have changed: the video list (VideoLibrary.changes) or a setting
 * (AlarmScheduler.changes, from a screen or from the alarm). Settings adds the yt-dlp line (YtDlpUpdater.status).
 */
fun appChanges(c: Context): Flow<Unit> = merge(VideoLibrary.changes.drop(1).map {}, AlarmScheduler.changes(c))

/**
 * A screen's ViewModel. Its [state] is what [read] makes from the settings, the video list and the yt-dlp
 * line, read again whenever one of them changes ([changes]) and when the screen calls [refresh], for what
 * nothing announces (a permission changed in the phone's settings). It's watched only while a screen collects
 * it (collectAsStateWithLifecycle), and read again when one starts to.
 *
 * The first read, when the state is first asked for, blocks the main thread (runBlocking), so the screen's
 * first frame has its state: the app's one blocking read, a few milliseconds once DataStore has the file in
 * memory. Every later one runs on [io]. Tests pass Dispatchers.Main, so that Compose's idling waits for them,
 * and wait for the settings' reads too (Stores.busy). read() must be safe off the main thread: VideoLibrary is,
 * AlarmScheduler suspends onto IO itself, and a SavedStateHandle is read through a StateFlow's value.
 */
abstract class ScreenViewModel<S>(app: Application, private val io: CoroutineDispatcher = Dispatchers.IO) : AndroidViewModel(app) {
    /**
     * Each subclass has a Factory that passes the Application from the screen's CreationExtras. Not the default
     * factory: for a constructor taking only an Application it uses AndroidViewModelFactory.getInstance, which
     * keeps the first Application it's given for good, and Robolectric gives each test a new one.
     */
    protected val app: Application get() = getApplication()

    /** What the screen shows, read in one go. */
    protected abstract suspend fun read(): S

    /** When to read again, besides [refresh]. */
    protected open fun changes(): Flow<Unit> = appChanges(app)

    private val refreshes = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    // Lazy: read() may use the subclass's own properties, which aren't set yet while this class is made.
    val state: StateFlow<S> by lazy {
        merge(refreshes, changes())
            .onStart { emit(Unit) }
            .map { read() }
            .flowOn(io)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), runBlocking { read() })
    }

    /** Reads the state again. */
    fun refresh() {
        refreshes.tryEmit(Unit)
    }

    /** Saving videos' progress (0 to 100) by id, from Downloads.progress, for screens that show downloads. */
    protected fun downloadProgress(): StateFlow<Map<String, Int>> =
        Downloads.progress(app).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())
}
