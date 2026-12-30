package io.github.ensarhamzic.breeze.ui.live

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.ItemSnapshotList
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import io.github.ensarhamzic.breeze.R
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.data.db.Shelf
import io.github.ensarhamzic.breeze.ui.shell.ChannelRow
import io.github.ensarhamzic.breeze.ui.shell.ChannelRowPlaceholder
import io.github.ensarhamzic.breeze.ui.shell.Pictures
import io.github.ensarhamzic.breeze.ui.shell.RowPress
import io.github.ensarhamzic.breeze.ui.shell.rowShape
import io.github.ensarhamzic.breeze.ui.text
import kotlinx.coroutines.flow.combine

/** From this window width on the list is a column on the left. */
private val columnFrom = 840.dp
private val columnWidth = 400.dp

/**
 * The channels of the active playlist. [onPlay] gets the one that was tapped, and the list it is in.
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
) {
    val seen = rememberSaveable { mutableStateOf<String?>(null) }
    // Opened again, it is a change like any other.
    if (playing == null) SideEffect { seen.value = null }
    val state = live.state.collectAsStateWithLifecycle().value ?: return
    val reordering by live.reordering.collectAsStateWithLifecycle()
    val undo by live.undo.collectAsStateWithLifecycle()
    var panelOpen by rememberSaveable { mutableStateOf(false) }
    var chosen by remember { mutableStateOf<Item?>(null) }
    val snackbars = remember { SnackbarHostState() }
    val snackbar = @Composable {
        SnackbarHost(snackbars) {
            // The default for the action is orange.
            Snackbar(it, shape = RoundedCornerShape(14.dp), actionColor = MaterialTheme.colorScheme.inverseOnSurface)
        }
    }
    OfferUndo(undo, snackbars, live)
    SayNotSaved(snackbars, live)
    BackHandler(enabled = reordering != null, live::finishReordering)

    val wide = LocalWindowInfo.current.containerDpSize.width >= columnFrom
    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
        Column(if (wide) Modifier.widthIn(max = columnWidth) else Modifier) {
            if (hasTitle) Header(state, reordering != null, live) { panelOpen = true }
            // Without channels the reason is in the middle. A question is asked here all the same.
            val notice = state.notice.takeIf { state.hasChannels || it is Notice.Smaller }
            NoticeBar(notice, live.clock, live::refresh, live::useNewList, live::keepCurrentList)
            // Another shelf is another list, with its own place in it.
            key(state.list.playlistId, state.list.shelf) {
                val list = rememberLazyListState()
                val moving = reordering
                if (moving == null) {
                    Content(state, list, live, pictures, playing, seen, { onPlay(it, state.shelf) }) { chosen = it }
                } else {
                    val urls by live.urls.collectAsStateWithLifecycle()
                    ReorderList(moving, list, live::move, live::saveOrder) { channel, handle ->
                        ChannelRow(
                            channel.name,
                            remember(channel.logo, urls) { channel.logo?.let { urls?.reveal(it) } },
                            pictures,
                            trailing = handle,
                        )
                    }
                }
            }
        }
        if (!panelOpen) Box(Modifier.align(Alignment.BottomCenter)) { snackbar() }
    }

    // These are windows of their own, which would be over the picture.
    if (isCovered) return
    if (panelOpen) {
        CategorySheet(state.shelves, state.shelf, live::open, live::hide, live::show, { panelOpen = false }, snackbar)
    }
    chosen?.let { channel ->
        val favorites by live.favorites.collectAsStateWithLifecycle()
        ChannelSheet(channel, channel.key in favorites, { live.setFavorite(channel, it) }) { chosen = null }
    }
}

@Composable
private fun OfferUndo(undo: Undo?, snackbars: SnackbarHostState, live: LiveViewModel) {
    val resources = LocalResources.current
    LaunchedEffect(undo) {
        if (undo == null) return@LaunchedEffect
        val message = when (undo) {
            is Undo.Hidden -> R.string.category_hidden
            is Undo.Removed -> R.string.recent_removed
        }
        val result = snackbars.showSnackbar(
            resources.getString(message, undo.name), resources.getString(R.string.undo), duration = SnackbarDuration.Long,
        )
        if (result == SnackbarResult.ActionPerformed) live.undo(undo) else live.undoExpired(undo)
    }
}

@Composable
private fun SayNotSaved(snackbars: SnackbarHostState, live: LiveViewModel) {
    val notSaved = live.notSaved.collectAsStateWithLifecycle().value
    val message = stringResource(R.string.not_saved)
    LaunchedEffect(notSaved) {
        if (notSaved == null) return@LaunchedEffect
        // It must not wait until an offer to undo something else is over.
        snackbars.currentSnackbarData?.dismiss()
        snackbars.showSnackbar(message)
        live.notSavedShown(notSaved)
    }
}

@Composable
private fun shelfName(state: LiveState): String = when (val shelf = state.shelf) {
    Shelf.All -> stringResource(R.string.all_channels)
    Shelf.Favorites -> stringResource(R.string.favorites)
    Shelf.Recent -> stringResource(R.string.recently_watched)
    is Shelf.Of -> state.shelves.category(shelf.categoryKey)?.name.orEmpty()
}

/** The title opens the categories. While favorites are being moved it only says what they are. */
@Composable
private fun Header(state: LiveState, reordering: Boolean, live: LiveViewModel, onOpen: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val refresh = stringResource(R.string.refresh)
    Column {
        Row(
            Modifier.fillMaxWidth().padding(start = 10.dp, top = 8.dp, end = 10.dp, bottom = 2.dp),
            Arrangement.spacedBy(8.dp),
            Alignment.CenterVertically,
        ) {
            val button = if (reordering) {
                Modifier
            } else {
                Modifier
                    .clip(rowShape)
                    .semantics {
                        // Pulling the list down is not possible with a screen reader.
                        customActions = listOf(CustomAccessibilityAction(refresh) { live.refresh(); true })
                    }
                    .combinedClickable(
                        onClickLabel = stringResource(R.string.open_categories), role = Role.Button, onClick = onOpen,
                    )
            }
            Box(Modifier.weight(1f)) {
                Column(button.heightIn(min = 48.dp).padding(horizontal = 8.dp, vertical = 4.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            shelfName(state),
                            Modifier.weight(1f, fill = false).semantics { heading() },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.headlineSmall,
                        )
                        if (!reordering) Icon(painterResource(R.drawable.ic_down), null, Modifier.size(20.dp))
                    }
                    if (state.hasChannels) {
                        Text(
                            pluralStringResource(R.plurals.channels, state.count, state.count),
                            color = colors.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
            if (reordering) {
                HeaderButton(stringResource(R.string.done), live::finishReordering)
            } else if (state.shelf == Shelf.Favorites && state.count > 1) {
                HeaderButton(stringResource(R.string.reorder), live::startReordering)
            }
        }
        // It has its room all the time, so that the list does not move when a refresh begins.
        Box(Modifier.fillMaxWidth().height(9.dp).padding(start = 18.dp, end = 18.dp, bottom = 6.dp)) {
            if (state.isLoading) {
                val updating = stringResource(R.string.updating)
                LinearProgressIndicator(
                    Modifier.fillMaxWidth().height(3.dp).semantics { contentDescription = updating },
                    color = colors.onSurfaceVariant,
                    trackColor = colors.surfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun HeaderButton(text: String, onClick: () -> Unit) = TextButton(
    onClick,
    Modifier.heightIn(min = 48.dp),
    shape = rowShape,
    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
) {
    Text(text, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
}

/** The list, or what there is to say instead. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Content(
    state: LiveState,
    list: LazyListState,
    live: LiveViewModel,
    pictures: Pictures,
    playing: Item?,
    seen: MutableState<String?>,
    onPlay: (Item) -> Unit,
    onChoose: (Item) -> Unit,
) = PullToRefreshBox(
    // The bar under the title says that a refresh is going on, for as long as it does. This circle
    // would cover the first channels all that time.
    isRefreshing = false,
    onRefresh = live::refresh,
    modifier = Modifier.fillMaxSize(),
) {
    when {
        !state.hasChannels -> NoList(state, live)
        state.count > 0 -> Channels(state, list, live, pictures, playing, seen, onPlay, onChoose)
        else -> Message(
            stringResource(
                when (state.shelf) {
                    Shelf.Favorites -> R.string.no_favorites
                    Shelf.Recent -> R.string.no_recent
                    // A category without channels does not exist.
                    else -> R.string.all_hidden
                },
            ),
        )
    }
}

/** For a playlist without any channel: it is loading, that failed, or there are none. */
@Composable
private fun NoList(state: LiveState, live: LiveViewModel) {
    // Read here and not with the rest, because it changes several times in a second.
    val loaded by live.loaded.collectAsStateWithLifecycle()
    val error = (state.notice as? Notice.Failed)?.error
    val message = when {
        state.isLoading -> null
        error != null -> stringResource(error.text)
        state.playlist.updatedAt == null -> stringResource(R.string.nothing_loaded)
        else -> stringResource(R.string.no_channels)
    }
    Message(message) {
        when {
            // Outside of what is announced, because it changes all the time.
            state.isLoading -> Text(
                pluralStringResource(R.plurals.items_loaded, loaded, loaded),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
            error != null -> QuietButton(stringResource(R.string.retry), live::refresh)
            else -> QuietButton(stringResource(R.string.refresh), live::refresh)
        }
    }
}

/** In the middle of the free space. It scrolls, so that it can be pulled down and large text fits. */
@Composable
private fun Message(text: String?, below: @Composable () -> Unit = {}) = BoxWithConstraints {
    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .heightIn(min = maxHeight)
            .padding(horizontal = 32.dp, vertical = 16.dp),
        Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        Alignment.CenterHorizontally,
    ) {
        // Always there, because a screen reader announces a change in it, not its arrival.
        Box(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
            if (text != null) {
                Text(
                    text,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        below()
    }
}

@Composable
private fun Channels(
    state: LiveState,
    list: LazyListState,
    live: LiveViewModel,
    pictures: Pictures,
    playing: Item?,
    seen: MutableState<String?>,
    onPlay: (Item) -> Unit,
    onChoose: (Item) -> Unit,
) {
    val channels = state.list.channels.collectAsLazyPagingItems()
    // Drawn without rows, the list would forget the place it is returning to.
    if (channels.itemCount == 0) return
    val inPlace = keepPlace(list, channels, fromTop = state.shelf == Shelf.Recent) { live.placeOf(state.list, it) }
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
    KeepInSight(playing, seen, list, channels) { live.placeOn(state.list, it) }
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
                trailing = if (state.shelf == Shelf.Recent) ({ RemoveButton { live.removeRecent(channel) } }) else null,
            )
        }
    }
}

private class Loaded(val items: ItemSnapshotList<Item>)

@Composable
private fun RemoveButton(onClick: () -> Unit) = IconButton(onClick, Modifier.size(48.dp)) {
    Icon(
        painterResource(R.drawable.ic_remove),
        stringResource(R.string.remove_recent),
        Modifier.size(20.dp),
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** What can be done with a channel, after a long press on it. */
@Composable
private fun ChannelSheet(channel: Item, isFavorite: Boolean, onFavorite: (Boolean) -> Unit, onClosed: () -> Unit) =
    Sheet(onClosed) { close ->
        // As it was when this opened, so that the text does not change while it closes.
        val wasFavorite = remember { isFavorite }
        Column(Modifier.padding(start = 18.dp, end = 18.dp, bottom = 16.dp)) {
            Text(
                channel.name,
                Modifier.semantics { heading() },
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            )
            Box(
                Modifier
                    .padding(top = 8.dp)
                    .fillMaxWidth()
                    .clip(rowShape)
                    .combinedClickable(role = Role.Button) { close { onFavorite(!wasFavorite) } }
                    .heightIn(min = 48.dp)
                    .padding(vertical = 12.dp),
                Alignment.CenterStart,
            ) {
                Text(
                    stringResource(if (wasFavorite) R.string.remove_from_favorites else R.string.add_to_favorites),
                    fontWeight = FontWeight.Medium,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
