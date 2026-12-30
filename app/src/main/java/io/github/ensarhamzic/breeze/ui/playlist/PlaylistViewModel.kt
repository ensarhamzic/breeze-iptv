package io.github.ensarhamzic.breeze.ui.playlist

import android.database.SQLException
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.ensarhamzic.breeze.data.RefreshEvery
import io.github.ensarhamzic.breeze.data.Settings
import io.github.ensarhamzic.breeze.data.SettingsStore
import io.github.ensarhamzic.breeze.data.ThemeMode
import io.github.ensarhamzic.breeze.data.db.CategoryCount
import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.data.db.LibraryDao
import io.github.ensarhamzic.breeze.data.db.Playlist
import io.github.ensarhamzic.breeze.data.playlist.PlaylistRepository
import io.github.ensarhamzic.breeze.data.refresh.GuideState
import io.github.ensarhamzic.breeze.data.refresh.RefreshService
import io.github.ensarhamzic.breeze.data.refresh.RefreshState
import io.github.ensarhamzic.breeze.data.retryUnreadable
import io.github.ensarhamzic.breeze.ui.live.Notice
import io.github.ensarhamzic.breeze.ui.live.noticeOf
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class PlaylistState(
    val playlists: List<Playlist>,
    val active: Playlist,
    /** Those that are being removed, which takes a while for a large one. */
    val removing: Set<Long>,
    /** How far the list and the guide of [active] are. */
    val list: RefreshState,
    val guide: GuideState,
    /** The hidden categories of [active], only for the types that have any. */
    val hidden: Map<ItemType, List<CategoryCount>>,
    val refreshEvery: RefreshEvery,
    val theme: ThemeMode,
) {
    val hiddenCount: Int get() = hidden.values.sumOf { it.size }

    val isBusy: Boolean get() = list is RefreshState.Loading || guide == GuideState.LOADING

    /** What the person should know about the list. */
    val notice: Notice? get() = noticeOf(list, active)
}

/**
 * The playlists, and what can be set. [guide] says how far the guide of a playlist is. [refreshNow] loads the
 * list and the guide in the background, and [useNewList] takes one that is much smaller.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaylistViewModel(
    private val playlists: PlaylistRepository,
    private val library: LibraryDao,
    private val settings: SettingsStore,
    private val refresh: RefreshService,
    private val guide: (playlistId: Long) -> StateFlow<GuideState>,
    private val refreshNow: (playlistId: Long) -> Unit,
    private val useNewList: (playlistId: Long) -> Unit,
    internal val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {
    private class Loading(val list: RefreshState, val guide: GuideState, val hidden: Map<ItemType, List<CategoryCount>>)

    private val removing = MutableStateFlow(emptySet<Long>())

    private val active: Flow<Playlist?> = playlists.active.retryUnreadable()

    /** Null until everything is read, and without a playlist. */
    val state: StateFlow<PlaylistState?> = active.map { it?.id }.distinctUntilChanged()
        .flatMapLatest { id ->
            if (id == null) return@flatMapLatest flowOf(null)
            combine(
                playlists.playlists, loading(id), settings.settings.retryUnreadable { emit(Settings()) }, removing,
            ) { all, loading, settings, removing ->
                // Null for the moment until another one has taken its place.
                val active = all.firstOrNull { it.id == id } ?: return@combine null
                PlaylistState(all, active, removing, loading.list, loading.guide, loading.hidden, settings.refreshEvery, settings.theme)
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), null)

    private fun loading(id: Long): Flow<Loading> {
        val hidden = combine(ItemType.entries.map { type -> library.shelves(id, type).map { type to it.hidden } }) { all ->
            all.filter { it.second.isNotEmpty() }.toMap()
        }
        return combine(refresh.state(id), guide(id), hidden, ::Loading)
    }

    private val mutableNotSaved = MutableStateFlow(false)

    /** Something could not be written down, until the person is told. */
    val notSaved: StateFlow<Boolean> = mutableNotSaved.asStateFlow()

    fun notSavedShown() {
        mutableNotSaved.value = false
    }

    private fun change(write: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                write()
            } catch (e: IOException) {
                mutableNotSaved.value = true
            } catch (e: SQLException) {
                mutableNotSaved.value = true
            }
        }
    }

    fun select(id: Long) = change { playlists.select(id) }

    /** Goes on to its end when this screen is left. */
    fun remove(id: Long) = change {
        removing.update { it + id }
        try {
            withContext(NonCancellable) { playlists.remove(id) }
        } finally {
            removing.update { it - id }
        }
    }

    fun setRefreshEvery(every: RefreshEvery) = change { settings.update { it.copy(refreshEvery = every) } }

    fun setTheme(theme: ThemeMode) = change { settings.update { it.copy(theme = theme) } }

    fun show(type: ItemType, category: String) {
        val id = state.value?.active?.id ?: return
        change { library.setHidden(id, type, category, false) }
    }

    fun refreshNow() {
        state.value?.active?.let { refreshNow(it.id) }
    }

    fun useNewList() {
        state.value?.active?.let { useNewList(it.id) }
    }

    fun keepCurrentList() {
        state.value?.active?.let { refresh.dismiss(it.id) }
    }
}
