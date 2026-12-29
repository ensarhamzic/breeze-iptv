package io.github.ensarhamzic.breeze.data.db

import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.PagingSource.LoadParams
import androidx.paging.PagingSource.LoadResult
import androidx.paging.PagingState
import androidx.room.withTransaction
import io.github.ensarhamzic.breeze.data.db.ItemType.LIVE
import io.github.ensarhamzic.breeze.data.db.ItemType.MOVIE
import io.github.ensarhamzic.breeze.data.db.ItemType.SERIES
import io.github.ensarhamzic.breeze.data.searchText
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

private const val ID = 1L

/** Favorites, hidden categories, what was watched, and the lists they lead to. */
@RunWith(RobolectricTestRunner::class)
class LibraryTest {
    @get:Rule val folder = TemporaryFolder()

    private lateinit var db: BreezeDb
    private lateinit var library: LibraryDao

    @Before fun open() = runBlocking {
        db = openBreezeDb(RuntimeEnvironment.getApplication(), File(folder.root, "test.db").path)
        library = db.libraryDao()
        db.catalogDao().insertPlaylist(
            Playlist(ID, "Demo", PlaylistKind.XTREAM, byteArrayOf(1), null, null, null, null, null),
        )
        Unit
    }

    @After fun close() = db.close()

    /** Replaces the list like a refresh does: all rows go and come in one step. */
    private suspend fun refresh(vararg keys: String, categoryOf: (String) -> String = { "news" }) =
        db.withTransaction {
            db.stagingDao().deleteItems(ID, LIVE)
            db.stagingDao().deleteCategories(ID, LIVE)
            db.catalogDao().insertItems(keys.mapIndexed { i, key -> item(key, i, categoryOf(key)) })
            db.catalogDao().insertCategories(
                keys.map(categoryOf).distinct().mapIndexed { i, key -> Category(ID, LIVE, key, "Name of $key", i) },
            )
        }

    private fun item(key: String, position: Int, category: String = "news", type: ItemType = LIVE) =
        Item(ID, type, key, "Channel $key", searchText("Channel $key"), null, category, position, null, null, null)

    private class Opened(val source: PagingSource<Int, Item>, val page: LoadResult.Page<Int, Item>)

    /** Starts over like Paging does, when the change before it is only noticed while it loads. */
    private suspend fun open(
        shelf: Shelf,
        at: Int? = null,
        size: Int = 1_000,
        after: PagingState<Int, Item>? = null,
        type: ItemType = LIVE,
    ): Opened {
        while (true) {
            val source = library.items(ID, type, shelf)
            val key = if (after == null) at else source.getRefreshKey(after)
            val page = source.load(LoadParams.Refresh(key, size, true))
            if (page is LoadResult.Page) return Opened(source, page)
        }
    }

    private suspend fun Opened.next(params: LoadParams<Int>) = source.load(params) as LoadResult.Page<Int, Item>

    private suspend fun keys(shelf: Shelf, type: ItemType = LIVE): List<String> = open(shelf, type = type).page.data.map { it.key }

    private suspend fun favorite(vararg keys: String) = keys.forEach { library.setFavorite(ID, LIVE, it, true) }

    private suspend fun watch(key: String, at: Long, type: ItemType = LIVE) =
        library.recordWatch(Watch(ID, type, key, positionMs = 0, durationMs = 0, watchedAt = at))

    private suspend fun hide(category: String, hidden: Boolean = true) =
        library.setHidden(ID, LIVE, category, hidden)

    private fun rows(sql: String): List<String> = db.openHelper.readableDatabase.query(sql).use { cursor ->
        buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
    }

    // Favorites

    @Test fun favorite_survives_refresh() = runBlocking {
        refresh("a", "b", "c")
        favorite("b")

        refresh("x", "b", "y")

        assertEquals(listOf("b"), keys(Shelf.Favorites))
    }

    @Test fun missing_favorite_is_skipped_and_returns() = runBlocking {
        refresh("a", "b", "c")
        favorite("c", "b", "a")

        refresh("a", "c")
        assertEquals(listOf("c", "a"), keys(Shelf.Favorites))

        refresh("a", "b", "c")
        assertEquals(listOf("c", "b", "a"), keys(Shelf.Favorites))
    }

    @Test fun new_favorite_goes_last() = runBlocking {
        refresh("a", "b", "c")

        favorite("c", "a", "b")

        assertEquals(listOf("c", "a", "b"), keys(Shelf.Favorites))
    }

    @Test fun adding_a_favorite_again_keeps_its_place() = runBlocking {
        refresh("a", "b", "c")
        favorite("a", "b", "c")

        favorite("a")

        assertEquals(listOf("a", "b", "c"), keys(Shelf.Favorites))
    }

    @Test fun a_removed_favorite_is_gone() = runBlocking {
        refresh("a", "b")
        favorite("a", "b")

        library.setFavorite(ID, LIVE, "a", false)

        assertEquals(listOf("b"), keys(Shelf.Favorites))
        assertEquals(setOf("b"), library.favoriteKeys(ID, LIVE).first().toSet())
    }

    @Test fun favorites_keep_custom_order_after_refresh() = runBlocking {
        refresh("a", "b", "c")
        favorite("a", "b", "c")

        library.reorderFavorites(ID, LIVE, listOf("c", "a", "b"))
        refresh("b", "a", "new", "c")

        assertEquals(listOf("c", "a", "b"), keys(Shelf.Favorites))
    }

    @Test fun reorder_keeps_missing_favorites() = runBlocking {
        refresh("a", "gone", "b", "c")
        favorite("a", "gone", "b", "c")
        refresh("a", "b", "c")

        library.reorderFavorites(ID, LIVE, listOf("c", "b", "a"))
        assertEquals(listOf("c", "b", "a"), keys(Shelf.Favorites))

        // Behind the one it was behind before.
        refresh("a", "gone", "b", "c")
        assertEquals(listOf("c", "b", "a", "gone"), keys(Shelf.Favorites))
    }

    @Test fun reorder_loses_and_invents_nothing() = runBlocking {
        refresh("a", "b", "c", "d")
        favorite("d", "a", "b", "c")

        // d and c were left out, and x is not a favorite.
        library.reorderFavorites(ID, LIVE, listOf("b", "x", "a", "b"))

        assertEquals(listOf("d", "b", "c", "a"), keys(Shelf.Favorites))
    }

    // Hidden categories

    private suspend fun search(query: String) = db.catalogDao().search(ID, LIVE, query).map { it.key }

    @Test fun hidden_category_leaves_all_and_search() = runBlocking {
        refresh("a", "b", "c") { if (it == "b") "kids" else "news" }

        hide("kids")

        assertEquals(listOf("a", "c"), keys(Shelf.All))
        assertEquals(listOf("a", "c"), search("channel"))
    }

    @Test fun hiding_live_hides_no_movies() = runBlocking {
        db.catalogDao().insertItems(listOf(item("m", 0, "kids", MOVIE)))

        hide("kids")

        assertEquals(listOf("m"), db.catalogDao().search(ID, MOVIE, "channel").map { it.key })
    }

    @Test fun hidden_category_keeps_favorites() = runBlocking {
        refresh("a", "b") { if (it == "b") "kids" else "news" }
        favorite("b")
        watch("b", at = 1)

        hide("kids")

        assertEquals(listOf("b"), keys(Shelf.Favorites))
        assertEquals(listOf("b"), keys(Shelf.Recent))
    }

    @Test fun unhidden_category_comes_back() = runBlocking {
        refresh("a", "b") { if (it == "b") "kids" else "news" }
        hide("kids")
        refresh("a", "b") { if (it == "b") "kids" else "news" }
        assertEquals("still hidden after a refresh", listOf("a"), keys(Shelf.All))

        hide("kids", false)

        assertEquals(listOf("a", "b"), keys(Shelf.All))
    }

    @Test fun items_without_a_category_can_be_hidden_too() = runBlocking {
        refresh("a", "b") { if (it == "b") "" else "news" }
        assertEquals(listOf("b"), keys(Shelf.Of("")))

        hide("")

        assertEquals(listOf("a"), keys(Shelf.All))
    }

    @Test fun counts_are_what_the_lists_show() = runBlocking {
        refresh("a", "b", "c", "d") { if (it == "b" || it == "c") "kids" else "news" }
        favorite("b", "missing")
        watch("a", at = 1)
        watch("missing", at = 2)
        hide("kids")

        val shelves = library.shelves(ID, LIVE).first()

        assertEquals(listOf(CategoryCount("news", "Name of news", 2, false)), shelves.categories)
        assertEquals(listOf(CategoryCount("kids", "Name of kids", 2, true)), shelves.hidden)
        for (shelf in listOf(Shelf.All, Shelf.Favorites, Shelf.Recent, Shelf.Of("news"))) {
            assertEquals("$shelf", keys(shelf).size, shelves.count(shelf))
        }
    }

    @Test fun categories_keep_the_order_of_the_server() = runBlocking {
        refresh("1", "2", "3") { mapOf("1" to "z", "2" to "a", "3" to "m").getValue(it) }

        assertEquals(listOf("z", "a", "m"), library.shelves(ID, LIVE).first().categories.map { it.key })
    }

    // Recently watched

    @Test fun recent_is_newest_first_max_10() = runBlocking {
        val all = (1..12).map { "$it" }
        refresh(*all.toTypedArray())
        all.forEachIndexed { i, key -> watch(key, at = i.toLong()) }
        watch("5", at = 100)

        val expected = listOf("5", "12", "11", "10", "9", "8", "7", "6", "4", "3")
        assertEquals(expected, keys(Shelf.Recent))
        assertEquals(10, library.shelves(ID, LIVE).first().count(Shelf.Recent))
    }

    @Test fun missing_channels_take_no_place_in_recent() = runBlocking {
        refresh(*(1..12).map { "$it" }.toTypedArray())
        (1..12).forEach { watch("$it", at = it.toLong()) }

        refresh(*(1..11).map { "$it" }.toTypedArray())

        assertEquals((11 downTo 2).map { "$it" }, keys(Shelf.Recent))
    }

    @Test fun remove_one_recent_keeps_others() = runBlocking {
        refresh("a", "b", "c")
        watch("a", at = 1)
        watch("b", at = 2)
        watch("c", at = 3)

        library.removeRecent(ID, LIVE, "b")

        assertEquals(listOf("c", "a"), keys(Shelf.Recent))
    }

    @Test fun a_restored_recent_returns_to_its_place() = runBlocking {
        refresh("a", "b", "c")
        watch("a", at = 1)
        watch("b", at = 2)
        watch("c", at = 3)
        val removed = library.removeRecent(ID, LIVE, "b")

        library.restoreRecent(removed)

        assertEquals(listOf("c", "b", "a"), keys(Shelf.Recent))
    }

    @Test fun restoring_does_not_undo_watching_again() = runBlocking {
        refresh("a", "b")
        watch("a", at = 1)
        watch("b", at = 2)
        val removed = library.removeRecent(ID, LIVE, "a")
        watch("a", at = 3)

        library.restoreRecent(removed)

        assertEquals(listOf("a", "b"), keys(Shelf.Recent))
        assertEquals(emptyList<Watch>(), library.removeRecent(ID, LIVE, "never watched"))
    }

    @Test fun only_channels_beyond_the_newest_50_are_forgotten() = runBlocking {
        (1..60).forEach { watch("$it", at = it.toLong(), type = MOVIE) }
        (1..60).forEach { watch("$it", at = it.toLong()) }

        val live = rows("SELECT `key` FROM Watch WHERE type = 'LIVE' ORDER BY watchedAt")
        assertEquals((11..60).map { "$it" }, live)
        assertEquals("60", rows("SELECT COUNT(*) FROM Watch WHERE type = 'MOVIE'").single())
    }

    private suspend fun episode(series: String, episode: String, at: Long) =
        library.recordWatch(Watch(ID, SERIES, series, episode, positionMs = at * 10, durationMs = 1_000, watchedAt = at))

    private suspend fun recentSeries() = keys(Shelf.Recent, SERIES).also {
        assertEquals(it.size, library.shelves(ID, SERIES).first().recent)
    }

    private fun progress() = rows("SELECT episodeKey || ':' || positionMs FROM Watch WHERE `key` = 's' ORDER BY episodeKey")

    @Test fun a_series_is_recent_once_by_its_newest_episode() = runBlocking {
        db.catalogDao().insertItems(listOf(item("s", 0, type = SERIES), item("t", 1, type = SERIES)))
        episode("s", "e1", at = 1)
        episode("s", "e2", at = 2)
        episode("t", "e1", at = 3)
        assertEquals(listOf("t", "s"), recentSeries())

        // At the same time as another one, which must not make it appear twice or not at all.
        episode("s", "e3", at = 4)
        episode("s", "e1", at = 4)

        assertEquals(listOf("s", "t"), recentSeries())
    }

    @Test fun a_series_that_leaves_recent_keeps_its_progress() = runBlocking {
        db.catalogDao().insertItems(listOf(item("s", 0, type = SERIES), item("t", 1, type = SERIES)))
        for (i in 1L..3) episode("s", "e$i", at = i)
        episode("t", "e1", at = 9)
        val before = listOf("e1:10", "e2:20", "e3:30")

        val removed = library.removeRecent(ID, SERIES, "s")
        assertEquals(listOf("t"), recentSeries())
        assertEquals(before, progress())

        library.restoreRecent(removed)
        assertEquals(listOf("t", "s"), recentSeries())
        assertEquals(before, progress())

        library.removeRecent(ID, SERIES, "s")
        episode("s", "e2", at = 10)
        assertEquals(listOf("s", "t"), recentSeries())
        assertEquals(listOf("e1:10", "e2:100", "e3:30"), progress())
    }

    // Reading long lists

    /** What [query] would do, one step per line. */
    private fun plan(query: ShelfQuery): List<String> {
        val arguments = query.arguments.toTypedArray()
        return db.openHelper.readableDatabase.query("EXPLAIN QUERY PLAN ${query.sql}", arguments).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(3)) }
        }
    }

    @Test fun every_list_is_read_in_the_order_of_an_index() = runBlocking {
        for (shelf in listOf(Shelf.All, Shelf.Of("news"), Shelf.Favorites, Shelf.Recent)) {
            for (query in listOf(pageQuery(ID, LIVE, shelf, 0, 60), countQuery(ID, LIVE, shelf))) {
                val steps = plan(query)

                assertTrue("$shelf: $steps", steps.none { "TEMP B-TREE" in it || it.startsWith("SCAN i") })
                assertTrue("$shelf: $steps", steps.any { "USING" in it && "INDEX" in it })
            }
        }
        val counting = plan(countQuery(ID, LIVE, Shelf.All)).first()
        assertTrue(counting, "COVERING INDEX index_Item" in counting)
        // This one knows the category too, so skipping rows does not have to look at them.
        val page = plan(pageQuery(ID, LIVE, Shelf.All, 0, 60)).first()
        assertTrue(page, "INDEX index_Item_playlistId_type_position_categoryKey" in page)
    }

    @Test fun pages_continue_each_other() = runBlocking {
        val all = (0 until 100).map { "$it" }
        refresh(*all.toTypedArray())

        val opened = open(Shelf.All, at = 50, size = 10)
        val first = opened.page
        val before = opened.next(LoadParams.Prepend(first.prevKey!!, 10, true))
        val after = opened.next(LoadParams.Append(first.nextKey!!, 10, true))

        val shown = before.data + first.data + after.data
        assertEquals(all.subList(before.itemsBefore, before.itemsBefore + 30), shown.map { it.key })
        assertEquals(100, first.itemsBefore + first.data.size + first.itemsAfter)
        val end = open(Shelf.All, at = 99, size = 10).page
        assertNull(end.nextKey)
        assertEquals("99", end.data.last().key)
        assertEquals(0, end.itemsAfter)
    }

    /** What Paging knows when the list is replaced while the item at [anchor] is on the screen. */
    private suspend fun stateAround(anchor: Int): PagingState<Int, Item> =
        PagingState(listOf(open(Shelf.All, at = anchor, size = 40).page), anchor, PagingConfig(40), 0)

    @Test fun a_new_list_is_opened_at_the_channel_that_was_on_the_screen() = runBlocking {
        val old = (0 until 500).map { "$it" }
        refresh(*old.toTypedArray())
        val state = stateAround(anchor = 300)

        // 200 more above it, and 50 fewer.
        val new = (0 until 200).map { "new$it" } + old.drop(50)
        refresh(*new.toTypedArray())
        val page = open(Shelf.All, size = 40, after = state).page

        assertTrue("300" in page.data.map { it.key })
        assertEquals(new.indexOf(page.data.first().key), page.itemsBefore)
    }

    @Test fun without_that_channel_it_opens_at_the_nearest_one_left() = runBlocking {
        val old = (0 until 500).map { "$it" }
        refresh(*old.toTypedArray())
        val state = stateAround(anchor = 300)

        refresh(*((0 until 200).map { "new$it" } + (old - "300")).toTypedArray())
        val page = open(Shelf.All, size = 40, after = state).page

        assertTrue("301" in page.data.map { it.key })
    }

    @Test fun a_page_from_another_list_is_refused() = runBlocking {
        val keys = (0 until 60).map { "$it" }
        refresh(*keys.toTypedArray())
        val opened = open(Shelf.All, size = 20)

        // Now the next page would repeat a channel of the first one, which no list can show.
        refresh(*(listOf("new") + keys).toTypedArray())
        val next = opened.source.load(LoadParams.Append(opened.page.nextKey!!, 20, true))

        assertTrue("$next", next is LoadResult.Invalid)
    }

    /** In the end, because a list that is not told of a change has nothing to wait for. */
    private suspend fun assertNotTold(shelf: Shelf, others: Shelf, change: suspend () -> Unit) {
        val source = open(shelf).source
        val other = open(others).source
        val told = CompletableFuture<Unit>()
        other.registerInvalidatedCallback { told.complete(Unit) }

        change()

        told.get(5, TimeUnit.SECONDS)
        assertFalse("$shelf", source.invalid)
    }

    @Test fun a_favorite_or_a_watch_leaves_the_other_lists_alone() = runBlocking {
        refresh("a", "b", "c")
        for (shelf in listOf(Shelf.All, Shelf.Of("news"), Shelf.Recent)) {
            assertNotTold(shelf, Shelf.Favorites) { library.setFavorite(ID, LIVE, "a", shelf != Shelf.Of("news")) }
        }
        for ((at, shelf) in listOf(Shelf.All, Shelf.Of("news"), Shelf.Favorites).withIndex()) {
            assertNotTold(shelf, Shelf.Recent) { watch("a", at = at.toLong()) }
        }
    }

    @Test fun a_change_makes_the_list_load_again() = runBlocking {
        refresh("a", "b")
        val changes: List<Pair<Shelf, suspend () -> Unit>> = listOf(
            Shelf.All to { hide("news") },
            Shelf.All to { refresh("a", "b") },
            Shelf.Of("news") to { refresh("a", "b") },
            Shelf.Favorites to { favorite("a") },
            Shelf.Favorites to { refresh("a", "b") },
            Shelf.Recent to { watch("a", at = 1) },
            Shelf.Recent to { refresh("a", "b") },
        )
        for ((shelf, change) in changes) {
            val source = open(shelf).source
            val invalid = CompletableFuture<Unit>()
            source.registerInvalidatedCallback { invalid.complete(Unit) }
            assertFalse("$shelf", source.invalid)

            change()

            invalid.get(5, TimeUnit.SECONDS)
        }
    }

    // The channel before and after

    private suspend fun neighbor(shelf: Shelf, key: String, step: Int, lastPlace: Int = 0): String? =
        library.neighbor(ID, LIVE, shelf, key, step, lastPlace)?.let { "${it.item.key}@${it.place}" }

    @Test fun neighbors_are_those_of_the_same_list_and_go_around() = runBlocking {
        refresh("a", "b", "c", "d", "e") { if (it in "bd") "sport" else "news" }
        favorite("e", "a", "c")
        watch("a", at = 1)
        watch("d", at = 2)

        assertEquals(listOf("b@1", "a@0"), listOf(neighbor(Shelf.All, "a", 1), neighbor(Shelf.All, "e", 1)))
        assertEquals("e@4", neighbor(Shelf.All, "a", -1))
        assertEquals("d@1", neighbor(Shelf.Of("sport"), "b", 1))
        assertEquals("d@1", neighbor(Shelf.Of("sport"), "b", -1))
        assertEquals("a@1", neighbor(Shelf.Favorites, "e", 1))
        assertEquals("c@2", neighbor(Shelf.Favorites, "e", -1))
        assertEquals("a@1", neighbor(Shelf.Recent, "d", 1))
    }

    @Test fun neighbors_skip_hidden_categories_in_all() = runBlocking {
        refresh("a", "b", "c") { if (it == "b") "sport" else "news" }
        hide("sport")

        assertEquals("c@1", neighbor(Shelf.All, "a", 1))
    }

    @Test fun neighbors_are_found_far_beyond_a_page() = runBlocking {
        refresh(*(0 until 2_000).map { "$it" }.toTypedArray())

        assertEquals("1501@1501", neighbor(Shelf.All, "1500", 1))
        assertEquals("1999@1999", neighbor(Shelf.All, "0", -1))
    }

    @Test fun a_channel_that_left_the_list_has_the_neighbors_it_had() = runBlocking {
        refresh("a", "c", "d")
        favorite("a", "c")

        // Both were at place 1, between "a" and "c".
        for (shelf in listOf(Shelf.All, Shelf.Favorites)) {
            assertEquals("c@1", neighbor(shelf, "gone", 1, lastPlace = 1))
            assertEquals("a@0", neighbor(shelf, "gone", -1, lastPlace = 1))
        }
        assertNull(library.placeOn(ID, LIVE, Shelf.All, "gone"))
        assertNull(library.placeOn(ID, LIVE, Shelf.Of("sport"), "a"))
        assertEquals(1, library.placeOn(ID, LIVE, Shelf.All, "c"))
        assertEquals(1, library.placeOn(ID, LIVE, Shelf.Favorites, "c"))
    }

    @Test fun neighbors_in_an_older_order_skip_what_is_gone() = runBlocking {
        refresh("a", "b", "c", "d")
        listOf("a", "b", "c", "d", "x").forEachIndexed { at, key -> watch(key, at = at + 1L) }
        val order = listOf("a", "x", "b", "c", "d")
        suspend fun next(key: String, step: Int) = library.recentNeighbor(order, ID, LIVE, key, step)?.key

        assertEquals(listOf("b", "d", "a"), listOf(next("a", 1), next("a", -1), next("b", -1)))
        // Also from one that is gone itself.
        assertEquals("b", next("x", 1))
        library.removeRecent(ID, LIVE, "b")
        assertEquals("c", next("a", 1))
        listOf("c", "d").forEach { library.removeRecent(ID, LIVE, it) }
        assertNull(next("a", 1))
    }

    @Test fun an_empty_list_has_no_neighbors() = runBlocking {
        refresh("a")

        assertNull(neighbor(Shelf.Favorites, "a", 1))
        assertNull(neighbor(Shelf.Of("sport"), "a", 1))
    }
}
