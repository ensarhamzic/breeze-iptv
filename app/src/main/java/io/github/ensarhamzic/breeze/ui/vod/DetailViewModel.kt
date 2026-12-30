package io.github.ensarhamzic.breeze.ui.vod

import android.database.SQLException
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.ensarhamzic.breeze.data.Facts
import io.github.ensarhamzic.breeze.data.VodDetails
import io.github.ensarhamzic.breeze.data.bySeason
import io.github.ensarhamzic.breeze.data.db.CatalogDao
import io.github.ensarhamzic.breeze.data.db.Episode
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.data.db.LibraryDao
import io.github.ensarhamzic.breeze.data.db.Watch
import io.github.ensarhamzic.breeze.data.episodeToPlay
import io.github.ensarhamzic.breeze.data.playlist.PlaylistRepository
import io.github.ensarhamzic.breeze.data.playlist.SecretLostException
import io.github.ensarhamzic.breeze.data.playlist.StreamUrls
import io.github.ensarhamzic.breeze.data.resumeMs
import io.github.ensarhamzic.breeze.data.retryUnreadable
import io.github.ensarhamzic.breeze.data.xtream.LoadException
import io.github.ensarhamzic.breeze.data.yearIn
import io.github.ensarhamzic.breeze.ui.live.urlsOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** How far the question to the server about a movie or series is. */
enum class Asking { ASKING, DONE, FAILED }

/** What the main button plays. [episode] is null for a movie, and [resumeMs] is 0 for the beginning. */
data class ToPlay(val episode: Episode?, val resumeMs: Long)

data class DetailState(
    val item: Item,
    val isFavorite: Boolean,
    /** Null until it is known, and for M3U lists, which don't have it. */
    val facts: Facts?,
    val asking: Asking,
    /** In order, and empty for a movie. */
    val seasons: Map<Int, List<Episode>>,
    /** The one whose episodes are shown. */
    val season: Int?,
    /** By the key of the episode, which is empty for a movie. */
    val watches: Map<String, Watch>,
    /** Null for a series without episodes. */
    val main: ToPlay?,
) {
    val year: String? get() = facts?.year ?: yearIn(item.name)

    /** The list said all there is. */
    private val isComplete: Boolean get() = item.url != null || seasons.values.any { it.first().url != null }

    /** There is likely more to come, so it gets its room. */
    val isWaiting: Boolean get() = asking == Asking.ASKING && facts == null && !isComplete
}

/** The page of the movie or series with [key] in the active playlist. */
@OptIn(ExperimentalCoroutinesApi::class)
class DetailViewModel(
    private val type: ItemType,
    key: String,
    private val playlists: PlaylistRepository,
    private val library: LibraryDao,
    private val catalog: CatalogDao,
    private val details: VodDetails,
) : ViewModel() {
    private val found: Flow<Item?> = playlists.active.retryUnreadable().map { it?.id }.distinctUntilChanged()
        .flatMapLatest { id -> if (id == null) flowOf(null) else library.item(id, type, key) }

    private val item: StateFlow<Item?> = found.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val mutableGone = MutableStateFlow(false)

    /** The playlist does not have it any more. */
    val isGone: StateFlow<Boolean> = mutableGone.asStateFlow()

    /** What the server of a playlist said, if it did. */
    private class Told(val playlistId: Long, val facts: Facts?)

    /** Null until it is known whether it said something earlier, so that the page does not change right after it opens. */
    private val told = MutableStateFlow<Told?>(null)
    private val asking = MutableStateFlow(Asking.ASKING)
    private val chosenSeason = MutableStateFlow<Int?>(null)

    private val mutableNotSaved = MutableStateFlow(false)

    /** A favorite could not be written down, until the person is told. */
    val notSaved: StateFlow<Boolean> = mutableNotSaved.asStateFlow()

    private class Stored(val item: Item, val isFavorite: Boolean, val seasons: Map<Int, List<Episode>>, val watches: List<Watch>)

    /** Null until what the database knows is read. */
    val state: StateFlow<DetailState?> = combine(
        item.filterNotNull().distinctUntilChanged().flatMapLatest(::stored), told.filterNotNull(), asking, chosenSeason,
    ) { stored, told, asking, chosen ->
        val main = if (type == ItemType.SERIES) {
            episodeToPlay(stored.seasons.values.flatten(), stored.watches)?.let { (episode, resumeMs) -> ToPlay(episode, resumeMs) }
        } else {
            ToPlay(null, stored.watches.firstOrNull()?.resumeMs ?: 0)
        }
        DetailState(
            stored.item, stored.isFavorite,
            // Another playlist can have something else under the same key.
            told.facts.takeIf { told.playlistId == stored.item.playlistId },
            asking, stored.seasons,
            season = chosen?.takeIf { it in stored.seasons } ?: main?.episode?.season,
            watches = stored.watches.associateBy { it.episodeKey },
            main = main,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(), null)

    private fun stored(item: Item): Flow<Stored> = combine(
        library.favoriteKeys(item.playlistId, type).map { item.key in it }.distinctUntilChanged(),
        if (type == ItemType.SERIES) catalog.episodes(item.playlistId, item.key).distinctUntilChanged().map(::bySeason) else flowOf(emptyMap()),
        library.watches(item.playlistId, type, item.key),
    ) { isFavorite, seasons, watches -> Stored(item, isFavorite, seasons, watches) }

    /** Null while the login can't be read. */
    val urls: StateFlow<StreamUrls?> =
        playlists.urlsOf(playlists.active.retryUnreadable()).stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private var loading: Job? = null

    /** The playlist that is asked. */
    private var askedOf: Long? = null

    init {
        viewModelScope.launch {
            playlists.active.retryUnreadable().filterNotNull().distinctUntilChanged { old, new -> old.id == new.id && old.secret.contentEquals(new.secret) }
                .map { it.id to details.source(it) }.distinctUntilChanged()
                .collect { (id, _) ->
                    askedOf = id
                    // The old source may have said something else about this key.
                    if (told.value != null) told.value = Told(id, null)
                    load()
                }
        }
        viewModelScope.launch { found.collect { mutableGone.value = it == null } }
    }

    /** Asks the server. What is already known stays on the page. */
    fun load() {
        val id = askedOf ?: return
        loading?.cancel()
        loading = viewModelScope.launch {
            // For a moment after a change it is still that of the playlist before.
            val item = item.filterNotNull().first { it.playlistId == id }
            if (told.value?.facts == null) told.value = Told(id, details.known(item))
            asking.value = Asking.ASKING
            asking.value = try {
                details.ask(item)?.let { told.value = Told(id, it) }
                // Or it would seem for a moment that there are no episodes.
                if (hasEpisodes(item)) state.first { it?.item?.playlistId == id && it.seasons.isNotEmpty() }
                Asking.DONE
            } catch (e: CancellationException) {
                throw e
            } catch (e: LoadException) {
                failed(item)
            } catch (e: SecretLostException) {
                failed(item)
            } catch (e: SQLException) {
                // The storage is full, so the episodes could not be kept.
                Asking.FAILED
            }
        }
    }

    /** Nothing is missing on the page if this is only a second look. */
    private suspend fun failed(item: Item): Asking {
        val isComplete = told.value?.facts != null && (type != ItemType.SERIES || hasEpisodes(item))
        return if (isComplete) Asking.DONE else Asking.FAILED
    }

    private suspend fun hasEpisodes(item: Item) =
        type == ItemType.SERIES && catalog.episodes(item.playlistId, item.key).first().isNotEmpty()

    fun choose(season: Int) {
        chosenSeason.value = season
    }

    fun setFavorite(on: Boolean) {
        val item = item.value ?: return
        viewModelScope.launch {
            try {
                library.setFavorite(item.playlistId, type, item.key, on)
            } catch (e: SQLException) {
                mutableNotSaved.value = true
            }
        }
    }

    fun notSavedShown() {
        mutableNotSaved.value = false
    }
}
