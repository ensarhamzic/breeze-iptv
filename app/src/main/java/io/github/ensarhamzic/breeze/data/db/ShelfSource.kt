package io.github.ensarhamzic.breeze.data.db

import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.room.InvalidationTracker
import java.lang.ref.WeakReference
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** How many items next to the one on the screen can take its place if it is gone. */
private const val NEIGHBORS = 50

/**
 * Pages of a shelf by their place in it, so that the scroll bar and jumps work on a list of any
 * length. When the list was replaced, it goes on at the item that was on the screen, wherever that
 * is now.
 */
internal class ShelfSource(
    private val library: LibraryDao,
    private val playlistId: Long,
    private val type: ItemType,
    private val shelf: Shelf,
) : PagingSource<Int, Item>() {
    override val jumpingSupported get() = true

    /** What was on the screen before, nearest first. */
    private var anchors = emptyList<String>()

    private val watching = Mutex()
    private var watched = false

    private val places = HashMap<String, Int>()
    private var count = 0

    override fun getRefreshKey(state: PagingState<Int, Item>): Int? {
        val anchor = state.anchorPosition ?: return null
        val before = state.pages.firstOrNull()?.itemsBefore ?: 0
        val loaded = state.pages.flatMap { it.data }
        // After a jump nothing near the anchor is loaded. Then only its place counts.
        if (anchor - before in loaded.indices) {
            anchors = loaded.withIndex()
                .filter { (index, _) -> abs(before + index - anchor) <= NEIGHBORS }
                .sortedBy { (index, _) -> abs(before + index - anchor) }
                .map { it.value.key }
        }
        return anchor
    }

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Item> {
        watchOnce()
        val size = params.loadSize
        val start = when (params) {
            is LoadParams.Refresh -> {
                count = library.number(countQuery(playlistId, type, shelf).toRoom())
                val shown = anchorPlace() ?: params.key ?: 0
                (shown - size / 2).coerceIn(0, (count - size).coerceAtLeast(0))
            }
            is LoadParams.Append -> params.key
            is LoadParams.Prepend -> (params.key - size).coerceAtLeast(0)
        }
        val length = if (params is LoadParams.Prepend) params.key - start else size
        val items = library.rows(pageQuery(playlistId, type, shelf, start, length).toRoom())
        // The list can be replaced between two pages, before that is known here. Together they could
        // then have an item twice.
        val moved = items.withIndex().any { (index, item) ->
            val place = places.getOrPut(item.key) { start + index }
            place != start + index
        }
        if (moved || invalid) return LoadResult.Invalid()
        val end = start + items.size
        return LoadResult.Page(
            data = items,
            prevKey = start.takeIf { it > 0 },
            nextKey = end.takeIf { it < count && items.isNotEmpty() },
            itemsBefore = start,
            itemsAfter = (count - end).coerceAtLeast(0),
        )
    }

    private suspend fun anchorPlace(): Int? {
        // The other lists are short and hardly change.
        if (anchors.isEmpty() || shelf == Shelf.Favorites || shelf == Shelf.Recent) return null
        val existing = library.existing(playlistId, type, anchors).toSet()
        val anchor = anchors.firstOrNull { it in existing } ?: return null
        return library.number(placeQuery(playlistId, type, shelf, anchor).toRoom())
    }

    /** Before anything is read, so that no change is missed. */
    private suspend fun watchOnce() = watching.withLock {
        if (watched) return@withLock
        withContext(Dispatchers.IO) {
            val observer = Watcher(this@ShelfSource, library.db.invalidationTracker)
            library.db.invalidationTracker.addObserver(observer)
        }
        watched = true
    }

    /** Does not keep a source alive that nobody shows any more, and goes away with it. */
    private class Watcher(source: ShelfSource, private val tracker: InvalidationTracker) :
        InvalidationTracker.Observer(arrayOf("Item", "HiddenCategory", "Favorite", "Watch")) {
        private val source = WeakReference(source)

        override fun onInvalidated(tables: Set<String>) {
            source.get()?.invalidate()
            tracker.removeObserver(this)
        }
    }
}
