package io.github.ensarhamzic.breeze.ui.live

import androidx.lifecycle.viewModelScope
import io.github.ensarhamzic.breeze.data.SettingsStore
import io.github.ensarhamzic.breeze.data.db.GuideDao
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.data.db.LibraryDao
import io.github.ensarhamzic.breeze.data.guide.GuideGaps
import io.github.ensarhamzic.breeze.data.playlist.PlaylistRepository
import io.github.ensarhamzic.breeze.data.refresh.RefreshService
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

/** How long the visible rows have to stay the same before their programs are looked up. */
private val guideWait = 150.milliseconds

/** The channels, and what is on. */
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
    private val visible = VisibleGuide(playlistId, guideDao, gaps, guideWait, clock)

    /** Runs only while somebody looks. */
    val guide: StateFlow<Guide> = visible.guide.stateIn(viewModelScope, SharingStarted.WhileSubscribed(), Guide(0, emptyMap()))

    /** The channels that are on the screen now, from top to bottom. */
    fun showing(channels: List<Item>) = visible.showing(channels)

    /** For the list of what is on [channel]. */
    fun programs(channel: Item): Flow<Programs> = programsOf(channel, guideDao, gaps, clock)
}
