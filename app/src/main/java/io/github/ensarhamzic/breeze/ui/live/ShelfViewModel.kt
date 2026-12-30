package io.github.ensarhamzic.breeze.ui.live

import android.database.SQLException
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.cachedIn
import io.github.ensarhamzic.breeze.data.SettingsStore
import io.github.ensarhamzic.breeze.data.db.CategoryCount
import io.github.ensarhamzic.breeze.data.db.Found
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.data.db.LibraryDao
import io.github.ensarhamzic.breeze.data.db.Playlist
import io.github.ensarhamzic.breeze.data.db.Shelf
import io.github.ensarhamzic.breeze.data.db.Shelves
import io.github.ensarhamzic.breeze.data.db.Watch
import io.github.ensarhamzic.breeze.data.db.items
import io.github.ensarhamzic.breeze.data.db.placeOf
import io.github.ensarhamzic.breeze.data.db.placeOn
import io.github.ensarhamzic.breeze.data.playlist.PlaylistRepository
import io.github.ensarhamzic.breeze.data.playlist.SecretLostException
import io.github.ensarhamzic.breeze.data.playlist.StreamUrls
import io.github.ensarhamzic.breeze.data.refresh.RefreshService
import io.github.ensarhamzic.breeze.data.refresh.RefreshState
import io.github.ensarhamzic.breeze.data.refresh.Shrunk
import io.github.ensarhamzic.breeze.data.retryUnreadable
import io.github.ensarhamzic.breeze.data.searchText
import io.github.ensarhamzic.breeze.data.xtream.LoadError
import java.io.IOException
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The items of one shelf. Another shelf is another object, with its own place in the list. */
class ItemList(val playlistId: Long, val shelf: Shelf, val items: Flow<PagingData<Item>>)

/** Turns the stored addresses of [playlist] into real ones. Null if the login cannot be read. */
internal fun PlaylistRepository.urlsOf(playlist: Flow<Playlist?>): Flow<StreamUrls?> = playlist
    // A row is read again for many reasons, and opening the login takes a while.
    .distinctUntilChanged { old, new -> old?.id == new?.id && old?.secret.contentEquals(new?.secret) }
    .map {
        try {
            it?.let { StreamUrls(source(it)) }
        } catch (e: SecretLostException) {
            null
        }
    }

/** Something the person should know about the list they see. */
sealed interface Notice {
    /** The list is from [updatedAt], or has never loaded in full. */
    data class Failed(val error: LoadError, val updatedAt: Long?) : Notice

    data class Smaller(val types: List<Shrunk>) : Notice
}

data class ShelfState(
    val type: ItemType,
    val playlist: Playlist,
    val shelves: Shelves,
    val list: ItemList,
    val isLoading: Boolean,
    val notice: Notice?,
) {
    val shelf: Shelf get() = list.shelf

    val count: Int get() = shelves.count(shelf)

    /** Whether the playlist has any items of this type, hidden ones too. */
    val hasItems: Boolean get() = shelves.categories.isNotEmpty() || shelves.hidden.isNotEmpty()
}

internal fun noticeOf(refresh: RefreshState, playlist: Playlist): Notice? = when (refresh) {
    is RefreshState.Loading -> null
    is RefreshState.Failed -> Notice.Failed(refresh.error, playlist.updatedAt)
    is RefreshState.MuchSmaller -> Notice.Smaller(refresh.types)
    // The stored one is from before the app was restarted.
    RefreshState.Idle -> LoadError.entries.firstOrNull { it.name == playlist.lastError }
        ?.let { Notice.Failed(it, playlist.updatedAt) }
}

/** Something that was just taken away and can be put back. [name] says what it was. */
sealed interface Undo {
    val name: String

    /** [wasOpen] if its items were on the screen. */
    class Hidden(val playlistId: Long, val category: CategoryCount, val wasOpen: Boolean) : Undo {
        override val name get() = category.name
    }

    /** [wasContinued] if it was taken off what can be continued, and not off what is recent. */
    class Removed(val watches: List<Watch>, override val name: String, val wasContinued: Boolean = false) : Undo
}

/** One time that something could not be saved. */
class NotSaved

/** Finds categories by name. Their names are prepared once, at the first search. */
class CategoryNames(private val categories: List<CategoryCount>, private val prepare: (String) -> String = ::searchText) {
    private val names by lazy { categories.map { prepare(it.name) } }

    /** The categories whose name has every word of [query], without regard to case and accents. */
    fun matching(query: String): List<CategoryCount> {
        val words = prepare(query).split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return categories
        return categories.filterIndexed { index, _ -> words.all { it in names[index] } }
    }
}

/**
 * What a tab with the channels, movies or series of the active playlist works with. [load] starts a refresh
 * in the background; its second argument accepts a much smaller list.
 */
@OptIn(ExperimentalCoroutinesApi::class)
abstract class ShelfViewModel(
    val type: ItemType,
    playlists: PlaylistRepository,
    protected val library: LibraryDao,
    private val settings: SettingsStore,
    private val refresh: RefreshService,
    private val load: (playlistId: Long, acceptSmaller: Boolean) -> Unit,
    internal val clock: () -> Long,
) : ViewModel() {
    private val active: StateFlow<Playlist?> =
        playlists.active.retryUnreadable().stateIn(viewModelScope, SharingStarted.Eagerly, null)

    protected val playlistId: Flow<Long?> = active.map { it?.id }.distinctUntilChanged()

    /**
     * What was opened since the start, by playlist. It counts even if it could not be saved. Must stay above
     * [state], which can need it at once.
     */
    private val opened = MutableStateFlow(emptyMap<Long, Shelf>())

    /** Null until everything it takes is read. It stays while the app is in the background. */
    val state: StateFlow<ShelfState?> = playlistId
        .flatMapLatest { if (it == null) flowOf(null) else shelf(it) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** How many items the running refresh has loaded so far. Apart from [state], because it changes all the time. */
    val loaded: StateFlow<Int> = playlistId
        .flatMapLatest { if (it == null) flowOf(RefreshState.Idle) else refresh.state(it) }
        .map { (it as? RefreshState.Loading)?.count ?: 0 }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), 0)

    /** The keys of the favorites. */
    val favorites: StateFlow<Set<String>> = playlistId
        .flatMapLatest { if (it == null) flowOf(emptyList()) else library.favoriteKeys(it, type) }
        .map { it.toSet() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    /** Turns the stored address of a picture into the real one. Null if the login cannot be read. */
    val urls: StateFlow<StreamUrls?> = playlists.urlsOf(active).stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val mutableUndo = MutableStateFlow<Undo?>(null)
    val undo: StateFlow<Undo?> = mutableUndo.asStateFlow()

    private val mutableNotSaved = MutableStateFlow<NotSaved?>(null)

    /** Something the person did that could not be written down, until they are told. */
    val notSaved: StateFlow<NotSaved?> = mutableNotSaved.asStateFlow()

    fun notSavedShown(shown: NotSaved) {
        mutableNotSaved.compareAndSet(shown, null)
    }

    private val mutableReordering = MutableStateFlow<List<Item>?>(null)

    /** The favorites while they are being put in another order. */
    val reordering: StateFlow<List<Item>?> = mutableReordering.asStateFlow()

    init {
        viewModelScope.launch {
            playlistId.collect { mutableReordering.value = null }
        }
    }

    // The list

    private class Shown(val shelves: Shelves, val list: ItemList)

    private fun shelf(id: Long): Flow<ShelfState> =
        combine(active.filterNotNull().filter { it.id == id }, shown(id), refresh.state(id)) { playlist, shown, refresh ->
            ShelfState(type, playlist, shown.shelves, shown.list, refresh is RefreshState.Loading, noticeOf(refresh, playlist))
        }

    private fun shown(id: Long): Flow<Shown> = flow {
        var list: ItemList? = null
        var loading: CoroutineScope? = null
        try {
            combine(library.shelves(id, type), openShelf(id), ::Pair)
                .collect { (shelves, wanted) ->
                    val shelf = wanted.takeIf { it !is Shelf.Of || shelves.category(it.categoryKey) != null } ?: Shelf.All
                    // Without this, the list would change by itself when the category comes back. A
                    // playlist that has not loaded yet says nothing about its categories.
                    val isLoaded = shelves.categories.isNotEmpty() || shelves.hidden.isNotEmpty()
                    if (shelf != wanted && isLoaded) saved { setShelf(id, shelf) }
                    if (list?.shelf != shelf) {
                        loading?.cancel()
                        loading = CoroutineScope(viewModelScope.coroutineContext + Job(viewModelScope.coroutineContext.job))
                        list = items(id, shelf, loading)
                    }
                    emit(Shown(shelves, list))
                }
        } finally {
            loading?.cancel()
        }
    }

    private fun openShelf(id: Long): Flow<Shelf> =
        combine(settings.shelf(id, type).retryUnreadable { emit(Shelf.All) }, opened) { saved, opened -> opened[id] ?: saved }
            .distinctUntilChanged()

    /** Remembers it for the next start and opens it, also if remembering it fails. */
    private suspend fun setShelf(id: Long, shelf: Shelf) {
        try {
            settings.setShelf(id, type, shelf)
        } finally {
            opened.update { it + (id to shelf) }
        }
    }

    private fun items(id: Long, shelf: Shelf, scope: CoroutineScope): ItemList {
        val config = PagingConfig(
            pageSize = 60,
            prefetchDistance = 60,
            initialLoadSize = 180,
            // Beyond that, the pages in between are skipped instead of loaded one after another.
            jumpThreshold = 180,
            maxSize = 600,
        )
        return ItemList(id, shelf, Pager(config) { library.items(id, type, shelf) }.flow.cachedIn(scope))
    }

    /** The place where the first of [keys] that is left is now, with its number among them. */
    suspend fun placeOf(list: ItemList, keys: List<String>): Found? =
        library.placeOf(list.playlistId, type, list.shelf, keys)

    /** The place of the item with [key], or null if it is not in the list. */
    suspend fun placeOn(list: ItemList, key: String): Int? = library.placeOn(list.playlistId, type, list.shelf, key)

    fun open(shelf: Shelf) {
        val id = state.value?.playlist?.id ?: return
        change { setShelf(id, shelf) }
    }

    // Loading

    fun refresh() = startLoading(acceptSmaller = false)

    fun useNewList() = startLoading(acceptSmaller = true)

    private fun startLoading(acceptSmaller: Boolean) {
        load(state.value?.playlist?.id ?: return, acceptSmaller)
    }

    fun keepCurrentList() {
        refresh.dismiss(state.value?.playlist?.id ?: return)
    }

    // What the person changes

    /** Returns false if [write] fails, which it does when the storage is full. */
    private suspend fun saved(write: suspend () -> Unit): Boolean = try {
        write()
        true
    } catch (e: IOException) {
        false
    } catch (e: SQLException) {
        false
    }

    /** Like [saved], for what the person did: they are told if it fails. */
    private suspend fun savedOrSaid(write: suspend () -> Unit) {
        if (!saved(write)) mutableNotSaved.value = NotSaved()
    }

    private fun change(write: suspend () -> Unit) {
        viewModelScope.launch { savedOrSaid(write) }
    }

    fun setFavorite(item: Item, on: Boolean) {
        change { library.setFavorite(item.playlistId, type, item.key, on) }
    }

    fun hide(category: CategoryCount) {
        val current = state.value ?: return
        val id = current.playlist.id
        val wasOpen = current.shelf == Shelf.Of(category.key)
        // If it is open, All opens because it is gone.
        change {
            library.setHidden(id, type, category.key, true)
            mutableUndo.value = Undo.Hidden(id, category, wasOpen)
        }
    }

    fun show(category: CategoryCount) {
        val id = state.value?.playlist?.id ?: return
        change { library.setHidden(id, type, category.key, false) }
    }

    fun removeRecent(item: Item) {
        change {
            val watches = library.removeRecent(item.playlistId, type, item.key)
            if (watches.isNotEmpty()) mutableUndo.value = Undo.Removed(watches, item.name)
        }
    }

    /** Takes it off what is offered to be continued. */
    fun removeFromContinue(item: Item) {
        change {
            val watches = library.removeFromContinue(item.playlistId, type, item.key)
            if (watches.isNotEmpty()) mutableUndo.value = Undo.Removed(watches, item.name, wasContinued = true)
        }
    }

    fun undo(undo: Undo) {
        undoExpired(undo)
        change {
            when (undo) {
                is Undo.Removed ->
                    if (undo.wasContinued) library.restoreContinue(undo.watches) else library.restoreRecent(undo.watches)
                is Undo.Hidden -> {
                    val key = undo.category.key
                    library.setHidden(undo.playlistId, type, key, false)
                    if (!undo.wasOpen) return@change
                    // Opened before the screen knows of the category, it would count as gone. If a
                    // refresh took it away, there is nothing to return to.
                    val shown = withTimeoutOrNull(5.seconds) {
                        state.first { it?.playlist?.id == undo.playlistId && it.shelves.category(key) != null }
                    }
                    if (shown?.shelf == Shelf.All) setShelf(undo.playlistId, Shelf.Of(key))
                }
            }
        }
    }

    /** The offer is no longer on the screen. */
    fun undoExpired(undo: Undo) {
        mutableUndo.compareAndSet(undo, null)
    }

    // The order of the favorites

    fun startReordering() {
        val id = state.value?.playlist?.id ?: return
        viewModelScope.launch {
            val favorites = library.favorites(id, type)
            // Another playlist may have been opened in the meantime.
            if (active.value?.id == id) mutableReordering.value = favorites
        }
    }

    /** Moves a favorite to another place in [reordering]. */
    fun move(from: Int, to: Int) {
        val items = mutableReordering.value ?: return
        if (from !in items.indices || to !in items.indices) return
        mutableReordering.value = items.toMutableList().apply { add(to, removeAt(from)) }
    }

    /**
     * Saves the order so far. Called after every move that is complete, so that the list behind has
     * the new order already when reordering ends.
     */
    fun saveOrder() {
        change { save() }
    }

    fun finishReordering() {
        viewModelScope.launch {
            savedOrSaid { save() }
            mutableReordering.value = null
        }
    }

    private suspend fun save() {
        val items = mutableReordering.value ?: return
        val id = items.firstOrNull()?.playlistId ?: return
        library.reorderFavorites(id, type, items.map { it.key })
    }
}
