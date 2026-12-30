package io.github.ensarhamzic.breeze.ui.live

import androidx.activity.compose.BackHandler
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalResources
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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.ensarhamzic.breeze.R
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.data.db.Shelf
import io.github.ensarhamzic.breeze.ui.playlist.expiryWarning
import io.github.ensarhamzic.breeze.ui.shell.ChannelRow
import io.github.ensarhamzic.breeze.ui.shell.Pictures
import io.github.ensarhamzic.breeze.ui.shell.rowShape
import io.github.ensarhamzic.breeze.ui.text

/** What a tab says that depends on what it lists. */
internal class ShelfTexts(
    @param:StringRes val all: Int,
    @param:PluralsRes val count: Int,
    @param:StringRes val noFavorites: Int,
    @param:StringRes val none: Int,
)

private val channelTexts = ShelfTexts(R.string.all_channels, R.plurals.channels, R.string.no_favorites, R.string.no_channels)
private val movieTexts = ShelfTexts(R.string.all_movies, R.plurals.movies, R.string.no_favorite_movies, R.string.no_movies)
private val seriesTexts = ShelfTexts(R.string.all_series, R.plurals.series, R.string.no_favorite_series, R.string.no_series)

internal val ItemType.texts: ShelfTexts
    get() = when (this) {
        ItemType.LIVE -> channelTexts
        ItemType.MOVIE -> movieTexts
        ItemType.SERIES -> seriesTexts
    }

/**
 * A tab with the channels, movies or series of the active playlist: the title that opens the categories,
 * what there is to say about the list, and [content]. That gets the favorites while they are being put in
 * another order, and what to call when an item was held.
 * [onPrograms] shows what is on a channel, and is null for what has no programs. [settings] is the button that
 * leads to the playlists.
 */
@Composable
internal fun ShelfScreen(
    model: ShelfViewModel,
    hasTitle: Boolean = true,
    isCovered: Boolean = false,
    settings: @Composable () -> Unit = {},
    onPrograms: ((Item, Shelf) -> Unit)? = null,
    content: @Composable (state: ShelfState, moving: List<Item>?, onChoose: (Item) -> Unit) -> Unit,
) {
    val state = model.state.collectAsStateWithLifecycle().value ?: return
    val reordering by model.reordering.collectAsStateWithLifecycle()
    val undo by model.undo.collectAsStateWithLifecycle()
    var panelOpen by rememberSaveable { mutableStateOf(false) }
    var chosen by remember { mutableStateOf<Item?>(null) }
    val snackbars = remember { SnackbarHostState() }
    val snackbar = @Composable {
        SnackbarHost(snackbars) {
            // The default for the action is orange.
            Snackbar(it, shape = RoundedCornerShape(14.dp), actionColor = MaterialTheme.colorScheme.inverseOnSurface)
        }
    }
    OfferUndo(undo, snackbars, model)
    SayNotSaved(snackbars, model)
    BackHandler(enabled = reordering != null, model::finishReordering)

    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
        Column {
            if (hasTitle) Header(state, reordering != null, model, settings) { panelOpen = true }
            // Without items the reason is in the middle. A question is asked here all the same.
            val notice = state.notice.takeIf { state.hasItems || it is Notice.Smaller }
            NoticeBar(notice, model.clock, model::refresh, model::useNewList, model::keepCurrentList)
            // Another shelf is another list, with its own place in it.
            key(state.list.playlistId, state.list.shelf) { content(state, reordering) { chosen = it } }
        }
        if (!panelOpen) Box(Modifier.align(Alignment.BottomCenter)) { snackbar() }
    }

    // These are windows of their own, which would be over the picture.
    if (isCovered) return
    if (panelOpen) {
        CategorySheet(state.type, state.shelves, state.shelf, model::open, model::hide, model::show, { panelOpen = false }, snackbar)
    }
    chosen?.let { item ->
        val favorites by model.favorites.collectAsStateWithLifecycle()
        ItemSheet(item, item.key in favorites, { model.setFavorite(item, it) }, onPrograms?.let { { it(item, state.shelf) } }) { chosen = null }
    }
}

/** The favorites of [model] while they are put in another order. */
@Composable
internal fun ReorderFavorites(moving: List<Item>, list: LazyListState, model: ShelfViewModel, pictures: Pictures) {
    val urls by model.urls.collectAsStateWithLifecycle()
    ReorderList(moving, list, model::move, model::saveOrder) { item, handle ->
        ChannelRow(
            item.name,
            remember(item.logo, urls) { item.logo?.let { urls?.reveal(it) } },
            pictures,
            hasArchive = item.archiveDays != null,
            trailing = handle,
        )
    }
}

@Composable
private fun OfferUndo(undo: Undo?, snackbars: SnackbarHostState, model: ShelfViewModel) {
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
        if (result == SnackbarResult.ActionPerformed) model.undo(undo) else model.undoExpired(undo)
    }
}

@Composable
private fun SayNotSaved(snackbars: SnackbarHostState, model: ShelfViewModel) {
    val notSaved = model.notSaved.collectAsStateWithLifecycle().value
    val message = stringResource(R.string.not_saved)
    LaunchedEffect(notSaved) {
        if (notSaved == null) return@LaunchedEffect
        // It must not wait until an offer to undo something else is over.
        snackbars.currentSnackbarData?.dismiss()
        snackbars.showSnackbar(message)
        model.notSavedShown(notSaved)
    }
}

@Composable
private fun shelfName(state: ShelfState): String = when (val shelf = state.shelf) {
    Shelf.All -> stringResource(state.type.texts.all)
    Shelf.Favorites -> stringResource(R.string.favorites)
    Shelf.Recent -> stringResource(R.string.recently_watched)
    is Shelf.Of -> state.shelves.category(shelf.categoryKey)?.name.orEmpty()
}

/** The title opens the categories. While favorites are being moved it only says what they are. */
@Composable
private fun Header(state: ShelfState, reordering: Boolean, model: ShelfViewModel, settings: @Composable () -> Unit, onOpen: () -> Unit) {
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
                        customActions = listOf(CustomAccessibilityAction(refresh) { model.refresh(); true })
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
                    if (state.hasItems) {
                        Text(
                            pluralStringResource(state.type.texts.count, state.count, state.count),
                            color = colors.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    val warning = if (state.type == ItemType.LIVE) expiryWarning(state.playlist.expiresAt, model.clock()) else null
                    if (warning != null) Text(warning, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
            }
            if (reordering) {
                HeaderButton(stringResource(R.string.done), model::finishReordering)
            } else if (state.shelf == Shelf.Favorites && state.count > 1) {
                HeaderButton(stringResource(R.string.reorder), model::startReordering)
            }
            if (!reordering) settings()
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

/** [items], or what there is to say instead. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ShelfContent(state: ShelfState, model: ShelfViewModel, items: @Composable () -> Unit) = PullToRefreshBox(
    // The bar under the title says that a refresh is going on, for as long as it does. This circle
    // would cover the first items all that time.
    isRefreshing = false,
    onRefresh = model::refresh,
    modifier = Modifier.fillMaxSize(),
) {
    when {
        !state.hasItems -> NoList(state, model)
        state.count > 0 -> items()
        else -> Message(
            stringResource(
                when (state.shelf) {
                    Shelf.Favorites -> state.type.texts.noFavorites
                    Shelf.Recent -> R.string.no_recent
                    // A category without items does not exist.
                    else -> R.string.all_hidden
                },
            ),
        )
    }
}

/** For a playlist without any items of this type: it is loading, that failed, or there are none. */
@Composable
private fun NoList(state: ShelfState, model: ShelfViewModel) {
    // Read here and not with the rest, because it changes several times in a second.
    val loaded by model.loaded.collectAsStateWithLifecycle()
    val error = (state.notice as? Notice.Failed)?.error
    val message = when {
        state.isLoading -> null
        error != null -> stringResource(error.text)
        state.playlist.updatedAt == null -> stringResource(R.string.nothing_loaded)
        else -> stringResource(state.type.texts.none)
    }
    Message(message) {
        when {
            // Outside of what is announced, because it changes all the time.
            state.isLoading -> Text(
                pluralStringResource(R.plurals.items_loaded, loaded, loaded),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
            error != null -> QuietButton(stringResource(R.string.retry), model::refresh)
            else -> QuietButton(stringResource(R.string.refresh), model::refresh)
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
internal fun RemoveButton(@StringRes description: Int = R.string.remove_recent, onClick: () -> Unit) = IconButton(onClick, Modifier.size(48.dp)) {
    Icon(
        painterResource(R.drawable.ic_remove),
        stringResource(description),
        Modifier.size(20.dp),
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** What can be done with an item, after a long press on it. */
@Composable
private fun ItemSheet(
    item: Item, isFavorite: Boolean, onFavorite: (Boolean) -> Unit, onPrograms: (() -> Unit)?, onClosed: () -> Unit,
) =
    Sheet(onClosed) { close ->
        // As it was when this opened, so that the text does not change while it closes.
        val wasFavorite = remember { isFavorite }
        Column(Modifier.padding(start = 18.dp, end = 18.dp, bottom = 16.dp)) {
            Text(
                item.name,
                Modifier.semantics { heading() },
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            )
            Spacer(Modifier.height(8.dp))
            SheetAction(if (wasFavorite) R.string.remove_from_favorites else R.string.add_to_favorites) {
                close { onFavorite(!wasFavorite) }
            }
            if (onPrograms != null) SheetAction(R.string.programs) { close(onPrograms) }
        }
    }

@Composable
private fun SheetAction(@StringRes text: Int, onClick: () -> Unit) = Box(
    Modifier
        .fillMaxWidth()
        .clip(rowShape)
        .combinedClickable(role = Role.Button, onClick = onClick)
        .heightIn(min = 48.dp)
        .padding(vertical = 12.dp),
    Alignment.CenterStart,
) {
    Text(stringResource(text), fontWeight = FontWeight.Medium, style = MaterialTheme.typography.bodyMedium)
}
