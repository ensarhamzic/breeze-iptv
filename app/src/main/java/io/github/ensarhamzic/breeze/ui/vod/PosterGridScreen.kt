package io.github.ensarhamzic.breeze.ui.vod

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import io.github.ensarhamzic.breeze.R
import io.github.ensarhamzic.breeze.data.Started
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.data.db.Shelf
import io.github.ensarhamzic.breeze.ui.joined
import io.github.ensarhamzic.breeze.ui.lengthText
import io.github.ensarhamzic.breeze.ui.live.ItemPlaces
import io.github.ensarhamzic.breeze.ui.live.RemoveButton
import io.github.ensarhamzic.breeze.ui.live.ReorderFavorites
import io.github.ensarhamzic.breeze.ui.live.ShelfContent
import io.github.ensarhamzic.breeze.ui.live.ShelfScreen
import io.github.ensarhamzic.breeze.ui.live.ShelfState
import io.github.ensarhamzic.breeze.ui.live.keepPlace
import io.github.ensarhamzic.breeze.ui.shell.Logo
import io.github.ensarhamzic.breeze.ui.shell.Pictures
import io.github.ensarhamzic.breeze.ui.shell.Progress
import io.github.ensarhamzic.breeze.ui.shell.lineHeight
import io.github.ensarhamzic.breeze.ui.shell.progressHeight
import io.github.ensarhamzic.breeze.ui.shell.rowShape

private val besideGap = 10.dp
private val belowGap = 14.dp
private val sideSpace = 16.dp

/** The movies or series of the active playlist. [onOpen] gets the one that was tapped. */
@Composable
fun PosterGridScreen(model: VodViewModel, pictures: Pictures, settings: @Composable () -> Unit = {}, onOpen: (Item) -> Unit) =
    ShelfScreen(model, settings = settings) { state, moving, onChoose ->
        val grid = rememberLazyGridState()
        if (moving == null) {
            ShelfContent(state, model) { Posters(state, grid, model, pictures, onOpen, onChoose) }
        } else {
            ReorderFavorites(moving, rememberLazyListState(), model, pictures)
        }
    }

/** The items of a grid that begins with [above] other rows. */
private class GridPlaces(private val grid: LazyGridState, var above: Int) : ItemPlaces {
    override val first get() = grid.firstVisibleItemIndex - above
    override val offset get() = grid.firstVisibleItemScrollOffset
    override val visible get() = grid.layoutInfo.visibleItemsInfo.size

    override fun scrollTo(place: Int, offset: Int) = grid.requestScrollToItem(place + above, offset)
}

@Composable
private fun Posters(
    state: ShelfState,
    grid: LazyGridState,
    model: VodViewModel,
    pictures: Pictures,
    onOpen: (Item) -> Unit,
    onChoose: (Item) -> Unit,
) {
    val found = state.list.items.collectAsLazyPagingItems()
    // Waited for, or the posters would move down a moment later.
    val all = model.started.collectAsStateWithLifecycle().value ?: return
    val started = if (state.shelf == Shelf.All) all else emptyList()
    // Drawn without items, the grid would forget the place it is returning to.
    if (found.itemCount == 0) return
    val above = if (started.isEmpty()) 0 else 1
    val places = remember(grid) { GridPlaces(grid, above) }
    SideEffect {
        // Seen when it comes, unless the person is somewhere further down.
        if (above > places.above && grid.firstVisibleItemIndex == 0 && grid.firstVisibleItemScrollOffset == 0) {
            grid.requestScrollToItem(0)
        }
        places.above = above
    }
    if (!keepPlace(places, found, fromTop = state.shelf == Shelf.Recent) { model.placeOf(state.list, it) }) return
    val favorites by model.favorites.collectAsStateWithLifecycle()
    val urls by model.urls.collectAsStateWithLifecycle()

    BoxWithConstraints {
        val room = maxWidth - sideSpace * 2
        // More posters in a row than on a phone, but larger ones too.
        val narrowest = if (maxWidth >= 720.dp) 140.dp else 104.dp
        val columns = ((room + besideGap) / (narrowest + besideGap)).toInt().coerceAtLeast(1)
        val width = (room - besideGap * (columns - 1)) / columns
        val size = DpSize(width, width * 3 / 2)
        val textHeight = lineHeight(MaterialTheme.typography.bodySmall) * 2
        LazyVerticalGrid(
            GridCells.Fixed(columns),
            Modifier.fillMaxSize(),
            grid,
            PaddingValues(start = sideSpace, end = sideSpace, bottom = belowGap),
            verticalArrangement = Arrangement.spacedBy(belowGap),
            horizontalArrangement = Arrangement.spacedBy(besideGap),
        ) {
            if (started.isNotEmpty()) {
                item("continue watching", { GridItemSpan(maxLineSpan) }, "started") {
                    ContinueRow(started, { it?.let { urls?.reveal(it) } }, pictures, onOpen, model::removeFromContinue)
                }
            }
            items(
                found.itemCount, found.itemKey { it.key }, contentType = { if (found.peek(it) == null) "placeholder" else "poster" },
            ) { index ->
                val item = found[index]
                if (item == null) {
                    Column {
                        Box(Modifier.size(size).background(MaterialTheme.colorScheme.surface, pictureShape))
                        Box(Modifier.padding(top = 6.dp).height(textHeight))
                    }
                    return@items
                }
                val isFavorite = item.key in favorites
                val favorite = stringResource(R.string.favorite)
                val change = stringResource(if (isFavorite) R.string.remove_from_favorites else R.string.add_to_favorites)
                Box {
                    Column(
                        Modifier
                            .clip(pictureShape)
                            .semantics {
                                if (isFavorite) stateDescription = favorite
                                customActions = listOf(
                                    CustomAccessibilityAction(change) { model.setFavorite(item, !isFavorite); true },
                                )
                            }
                            // With a vibration on the long press.
                            .combinedClickable(
                                onClickLabel = stringResource(R.string.open_page),
                                onLongClickLabel = stringResource(R.string.channel_options),
                                onLongClick = { onChoose(item) },
                                onClick = { onOpen(item) },
                            ),
                    ) {
                        Poster(
                            item.name, remember(item.logo, urls) { item.logo?.let { urls?.reveal(it) } }, pictures, size, Modifier.size(size),
                        )
                        Text(
                            item.name,
                            Modifier.padding(top = 6.dp).height(textHeight),
                            fontWeight = FontWeight.Medium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    if (state.shelf == Shelf.Recent) OnPicture(Modifier.align(Alignment.TopEnd)) { RemoveButton { model.removeRecent(item) } }
                }
            }
        }
    }
}

/** Keeps a button readable on any picture. */
@Composable
private fun OnPicture(modifier: Modifier, button: @Composable () -> Unit) = Box(modifier.size(48.dp), Alignment.Center) {
    Box(Modifier.size(32.dp).background(MaterialTheme.colorScheme.background.copy(alpha = 0.85f), CircleShape))
    button()
}

/** What was started and not finished. It scrolls to the side. */
@Composable
private fun ContinueRow(
    started: List<Started>,
    address: (stored: String?) -> String?,
    pictures: Pictures,
    onOpen: (Item) -> Unit,
    onRemove: (Item) -> Unit,
) = Column(Modifier.padding(bottom = 4.dp), Arrangement.spacedBy(8.dp)) {
    Text(
        stringResource(R.string.continue_watching),
        Modifier.semantics { heading() },
        fontWeight = FontWeight.Bold,
        style = MaterialTheme.typography.bodyMedium,
    )
    val list = rememberLazyListState()
    val newest = started.first().item.key
    var seen by rememberSaveable { mutableStateOf(newest) }
    LaunchedEffect(newest) {
        // It comes in front of what is seen.
        if (seen != newest) list.scrollToItem(0)
        seen = newest
    }
    LazyRow(state = list, horizontalArrangement = Arrangement.spacedBy(besideGap)) {
        items(started, { it.item.key }) { one ->
            // The edge of the next one shows that there are more.
            val part = if (started.size == 1) 1f else 0.86f
            StartedCard(
                one, address(one.item.logo), pictures, Modifier.fillParentMaxWidth(part).widthIn(max = 340.dp), { onOpen(one.item) },
            ) { onRemove(one.item) }
        }
    }
}

@Composable
private fun StartedCard(started: Started, logo: String?, pictures: Pictures, modifier: Modifier, onOpen: () -> Unit, onRemove: () -> Unit) = Row(
    modifier
        .clip(rowShape)
        .background(MaterialTheme.colorScheme.surface)
        .combinedClickable(onClickLabel = stringResource(R.string.open_page), onClick = onOpen)
        .padding(start = 10.dp, top = 10.dp, end = 2.dp, bottom = 10.dp),
    Arrangement.spacedBy(12.dp),
    Alignment.CenterVertically,
) {
    Logo(started.item.name, logo, pictures)
    Column(Modifier.weight(1f)) {
        Text(
            started.item.name,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            joined(
                listOf(
                    started.episode?.let { stringResource(R.string.episode_mark, it.season, it.number) },
                    started.leftMs?.let { stringResource(R.string.time_left, lengthText(it)) },
                ),
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodySmall,
        )
        // Its room stays, so that all of them are equally high.
        if (started.progress != null) Progress(started.progress) else Spacer(Modifier.height(progressHeight))
    }
    RemoveButton(R.string.remove_from_continue, onRemove)
}
