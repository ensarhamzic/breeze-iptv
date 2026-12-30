package io.github.ensarhamzic.breeze.ui.live

import androidx.lifecycle.viewModelScope
import io.github.ensarhamzic.breeze.data.SettingsStore
import io.github.ensarhamzic.breeze.data.db.GuideDao
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.data.db.LibraryDao
import io.github.ensarhamzic.breeze.data.db.NowNext
import io.github.ensarhamzic.breeze.data.db.nowNextOn
import io.github.ensarhamzic.breeze.data.guide.GuideGaps
import io.github.ensarhamzic.breeze.data.playlist.PlaylistRepository
import io.github.ensarhamzic.breeze.data.refresh.RefreshService
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

private const val MINUTE = 60_000L

/** How long the visible rows have to stay the same before their programs are looked up. */
private val guideWait = 150.milliseconds

/** The same for asking the server about those that have none. */
private val gapsWait = 500.milliseconds

/** What is on, as of [at], by the key of the channel. */
data class Guide(val at: Long, val programmes: Map<String, NowNext>)

/** The time now, and again whenever a minute begins. */
internal fun minutes(clock: () -> Long): Flow<Long> = flow {
    while (true) {
        val now = clock()
        emit(now)
        delay(MINUTE - now % MINUTE)
    }
}

/** The channels, and what is on. */
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class LiveViewModel(
    playlists: PlaylistRepository,
    library: LibraryDao,
    private val guideDao: GuideDao,
    settings: SettingsStore,
    refresh: RefreshService,
    private val gaps: GuideGaps,
    load: (playlistId: Long, acceptSmaller: Boolean) -> Unit,
    clock: () -> Long = System::currentTimeMillis,
) : ShelfViewModel(ItemType.LIVE, playlists, library, settings, refresh, load, clock) {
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

    /** The channels that are on the screen now, from top to bottom. */
    fun showing(channels: List<Item>) {
        visible.value = channels
    }
}
