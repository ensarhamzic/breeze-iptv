package io.github.ensarhamzic.breeze.ui.live

import android.os.Looper
import androidx.lifecycle.viewModelScope
import androidx.paging.testing.asSnapshot
import io.github.ensarhamzic.breeze.data.db.CategoryCount
import io.github.ensarhamzic.breeze.data.db.GuideDao
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.data.db.ItemType.LIVE
import io.github.ensarhamzic.breeze.data.db.Programme
import io.github.ensarhamzic.breeze.data.db.Shelf
import io.github.ensarhamzic.breeze.data.db.Watch
import io.github.ensarhamzic.breeze.data.db.items
import io.github.ensarhamzic.breeze.data.db.nowNextOn
import io.github.ensarhamzic.breeze.data.db.streamGuideId
import io.github.ensarhamzic.breeze.data.refresh.RefreshState
import io.github.ensarhamzic.breeze.data.refresh.Shrunk
import io.github.ensarhamzic.breeze.data.xtream.LoadError
import io.github.ensarhamzic.breeze.ui.HOUR
import io.github.ensarhamzic.breeze.ui.Held
import io.github.ensarhamzic.breeze.ui.NOW
import io.github.ensarhamzic.breeze.ui.TestApp
import io.github.ensarhamzic.breeze.ui.account
import io.github.ensarhamzic.breeze.ui.channel
import io.github.ensarhamzic.breeze.ui.response
import io.github.ensarhamzic.breeze.ui.waitUntil
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

private const val MINUTE = 60_000L

@RunWith(RobolectricTestRunner::class)
class LiveViewModelTest {
    @get:Rule val folder = TemporaryFolder()

    private lateinit var app: TestApp
    @Volatile private var now = NOW

    @Before fun open() {
        app = TestApp(folder.root)
    }

    @After fun close() = app.close()

    private fun model(guide: GuideDao = app.db.guideDao()) = app.live(guide) { now }

    /** As after the app was closed. */
    private fun again(old: LiveViewModel): LiveViewModel {
        old.viewModelScope.cancel()
        return model()
    }

    private fun LiveViewModel.await(what: String, condition: (ShelfState) -> Boolean): ShelfState {
        waitUntil(what) { state.value?.let(condition) == true }
        return state.value!!
    }

    private fun LiveViewModel.awaitShelf(shelf: Shelf) = await("$shelf") { it.shelf == shelf }

    /** Virtual time of the main thread, where the ViewModel waits. */
    private fun pass(milliseconds: Long) {
        now += milliseconds
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(milliseconds))
    }

    private val threeCategories = listOf(channel("1", "News"), channel("2", "Kids"), channel("3", "Kids"), channel("4", "Music"))

    private fun watch(id: Long, key: String, at: Long) = runBlocking {
        app.db.libraryDao().recordWatch(Watch(id, LIVE, key, positionMs = 0, durationMs = 0, watchedAt = at))
    }

    private fun keys(id: Long, shelf: Shelf): List<String> = runBlocking {
        val library = app.db.libraryDao()
        androidx.paging.Pager(androidx.paging.PagingConfig(50)) { library.items(id, LIVE, shelf) }.flow.asSnapshot().map { it.key }
    }

    // The shelf

    @Test fun begins_with_all_channels() {
        app.playlistWith(threeCategories)

        val state = model().awaitShelf(Shelf.All)

        assertEquals(4, state.count)
        assertEquals(listOf("News", "Kids", "Music"), state.shelves.categories.map { it.name })
    }

    @Test fun reopens_last_shelf() {
        val first = app.playlistWith(threeCategories)
        var live = model()
        live.awaitShelf(Shelf.All)
        live.open(Shelf.Of("Kids"))
        assertEquals(2, live.awaitShelf(Shelf.Of("Kids")).count)

        live = again(live)
        live.awaitShelf(Shelf.Of("Kids"))

        val second = app.playlistWith(threeCategories)
        live.await("the other playlist") { it.playlist.id == second && it.shelf == Shelf.All }
        live.open(Shelf.Favorites)
        live.awaitShelf(Shelf.Favorites)
        runBlocking { app.playlists.select(first) }
        live.await("back to the first") { it.playlist.id == first && it.shelf == Shelf.Of("Kids") }
    }

    @Test fun a_category_that_is_gone_opens_all() {
        val id = app.playlistWith(threeCategories)
        val live = model()
        live.awaitShelf(Shelf.All)
        live.open(Shelf.Of("Kids"))
        live.awaitShelf(Shelf.Of("Kids"))

        runBlocking { app.replace(id, listOf(channel("1", "News"))) }

        live.awaitShelf(Shelf.All)
        // Written down, or the list would change by itself when the category returns.
        waitUntil("forgotten") { runBlocking { app.settings.shelf(id, LIVE).first() } == Shelf.All }
        runBlocking { app.replace(id, threeCategories) }
        assertEquals(Shelf.All, live.await("the category returns") { it.count == 4 }.shelf)
    }

    @Test fun a_category_that_was_hidden_opens_all() {
        val id = app.playlistWith(threeCategories)
        runBlocking {
            app.settings.setShelf(id, LIVE, Shelf.Of("Kids"))
            app.db.libraryDao().setHidden(id, LIVE, "Kids", true)
        }

        assertEquals(2, model().awaitShelf(Shelf.All).count)
    }

    @Test fun a_category_that_is_gone_opens_all_even_if_that_cannot_be_saved() {
        val id = app.playlistWith(threeCategories)
        runBlocking { app.settings.setShelf(id, LIVE, Shelf.Of("Gone")) }
        app.settingsFull = true

        val live = model()

        assertEquals(4, live.awaitShelf(Shelf.All).count)
        // Nobody asked for anything.
        assertNull(live.notSaved.value)
        app.settingsFull = false
        live.open(Shelf.Of("Kids"))
        live.awaitShelf(Shelf.Of("Kids"))
    }

    @Test fun what_cannot_be_saved_is_said_and_nothing_stops() {
        val id = app.playlistWith(threeCategories)
        watch(id, "1", 1)
        val live = model()
        val kids = live.awaitShelf(Shelf.All).shelves.category("Kids")!!
        app.makeFull("Favorite")
        app.makeFull("HiddenCategory")
        app.settingsFull = true
        val item = channel("1").copy(playlistId = id)

        for (action in listOf({ live.setFavorite(item, true) }, { live.hide(kids) }, { live.open(Shelf.Favorites) })) {
            action()
            waitUntil("said") { live.notSaved.value != null }
            live.notSavedShown(live.notSaved.value!!)
            assertNull(live.notSaved.value)
        }

        // Only remembering it for the next start failed.
        live.awaitShelf(Shelf.Favorites)
        assertEquals(Shelf.All, runBlocking { app.settings.shelf(id, LIVE).first() })
        assertNull(live.undo.value)
        live.removeRecent(item)
        live.await("still works") { it.shelves.recent == 0 }
    }

    @Test fun a_shelf_that_cannot_be_saved_belongs_to_its_playlist() {
        val first = app.playlistWith(threeCategories)
        val second = app.playlistWith(threeCategories)
        val live = model()
        live.await("the second") { it.playlist.id == second }
        app.settingsFull = true
        live.open(Shelf.Of("Kids"))
        live.awaitShelf(Shelf.Of("Kids"))
        waitUntil("said") { live.notSaved.value != null }
        app.settingsFull = false

        runBlocking { app.playlists.select(first) }
        live.await("the first") { it.playlist.id == first && it.shelf == Shelf.All }
        runBlocking { app.playlists.select(second) }

        live.await("back") { it.playlist.id == second && it.shelf == Shelf.Of("Kids") }
    }

    @Test fun a_category_that_returns_does_not_open_by_itself_with_full_storage() {
        val id = app.playlistWith(threeCategories)
        val live = model()
        live.awaitShelf(Shelf.All)
        live.open(Shelf.Of("Kids"))
        live.awaitShelf(Shelf.Of("Kids"))
        waitUntil("saved") { runBlocking { app.settings.shelf(id, LIVE).first() } == Shelf.Of("Kids") }
        app.settingsFull = true

        runBlocking { app.replace(id, listOf(channel("1", "News"))) }
        live.awaitShelf(Shelf.All)
        runBlocking { app.replace(id, threeCategories) }

        assertEquals(Shelf.All, live.await("the category returns") { it.shelves.all == 4 }.shelf)
    }

    @Test fun an_empty_playlist_does_not_forget_the_shelf() {
        val id = app.playlistWith(emptyList(), updatedAt = null)
        runBlocking { app.settings.setShelf(id, LIVE, Shelf.Of("Kids")) }
        val live = model()
        live.awaitShelf(Shelf.All)

        runBlocking { app.replace(id, threeCategories) }

        live.awaitShelf(Shelf.Of("Kids"))
    }

    // Hiding

    @Test fun hiding_the_open_category_goes_to_all_and_undo_returns() {
        val id = app.playlistWith(threeCategories)
        val live = model()
        live.awaitShelf(Shelf.All)
        live.open(Shelf.Of("Kids"))
        val kids = live.awaitShelf(Shelf.Of("Kids")).shelves.category("Kids")!!

        live.hide(kids)

        live.await("hidden") { it.shelf == Shelf.All && it.count == 2 }
        waitUntil("the offer") { live.undo.value != null }
        assertEquals("Kids", live.undo.value!!.name)

        live.undo(live.undo.value!!)

        live.await("back") { it.shelf == Shelf.Of("Kids") && it.count == 2 && it.shelves.hidden.isEmpty() }
        assertNull(live.undo.value)
        assertEquals(Shelf.Of("Kids"), runBlocking { app.settings.shelf(id, LIVE).first() })
    }

    @Test fun hiding_another_category_stays_here() {
        app.playlistWith(threeCategories)
        val live = model()
        live.awaitShelf(Shelf.All)
        live.open(Shelf.Of("Music"))
        val state = live.awaitShelf(Shelf.Of("Music"))

        live.hide(state.shelves.category("Kids")!!)
        waitUntil("the offer") { live.undo.value != null }
        live.undo(live.undo.value!!)

        val end = live.await("shown again") { it.shelves.hidden.isEmpty() && it.shelves.all == 4 }
        assertEquals(Shelf.Of("Music"), end.shelf)
    }

    @Test fun a_hidden_category_can_be_shown_again() {
        app.playlistWith(threeCategories)
        val live = model()
        live.hide(live.awaitShelf(Shelf.All).shelves.category("Kids")!!)
        val hidden = live.await("hidden") { it.shelves.hidden.isNotEmpty() }.shelves.hidden.single()

        live.show(hidden)

        live.await("shown") { it.shelves.hidden.isEmpty() && it.count == 4 }
    }

    // Favorites and recently watched

    @Test fun undo_puts_a_removed_channel_back_in_its_place() {
        val id = app.playlistWith(threeCategories)
        for ((key, at) in listOf("1" to 1L, "2" to 2L, "3" to 3L)) watch(id, key, at)
        val live = model()
        live.awaitShelf(Shelf.All)

        live.removeRecent(channel("2").copy(playlistId = id))
        waitUntil("removed") { keys(id, Shelf.Recent) == listOf("3", "1") && live.undo.value != null }
        assertEquals("Channel 2", live.undo.value!!.name)
        live.undo(live.undo.value!!)

        waitUntil("back") { keys(id, Shelf.Recent) == listOf("3", "2", "1") }
    }

    @Test fun an_old_offer_does_not_take_a_new_one_away() {
        val id = app.playlistWith(threeCategories)
        watch(id, "1", 1)
        watch(id, "2", 2)
        val live = model()
        live.awaitShelf(Shelf.All)
        live.removeRecent(channel("1").copy(playlistId = id))
        waitUntil("first") { live.undo.value?.name == "Channel 1" }
        val old = live.undo.value!!
        live.removeRecent(channel("2").copy(playlistId = id))
        waitUntil("second") { live.undo.value?.name == "Channel 2" }

        live.undoExpired(old)

        assertEquals("Channel 2", live.undo.value?.name)
    }

    @Test fun favorites_are_known() {
        val id = app.playlistWith(threeCategories)
        val live = model()
        live.awaitShelf(Shelf.All)
        val item = channel("2").copy(playlistId = id)

        live.setFavorite(item, true)
        live.await("counted") { it.shelves.favorites == 1 }
        waitUntil("known") { live.favorites.value == setOf("2") }

        live.setFavorite(item, false)
        waitUntil("gone") { live.favorites.value.isEmpty() }
    }

    private fun reordering(id: Long): LiveViewModel {
        runBlocking { for (key in listOf("1", "2", "3", "4")) app.db.libraryDao().setFavorite(id, LIVE, key, true) }
        val live = model()
        live.awaitShelf(Shelf.All)
        live.open(Shelf.Favorites)
        live.awaitShelf(Shelf.Favorites)
        live.startReordering()
        waitUntil("started") { live.reordering.value != null }
        return live
    }

    private fun LiveViewModel.order() = reordering.value?.map(Item::key)

    @Test fun a_new_order_is_saved_when_done() {
        val id = app.playlistWith(threeCategories)
        val live = reordering(id)

        live.move(0, 2)
        live.move(3, 0)
        assertEquals(listOf("4", "2", "3", "1"), live.order())
        live.finishReordering()

        waitUntil("finished") { live.reordering.value == null }
        assertEquals(listOf("4", "2", "3", "1"), keys(id, Shelf.Favorites))
    }

    @Test fun a_refresh_does_not_disturb_reordering() {
        val id = app.playlistWith(threeCategories)
        val live = reordering(id)
        live.move(0, 3)

        // "3" goes away and comes back.
        runBlocking { app.replace(id, listOf(channel("4"), channel("new"), channel("1"), channel("2"))) }
        live.await("the new list") { it.shelves.favorites == 3 }
        assertEquals(listOf("2", "3", "4", "1"), live.order())
        live.move(2, 0)
        live.finishReordering()
        waitUntil("finished") { live.reordering.value == null }

        assertEquals(listOf("4", "2", "1"), keys(id, Shelf.Favorites))
        runBlocking { app.replace(id, threeCategories) }
        assertEquals(listOf("4", "2", "3", "1"), keys(id, Shelf.Favorites))
    }

    @Test fun favorites_of_another_playlist_do_not_open_for_reordering() {
        val second = app.playlistWith(threeCategories)
        val first = app.playlistWith(threeCategories)
        runBlocking { app.db.libraryDao().setFavorite(first, LIVE, "1", true) }
        val live = model()
        live.await("the first") { it.playlist.id == first }
        waitUntil("the login") { live.urls.value != null }
        val urls = live.urls.value
        val busy = CountDownLatch(1)
        val done = CountDownLatch(1)
        // The database has one connection here, so reading waits for this.
        val holding = Thread {
            app.db.runInTransaction { busy.countDown(); done.await(10, TimeUnit.SECONDS) }
        }.apply { start() }
        busy.await()

        live.startReordering()
        runBlocking { app.playlists.select(second) }
        waitUntil("the switch") { live.urls.value !== urls }
        done.countDown()
        holding.join()
        live.await("the second") { it.playlist.id == second }
        pass(1_000)

        assertNull(live.reordering.value)
    }

    @Test fun moving_outside_the_list_does_nothing() {
        val live = reordering(app.playlistWith(threeCategories))

        live.move(0, -1)
        live.move(3, 4)

        assertEquals(listOf("1", "2", "3", "4"), live.order())
    }

    // The guide

    /** Remembers what was asked for. */
    private inner class CountingGuide(private val real: GuideDao = app.db.guideDao()) : GuideDao by real {
        val asked = CopyOnWriteArrayList<Set<String>>()

        override fun around(playlistId: Long, epgIds: List<String>, at: Long): Flow<List<Programme>> {
            asked += epgIds.toSet()
            return real.around(playlistId, epgIds, at)
        }
    }

    private fun programme(id: Long, epgId: String, start: Long, stop: Long, title: String) =
        app.db.openHelper.writableDatabase.execSQL(
            "INSERT INTO Programme (playlistId, epgId, start, stop, title) VALUES (?, ?, ?, ?, ?)",
            arrayOf<Any>(id, epgId, start, stop, title),
        )

    /** The channels with these keys are on the screen, each with the same guide id. */
    private fun LiveViewModel.showing(id: Long, vararg keys: String) =
        showing(keys.map { channel(it, epgId = it).copy(playlistId = id) })

    private fun LiveViewModel.title(key: String) = guide.value.programmes[key]?.now?.title

    @Test fun the_guide_is_asked_once_for_what_is_visible_after_scrolling() {
        val id = app.playlistWith(threeCategories)
        for (key in listOf("a", "b", "c", "d")) programme(id, key, NOW - HOUR, NOW + HOUR, "On $key")
        val dao = CountingGuide()
        val live = model(dao)
        live.awaitShelf(Shelf.All)
        live.viewModelScope.launch { live.guide.collect {} }

        live.showing(id, "a", "b")
        pass(50)
        live.showing(id, "b", "c")
        pass(50)
        live.showing(id, "c", "d")
        assertEquals(emptyList<Any>(), dao.asked)
        pass(200)

        waitUntil("the guide") { live.title("d") == "On d" }
        assertEquals(listOf(setOf("c", "d", streamGuideId("c"), streamGuideId("d"))), dao.asked)
        assertNull(live.title("a"))
    }

    @Test fun the_guide_moves_on_every_minute_while_somebody_looks() {
        val id = app.playlistWith(threeCategories)
        programme(id, "a", NOW - HOUR, NOW + MINUTE, "First")
        programme(id, "a", NOW + MINUTE, NOW + HOUR, "Second")
        now = NOW + 20_000
        val dao = CountingGuide()
        val live = model(dao)
        live.awaitShelf(Shelf.All)
        val looking = live.viewModelScope.launch { live.guide.collect {} }
        live.showing(id, "a")
        pass(1_000)
        waitUntil("the first") { live.title("a") == "First" }

        // To the full minute, not a minute from when it began.
        pass(39_000)
        waitUntil("the second") { live.title("a") == "Second" }
        assertEquals(NOW + MINUTE, live.guide.value.at)
        assertEquals(2, dao.asked.size)

        looking.cancel()
        shadowOf(Looper.getMainLooper()).idle()
        pass(10 * MINUTE)
        assertEquals(2, dao.asked.size)
    }

    private val short = {
        response(
            "{\"epg_listings\":[{\"title\":\"Short\",\"start_timestamp\":${(NOW - HOUR) / 1_000},\"stop_timestamp\":${(NOW + HOUR) / 1_000}}]}",
        )
    }

    @Test fun visible_channels_without_a_program_are_asked_about_once_the_list_stands_still() {
        val id = app.playlistWith(threeCategories)
        programme(id, "a", NOW - HOUR, NOW + HOUR, "On a")
        app.reply = short
        app.fillsGaps = true
        val live = model()
        live.awaitShelf(Shelf.All)
        live.viewModelScope.launch { live.guide.collect {} }

        repeat(4) {
            live.showing(id, "x$it", "a")
            pass(400)
        }
        live.showing(id, "a", "b")
        pass(490)
        Thread.sleep(100)
        assertEquals(emptyList<String>(), app.requests)
        pass(20)

        waitUntil("the program") { live.title("b") == "Short" }
        assertEquals("On a", live.title("a"))
        assertEquals(listOf("get_short_epg"), app.requests)
    }

    @Test fun nothing_more_is_asked_once_the_list_moves() {
        val id = app.playlistWith(threeCategories)
        val answer = Held(short())
        app.reply = { answer() }
        app.fillsGaps = true
        val live = model()
        live.awaitShelf(Shelf.All)
        live.viewModelScope.launch { live.guide.collect {} }
        live.showing(id, "a", "b", "c", "d")
        pass(500)
        waitUntil("two at a time") { app.requests.size == 2 }

        live.showing(id, "x", "y")
        answer.release()
        val asked = { runBlocking { app.db.guideDao().nowNextOn(listOf("a", "b").map { channel(it).copy(playlistId = id) }, NOW).first() } }
        waitUntil("what was asked is kept") { asked().values.all { it.now?.title == "Short" } }
        pass(490)
        Thread.sleep(100)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(2, app.requests.size)

        pass(20)
        waitUntil("the new ones") { live.title("x") == "Short" && live.title("y") == "Short" }
        assertEquals(4, app.requests.size)
    }

    @Test fun a_minute_that_begins_while_the_list_moves_asks_nothing() {
        val id = app.playlistWith(threeCategories)
        programme(id, "a", NOW - HOUR, NOW + MINUTE, "First")
        now = NOW + 58_000
        app.reply = short
        app.fillsGaps = true
        val live = model()
        live.awaitShelf(Shelf.All)
        live.viewModelScope.launch { live.guide.collect {} }
        live.showing(id, "a")
        pass(1_000)
        waitUntil("the first") { live.title("a") == "First" }

        repeat(8) {
            live.showing(id, "a", "x$it")
            pass(400)
            Thread.sleep(20)
        }
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(emptyList<String>(), app.requests)
    }

    @Test fun nothing_is_asked_while_nobody_looks() {
        val id = app.playlistWith(threeCategories)
        app.reply = short
        app.fillsGaps = true
        val live = model()
        live.awaitShelf(Shelf.All)

        live.showing(id, "b")
        pass(5_000)
        Thread.sleep(100)

        assertEquals(emptyList<String>(), app.requests)
    }

    // Loading

    @Test fun channels_appear_while_movies_are_still_loading() {
        val id = app.playlistWith(emptyList(), updatedAt = null)
        val movies = Held(response("[]"))
        app.reply = {
            when (app.requests.last()) {
                "account" -> account()
                "get_live_streams" -> response("""[{"stream_id":1,"name":"One"}]""")
                "get_vod_categories" -> movies()
                else -> response("[]")
            }
        }
        val live = model()
        live.awaitShelf(Shelf.All)

        live.refresh()

        val state = live.await("the channels") { it.count == 1 }
        assertTrue(state.isLoading)
        live.viewModelScope.launch { live.loaded.collect {} }
        waitUntil("the count") { live.loaded.value == 1 }
        assertEquals(listOf(id), app.loads)
        movies.release()
        live.await("the end") { !it.isLoading && it.playlist.updatedAt != null }
    }

    @Test fun counting_does_not_change_the_screen() {
        app.playlistWith(threeCategories)
        val streams = (1..4_000).joinToString(",", "[", "]") { """{"stream_id":$it,"name":"One"}""" }
        app.reply = {
            when (app.requests.last()) {
                "account" -> account()
                "get_live_streams" -> response(streams).newBuilder().throttleBody(20_000, 250, TimeUnit.MILLISECONDS).build()
                else -> response("[]")
            }
        }
        val live = model()
        live.awaitShelf(Shelf.All)
        val states = ArrayList<ShelfState>()
        val counts = LinkedHashSet<Int?>()
        live.viewModelScope.launch { live.state.collect { it?.let(states::add) } }
        live.viewModelScope.launch { live.loaded.collect(counts::add) }

        live.refresh()
        live.await("the new list") { it.count == 4_000 }

        assertTrue("$counts", counts.size > 3)
        // When it begins, and when the time of the attempt is written down. Later the new list is news.
        val seen = states.count { it.isLoading && it.count == 4 }
        assertTrue("$seen", seen <= 2)
    }

    @Test fun a_failure_from_before_the_restart_is_still_shown() {
        app.playlistWith(threeCategories, updatedAt = NOW - HOUR, lastError = "UNREACHABLE")

        val state = model().awaitShelf(Shelf.All)

        assertEquals(Notice.Failed(LoadError.UNREACHABLE, NOW - HOUR), state.notice)
    }

    @Test fun nothing_is_wrong_while_loading() {
        val playlist = runBlocking {
            app.db.catalogDao().playlist(app.playlistWith(threeCategories, lastError = "UNREACHABLE"))!!
        }

        assertNull(noticeOf(RefreshState.Loading(3), playlist))
        assertEquals(
            Notice.Failed(LoadError.EXPIRED, playlist.updatedAt),
            noticeOf(RefreshState.Failed(LoadError.EXPIRED), playlist),
        )
        assertNull(noticeOf(RefreshState.Idle, playlist.copy(lastError = "FROM_A_NEWER_VERSION")))
    }

    @Test fun a_much_smaller_list_can_be_turned_down_or_used() {
        app.playlistWith((1..10).map { channel("old$it") })
        app.reply = {
            when (app.requests.last()) {
                "account" -> account()
                "get_live_streams" -> response("""[{"stream_id":1,"name":"One"}]""")
                else -> response("[]")
            }
        }
        val live = model()
        live.awaitShelf(Shelf.All)
        val question = Notice.Smaller(listOf(Shrunk(LIVE, 10, 1)))

        live.refresh()
        live.await("the question") { it.notice == question }
        live.keepCurrentList()
        assertEquals(10, live.await("no question") { it.notice == null }.count)

        live.refresh()
        live.await("the question again") { it.notice == question }
        live.useNewList()
        live.await("the new list") { it.notice == null && it.count == 1 }
    }

    // Finding a category

    @Test fun categories_are_found_like_channels() {
        app.playlistWith(listOf(channel("1", "Šport Klub"), channel("2", "Sport HD"), channel("3", "Kids")))
        val categories = model().awaitShelf(Shelf.All).shelves.categories
        val names = CategoryNames(categories)

        assertEquals(listOf("Šport Klub", "Sport HD"), names.matching("SPORT").map { it.name })
        assertEquals(listOf("Šport Klub"), names.matching(" klub  šp ").map { it.name })
        assertEquals(emptyList<String>(), names.matching("%").map { it.name })
        assertEquals(3, names.matching(" ").size)
    }

    @Test fun the_names_of_categories_are_prepared_once() {
        val prepared = ArrayList<String>()
        val categories = (1..500).map { CategoryCount("$it", "Name $it", 1, false) }
        val names = CategoryNames(categories) { prepared += it; it.lowercase() }

        for (query in listOf("n", "na", "name 7")) names.matching(query)

        assertEquals(categories.map { it.name }, prepared - listOf("n", "na", "name 7").toSet())
    }
}
