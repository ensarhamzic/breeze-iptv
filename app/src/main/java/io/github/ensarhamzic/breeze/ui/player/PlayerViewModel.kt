package io.github.ensarhamzic.breeze.ui.player

import android.database.SQLException
import androidx.lifecycle.ViewModel
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.viewModelScope
import io.github.ensarhamzic.breeze.data.Aspect
import io.github.ensarhamzic.breeze.data.SettingsStore
import io.github.ensarhamzic.breeze.data.WatchTracker
import io.github.ensarhamzic.breeze.data.db.CatalogDao
import io.github.ensarhamzic.breeze.data.db.Episode
import io.github.ensarhamzic.breeze.data.db.programsOn
import io.github.ensarhamzic.breeze.data.episodeAfter
import io.github.ensarhamzic.breeze.data.episodeBefore
import io.github.ensarhamzic.breeze.data.db.GuideDao
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.data.db.ItemType.LIVE
import io.github.ensarhamzic.breeze.data.db.LibraryDao
import io.github.ensarhamzic.breeze.data.db.Placed
import io.github.ensarhamzic.breeze.data.db.Programme
import io.github.ensarhamzic.breeze.data.db.Shelf
import io.github.ensarhamzic.breeze.data.db.Watch
import io.github.ensarhamzic.breeze.data.db.neighbor
import io.github.ensarhamzic.breeze.data.db.neighborIn
import io.github.ensarhamzic.breeze.data.db.nowLaterOn
import io.github.ensarhamzic.breeze.data.db.placeOn
import io.github.ensarhamzic.breeze.data.db.recentKeys
import io.github.ensarhamzic.breeze.data.db.recentNeighbor
import io.github.ensarhamzic.breeze.data.guide.GuideGaps
import io.github.ensarhamzic.breeze.data.playlist.PlaylistRepository
import io.github.ensarhamzic.breeze.data.playlist.SecretLostException
import io.github.ensarhamzic.breeze.data.playlist.StreamUrls
import io.github.ensarhamzic.breeze.data.retryUnreadable
import io.github.ensarhamzic.breeze.playback.CatchUpLinks
import io.github.ensarhamzic.breeze.playback.Past
import io.github.ensarhamzic.breeze.playback.PlayState
import io.github.ensarhamzic.breeze.playback.Playable
import io.github.ensarhamzic.breeze.playback.PlayerController
import io.github.ensarhamzic.breeze.playback.catchUpZone
import io.github.ensarhamzic.breeze.playback.isXtreamArchive
import io.github.ensarhamzic.breeze.playback.xtreamCatchUp
import io.github.ensarhamzic.breeze.ui.live.Programs
import io.github.ensarhamzic.breeze.ui.live.minutes
import io.github.ensarhamzic.breeze.ui.live.programsOf
import java.io.IOException
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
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

/** How long a channel has to stay before the server is asked what is on. Many are only passed over. */
private val gapsWait = 500.milliseconds

/** How often the place in a movie is written down, in case the app is ended without a word. */
private const val SAVE_EVERY_MS = 10_000L

private const val NEXT_AFTER_S = 10

/** For servers that do not say what a movie or episode is packed as. */
private const val USUAL_EXT = "mp4"

/** [episode] begins in [seconds]. */
data class NextUp(val episode: Episode, val seconds: Int)

/** An archived program is over. [next] is the one after it, if it has begun. */
data class PastEnd(val next: Programme?)

/** What is on a channel as of [at], and what comes after it. */
data class ChannelGuide(val at: Long, val now: Programme?, val later: List<Programme>)

/** What is being watched. There is one for the whole app, like the player. */
@OptIn(ExperimentalCoroutinesApi::class)
class PlayerViewModel(
    val controller: PlayerController,
    private val playlists: PlaylistRepository,
    private val library: LibraryDao,
    private val catalog: CatalogDao,
    private val guideDao: GuideDao,
    private val settings: SettingsStore,
    private val gaps: GuideGaps,
    private val tracker: WatchTracker,
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {
    val screen = PlayerScreenState()

    private val mutableChannel = MutableStateFlow<Item?>(null)

    /**
     * What the person chose, at once and before it plays: a channel, a movie or a series. Null while the
     * player is closed. It stays as it was if it disappears from the list.
     */
    val channel: StateFlow<Item?> = mutableChannel.asStateFlow()

    private val mutableEpisode = MutableStateFlow<Episode?>(null)

    /** Which one of the series in [channel]. Null for everything else. */
    val episode: StateFlow<Episode?> = mutableEpisode.asStateFlow()

    /** What comes after [episode]. */
    val nextEpisode: StateFlow<Episode?> = mutableEpisode
        .flatMapLatest { if (it == null) flowOf(null) else after(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), null)

    /** What comes before it. */
    val previousEpisode: StateFlow<Episode?> = mutableEpisode
        .flatMapLatest { now ->
            if (now == null) flowOf(null) else catalog.episodes(now.playlistId, now.seriesKey).map { episodeBefore(it, now.key) }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), null)

    private val mutablePast = MutableStateFlow<Programme?>(null)

    /** The program from the archive of [channel] that plays instead of what is on. */
    val past: StateFlow<Programme?> = mutablePast.asStateFlow()

    private val mutablePastEnd = MutableStateFlow<PastEnd?>(null)

    /** Set while [past] is over and nothing else was chosen yet. */
    val pastEnd: StateFlow<PastEnd?> = mutablePastEnd.asStateFlow()

    private val mutableNextUp = MutableStateFlow<NextUp?>(null)

    /** The next episode while it waits to begin by itself. */
    val nextUp: StateFlow<NextUp?> = mutableNextUp.asStateFlow()

    private val mutableLoginLost = MutableStateFlow(false)

    /** It can't play, because the saved login can no longer be read. */
    val isLoginLost: StateFlow<Boolean> = mutableLoginLost.asStateFlow()

    private val mutableLogo = MutableStateFlow<String?>(null)

    /** Its address can hold the login, like that of the stream. */
    val logo: StateFlow<String?> = mutableLogo.asStateFlow()

    /** Null if nothing is known. Read only while somebody looks. */
    val guide: StateFlow<ChannelGuide?> = channelFlow {
        launch { fillGaps() }
        this@PlayerViewModel.channel.flatMapLatest { if (it?.type != LIVE) flowOf(null) else guide(it) }.collect(::send)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(), null)

    val isFavorite: StateFlow<Boolean> = channel
        .flatMapLatest { channel ->
            if (channel == null) return@flatMapLatest flowOf(false)
            library.favoriteKeys(channel.playlistId, channel.type).map { channel.key in it }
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

    /**
     * The list that the channel was opened from. [recent] is its order at that time if it is the one of
     * what was watched recently, because watching changes it. [found] is what a search found instead.
     */
    private data class Origin(val shelf: Shelf, val recent: List<String>? = null, val found: List<String>? = null)

    private val origin = MutableStateFlow(Origin(Shelf.All))

    /** Where the channel was on that list. */
    private var place = 0

    /** There is another channel on that list. Taken for granted until it is known. */
    val hasNeighbors: StateFlow<Boolean> = combine(channel, origin, ::Pair)
        .flatMapLatest { (channel, origin) ->
            if (channel == null) return@flatMapLatest flowOf(true)
            if (channel.type != LIVE) return@flatMapLatest flowOf(false)
            library.shelves(channel.playlistId, LIVE).map { next(channel, origin, 1).let { it != null && it.item.key != channel.key } }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), true)

    private var opening: Job? = null

    /** One after another, so that every swipe goes on from where the one before it led. */
    private val zapping = Mutex()

    init {
        viewModelScope.launch {
            playlists.active.retryUnreadable().map { it?.id }.distinctUntilChanged()
                .collect { active -> channel.value?.let { if (it.playlistId != active) close() } }
        }
        viewModelScope.launch { countWatches() }
        viewModelScope.launch { savePlaces() }
        viewModelScope.launch {
            controller.state.collect { if (it == PlayState.Paused || it == PlayState.Ended || it is PlayState.Failed) savePlace() }
        }
        viewModelScope.launch { controller.state.collectLatest { if (it == PlayState.Ended) ended() } }
        viewModelScope.launch { channel.collect { gaps.watching(it != null) } }
    }

    /** What it finds shows up in [guide]. */
    private suspend fun fillGaps(): Unit = channel.collectLatest { channel ->
        if (channel?.type != LIVE) return@collectLatest
        delay(gapsWait)
        // Again every minute, because programs end.
        minutes(clock).collect { gaps.fillPlaying(channel) }
    }

    private fun guide(channel: Item): Flow<ChannelGuide?> = minutes(clock).flatMapLatest { at ->
        guideDao.nowLaterOn(channel, at, LATER).map { (now, later) ->
            ChannelGuide(at, now, later).takeIf { now != null || later.isNotEmpty() }
        }
    }

    /** Plays [channel]. Its neighbors are those on [shelf]. */
    fun open(channel: Item, shelf: Shelf) = open(channel, shelf, null)

    /** The same with a [program] from its archive. */
    fun openPast(channel: Item, shelf: Shelf, program: Programme) = open(channel, shelf, program)

    private fun open(channel: Item, shelf: Shelf, past: Programme?) {
        val from = Origin(shelf)
        origin.value = from
        place = 0
        screen.isAlwaysWhole = false
        start(channel, past = past)
        viewModelScope.launch {
            zapping.withLock {
                val recent = if (shelf == Shelf.Recent) library.recentKeys(channel.playlistId, LIVE) else null
                val found = library.placeOn(channel.playlistId, LIVE, shelf, channel.key)
                if (!isCurrent(channel) || origin.value != from) return@withLock
                origin.value = Origin(shelf, recent)
                if (found != null) place = found
            }
        }
    }

    /** Plays [channel], which is one of those that a search [found]. The others are its neighbors. */
    fun openFound(channel: Item, found: List<String>) {
        origin.value = Origin(Shelf.All, found = found)
        place = 0
        screen.isAlwaysWhole = false
        start(channel)
    }

    /** Plays [item], which is a movie, or this [episode] of a series, where it was left or [fromStart]. */
    fun watch(item: Item, episode: Episode? = null, fromStart: Boolean = false) {
        screen.isAlwaysWhole = true
        screen.enterFullScreen()
        start(item, episode, fromStart)
    }

    /** Plays a [program] from the archive of the channel that is watched. */
    fun watchPast(program: Programme) {
        channel.value?.let { start(it, past = program) }
    }

    /** From a program in the archive to what is on now. */
    fun backToLive() {
        channel.value?.let { start(it) }
    }

    /** For the list of what is on [channel]. */
    fun programs(channel: Item): Flow<Programs> = programsOf(channel, guideDao, gaps, clock)

    /** The one after [program] on this channel, unless that is still to come. */
    private suspend fun after(channel: Item, program: Programme): Programme? = clock().let { now ->
        guideDao.programsOn(channel, program.stop, now + 1).first().firstOrNull { it.start > program.start && it.start <= now }
    }

    private fun after(episode: Episode): Flow<Episode?> =
        catalog.episodes(episode.playlistId, episode.seriesKey).map { episodeAfter(it, episode.key) }

    /** Plays the episode after this one now. */
    fun playNext() = playNextOr {}

    /** Plays the episode before this one. */
    fun playPrevious() {
        val previous = previousEpisode.value ?: return
        channel.value?.let { watch(it, previous) }
    }

    private fun playNextOr(ifNone: () -> Unit) {
        val now = episode.value ?: return ifNone()
        viewModelScope.launch {
            val next = after(now).first()
            // It may have been closed or changed in the meantime.
            if (episode.value != now) return@launch
            if (next == null) ifNone() else channel.value?.let { watch(it, next) }
        }
    }

    /** What was watched is over. A movie leads back to its page, and an episode to the next one after a while. */
    private suspend fun ended() {
        val over = past.value
        if (over != null) {
            // Still on, so it has caught up with the channel. One that broke off before that has failed instead.
            if (clock() < over.stop) return backToLive()
            try {
                mutablePastEnd.value = PastEnd(channel.value?.let { after(it, over) })
                awaitCancellation()
            } finally {
                mutablePastEnd.value = null
            }
        }
        val next = episode.value?.let { after(it).first() }
        if (next == null) {
            // The small window would show the page, on which nothing can be read there.
            snapshotFlow { screen.isPictureInPicture }.first { !it }
            return close()
        }
        try {
            for (seconds in NEXT_AFTER_S downTo 1) {
                mutableNextUp.value = NextUp(next, seconds)
                delay(1.seconds)
            }
        } finally {
            mutableNextUp.value = null
        }
        channel.value?.let { start(it, next) }
    }

    /** The same channel can come from the list again as another object. */
    private fun isCurrent(channel: Item) = this.channel.value.let { it?.playlistId == channel.playlistId && it.key == channel.key }

    private suspend fun next(channel: Item, origin: Origin, step: Int): Placed? {
        if (origin.found != null) {
            return library.neighborIn(origin.found, channel.playlistId, LIVE, channel.key, step)?.let { Placed(it, 0) }
        }
        val order = origin.recent
        if (order == null || channel.key !in order) {
            return library.neighbor(channel.playlistId, LIVE, origin.shelf, channel.key, step, place)
        }
        return library.recentNeighbor(order, channel.playlistId, LIVE, channel.key, step)?.let { Placed(it, 0) }
    }

    /** Plays the next channel of the same list, or with -1 the one before. */
    fun zap(step: Int) {
        viewModelScope.launch {
            zapping.withLock {
                val now = channel.value ?: return@withLock
                val from = origin.value
                val next = next(now, from, step) ?: return@withLock
                // It may have been closed or changed in the list in the meantime.
                if (!isCurrent(now) || origin.value != from || next.item.key == now.key) return@withLock
                place = next.place
                start(next.item)
            }
        }
    }

    private fun start(channel: Item, episode: Episode? = null, fromStart: Boolean = false, past: Programme? = null) {
        savePlace()
        opening?.cancel()
        mutableChannel.value = channel
        mutableEpisode.value = episode
        mutablePast.value = past
        mutableNextUp.value = null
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
            val item = playable(channel, episode, urls)
            if (past != null) {
                // One that failed goes on from its place.
                controller.play(item.copy(past = Past(past.start, past.stop, past.title, archiveOf(channel, urls))))
            } else {
                controller.play(item, if (item.isLive || fromStart) 0 else tracker.resumeAt(item))
            }
        }
    }

    private suspend fun archiveOf(channel: Item, urls: StreamUrls): CatchUpLinks {
        val stored = catalog.playlist(channel.playlistId)?.serverZone
        // A list of links says nothing about its server. Other players take the time of the phone then, but
        // that of an Xtream server has nothing to do with it.
        val listed = channel.archiveUrl ?: return xtreamCatchUp(urls, channel.key, catchUpZone(stored, ZoneOffset.UTC))
        val usual = if (isXtreamArchive(listed)) ZoneOffset.UTC else ZoneId.systemDefault()
        return CatchUpLinks(listed, urls, catchUpZone(stored, usual))
    }

    private fun playable(channel: Item, episode: Episode?, urls: StreamUrls) = Playable(
        channel.playlistId, channel.type, channel.key, episode?.key.orEmpty(),
        title = channel.name,
        url = when {
            episode != null -> episode.url?.let(urls::reveal) ?: urls.xtreamEpisode(episode.key, episode.ext ?: USUAL_EXT)
            channel.url != null -> urls.reveal(channel.url)
            channel.type == LIVE -> urls.xtream(LIVE, channel.key, urls.liveExt)
            else -> urls.xtream(channel.type, channel.key, channel.ext ?: USUAL_EXT)
        },
    )

    /** Also for the button in the small window, which tries again what has failed, and goes on after an episode. */
    fun togglePlaying() = when (controller.state.value) {
        PlayState.Paused -> controller.resume()
        PlayState.Ended -> if (past.value == null) playNextOr(controller::resume) else playNextPast()
        is PlayState.Failed -> controller.retry()
        else -> controller.pause()
    }

    /** After a program from the archive the next one, or the channel if it has not begun yet. */
    fun playNextPast() = pastEnd.value?.next?.let(::watchPast) ?: backToLive()

    fun setFavorite(on: Boolean) {
        val channel = channel.value ?: return
        viewModelScope.launch {
            try {
                library.setFavorite(channel.playlistId, channel.type, channel.key, on)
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
        savePlace()
        opening?.cancel()
        controller.stop()
        mutableChannel.value = null
        mutableEpisode.value = null
        mutablePast.value = null
        mutableLoginLost.value = false
        screen.reset()
    }

    /** Every ten seconds. Whenever a movie or episode stops, which leaving the app does too, that is done besides. */
    private suspend fun savePlaces() {
        controller.progress.collect {
            // It starts over with every opening.
            if (it.playedMs < savedAt) savedAt = 0
            if (it.playedMs - savedAt >= SAVE_EVERY_MS) savePlace()
        }
    }

    /** [Progress.playedMs] when the place was last written down. */
    private var savedAt = 0L

    private fun savePlace() {
        val item = controller.current.value?.takeIf { it.type != LIVE } ?: return
        val progress = controller.progress.value
        val isOver = controller.state.value == PlayState.Ended
        // Without this, only opening it would already make it the last one that was watched.
        if (progress.playedMs == 0L && !isOver) return
        savedAt = progress.playedMs
        tracker.record(item, progress.positionMs, progress.durationMs, progress.canSeek, isOver)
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

    override fun onCleared() {
        savePlace()
        controller.stop()
        gaps.watching(false)
    }
}
