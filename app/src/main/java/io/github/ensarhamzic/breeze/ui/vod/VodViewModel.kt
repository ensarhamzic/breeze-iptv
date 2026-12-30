package io.github.ensarhamzic.breeze.ui.vod

import androidx.lifecycle.viewModelScope
import io.github.ensarhamzic.breeze.data.SettingsStore
import io.github.ensarhamzic.breeze.data.Started
import io.github.ensarhamzic.breeze.data.WatchTracker
import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.data.db.LibraryDao
import io.github.ensarhamzic.breeze.data.playlist.PlaylistRepository
import io.github.ensarhamzic.breeze.data.refresh.RefreshService
import io.github.ensarhamzic.breeze.ui.live.ShelfViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn

/** The movies or the series, and which of them can be continued. */
@OptIn(ExperimentalCoroutinesApi::class)
class VodViewModel(
    type: ItemType,
    playlists: PlaylistRepository,
    library: LibraryDao,
    settings: SettingsStore,
    refresh: RefreshService,
    tracker: WatchTracker,
    load: (playlistId: Long, acceptSmaller: Boolean) -> Unit,
    clock: () -> Long = System::currentTimeMillis,
) : ShelfViewModel(type, playlists, library, settings, refresh, load, clock) {
    /** What was started and not finished, the newest first. Stays while the tab is not on the screen. */
    val started: StateFlow<List<Started>> = playlistId
        .flatMapLatest { if (it == null) flowOf(emptyList()) else tracker.continueWatching(it, type) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), emptyList())
}
