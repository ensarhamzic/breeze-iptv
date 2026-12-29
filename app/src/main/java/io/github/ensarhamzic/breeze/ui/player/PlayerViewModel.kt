package io.github.ensarhamzic.breeze.ui.player

import android.database.SQLException
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.ensarhamzic.breeze.data.Aspect
import io.github.ensarhamzic.breeze.data.SettingsStore
import io.github.ensarhamzic.breeze.data.db.GuideDao
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.data.db.ItemType.LIVE
import io.github.ensarhamzic.breeze.data.db.LibraryDao
import io.github.ensarhamzic.breeze.data.db.Programme
import io.github.ensarhamzic.breeze.data.db.Shelf
import io.github.ensarhamzic.breeze.data.db.Watch
import io.github.ensarhamzic.breeze.data.db.later
import io.github.ensarhamzic.breeze.data.db.neighbor
import io.github.ensarhamzic.breeze.data.db.nowNext
import io.github.ensarhamzic.breeze.data.db.placeOn
import io.github.ensarhamzic.breeze.data.playlist.PlaylistRepository
import io.github.ensarhamzic.breeze.data.playlist.SecretLostException
import io.github.ensarhamzic.breeze.data.playlist.StreamUrls
import io.github.ensarhamzic.breeze.data.retryUnreadable
import io.github.ensarhamzic.breeze.playback.PlayState
import io.github.ensarhamzic.breeze.playback.Playable
import io.github.ensarhamzic.breeze.playback.PlayerController
import io.github.ensarhamzic.breeze.ui.live.minutes
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** How long a channel has to play until it counts as watched. */
private const val WATCHED_MS = 10_000L

/** How many later programs are shown where there is room. */
private const val LATER = 2

/** What is on a channel as of [at], and what comes after it. */
data class ChannelGuide(val at: Long, val now: Programme?, val later: List<Programme>)

/** What is being watched. There is one for the whole app, like the player. */
@OptIn(ExperimentalCoroutinesApi::class)
class PlayerViewModel(
    val controller: PlayerController,
    private val playlists: PlaylistRepository,
    private val library: LibraryDao,
    private val guideDao: GuideDao,
    private val settings: SettingsStore,
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {
    val screen = PlayerScreenState()

    private val mutableChannel = MutableStateFlow<Item?>(null)

    /**
     * What the person chose, at once and before it plays. Null while the player is closed. It stays as
     * it was if the channel disappears from the list.
     */
    val channel: StateFlow<Item?> = mutableChannel.asStateFlow()

    private val mutableLoginLost = MutableStateFlow(false)

    /** The channel can't play, because the saved login can no longer be read. */
    val isLoginLost: StateFlow<Boolean> = mutableLoginLost.asStateFlow()

    private val mutableLogo = MutableStateFlow<String?>(null)

    /** Its address can hold the login, like that of the stream. */
    val logo: StateFlow<String?> = mutableLogo.asStateFlow()

    /** Null if nothing is known. Read only while somebody looks. */
    val guide: StateFlow<ChannelGuide?> = channel
        .flatMapLatest { if (it?.epgId == null) flowOf(null) else guide(it.playlistId, it.epgId) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), null)

    val isFavorite: StateFlow<Boolean> = channel
        .flatMapLatest { channel ->
            if (channel == null) return@flatMapLatest flowOf(false)
            library.favoriteKeys(channel.playlistId, LIVE).map { channel.key in it }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), false)

    /** What was chosen since the start. It counts even if it could not be saved. */
    private val chosenAspect = MutableStateFlow<Aspect?>(null)

    val aspect: StateFlow<Aspect> = combine(settings.aspect.retryUnreadable { emit(Aspect.FIT) }, chosenAspect) { saved, chosen ->
        chosen ?: saved
    }.stateIn(viewModelScope, SharingStarted.Eagerly, Aspect.FIT)

    private val mutableNotSaved = MutableStateFlow(false)

    /** A favorite could not be written down, until the person is told. */
    val notSaved: StateFlow<Boolean> = mutableNotSaved.asStateFlow()

    /** The list that the channel was opened from, and its place there when it was opened. */
    private var shelf: Shelf = Shelf.All
    private var place = 0

    private var opening: Job? = null

    /** One after another, so that every swipe goes on from where the one before it led. */
    private val zapping = Mutex()

    init {
        viewModelScope.launch {
            playlists.active.retryUnreadable().map { it?.id }.distinctUntilChanged()
                .collect { active -> channel.value?.let { if (it.playlistId != active) close() } }
        }
        viewModelScope.launch { countWatches() }
    }

    private fun guide(playlistId: Long, epgId: String): Flow<ChannelGuide?> = minutes(clock).flatMapLatest { at ->
        combine(
            guideDao.nowNext(playlistId, listOf(epgId), at),
            guideDao.later(playlistId, epgId, at, LATER),
        ) { now, later -> ChannelGuide(at, now[epgId]?.now, later).takeIf { it.now != null || later.isNotEmpty() } }
    }

    /** Plays [channel]. Its neighbors are those on [shelf]. */
    fun open(channel: Item, shelf: Shelf) {
        this.shelf = shelf
        place = 0
        start(channel)
        viewModelScope.launch {
            zapping.withLock {
                val found = library.placeOn(channel.playlistId, LIVE, shelf, channel.key) ?: return@withLock
                if (this@PlayerViewModel.channel.value === channel) place = found
            }
        }
    }

    /** Plays the next channel of the same list, or with -1 the one before. */
    fun zap(step: Int) {
        viewModelScope.launch {
            zapping.withLock {
                val now = channel.value ?: return@withLock
                val next = library.neighbor(now.playlistId, LIVE, shelf, now.key, step, place) ?: return@withLock
                // It may have been closed or changed in the list in the meantime.
                if (channel.value !== now || next.item.key == now.key) return@withLock
                place = next.place
                start(next.item)
            }
        }
    }

    private fun start(channel: Item) {
        opening?.cancel()
        mutableChannel.value = channel
        mutableLoginLost.value = false
        mutableLogo.value = null
        opening = viewModelScope.launch {
            val urls = try {
                playlists.streamUrls(channel.playlistId)
            } catch (e: SecretLostException) {
                controller.stop()
                mutableLoginLost.value = true
                return@launch
            } catch (e: IllegalArgumentException) {
                // The playlist was removed a moment ago.
                return@launch close()
            }
            mutableLogo.value = channel.logo?.let(urls::reveal)
            controller.play(playable(channel, urls))
        }
    }

    private fun playable(channel: Item, urls: StreamUrls) = Playable(
        channel.playlistId, channel.type, channel.key,
        title = channel.name,
        url = channel.url?.let(urls::reveal) ?: urls.xtream(LIVE, channel.key, urls.liveExt),
    )

    fun togglePlaying() {
        if (controller.state.value == PlayState.Paused) controller.resume() else controller.pause()
    }

    fun setFavorite(on: Boolean) {
        val channel = channel.value ?: return
        viewModelScope.launch {
            try {
                library.setFavorite(channel.playlistId, LIVE, channel.key, on)
            } catch (e: SQLException) {
                mutableNotSaved.value = true
            }
        }
    }

    fun notSavedShown() {
        mutableNotSaved.value = false
    }

    /** For the whole app, and remembered. */
    fun setAspect(aspect: Aspect) {
        chosenAspect.value = aspect
        viewModelScope.launch {
            try {
                settings.setAspect(aspect)
            } catch (e: IOException) {
                // It holds until the app is closed, and that is all it is needed for.
            }
        }
    }

    /** Stops the stream too. */
    fun close() {
        opening?.cancel()
        controller.stop()
        mutableChannel.value = null
        mutableLoginLost.value = false
        screen.reset()
    }

    /** Every opening counts once. Tapping the channel that plays already is not one. */
    private suspend fun countWatches() {
        var opened: Playable? = null
        var isCounted = false
        controller.progress.collect { progress ->
            val current = controller.current.value
            if (current != opened) {
                opened = current
                // For a moment after a change, the time is still that of the channel before.
                isCounted = progress.playedMs >= WATCHED_MS
            } else if (progress.playedMs < WATCHED_MS) {
                isCounted = false
            } else if (!isCounted && current?.type == LIVE) {
                isCounted = true
                try {
                    library.recordWatch(Watch(current.playlistId, LIVE, current.key, "", 0, 0, clock()))
                } catch (e: SQLException) {
                    // Nothing that is worth disturbing someone who watches.
                }
            }
        }
    }

    override fun onCleared() = controller.stop()
}
