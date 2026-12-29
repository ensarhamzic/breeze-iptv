package io.github.ensarhamzic.breeze.ui.live

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.cachedIn
import io.github.ensarhamzic.breeze.data.SettingsStore
import io.github.ensarhamzic.breeze.data.db.CategoryCount
import io.github.ensarhamzic.breeze.data.db.GuideDao
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.data.db.ItemType.LIVE
import io.github.ensarhamzic.breeze.data.db.LibraryDao
import io.github.ensarhamzic.breeze.data.db.NowNext
import io.github.ensarhamzic.breeze.data.db.Playlist
import io.github.ensarhamzic.breeze.data.db.Shelf
import io.github.ensarhamzic.breeze.data.db.Shelves
import io.github.ensarhamzic.breeze.data.db.Watch
import io.github.ensarhamzic.breeze.data.db.items
import io.github.ensarhamzic.breeze.data.db.nowNext
import io.github.ensarhamzic.breeze.data.playlist.PlaylistRepository
import io.github.ensarhamzic.breeze.data.playlist.SecretLostException
import io.github.ensarhamzic.breeze.data.playlist.StreamUrls
import io.github.ensarhamzic.breeze.data.refresh.RefreshService
import io.github.ensarhamzic.breeze.data.refresh.RefreshState
import io.github.ensarhamzic.breeze.data.refresh.Shrunk
import io.github.ensarhamzic.breeze.data.retryUnreadable
import io.github.ensarhamzic.breeze.data.searchText
import io.github.ensarhamzic.breeze.data.xtream.LoadError
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val MINUTE = 60_000L

/** How long the visible rows have to stay the same before their programs are looked up. */
private val guideWait = 150.milliseconds

/** The channels of one shelf. Another shelf is another object, with its own place in the list. */
class ChannelList(val playlistId: Long, val shelf: Shelf, val channels: Flow<PagingData<Item>>)

/** Something the person should know about the list they see. */
sealed interface Notice {
    /** The list is from [updatedAt], or has never loaded in full. */
    data class Failed(val error: LoadError, val updatedAt: Long?) : Notice

    data class Smaller(val types: List<Shrunk>) : Notice
}

data class LiveState(
    val playlist: Playlist,
    val shelves: Shelves,
    val list: ChannelList,
    val refresh: RefreshState,
) {
    val shelf: Shelf get() = list.shelf

    val count: Int get() = shelves.count(shelf)

    val notice: Notice? get() = noticeOf(refresh, playlist)

    /** Whether the playlist has channels, hidden ones too. */
    val hasChannels: Boolean get() = shelves.categories.isNotEmpty() || shelves.hidden.isNotEmpty()
}

internal fun noticeOf(refresh: RefreshState, playlist: Playlist): Notice? = when (refresh) {
    is RefreshState.Loading -> null
    is RefreshState.Failed -> Notice.Failed(refresh.error, playlist.updatedAt)
    is RefreshState.MuchSmaller -> Notice.Smaller(refresh.types)
    // The stored one is from before the app was restarted.
    RefreshState.Idle -> LoadError.entries.firstOrNull { it.name == playlist.lastError }
        ?.let { Notice.Failed(it, playlist.updatedAt) }
}

/** What is on, as of [at], by the guide id of the channel. */
data class Guide(val at: Long, val programmes: Map<String, NowNext>)

/** Something that was just taken away and can be put back. [name] says what it was. */
sealed interface Undo {
    val name: String

    /** [wasOpen] if its channels were on the screen. */
    class Hidden(val playlistId: Long, val category: CategoryCount, val wasOpen: Boolean) : Undo {
        override val name get() = category.name
    }

    class Removed(val watch: Watch, override val name: String) : Undo
}

/** The categories whose name has every word of [query], without regard to case and accents. */
fun List<CategoryCount>.matching(query: String): List<CategoryCount> {
    val words = searchText(query).split(' ').filter { it.isNotEmpty() }
    if (words.isEmpty()) return this
    return filter { category ->
        val name = searchText(category.name)
        words.all { it in name }
    }
}

/** [load] starts a refresh in the background; its second argument accepts a much smaller list. */
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class LiveViewModel(
    private val playlists: PlaylistRepository,
    private val library: LibraryDao,
    private val guideDao: GuideDao,
    private val settings: SettingsStore,
    private val refresh: RefreshService,
    private val load: (playlistId: Long, acceptSmaller: Boolean) -> Unit,
    internal val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {
    private val active: StateFlow<Playlist?> =
        playlists.active.retryUnreadable().stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val playlistId: Flow<Long?> = active.map { it?.id }.distinctUntilChanged()

    /** Null until everything it takes is read. It stays while the app is in the background. */
    val state: StateFlow<LiveState?> = playlistId
        .flatMapLatest { if (it == null) flowOf(null) else live(it) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** The keys of the favorite channels. */
    val favorites: StateFlow<Set<String>> = playlistId
        .flatMapLatest { if (it == null) flowOf(emptyList()) else library.favoriteKeys(it, LIVE) }
        .map { it.toSet() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    /** Turns the stored address of a logo into the real one. Null if the login cannot be read. */
    val urls: StateFlow<StreamUrls?> = active
        // A row is read again for many reasons, and opening the login takes a while.
        .distinctUntilChanged { old, new -> old?.id == new?.id && old?.secret.contentEquals(new?.secret) }
        .map { playlist ->
            try {
                playlist?.let { StreamUrls(playlists.source(it)) }
            } catch (e: SecretLostException) {
                null
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val visible = MutableStateFlow(emptySet<String>())

    /** Runs only while somebody looks. */
    val guide: StateFlow<Guide> = combine(playlistId, visible.debounce(guideWait), minutes(), ::Triple)
        .flatMapLatest { (id, epgIds, at) ->
            if (id == null) flowOf(Guide(at, emptyMap())) else guideDao.nowNext(id, epgIds.toList(), at).map { Guide(at, it) }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), Guide(0, emptyMap()))

    private val mutableUndo = MutableStateFlow<Undo?>(null)
    val undo: StateFlow<Undo?> = mutableUndo.asStateFlow()

    private val mutableReordering = MutableStateFlow<List<Item>?>(null)

    /** The favorites while they are being put in another order. */
    val reordering: StateFlow<List<Item>?> = mutableReordering.asStateFlow()

    init {
        viewModelScope.launch {
            playlistId.collect { mutableReordering.value = null }
        }
    }

    private fun minutes(): Flow<Long> = flow {
        while (true) {
            val now = clock()
            emit(now)
            delay(MINUTE - now % MINUTE)
        }
    }

    // The list

    private class Shown(val shelves: Shelves, val list: ChannelList)

    private fun live(id: Long): Flow<LiveState> =
        combine(active.filterNotNull().filter { it.id == id }, shown(id), refresh.state(id)) { playlist, shown, refresh ->
            LiveState(playlist, shown.shelves, shown.list, refresh)
        }

    private fun shown(id: Long): Flow<Shown> = flow {
        var list: ChannelList? = null
        var loading: CoroutineScope? = null
        try {
            combine(library.shelves(id, LIVE), settings.shelf(id).retryUnreadable { emit(Shelf.All) }, ::Pair)
                .collect { (shelves, wanted) ->
                    val shelf = wanted.takeIf { it !is Shelf.Of || shelves.category(it.categoryKey) != null } ?: Shelf.All
                    // Without this, the list would change by itself when the category comes back. A
                    // playlist that has not loaded yet says nothing about its categories.
                    val isLoaded = shelves.categories.isNotEmpty() || shelves.hidden.isNotEmpty()
                    if (shelf != wanted && isLoaded) settings.setShelf(id, shelf)
                    if (list?.shelf != shelf) {
                        loading?.cancel()
                        loading = CoroutineScope(viewModelScope.coroutineContext + Job(viewModelScope.coroutineContext.job))
                        list = channels(id, shelf, loading)
                    }
                    emit(Shown(shelves, list))
                }
        } finally {
            loading?.cancel()
        }
    }

    private fun channels(id: Long, shelf: Shelf, scope: CoroutineScope): ChannelList {
        val config = PagingConfig(
            pageSize = 60,
            prefetchDistance = 60,
            initialLoadSize = 180,
            // Beyond that, the pages in between are skipped instead of loaded one after another.
            jumpThreshold = 180,
            maxSize = 600,
        )
        return ChannelList(id, shelf, Pager(config) { library.items(id, LIVE, shelf) }.flow.cachedIn(scope))
    }

    fun open(shelf: Shelf) {
        val id = state.value?.playlist?.id ?: return
        viewModelScope.launch { settings.setShelf(id, shelf) }
    }

    /** The guide ids of the channels that are on the screen now. */
    fun showing(epgIds: Set<String>) {
        visible.value = epgIds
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

    fun setFavorite(channel: Item, on: Boolean) {
        viewModelScope.launch { library.setFavorite(channel.playlistId, LIVE, channel.key, on) }
    }

    fun hide(category: CategoryCount) {
        val current = state.value ?: return
        val id = current.playlist.id
        val wasOpen = current.shelf == Shelf.Of(category.key)
        viewModelScope.launch {
            if (wasOpen) settings.setShelf(id, Shelf.All)
            library.setHidden(id, LIVE, category.key, true)
            mutableUndo.value = Undo.Hidden(id, category, wasOpen)
        }
    }

    fun show(category: CategoryCount) {
        val id = state.value?.playlist?.id ?: return
        viewModelScope.launch { library.setHidden(id, LIVE, category.key, false) }
    }

    fun removeRecent(channel: Item) {
        viewModelScope.launch {
            val watch = library.removeRecent(channel.playlistId, LIVE, channel.key) ?: return@launch
            mutableUndo.value = Undo.Removed(watch, channel.name)
        }
    }

    fun undo(undo: Undo) {
        undoExpired(undo)
        viewModelScope.launch {
            when (undo) {
                is Undo.Removed -> library.restoreWatch(undo.watch)
                is Undo.Hidden -> {
                    val key = undo.category.key
                    library.setHidden(undo.playlistId, LIVE, key, false)
                    if (!undo.wasOpen) return@launch
                    // Opened before the screen knows of the category, it would count as gone. If a
                    // refresh took it away, there is nothing to return to.
                    val shown = withTimeoutOrNull(5.seconds) {
                        state.first { it?.playlist?.id == undo.playlistId && it.shelves.category(key) != null }
                    }
                    if (shown?.shelf == Shelf.All) settings.setShelf(undo.playlistId, Shelf.Of(key))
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
        viewModelScope.launch { mutableReordering.value = library.favorites(id, LIVE) }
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
        viewModelScope.launch { save() }
    }

    fun finishReordering() {
        viewModelScope.launch {
            save()
            mutableReordering.value = null
        }
    }

    private suspend fun save() {
        val items = mutableReordering.value ?: return
        val id = items.firstOrNull()?.playlistId ?: return
        library.reorderFavorites(id, LIVE, items.map { it.key })
    }
}
