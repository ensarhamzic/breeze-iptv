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
import io.github.ensarhamzic.breeze.data.db.nowNextOn
import io.github.ensarhamzic.breeze.data.db.placeOf
import io.github.ensarhamzic.breeze.data.db.placeOn
import io.github.ensarhamzic.breeze.data.guide.GuideGaps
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
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val MINUTE = 60_000L

/** How long the visible rows have to stay the same before their programs are looked up. */
private val guideWait = 150.milliseconds

/** The same for asking the server about those that have none. */
private val gapsWait = 500.milliseconds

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
    val isLoading: Boolean,
    val notice: Notice?,
) {
    val shelf: Shelf get() = list.shelf

    val count: Int get() = shelves.count(shelf)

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

/** What is on, as of [at], by the key of the channel. */
data class Guide(val at: Long, val programmes: Map<String, NowNext>)

/** Something that was just taken away and can be put back. [name] says what it was. */
sealed interface Undo {
    val name: String

    /** [wasOpen] if its channels were on the screen. */
    class Hidden(val playlistId: Long, val category: CategoryCount, val wasOpen: Boolean) : Undo {
        override val name get() = category.name
    }

    class Removed(val watches: List<Watch>, override val name: String) : Undo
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

/** The time now, and again whenever a minute begins. */
internal fun minutes(clock: () -> Long): Flow<Long> = flow {
    while (true) {
        val now = clock()
        emit(now)
        delay(MINUTE - now % MINUTE)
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
    private val gaps: GuideGaps,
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

    /** How many items the running refresh has loaded so far. Apart from [state], because it changes all the time. */
    val loaded: StateFlow<Int> = playlistId
        .flatMapLatest { if (it == null) flowOf(RefreshState.Idle) else refresh.state(it) }
        .map { (it as? RefreshState.Loading)?.count ?: 0 }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), 0)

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

    private val visible = MutableStateFlow(emptyList<Item>())

    /** Runs only while somebody looks. */
    val guide: StateFlow<Guide> = channelFlow {
        launch { fillGaps() }
        programmes().collect(::send)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(), Guide(0, emptyMap()))

    private fun programmes(): Flow<Guide> = combine(playlistId, visible.debounce(guideWait), minutes(clock), ::Triple)
        .flatMapLatest { (id, channels, at) ->
            guideDao.nowNextOn(channels.filter { it.playlistId == id }, at).map { Guide(at, it) }
        }

    /** What it finds shows up in [programmes]. */
    private suspend fun fillGaps() = combine(playlistId, visible, ::Pair).collectLatest { (id, channels) ->
        val here = channels.filter { it.playlistId == id }
        // Here and not with debounce, so that what waits is dropped as soon as the list moves.
        delay(gapsWait)
        // Again every minute, because programs end.
        if (here.isNotEmpty()) minutes(clock).collect { gaps.fill(here) }
    }

    private val mutableUndo = MutableStateFlow<Undo?>(null)
    val undo: StateFlow<Undo?> = mutableUndo.asStateFlow()

    private val mutableNotSaved = MutableStateFlow<NotSaved?>(null)

    /** Something the person did that could not be written down, until they are told. */
    val notSaved: StateFlow<NotSaved?> = mutableNotSaved.asStateFlow()

    fun notSavedShown(shown: NotSaved) {
        mutableNotSaved.compareAndSet(shown, null)
    }

    /** What was opened since the start, by playlist. It counts even if it could not be saved. */
    private val opened = MutableStateFlow(emptyMap<Long, Shelf>())

    private val mutableReordering = MutableStateFlow<List<Item>?>(null)

    /** The favorites while they are being put in another order. */
    val reordering: StateFlow<List<Item>?> = mutableReordering.asStateFlow()

    init {
        viewModelScope.launch {
            playlistId.collect { mutableReordering.value = null }
        }
    }

    // The list

    private class Shown(val shelves: Shelves, val list: ChannelList)

    private fun live(id: Long): Flow<LiveState> =
        combine(active.filterNotNull().filter { it.id == id }, shown(id), refresh.state(id)) { playlist, shown, refresh ->
            LiveState(playlist, shown.shelves, shown.list, refresh is RefreshState.Loading, noticeOf(refresh, playlist))
        }

    private fun shown(id: Long): Flow<Shown> = flow {
        var list: ChannelList? = null
        var loading: CoroutineScope? = null
        try {
            combine(library.shelves(id, LIVE), openShelf(id), ::Pair)
                .collect { (shelves, wanted) ->
                    val shelf = wanted.takeIf { it !is Shelf.Of || shelves.category(it.categoryKey) != null } ?: Shelf.All
                    // Without this, the list would change by itself when the category comes back. A
                    // playlist that has not loaded yet says nothing about its categories.
                    val isLoaded = shelves.categories.isNotEmpty() || shelves.hidden.isNotEmpty()
                    if (shelf != wanted && isLoaded) saved { setShelf(id, shelf) }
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

    private fun openShelf(id: Long): Flow<Shelf> =
        combine(settings.shelf(id).retryUnreadable { emit(Shelf.All) }, opened) { saved, opened -> opened[id] ?: saved }
            .distinctUntilChanged()

    /** Remembers it for the next start and opens it, also if remembering it fails. */
    private suspend fun setShelf(id: Long, shelf: Shelf) {
        try {
            settings.setShelf(id, shelf)
        } finally {
            opened.update { it + (id to shelf) }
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

    /** The place where the first of [keys] that is left is now, with its number among them. */
    suspend fun placeOf(list: ChannelList, keys: List<String>): Found? =
        library.placeOf(list.playlistId, LIVE, list.shelf, keys)

    /** The place of the channel with [key], or null if it is not in the list. */
    suspend fun placeOn(list: ChannelList, key: String): Int? = library.placeOn(list.playlistId, LIVE, list.shelf, key)

    fun open(shelf: Shelf) {
        val id = state.value?.playlist?.id ?: return
        change { setShelf(id, shelf) }
    }

    /** The channels that are on the screen now, from top to bottom. */
    fun showing(channels: List<Item>) {
        visible.value = channels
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

    fun setFavorite(channel: Item, on: Boolean) {
        change { library.setFavorite(channel.playlistId, LIVE, channel.key, on) }
    }

    fun hide(category: CategoryCount) {
        val current = state.value ?: return
        val id = current.playlist.id
        val wasOpen = current.shelf == Shelf.Of(category.key)
        // If it is open, All opens because it is gone.
        change {
            library.setHidden(id, LIVE, category.key, true)
            mutableUndo.value = Undo.Hidden(id, category, wasOpen)
        }
    }

    fun show(category: CategoryCount) {
        val id = state.value?.playlist?.id ?: return
        change { library.setHidden(id, LIVE, category.key, false) }
    }

    fun removeRecent(channel: Item) {
        change {
            val watches = library.removeRecent(channel.playlistId, LIVE, channel.key)
            if (watches.isNotEmpty()) mutableUndo.value = Undo.Removed(watches, channel.name)
        }
    }

    fun undo(undo: Undo) {
        undoExpired(undo)
        change {
            when (undo) {
                is Undo.Removed -> library.restoreRecent(undo.watches)
                is Undo.Hidden -> {
                    val key = undo.category.key
                    library.setHidden(undo.playlistId, LIVE, key, false)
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
            val favorites = library.favorites(id, LIVE)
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
        library.reorderFavorites(id, LIVE, items.map { it.key })
    }
}
