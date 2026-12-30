package io.github.ensarhamzic.breeze.ui.vod

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.ensarhamzic.breeze.R
import io.github.ensarhamzic.breeze.ui.joined
import io.github.ensarhamzic.breeze.ui.lengthText
import io.github.ensarhamzic.breeze.ui.live.QuietButton
import io.github.ensarhamzic.breeze.ui.shell.Pictures
import io.github.ensarhamzic.breeze.ui.shell.lineHeight
import io.github.ensarhamzic.breeze.ui.shell.TwoPane
import io.github.ensarhamzic.breeze.ui.shell.LocalIsWide
import io.github.ensarhamzic.breeze.ui.shell.rowShape

/** Wider than this, lines get too long to read. */
private val widest = 720.dp
private val posterSize = DpSize(110.dp, 165.dp)

/** How much of a description shows above episodes. */
private const val SHORT_PLOT = 3

/**
 * The page of a movie or series: a bar with Back and the star, and below it what [content] adds, which scrolls.
 * [beside] comes under that, or next to it in a wide window, where it scrolls by itself.
 * It leaves when the playlist does not have it any more, but not while [isWatched]: that would stop the player.
 */
@Composable
internal fun DetailPage(
    model: DetailViewModel,
    pictures: Pictures,
    isWatched: Boolean,
    onBack: () -> Unit,
    beside: (LazyListScope.(DetailState) -> Unit)? = null,
    content: @Composable ColumnScope.(DetailState) -> Unit,
) {
    val isDivided = beside != null && LocalIsWide.current
    val list = rememberLazyListState()
    val besideList = rememberLazyListState()
    KeepPlace(isDivided, list, besideList)
    val isGone by model.isGone.collectAsStateWithLifecycle()
    LaunchedEffect(isGone, isWatched) { if (isGone && !isWatched) onBack() }
    val state = model.state.collectAsStateWithLifecycle().value
    val urls by model.urls.collectAsStateWithLifecycle()
    val notSaved by model.notSaved.collectAsStateWithLifecycle()
    val snackbars = remember { SnackbarHostState() }
    val message = stringResource(R.string.not_saved)
    LaunchedEffect(notSaved) {
        if (!notSaved) return@LaunchedEffect
        snackbars.showSnackbar(message)
        model.notSavedShown()
    }

    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
        Column(Modifier.align(Alignment.TopCenter).widthIn(max = if (isDivided) Dp.Unspecified else widest)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp), Arrangement.SpaceBetween) {
                IconButton(onBack, Modifier.size(48.dp)) {
                    Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back), Modifier.size(24.dp))
                }
                if (state != null) {
                    IconButton({ model.setFavorite(!state.isFavorite) }, Modifier.size(48.dp)) {
                        Icon(
                            painterResource(if (state.isFavorite) R.drawable.ic_star_filled else R.drawable.ic_star),
                            stringResource(if (state.isFavorite) R.string.remove_from_favorites else R.string.add_to_favorites),
                            Modifier.size(24.dp),
                        )
                    }
                }
            }
            if (state == null) return@Column
            val logo = remember(state.item.logo, urls) { state.item.logo?.let { urls?.reveal(it) } }
            val space = PaddingValues(start = 18.dp, end = 18.dp, bottom = 18.dp)
            TwoPane(second = if (isDivided) ({ LazyColumn(Modifier.fillMaxSize(), besideList, space) { beside(state) } }) else null) {
                LazyColumn(Modifier.fillMaxSize(), list, space) {
                    // One item, so that the place in what comes after it is always one further here.
                    item("about") {
                        Column {
                            Head(state, logo, pictures)
                            content(state)
                        }
                    }
                    if (!isDivided) beside?.invoke(this, state)
                }
            }
        }
        SnackbarHost(snackbars, Modifier.align(Alignment.BottomCenter)) { Snackbar(it, shape = RoundedCornerShape(14.dp)) }
    }
}

/** What is seen of [beside] stays in sight when it moves into [list] or out of it. */
@Composable
private fun KeepPlace(isDivided: Boolean, list: LazyListState, beside: LazyListState) {
    val was = remember { booleanArrayOf(isDivided) }
    // Where [list] was before it was divided, until something is scrolled. The two can be too short to hold that place.
    var before by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    LaunchedEffect(list, beside) {
        snapshotFlow { list.isScrollInProgress || beside.isScrollInProgress }.collect { if (it) before = null }
    }
    SideEffect {
        if (was[0] == isDivided) return@SideEffect
        was[0] = isDivided
        val back = before
        before = if (isDivided) list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset else null
        if (!isDivided && back != null) return@SideEffect list.requestScrollToItem(back.first, back.second)
        val (from, to, step) = if (isDivided) Triple(list, beside, -1) else Triple(beside, list, 1)
        val place = from.firstVisibleItemIndex + step
        val isAtTop = from.firstVisibleItemIndex == 0 && from.firstVisibleItemScrollOffset == 0
        if (place < 0 || isAtTop) return@SideEffect
        to.requestScrollToItem(place, from.firstVisibleItemScrollOffset)
        if (isDivided) list.requestScrollToItem(0)
    }
}

@Composable
private fun Head(state: DetailState, logo: String?, pictures: Pictures) = Row(
    Modifier.padding(bottom = 16.dp), Arrangement.spacedBy(16.dp),
) {
    val colors = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    Poster(state.item.name, logo, pictures, posterSize, Modifier.size(posterSize))
    Column(Modifier.weight(1f), Arrangement.spacedBy(6.dp)) {
        Text(state.item.name, Modifier.semantics { heading() }, style = typography.headlineSmall)
        val facts = state.facts
        val length = facts?.durationSec?.let { lengthText(it * 1_000L) }
        val basics = joined(listOf(state.year, length))
        if (basics.isNotEmpty()) Text(basics, color = colors.onSurfaceVariant, style = typography.bodyMedium)
        facts?.rating?.let {
            val description = stringResource(R.string.rating_description, it)
            Text(
                stringResource(R.string.rating, it),
                Modifier.semantics { contentDescription = description },
                color = colors.onSurfaceVariant,
                style = typography.bodyMedium,
            )
        }
        facts?.genre?.let { Text(it, color = colors.onSurfaceVariant, style = typography.bodyMedium) }
    }
}

/** The one orange button of the page. */
@Composable
internal fun MainButton(text: String, enabled: Boolean = true, onClick: () -> Unit) = Button(
    onClick,
    Modifier.fillMaxWidth().heightIn(min = 50.dp),
    enabled = enabled,
    shape = rowShape,
) {
    Icon(painterResource(R.drawable.ic_play), null, Modifier.size(22.dp))
    Text(
        text,
        Modifier.padding(start = 8.dp),
        fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Center,
        style = MaterialTheme.typography.bodyLarge,
    )
}

/** Under the main button when that does not play from the beginning. */
@Composable
internal fun FromBeginning(onClick: () -> Unit) =
    QuietButton(stringResource(R.string.play_from_beginning), onClick, Modifier.padding(top = 8.dp).fillMaxWidth())

/** What it is about. With [isShort] only the beginning, until it is tapped, and with room for that much while it is awaited. */
@Composable
internal fun Plot(state: DetailState, isShort: Boolean) {
    val style = MaterialTheme.typography.bodyMedium
    val plot = state.facts?.plot
    if (plot == null) {
        if (isShort && state.isWaiting) Box(Modifier.padding(top = 16.dp).height(lineHeight(style) * SHORT_PLOT))
        return
    }
    var isOpen by rememberSaveable { mutableStateOf(false) }
    var isCut by remember(plot) { mutableStateOf(false) }
    val canOpen = isShort && (isCut || isOpen)
    Text(
        plot,
        Modifier
            .padding(top = 16.dp)
            .then(
                if (!canOpen) {
                    Modifier
                } else {
                    Modifier.clickable(onClickLabel = stringResource(if (isOpen) R.string.show_less else R.string.show_all)) { isOpen = !isOpen }
                },
            ),
        maxLines = if (isShort && !isOpen) SHORT_PLOT else Int.MAX_VALUE,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { if (!isOpen) isCut = it.hasVisualOverflow },
        style = style,
    )
}

@Composable
internal fun Cast(state: DetailState) {
    val cast = state.facts?.cast ?: return
    Column(Modifier.padding(top = 16.dp)) {
        Text(
            stringResource(R.string.cast),
            Modifier.semantics { heading() },
            fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(cast, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
}

/** Says quietly that something is missing. Everything else goes on working. */
@Composable
internal fun NotLoaded(text: String, onRetry: () -> Unit) = Row(
    Modifier.padding(top = 16.dp).fillMaxWidth(),
    Arrangement.spacedBy(12.dp),
    Alignment.CenterVertically,
) {
    Text(
        text,
        Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium,
    )
    QuietButton(stringResource(R.string.retry), onRetry)
}
