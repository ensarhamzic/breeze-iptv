package io.github.ensarhamzic.breeze.ui.search

import android.os.Looper
import androidx.lifecycle.viewModelScope
import androidx.room.RoomRawQuery
import io.github.ensarhamzic.breeze.data.db.CatalogDao
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.data.db.ItemType.LIVE
import io.github.ensarhamzic.breeze.data.db.ItemType.MOVIE
import io.github.ensarhamzic.breeze.ui.TestApp
import io.github.ensarhamzic.breeze.ui.channel
import io.github.ensarhamzic.breeze.ui.movie
import io.github.ensarhamzic.breeze.ui.series
import io.github.ensarhamzic.breeze.ui.waitUntil
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class SearchViewModelTest {
    @get:Rule val folder = TemporaryFolder()

    private lateinit var app: TestApp

    @Before fun open() {
        app = TestApp(folder.root)
    }

    @After fun close() = app.close()

    /** Counts the questions to the database, and lets the first of them wait for [hold]. */
    private inner class Watched(private val hold: CompletableDeferred<Unit>? = null) : CatalogDao by app.db.catalogDao() {
        val asked = CopyOnWriteArrayList<Unit>()

        override suspend fun items(query: RoomRawQuery): List<Item> {
            asked += Unit
            if (asked.size == 1) hold?.await()
            return app.db.catalogDao().items(query)
        }
    }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)

    /** Everything that was shown, in order. */
    private fun SearchViewModel.seen() = CopyOnWriteArrayList<SearchResults?>().also { seen ->
        viewModelScope.launch { results.collect { seen += it } }
    }

    private fun SearchViewModel.await(query: String, condition: (SearchResults) -> Boolean = { true }): SearchResults {
        waitUntil(query) {
            pass(20)
            results.value?.let { it.query == query && condition(it) } == true
        }
        return results.value!!
    }

    private fun SearchViewModel.find(query: String): SearchResults {
        search(query)
        return await(query)
    }

    private fun names(items: List<Item>) = items.map { it.name }

    @Test fun new_letter_cancels_old_search() {
        app.playlistWith(listOf(channel("1", name = "Sport"), channel("2", name = "Spy")))
        val hold = CompletableDeferred<Unit>()
        val catalog = Watched(hold)
        val model = app.search(catalog)
        val seen = model.seen()
        model.search("sp")
        waitUntil("the first search") {
            pass(20)
            catalog.asked.isNotEmpty()
        }
        model.search("spo")
        assertEquals(listOf("Sport"), names(model.await("spo").live))
        hold.complete(Unit)
        repeat(20) {
            Thread.sleep(5)
            pass(20)
        }
        assertEquals(listOf(null, "spo"), seen.map { it?.query })
        assertEquals("One for the old, three for the new", 4, catalog.asked.size)
    }

    @Test fun letters_typed_quickly_are_one_search() {
        app.playlistWith(listOf(channel("1", name = "Sport")))
        val catalog = Watched()
        val model = app.search(catalog)
        model.find("x")
        val before = catalog.asked.size
        for (text in listOf("s", "sp", "spo")) {
            model.search(text)
            pass(40)
        }
        model.await("spo")
        assertEquals(before + 3, catalog.asked.size)
    }

    @Test fun blank_query_shows_nothing() {
        app.playlistWith(listOf(channel("1", name = "Sport")))
        val model = app.search()
        assertNull(model.results.value)
        model.find("sport")
        model.search("   ")
        waitUntil("nothing") { model.results.value == null }
        pass(500)
        assertNull(model.results.value)
    }

    @Test fun old_results_stay_until_the_new_ones_are_there() {
        app.playlistWith(listOf(channel("1", name = "Sport")))
        val model = app.search()
        val seen = model.seen()
        model.find("s")
        model.find("sp")
        assertEquals(listOf(null, "s", "sp"), seen.map { it?.query })
    }

    @Test fun a_space_at_the_end_is_not_a_new_search() {
        app.playlistWith(listOf(channel("1", name = "Sport")))
        val model = app.search()
        val first = model.find("sport")
        model.search("sport ")
        pass(500)
        assertEquals(first, model.results.value)
    }

    @Test fun finds_all_three_types_without_accents() {
        app.playlistWith(
            listOf(channel("1", name = "Šport Klub"), channel("2", name = "News"), movie("1", name = "SPORT day"), series("1", name = "Šport")),
        )
        val found = app.search().find("sport")
        assertEquals(listOf("Šport Klub"), names(found.live))
        assertEquals(listOf("SPORT day"), names(found.movies))
        assertEquals(listOf("Šport"), names(found.series))
    }

    @Test fun hidden_categories_stay_out_from_the_moment_they_are_hidden() {
        val id = app.playlistWith(
            listOf(channel("1", "News", name = "Sport 1"), channel("2", "Adult", name = "Sport 2"), movie("1", "Adult", name = "Sport 3")),
        )
        val model = app.search()
        assertEquals(2, model.find("sport").live.size)
        runBlocking { app.db.libraryDao().setHidden(id, LIVE, "Adult", true) }
        val found = model.await("sport") { it.live.size == 1 }
        assertEquals(listOf("Sport 1"), names(found.live))
        assertEquals("Only that type is hidden", 1, found.movies.size)
    }

    @Test fun only_the_active_playlist_is_searched() {
        val first = app.playlistWith(listOf(channel("1", name = "Sport first")))
        val second = app.playlistWith(listOf(channel("1", name = "Sport second")))
        runBlocking { app.playlists.select(first) }
        val model = app.search()
        assertEquals(listOf("Sport first"), names(model.find("sport").live))
        val seen = model.seen()
        runBlocking { app.playlists.select(second) }
        model.await("sport") { names(it.live) == listOf("Sport second") }
        assertEquals("Not one of the other playlist for a moment", listOf(first, null, second), seen.map { it?.live?.first()?.playlistId })
    }

    @Test fun results_follow_a_refresh() {
        val id = app.playlistWith(listOf(channel("1", name = "Sport")))
        val model = app.search()
        model.find("sport")
        runBlocking { app.replace(id, listOf(channel("1", name = "Sport"), channel("2", name = "Sport 2"))) }
        model.await("sport") { it.live.size == 2 }
    }

    @Test fun no_more_than_two_hundred_of_a_type() {
        app.playlistWith(List(250) { channel("$it", name = "Sport $it") } + movie("1", name = "Sport"))
        val found = app.search().find("sport")
        assertEquals(200, found.live.size)
        assertEquals(1, found.movies.size)
    }

    @Test fun categories_are_known_by_type() {
        app.playlistWith(listOf(channel("1", "News"), movie("1", "Drama")))
        val model = app.search()
        waitUntil("the categories") { model.categories.value.size == 2 }
        assertEquals("News", model.categories.value[LIVE to "News"])
        assertNull(model.categories.value[MOVIE to "News"])
    }
}
