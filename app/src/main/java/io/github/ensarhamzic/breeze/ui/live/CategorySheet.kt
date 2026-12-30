package io.github.ensarhamzic.breeze.ui.live

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.ensarhamzic.breeze.R
import io.github.ensarhamzic.breeze.data.db.CategoryCount
import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.data.db.Shelf
import io.github.ensarhamzic.breeze.data.db.Shelves
import kotlinx.coroutines.launch

/** A panel from the bottom. [content] gets a function that closes it and then does something. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Sheet(onClosed: () -> Unit, content: @Composable (close: (then: () -> Unit) -> Unit) -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    ModalBottomSheet(
        onDismissRequest = onClosed,
        sheetState = state,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        containerColor = MaterialTheme.colorScheme.surface,
        // Not the top one: it grows as the panel moves up, which changes the height of the panel, which
        // moves it again. After a fast fling to the end of the list it never came to rest.
        contentWindowInsets = { WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom) },
    ) {
        content { then ->
            then()
            scope.launch { state.hide() }.invokeOnCompletion { onClosed() }
        }
    }
}

/** The lists there are. [snackbar] is where the offer to undo appears while this covers the screen. */
@Composable
internal fun CategorySheet(
    type: ItemType,
    shelves: Shelves,
    current: Shelf,
    onOpen: (Shelf) -> Unit,
    onHide: (CategoryCount) -> Unit,
    onShow: (CategoryCount) -> Unit,
    onClosed: () -> Unit,
    snackbar: @Composable () -> Unit,
) = Sheet(onClosed) { close ->
    var query by rememberSaveable { mutableStateOf("") }
    var hiddenOpen by rememberSaveable { mutableStateOf(false) }
    val names = remember(shelves.categories) { CategoryNames(shelves.categories) }
    val found = remember(names, query) { names.matching(query) }
    val searching = query.isNotBlank()
    val list = rememberLazyListState()
    val open = { shelf: Shelf -> close { onOpen(shelf) } }
    // The best match is what someone who types wants to see.
    LaunchedEffect(query) { list.scrollToItem(0) }

    Box {
        // As high as it can be, so that it does not jump while the list gets shorter.
        Column(Modifier.fillMaxHeight(0.92f).padding(horizontal = 18.dp)) {
            Text(
                stringResource(R.string.categories),
                Modifier.semantics { heading() },
                style = MaterialTheme.typography.headlineSmall.copy(fontSize = 20.sp, lineHeight = 23.sp),
            )
            SearchField(query) { query = it }
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), list) {
                if (!searching) {
                    item { ShelfRow(stringResource(R.string.favorites), shelves.favorites, current == Shelf.Favorites, { open(Shelf.Favorites) }) }
                    item { ShelfRow(stringResource(R.string.recently_watched), shelves.recent, current == Shelf.Recent, { open(Shelf.Recent) }) }
                    item { ShelfRow(stringResource(type.texts.all), shelves.all, current == Shelf.All, { open(Shelf.All) }) }
                }
                items(found, key = { it.key }) { category ->
                    val shelf = Shelf.Of(category.key)
                    ShelfRow(category.name, category.count, current == shelf, { open(shelf) }) {
                        if (current == shelf) close { onHide(category) } else onHide(category)
                    }
                }
                if (searching && found.isEmpty()) {
                    item {
                        Text(
                            stringResource(R.string.no_category_found),
                            Modifier.padding(horizontal = 4.dp, vertical = 14.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
                if (!searching && shelves.hidden.isNotEmpty()) {
                    item {
                        TextRow(
                            stringResource(R.string.hidden_categories, shelves.hidden.size),
                            stringResource(if (hiddenOpen) R.string.expanded else R.string.collapsed),
                            onClick = { hiddenOpen = !hiddenOpen },
                        )
                    }
                    // The prefix, because a category is in either part and its key must not be in both.
                    if (hiddenOpen) items(shelves.hidden, key = { "hidden:${it.key}" }) { HiddenRow(it, onShow) }
                }
            }
        }
        Box(Modifier.align(Alignment.BottomCenter)) { snackbar() }
    }
    LaunchedEffect(hiddenOpen) {
        // Otherwise they open below the end of the screen.
        if (hiddenOpen) list.animateScrollToItem(FIXED_ROWS + shelves.categories.size)
    }
}

@Composable
private fun SearchField(query: String, onChange: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    BasicTextField(
        value = query,
        onValueChange = onChange,
        modifier = Modifier.padding(top = 14.dp, bottom = 8.dp).fillMaxWidth(),
        textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface),
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
        singleLine = true,
        cursorBrush = SolidColor(colors.onSurface),
    ) { input ->
        Box(
            Modifier
                .heightIn(min = 48.dp)
                .background(colors.background, RoundedCornerShape(14.dp))
                .padding(horizontal = 16.dp, vertical = 14.dp),
            Alignment.CenterStart,
        ) {
            if (query.isEmpty()) {
                Text(
                    stringResource(R.string.find_category),
                    color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            input()
        }
    }
}

/** Favorites, Recently watched and all. */
private const val FIXED_ROWS = 3

private val panelRowShape = RoundedCornerShape(10.dp)

/** With [onHide] a long press offers to hide it. */
@Composable
private fun ShelfRow(name: String, count: Int, isCurrent: Boolean, onOpen: () -> Unit, onHide: (() -> Unit)? = null) {
    var menuOpen by remember { mutableStateOf(false) }
    val hide = stringResource(R.string.hide_category)
    val colors = MaterialTheme.colorScheme
    val color = if (isCurrent) colors.primary else colors.onSurface
    Box {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(panelRowShape)
                .semantics {
                    selected = isCurrent
                    if (onHide != null) {
                        customActions = listOf(CustomAccessibilityAction(hide) { onHide(); true })
                    }
                }
                .combinedClickable(
                    role = Role.Button,
                    onLongClickLabel = hide.takeIf { onHide != null },
                    onLongClick = if (onHide == null) null else ({ menuOpen = true }),
                    onClick = onOpen,
                )
                .heightIn(min = 48.dp)
                .padding(horizontal = 4.dp, vertical = 12.dp),
            Arrangement.spacedBy(12.dp),
            Alignment.CenterVertically,
        ) {
            Text(
                name,
                Modifier.weight(1f),
                color = color,
                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                stringResource(R.string.count, count),
                color = if (isCurrent) color else colors.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        if (onHide != null) {
            DropdownMenu(menuOpen, { menuOpen = false }, containerColor = colors.surfaceVariant, shape = panelRowShape) {
                DropdownMenuItem(
                    text = { Text(hide, style = MaterialTheme.typography.bodyMedium) },
                    onClick = {
                        menuOpen = false
                        onHide()
                    },
                )
            }
        }
    }
}

@Composable
private fun TextRow(text: String, state: String, onClick: () -> Unit) = Box(
    Modifier
        .fillMaxWidth()
        .clip(panelRowShape)
        .semantics { stateDescription = state }
        .combinedClickable(role = Role.Button, onClick = onClick)
        .heightIn(min = 48.dp)
        .padding(horizontal = 4.dp, vertical = 12.dp),
    Alignment.CenterStart,
) {
    Text(
        text,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontWeight = FontWeight.Medium,
        style = MaterialTheme.typography.bodyMedium,
    )
}

@Composable
internal fun HiddenRow(category: CategoryCount, onShow: (CategoryCount) -> Unit) = Row(
    Modifier.fillMaxWidth().padding(start = 4.dp, top = 4.dp, bottom = 4.dp),
    Arrangement.spacedBy(12.dp),
    Alignment.CenterVertically,
) {
    Text(
        category.name,
        // The button says the name too.
        Modifier.weight(1f).clearAndSetSemantics {},
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.bodyMedium,
    )
    val description = stringResource(R.string.show_named_category, category.name)
    QuietButton(
        stringResource(R.string.show_category),
        { onShow(category) },
        Modifier.semantics { contentDescription = description },
    )
}
