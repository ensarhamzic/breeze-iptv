package io.github.ensarhamzic.breeze.ui.live

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.unit.IntSize
import androidx.paging.ItemSnapshotList
import androidx.paging.compose.LazyPagingItems
import io.github.ensarhamzic.breeze.data.db.Found
import io.github.ensarhamzic.breeze.data.db.Item
import kotlin.math.abs

/** A lazy list looks for its first row only about this far from where it was. */
private const val FOUND_BY_LIST = 60

/** The keys of the visible items, the first one first, and how far that one is scrolled out. */
private class Place(val keys: List<String>, val offset: Int)

/** [current] is the place to save, and [returnTo] the one to go back to first. */
private class SavedPlace(returnTo: Place?) {
    var returnTo by mutableStateOf(returnTo)
    var current: () -> Place? = { null }
}

/** Where a lazy layout is in its items. What it shows above the first item does not count. */
internal interface ItemPlaces {
    /** The first visible item. Below 0 while what is above the items can be seen. */
    val first: Int

    /** How far that one is scrolled out. */
    val offset: Int
    val visible: Int

    fun scrollTo(place: Int, offset: Int = 0)
}

internal class ListPlaces(private val list: LazyListState) : ItemPlaces {
    override val first get() = list.firstVisibleItemIndex
    override val offset get() = list.firstVisibleItemScrollOffset
    override val visible get() = list.layoutInfo.visibleItemsInfo.size

    override fun scrollTo(place: Int, offset: Int) = list.requestScrollToItem(place, offset)
}

private val placeSaver = Saver<SavedPlace, ArrayList<String>>(
    save = { saved -> (saved.returnTo ?: saved.current())?.let { ArrayList(listOf("${it.offset}") + it.keys) } },
    restore = { SavedPlace(Place(it.drop(1), it[0].toInt())) },
)

/**
 * Keeps the first visible item where it is when [items] is replaced by a list in which it has
 * another place, or if it is gone, the next one that is left. That also holds when this happens while
 * the list is not on the screen. With [fromTop] a list that is at its top stays there instead, so that
 * what is new is seen.
 *
 * Returns false while [find] looks for a place that is not loaded. The list must not be drawn then.
 */
@Composable
internal fun keepPlace(
    list: ItemPlaces,
    items: LazyPagingItems<Item>,
    fromTop: Boolean,
    find: suspend (keys: List<String>) -> Found?,
): Boolean {
    val before = remember(list) { arrayOfNulls<ItemSnapshotList<Item>>(1) }
    val now = items.itemSnapshotList
    val saved = rememberSaveable(saver = placeSaver) { SavedPlace(null) }
    saved.current = {
        val shown = items.itemSnapshotList
        val first = list.first
        val isTop = first == 0 && list.offset == 0
        // Without the first one there is nothing the offset belongs to.
        if ((fromTop && isTop) || shown.getOrNull(first) == null) {
            null
        } else {
            val keys = (first until first + list.visible).mapNotNull { shown.getOrNull(it)?.key }
            Place(keys, list.offset)
        }
    }

    val returnTo = saved.returnTo
    // Only while returning, because [remember] compares the whole lists, row by row.
    val loaded = if (returnTo == null) null else remember(now, returnTo) { now.find(returnTo.keys) }
    if (returnTo != null && loaded == null) {
        LaunchedEffect(returnTo) {
            find(returnTo.keys)?.let { list.scrollTo(it.firstRow, returnTo.offset) }
            saved.returnTo = null
        }
        return false
    }
    // After the list has its new rows and before they are laid out.
    SideEffect {
        val old = before[0]
        before[0] = now
        if (returnTo != null && loaded != null) {
            list.scrollTo(loaded.firstRow, returnTo.offset)
            saved.returnTo = null
            return@SideEffect
        }
        if (old == null || old === now) return@SideEffect
        Snapshot.withoutReadObservation {
            val first = list.first
            val offset = list.offset
            if (fromTop && first == 0 && offset == 0) return@withoutReadObservation list.scrollTo(0)
            val place = placeAfter(old, now, first, list.visible) ?: return@withoutReadObservation
            list.scrollTo(place, offset)
        }
    }
    return true
}

/** Where the first visible row has to be, for the one that was found to be in its old place. */
private val Found.firstRow: Int get() = (place - index).coerceAtLeast(0)

/** The first of [keys] that is loaded. */
private fun ItemSnapshotList<Item>.find(keys: List<String?>): Found? {
    var found: Found? = null
    // Not the whole list, which is mostly rows that are not loaded.
    items.forEachIndexed { i, item ->
        val index = keys.indexOf(item.key)
        if (index >= 0 && index < (found?.index ?: Int.MAX_VALUE)) found = Found(index, placeholdersBefore + i)
    }
    return found
}

/** The new index of the first row, or null if the list finds it by itself or nothing is known. */
private fun placeAfter(old: ItemSnapshotList<Item>, now: ItemSnapshotList<Item>, first: Int, visible: Int): Int? {
    val shown = old.getOrNull(first) ?: return null
    if (now.getOrNull(first)?.key == shown.key) return null
    val found = now.find((first..first + visible).map { old.getOrNull(it)?.key }) ?: return null
    if (found.index == 0 && abs(found.place - first) <= FOUND_BY_LIST) return null
    return found.firstRow
}

/**
 * Moves the list when [playing] changes, but no more than it takes to see that channel. [find] gives
 * its place, and [above] how much at the top of the list is covered. [seen] remembers for which channel that
 * was done, for as long as the list is only away or made again.
 *
 * The player above the list grows when more is known about the channel, which can take seconds. The
 * channel stays in full view then, unless it was scrolled away.
 */
@Composable
internal fun KeepInSight(
    playing: Item?,
    seen: MutableState<String?>,
    list: LazyListState,
    above: () -> Int = { 0 },
    find: suspend (key: String) -> Int?,
) = LaunchedEffect(list, playing?.playlistId, playing?.key) {
    val key = playing?.key ?: return@LaunchedEffect
    val name = "${playing.playlistId} $key"
    val isNew = seen.value != name
    var place = find(key)
    seen.value = name
    var isWanted = isNew
    var room: IntSize? = if (isNew) null else list.layoutInfo.viewportSize
    snapshotFlow { InSight(list.layoutInfo.viewportSize, place?.let { list.shows(it, above()) }, list.isScrollInProgress) }.collect { now ->
        when {
            now.room == room -> isWanted = now.isShown ?: isWanted
            // Whoever scrolls decides where the list is.
            now.isScrolled -> room = now.room
            else -> {
                room = now.room
                if (isWanted) {
                    place = find(key)
                    place?.let { list.showRow(it, above()) }
                }
            }
        }
    }
}

/** [isShown] is null while that can't be said. */
private data class InSight(val room: IntSize, val isShown: Boolean?, val isScrolled: Boolean)

/** Whether the row is in full view, or null if no row would fit. */
private fun LazyListState.shows(index: Int, above: Int): Boolean? {
    val rows = layoutInfo.visibleItemsInfo
    val end = layoutInfo.viewportEndOffset - layoutInfo.afterContentPadding
    val row = rows.firstOrNull { it.index == index }
    val height = (row ?: rows.lastOrNull())?.size ?: return null
    if (height > end - above) return null
    return row != null && row.offset >= above && row.offset + row.size <= end
}

/** The place of the item with [key], if it is loaded. */
internal fun LazyPagingItems<Item>.placeOf(key: String): Int? = itemSnapshotList.find(listOf(key))?.place

private suspend fun LazyListState.showRow(index: Int, above: Int) {
    val rows = layoutInfo.visibleItemsInfo
    val row = rows.firstOrNull { it.index == index }
    val end = layoutInfo.viewportEndOffset - layoutInfo.afterContentPadding
    when {
        shows(index, above) == true -> Unit
        index <= firstVisibleItemIndex -> scrollToItem(index, -above)
        else -> {
            fun toBottom(height: Int) = -(end - height).coerceAtLeast(0)
            val height = (row ?: rows.lastOrNull())?.size ?: 0
            scrollToItem(index, toBottom(height))
            // With large text the rows differ in height, and only now this one is measured.
            val real = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.size ?: return
            if (real > height) scrollToItem(index, toBottom(real))
        }
    }
}
