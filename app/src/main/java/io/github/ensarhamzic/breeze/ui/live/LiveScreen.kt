package io.github.ensarhamzic.breeze.ui.live

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.ItemSnapshotList
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import io.github.ensarhamzic.breeze.R
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.data.db.Programme
import io.github.ensarhamzic.breeze.data.db.Shelf
import io.github.ensarhamzic.breeze.ui.shell.ChannelRow
import io.github.ensarhamzic.breeze.ui.shell.ChannelRowPlaceholder
import io.github.ensarhamzic.breeze.ui.shell.Pictures
import io.github.ensarhamzic.breeze.ui.shell.RowPress
import io.github.ensarhamzic.breeze.ui.shell.TwoPane
import io.github.ensarhamzic.breeze.ui.shell.LocalIsWide
import kotlinx.coroutines.flow.combine

/**
 * The channels of the active playlist. [onPlay] gets the one that was tapped, and the list it is in, and
 * [onPlayPast] also a program from its archive.
 * [playing] is marked, and [isCovered] says that its picture is over all of this.
 */
@Composable
fun LiveScreen(
    live: LiveViewModel,
    pictures: Pictures,
    onPlay: (Item, Shelf) -> Unit,
    playing: Item? = null,
    hasTitle: Boolean = true,
    isCovered: Boolean = false,
    onPlayPast: (Item, Shelf, Programme) -> Unit = { _, _, _ -> },
    past: Programme? = null,
    settings: @Composable () -> Unit = {},
) {
    var programsOf by remember { mutableStateOf<Pair<Item, Shelf>?>(null) }
    val seen = rememberSaveable { mutableStateOf<String?>(null) }
    // Opened again, it is a change like any other.
    if (playing == null) SideEffect { seen.value = null }
    // Next to a picture the list is a column already.
    TwoPane(second = if (LocalIsWide.current && playing == null) ({ ChooseChannel() }) else null) {
        ShelfScreen(live, hasTitle, isCovered, settings, onPrograms = { item, shelf -> programsOf = item to shelf }) { state, moving, onChoose ->
            val list = rememberLazyListState()
            if (moving == null) {
                ShelfContent(state, live) { Channels(state, list, live, pictures, playing, seen, { onPlay(it, state.shelf) }, onChoose) }
            } else {
                ReorderFavorites(moving, list, live, pictures)
            }
        }
    }
    // A window of its own, as in ShelfScreen.
    programsOf?.takeIf { !isCovered }?.let { (channel, shelf) ->
        val isPlaying = channel.key == playing?.key && channel.playlistId == playing.playlistId
        ProgramSheet(
            channel, live::programs, { onPlayPast(channel, shelf, it) }, { programsOf = null }, playing = past.takeIf { isPlaying },
        )
    }
}

@Composable
private fun Channels(
    state: ShelfState,
    list: LazyListState,
    live: LiveViewModel,
    pictures: Pictures,
    playing: Item?,
    seen: MutableState<String?>,
    onPlay: (Item) -> Unit,
    onChoose: (Item) -> Unit,
) {
    val channels = state.list.items.collectAsLazyPagingItems()
    // Drawn without rows, the list would forget the place it is returning to.
    if (channels.itemCount == 0) return
    val inPlace = keepPlace(remember(list) { ListPlaces(list) }, channels, fromTop = state.shelf == Shelf.Recent) { live.placeOf(state.list, it) }
    if (!inPlace) return
    LaunchedEffect(list, channels) {
        val rows = snapshotFlow {
            val visible = list.layoutInfo.visibleItemsInfo
            if (visible.isEmpty()) IntRange.EMPTY else visible.first().index..visible.last().index
        }
        // Wrapped, because comparing two long lists takes a while.
        val loaded = snapshotFlow { Loaded(channels.itemSnapshotList) }
        // Only when other rows are visible, not for every step of a scroll.
        combine(rows, loaded) { visible, now -> visible.mapNotNull { now.items.getOrNull(it) } }
            .collect(live::showing)
    }
    KeepInSight(playing, seen, list) { channels.placeOf(it) ?: live.placeOn(state.list, it) }
    val favorites by live.favorites.collectAsStateWithLifecycle()
    val urls by live.urls.collectAsStateWithLifecycle()
    val guide by live.guide.collectAsStateWithLifecycle()

    LazyColumn(Modifier.fillMaxSize(), list, PaddingValues(start = 10.dp, end = 10.dp, bottom = 8.dp)) {
        items(channels.itemCount, channels.itemKey { it.key }, { if (channels.peek(it) == null) "placeholder" else "channel" }) { index ->
            val channel = channels[index]
            if (channel == null) {
                ChannelRowPlaceholder()
                return@items
            }
            val isFavorite = channel.key in favorites
            val isPlaying = channel.key == playing?.key && channel.playlistId == playing.playlistId
            val favorite = stringResource(R.string.favorite)
            val change = stringResource(if (isFavorite) R.string.remove_from_favorites else R.string.add_to_favorites)
            val press = remember { RowPress() }
            ChannelRow(
                name = channel.name,
                logo = remember(channel.logo, urls) { channel.logo?.let { urls?.reveal(it) } },
                pictures = pictures,
                modifier = press.modifier
                    .semantics {
                        if (isFavorite) stateDescription = favorite
                        if (isPlaying) selected = true
                        customActions = listOf(
                            CustomAccessibilityAction(change) { live.setFavorite(channel, !isFavorite); true },
                        )
                    }
                    // With a vibration on the long press.
                    .combinedClickable(
                        interactionSource = null,
                        indication = press,
                        onClickLabel = stringResource(R.string.play),
                        onLongClickLabel = stringResource(R.string.channel_options),
                        onLongClick = { onChoose(channel) },
                        onClick = { onPlay(channel) },
                    ),
                programme = guide.programmes[channel.key]?.now,
                at = guide.at,
                // The server of an Xtream playlist is asked about every channel, and only M3U ones have an address.
                mayHaveGuide = channel.epgId != null || channel.url == null,
                isPlaying = isPlaying,
                hasArchive = channel.archiveDays != null,
                trailing = if (state.shelf == Shelf.Recent) ({ RemoveButton { live.removeRecent(channel) } }) else null,
            )
        }
    }
}

@Composable
private fun ChooseChannel() = Box(Modifier.fillMaxSize().safeDrawingPadding().padding(32.dp), Alignment.Center) {
    Text(
        stringResource(R.string.choose_channel),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        style = MaterialTheme.typography.bodyMedium,
    )
}

private class Loaded(val items: ItemSnapshotList<Item>)
