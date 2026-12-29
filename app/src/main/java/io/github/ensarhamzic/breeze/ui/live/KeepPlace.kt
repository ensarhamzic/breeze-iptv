package io.github.ensarhamzic.breeze.ui.live

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.paging.ItemSnapshotList
import androidx.paging.compose.LazyPagingItems
import io.github.ensarhamzic.breeze.data.db.Item

/** A lazy list looks for its first row only about this far from where it was. */
private const val FOUND_BY_LIST = 60

/**
 * Keeps the first visible channel where it is when [channels] is replaced by a list in which it has
 * another place, or if it is gone, the next one that is left. With [fromTop] a list that is at its
 * top stays there instead, so that what is new is seen.
 */
@Composable
internal fun KeepPlace(list: LazyListState, channels: LazyPagingItems<Item>, fromTop: Boolean) {
    val before = remember(list) { arrayOfNulls<ItemSnapshotList<Item>>(1) }
    val now = channels.itemSnapshotList
    // After the list has its new rows and before they are laid out.
    SideEffect {
        val old = before[0]
        before[0] = now
        if (old == null || old === now) return@SideEffect
        Snapshot.withoutReadObservation {
            val first = list.firstVisibleItemIndex
            val offset = list.firstVisibleItemScrollOffset
            if (fromTop && first == 0 && offset == 0) return@withoutReadObservation list.requestScrollToItem(0)
            val place = placeAfter(old, now, first, list.layoutInfo.visibleItemsInfo.size) ?: return@withoutReadObservation
            list.requestScrollToItem(place, offset)
        }
    }
}

/** The new index of the first row, or null if the list finds it by itself or nothing is known. */
internal fun placeAfter(old: List<Item?>, now: List<Item?>, first: Int, visible: Int): Int? {
    val shown = old.getOrNull(first) ?: return null
    if (now.getOrNull(first)?.key == shown.key) return null
    val places = HashMap<String, Int>()
    now.forEachIndexed { index, item -> if (item != null) places[item.key] = index }
    for (row in 0..visible) {
        val key = old.getOrNull(first + row)?.key ?: continue
        val place = places[key] ?: continue
        if (row == 0 && kotlin.math.abs(place - first) <= FOUND_BY_LIST) return null
        return (place - row).coerceAtLeast(0)
    }
    return null
}
