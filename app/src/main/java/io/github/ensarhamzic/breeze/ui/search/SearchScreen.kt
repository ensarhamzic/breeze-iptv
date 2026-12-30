package io.github.ensarhamzic.breeze.ui.search

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fitInside
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.WindowInsetsRulers
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.ensarhamzic.breeze.R
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.data.foundIn
import io.github.ensarhamzic.breeze.data.searchWords
import io.github.ensarhamzic.breeze.ui.live.KeepInSight
import io.github.ensarhamzic.breeze.ui.live.RemoveButton
import io.github.ensarhamzic.breeze.ui.shell.ChannelRow
import io.github.ensarhamzic.breeze.ui.shell.Pictures
import io.github.ensarhamzic.breeze.ui.shell.RowPress
import io.github.ensarhamzic.breeze.ui.shell.rowShape

/** As in Live: from this window width on the menu is on the left, and the list is a column next to it. */
private val wideFrom = 840.dp
private val columnWidth = 400.dp

private val fieldShape = RoundedCornerShape(14.dp)

/** How many of a group are shown at first, if there are other groups. */
internal const val FIRST_FEW = 5

/**
 * One field for the channels, movies and series of the active playlist, and what was found. [onPlay] gets
 * the channel that was tapped and the keys of all that were found, and [onOpen] a movie or series.
 * [playing] and [isCovered] are as in Live.
 */
@Composable
fun SearchScreen(
    model: SearchViewModel,
    pictures: Pictures,
    onPlay: (channel: Item, found: List<String>) -> Unit,
    onOpen: (Item) -> Unit,
    playing: Item? = null,
    isCovered: Boolean = false,
) {
    var field by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    val results by model.results.collectAsStateWithLifecycle()
    val focus = LocalFocusManager.current
    val keyboard = remember { FocusRequester() }
    LaunchedEffect(model) {
        // The model is new if Android had ended the app.
        model.search(field.text)
        if (field.text.isEmpty()) keyboard.requestFocus()
    }
    // The keyboard would be over the picture.
    LaunchedEffect(isCovered) { if (isCovered) focus.clearFocus() }

    val wide = LocalWindowInfo.current.containerDpSize.width >= wideFrom
    Column(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))
            // Not a padding: the keyboard also covers the menu, which is no part of this.
            .fitInside(WindowInsetsRulers.Ime.current)
            .then(if (wide) Modifier.wrapContentWidth(Alignment.Start).width(columnWidth) else Modifier),
    ) {
        SearchField(
            field, keyboard,
            onChange = {
                field = it
                model.search(it.text)
            },
            onDone = focus::clearFocus,
        )
        Box(Modifier.weight(1f).fillMaxWidth().pointerInput(focus) { detectTapGestures { focus.clearFocus() } }) {
            val found = results
            val nothing = found != null && ItemType.entries.all { found.of(it).isEmpty() }
            // Always there, because a screen reader announces a change in it, not its arrival.
            Box(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
                if (found != null && nothing) {
                    Text(
                        stringResource(R.string.nothing_found, found.query),
                        Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            if (found != null && !nothing) {
                Results(
                    found, model, pictures, playing,
                    onOpen = { item ->
                        focus.clearFocus()
                        if (item.type == ItemType.LIVE) onPlay(item, found.live.map { it.key }) else onOpen(item)
                    },
                    onLookAround = focus::clearFocus,
                )
            }
        }
    }
}

@Composable
private fun SearchField(value: TextFieldValue, keyboard: FocusRequester, onChange: (TextFieldValue) -> Unit, onDone: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val text = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface, fontWeight = FontWeight.SemiBold)
    var isFocused by remember { mutableStateOf(false) }
    Row(
        Modifier
            .padding(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 10.dp)
            .fillMaxWidth()
            .background(colors.surface, fieldShape)
            .border(2.dp, if (isFocused) colors.primary else Color.Transparent, fieldShape),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicTextField(
            value = value,
            onValueChange = onChange,
            modifier = Modifier.weight(1f).focusRequester(keyboard).onFocusChanged { isFocused = it.isFocused },
            textStyle = text,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { onDone() }),
            singleLine = true,
            cursorBrush = SolidColor(colors.onSurface),
        ) { input ->
            Box(Modifier.heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 12.dp), Alignment.CenterStart) {
                if (value.text.isEmpty()) {
                    Text(
                        stringResource(R.string.search_hint),
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                input()
            }
        }
        if (value.text.isNotEmpty()) {
            RemoveButton(R.string.clear) {
                onChange(TextFieldValue())
                keyboard.requestFocus()
            }
        }
    }
}

private const val HEADER = "header"

@Composable
private fun Results(
    found: SearchResults,
    model: SearchViewModel,
    pictures: Pictures,
    playing: Item?,
    onOpen: (Item) -> Unit,
    onLookAround: () -> Unit,
) {
    val list = rememberLazyListState()
    // The groups that show everything. Another query begins again with the first few of each.
    var opened by rememberSaveable(found.query) { mutableStateOf(emptyList<ItemType>()) }
    ShowTopOfNew(found.query, list)
    LaunchedEffect(list) { list.interactionSource.interactions.collect { if (it is DragInteraction.Start) onLookAround() } }

    val groups = ItemType.entries.filter { found.of(it).isNotEmpty() }
    val shown = { type: ItemType -> if (groups.size == 1 || type in opened) found.of(type) else found.of(type).take(FIRST_FEW) }

    // Changing the channel can lead to one that is not among the first few.
    LaunchedEffect(playing?.key) {
        val place = found.live.indexOfFirst { it.key == playing?.key }
        if (place >= FIRST_FEW && ItemType.LIVE !in opened) opened = opened + ItemType.LIVE
    }
    val seen = rememberSaveable { mutableStateOf<String?>(null) }
    if (playing == null) SideEffect { seen.value = null }
    val headerHeight = { list.layoutInfo.visibleItemsInfo.firstOrNull { it.contentType == HEADER }?.size ?: 0 }
    KeepInSight(playing, seen, list, headerHeight) { key ->
        // Behind the header of the channels, which are always first.
        found.live.indexOfFirst { it.key == key }.takeIf { it >= 0 }?.plus(1)
    }
    LaunchedEffect(list, found.live) {
        val channels = found.live.associateBy { rowKey(it) }
        // Only when other rows are visible, not for every step of a scroll.
        snapshotFlow { list.layoutInfo.visibleItemsInfo.mapNotNull { channels[it.key] } }.collect(model::showing)
    }

    val categories by model.categories.collectAsStateWithLifecycle()
    val urls by model.urls.collectAsStateWithLifecycle()
    val guide by model.guide.collectAsStateWithLifecycle()
    val words = remember(found.query) { searchWords(found.query) }
    val mark = MaterialTheme.colorScheme.primary

    LazyColumn(Modifier.fillMaxSize(), list, PaddingValues(start = 10.dp, end = 10.dp, bottom = 8.dp)) {
        for (type in groups) {
            val all = found.of(type)
            val isOpen = type in opened
            stickyHeader(type.name, HEADER) { place ->
                val change = {
                    onLookAround()
                    opened = if (isOpen) opened - type else opened + type
                    // What is below it moves up, so the header is where one can go on.
                    if (isOpen && list.firstVisibleItemIndex > place) list.requestScrollToItem(place)
                }
                GroupHeader(type, all.size, isOpen, change.takeIf { groups.size > 1 && all.size > FIRST_FEW })
            }
            items(shown(type), ::rowKey, { "row" }) { item ->
                val press = remember { RowPress() }
                val isPlaying = playing?.type == type && playing.key == item.key && playing.playlistId == item.playlistId
                val programme = if (type == ItemType.LIVE) guide.programmes[item.key] else null
                // The server of an Xtream playlist is asked about every channel, and only M3U ones have an address.
                val mayHaveGuide = type == ItemType.LIVE && (item.epgId != null || item.url == null)
                ChannelRow(
                    name = item.name,
                    logo = remember(item.logo, urls) { item.logo?.let { urls?.reveal(it) } },
                    pictures = pictures,
                    modifier = press.modifier
                        .semantics { if (isPlaying) selected = true }
                        .clickable(
                            interactionSource = null,
                            indication = press,
                            onClickLabel = stringResource(if (type == ItemType.LIVE) R.string.play else R.string.open_page),
                        ) { onOpen(item) },
                    programme = programme?.now,
                    at = guide.at,
                    mayHaveGuide = mayHaveGuide,
                    // Not before it is known that there is no program, or it would be there only for a moment.
                    about = if (mayHaveGuide && programme == null) null else categories[type to item.categoryKey],
                    title = remember(item.name, words, mark) { marked(item.name, words, mark) },
                    isPlaying = isPlaying,
                    hasArchive = item.archiveDays != null,
                )
            }
        }
    }
}

private fun rowKey(item: Item) = "${item.type} ${item.key}"

/** A new query begins at the top. The list stays the same one, so that rows that are found again do not blink. */
@Composable
private fun ShowTopOfNew(query: String, list: LazyListState) {
    var before by rememberSaveable { mutableStateOf(query) }
    SideEffect {
        if (before == query) return@SideEffect
        before = query
        list.requestScrollToItem(0)
    }
}

private fun marked(name: String, words: List<String>, color: Color): AnnotatedString = buildAnnotatedString {
    append(name)
    for (part in foundIn(name, words)) addStyle(SpanStyle(color), part.first, part.last + 1)
}

/** With [onChange] there is more than the first few. It shows everything, or only those again. */
@Composable
private fun GroupHeader(type: ItemType, count: Int, isOpen: Boolean, onChange: (() -> Unit)?) = Row(
    // Rows go by behind it.
    Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).heightIn(min = 48.dp).padding(start = 8.dp),
    Arrangement.spacedBy(8.dp),
    Alignment.CenterVertically,
) {
    val name = stringResource(
        when (type) {
            ItemType.LIVE -> R.string.found_channels
            ItemType.MOVIE -> R.string.tab_movies
            ItemType.SERIES -> R.string.tab_series
        },
    )
    val number = stringResource(if (count >= MOST_FOUND) R.string.count_or_more else R.string.count, count)
    Text(
        stringResource(R.string.and_also, name, number),
        Modifier.weight(1f).semantics { heading() },
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall,
    )
    if (onChange != null) {
        val text = stringResource(if (isOpen) R.string.show_less else R.string.show_all)
        val description = stringResource(R.string.button_of, name, text)
        TextButton(
            onChange,
            Modifier.heightIn(min = 48.dp).semantics { contentDescription = description },
            shape = rowShape,
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
        ) {
            Text(text, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)
        }
    }
}
