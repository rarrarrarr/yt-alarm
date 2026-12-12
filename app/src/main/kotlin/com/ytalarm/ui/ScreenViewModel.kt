package com.ytalarm.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineDispatcher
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
import com.ytalarm.settings.AlarmSettingsRepository
import com.ytalarm.videos.Downloads
import com.ytalarm.videos.VideoLibrary

/**
 * A screen's ViewModel. Its [state] is what [read] makes from the settings, the video list and the yt-dlp
 * line, read again whenever one of them changes ([changes]) and when the screen calls [refresh], for what
 * nothing announces (a permission changed in the phone's settings). Changes are watched for as long as the
 * ViewModel lives (its activity), even while another screen is in front: a video taken out of the shuffle in
 * Settings is already gone from the main screen on the way back, never shown for a frame first.
 *
 * The first read, when the state is first asked for, blocks the main thread (runBlocking), so the screen's
 * first frame has its state: the app's one blocking read, a few milliseconds once DataStore has the file in
 * memory. The main thread only waits: the settings and the video list are read on IO (AlarmSettingsRepository
 * and VideoLibrary.load), so StrictMode has nothing to report. Every later read runs on [io]. Tests pass
 * Dispatchers.Main, so that Compose's idling waits for them, and wait for the settings' reads too
 * (SettingsIo.busy). read() must be safe off the main thread, and a SavedStateHandle is read through a
 * StateFlow's value.
 */
abstract class ScreenViewModel<S>(
    app: Application,
    private val io: CoroutineDispatcher,
    protected val settings: AlarmSettingsRepository,
    protected val library: VideoLibrary,
    private val downloads: Downloads,
) : AndroidViewModel(app) {
    /** Hilt makes each subclass (@HiltViewModel) with the app's Application; tests make them by hand. */
    protected val app: Application get() = getApplication()

    /** What the screen shows, read in one go. */
    protected abstract suspend fun read(): S

    /**
     * When to read again, besides [refresh]: the video list (VideoLibrary.changes) or a setting changed
     * (AlarmSettingsRepository.changes, from a screen or from the alarm). Settings adds the yt-dlp line.
     */
    protected open fun changes(): Flow<Unit> = merge(library.changes.drop(1).map {}, settings.changes)

    private val refreshes = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    // Lazy: read() may use the subclass's own properties, which aren't set yet while this class is made.
    val state: StateFlow<S> by lazy {
        merge(refreshes, changes())
            .onStart { emit(Unit) }
            .map { read() }
            .flowOn(io)
            .stateIn(viewModelScope, SharingStarted.Eagerly, runBlocking { read() })
    }

    /** Reads the state again. */
    fun refresh() {
        refreshes.tryEmit(Unit)
    }

    /** Saving videos' progress (0 to 100) by id, from Downloads.progress, for screens that show downloads. */
    protected fun downloadProgress(): StateFlow<Map<String, Int>> =
        downloads.progress.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())
}
