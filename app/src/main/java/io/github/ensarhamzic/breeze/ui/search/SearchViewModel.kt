package io.github.ensarhamzic.breeze.ui.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.ensarhamzic.breeze.data.db.CatalogDao
import io.github.ensarhamzic.breeze.data.db.GuideDao
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.data.db.LibraryDao
import io.github.ensarhamzic.breeze.data.db.Playlist
import io.github.ensarhamzic.breeze.data.db.search
import io.github.ensarhamzic.breeze.data.guide.GuideGaps
import io.github.ensarhamzic.breeze.data.playlist.PlaylistRepository
import io.github.ensarhamzic.breeze.data.playlist.StreamUrls
import io.github.ensarhamzic.breeze.data.retryUnreadable
import io.github.ensarhamzic.breeze.ui.live.Guide
import io.github.ensarhamzic.breeze.ui.live.VisibleGuide
import io.github.ensarhamzic.breeze.ui.live.urlsOf
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest

/** The most that is found of each type. */
internal const val MOST_FOUND = 200

/** How long to wait for the next letter. */
private val letterWait = 80.milliseconds

/** Short, because the rows of new results should not change once they are seen. */
private val guideWait = 30.milliseconds

/** What was found for [query], the best first. At most [MOST_FOUND] of each. */
data class SearchResults(val query: String, val live: List<Item>, val movies: List<Item>, val series: List<Item>) {
    fun of(type: ItemType): List<Item> = when (type) {
        ItemType.LIVE -> live
        ItemType.MOVIE -> movies
        ItemType.SERIES -> series
    }
}

/** Looks for channels, movies and series of the active playlist. */
@OptIn(ExperimentalCoroutinesApi::class)
class SearchViewModel(
    playlists: PlaylistRepository,
    private val catalog: CatalogDao,
    private val library: LibraryDao,
    guideDao: GuideDao,
    gaps: GuideGaps,
    clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {
    private val active: StateFlow<Playlist?> =
        playlists.active.retryUnreadable().stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val playlistId: Flow<Long?> = active.map { it?.id }.distinctUntilChanged()

    private val query = MutableStateFlow("")

    /** The playlist that [results] are from. */
    private var searchedIn: Long? = null

    /**
     * Null without a query, and until something was looked for. Those of the query before stay until the new
     * ones are there. They follow a refresh, and categories that are hidden or shown.
     */
    val results: StateFlow<SearchResults?> = combine(playlistId, query, ::Pair).transformLatest { (id, query) ->
        if (id == null || query.isEmpty()) return@transformLatest emit(null)
        if (id != searchedIn) emit(null)
        searchedIn = id
        delay(letterWait)
        library.db.invalidationTracker.createFlow("Item", "HiddenCategory").conflate().collect { emit(find(id, query)) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** One after another, so that nothing more is looked for once a new letter has cancelled this. */
    private suspend fun find(id: Long, query: String) = SearchResults(
        query,
        live = catalog.search(id, ItemType.LIVE, query, MOST_FOUND),
        movies = catalog.search(id, ItemType.MOVIE, query, MOST_FOUND),
        series = catalog.search(id, ItemType.SERIES, query, MOST_FOUND),
    )

    fun search(text: String) {
        query.value = text.trim()
    }

    /** The names of the categories, by the type and the key. */
    val categories: StateFlow<Map<Pair<ItemType, String>, String>> = playlistId
        .flatMapLatest { if (it == null) flowOf(emptyList()) else catalog.categories(it) }
        .map { all -> all.associate { (it.type to it.key) to it.name } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    /** Turns the stored address of a picture into the real one. Null if the login cannot be read. */
    val urls: StateFlow<StreamUrls?> = playlists.urlsOf(active).stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val visible = VisibleGuide(playlistId, guideDao, gaps, guideWait, clock)

    /** What is on. Runs only while somebody looks. */
    val guide: StateFlow<Guide> = visible.guide.stateIn(viewModelScope, SharingStarted.WhileSubscribed(), Guide(0, emptyMap()))

    /** The channels that are on the screen now, from top to bottom. */
    fun showing(channels: List<Item>) = visible.showing(channels)
}
