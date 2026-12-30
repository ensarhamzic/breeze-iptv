package io.github.ensarhamzic.breeze.ui.vod

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.lifecycle.viewModelScope
import io.github.ensarhamzic.breeze.data.SettingsStore
import io.github.ensarhamzic.breeze.data.db.CatalogDao
import io.github.ensarhamzic.breeze.data.db.Episode
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.data.db.ItemType.MOVIE
import io.github.ensarhamzic.breeze.data.db.ItemType.SERIES
import io.github.ensarhamzic.breeze.data.db.Shelf
import io.github.ensarhamzic.breeze.data.m3u.M3uClient
import io.github.ensarhamzic.breeze.data.playlist.PlaylistRepository
import io.github.ensarhamzic.breeze.data.playlist.Source
import io.github.ensarhamzic.breeze.data.xtream.XtreamClient
import io.github.ensarhamzic.breeze.data.xtream.XtreamLogin
import io.github.ensarhamzic.breeze.playback.Playable
import io.github.ensarhamzic.breeze.ui.Held
import io.github.ensarhamzic.breeze.ui.NOW
import io.github.ensarhamzic.breeze.ui.TestApp
import io.github.ensarhamzic.breeze.ui.account
import io.github.ensarhamzic.breeze.ui.channel
import io.github.ensarhamzic.breeze.ui.movie
import io.github.ensarhamzic.breeze.ui.response
import io.github.ensarhamzic.breeze.ui.series
import io.github.ensarhamzic.breeze.ui.seriesInfo
import io.github.ensarhamzic.breeze.ui.waitUntil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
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

@RunWith(RobolectricTestRunner::class)
class VodViewModelTest {
    @get:Rule val folder = TemporaryFolder()

    private lateinit var app: TestApp

    /** Stands for the screen, which is what the state is read for. */
    private val watcher = Job()

    @Before fun open() {
        app = TestApp(folder.root)
    }

    @After fun close() {
        watcher.cancel()
        app.close()
    }

    private fun page(item: Item): DetailViewModel {
        val page = app.detail(item.type, item.key)
        CoroutineScope(Dispatchers.Main + watcher).launch { page.state.collect {} }
        waitUntil("the page") { page.state.value != null }
        return page
    }

    private fun DetailViewModel.loaded(): DetailState {
        waitUntil("the answer") { state.value?.asking == Asking.DONE }
        return state.value!!
    }

    private fun watch(id: Long, item: Item, seconds: Long, episode: String = "") = app.tracker.record(
        Playable(id, item.type, item.key, episode, item.name, "http://example.test:8080/x"), seconds * 1_000, 3_000_000, canSeek = true,
    )

    /** The database usually answers later, but it can also be there before the ViewModel is complete. */
    @Test fun a_tab_opens_when_everything_is_read_at_once() {
        app.playlistWith(listOf(movie("m")))
        val saved = app.saved()
        val dao = object : CatalogDao by app.db.catalogDao() {
            override fun playlists() = flowOf(saved)
        }
        val settings = SettingsStore(
            object : DataStore<Preferences> {
                override val data = flowOf(emptyPreferences())
                override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences) = emptyPreferences()
            },
        )
        val http = OkHttpClient()
        val playlists = PlaylistRepository(dao, app.box, settings, XtreamClient(http), M3uClient(http))

        val movies = VodViewModel(MOVIE, playlists, app.db.libraryDao(), settings, app.refresh, app.tracker, { _, _ -> }) { NOW }

        try {
            waitUntil("the state") { movies.state.value != null }
        } finally {
            movies.viewModelScope.cancel()
        }
    }

    @Test fun m3u_and_xtream_episodes_look_same() {
        val show = series("s")
        app.playlistWith(listOf(show))
        app.reply = { seriesInfo(2, 1) }
        val asked = page(show).loaded().seasons

        app.reply = { io.github.ensarhamzic.breeze.ui.list() }
        val id = runBlocking {
            app.playlists.add("M3U", Source.M3u("${app.address}/list.m3u")).also {
                app.replace(it, listOf(show))
                app.db.catalogDao().insertEpisodes(
                    asked.values.flatten().reversed().map { e -> e.copy(playlistId = it, url = "u${e.key}", durationSec = null) },
                )
            }
        }
        app.requests.clear()
        val stored = page(show).loaded().seasons

        assertEquals(listOf(1, 2), stored.keys.toList())
        assertEquals(listOf("101", "102"), stored.getValue(1).map { it.key })
        fun Map<Int, List<Episode>>.shown() = mapValues { (_, all) -> all.map { listOf(it.key, it.season, it.number, it.name, it.ext) } }
        assertEquals(asked.shown(), stored.shown())
        assertEquals(setOf(id), stored.values.flatten().map { it.playlistId }.toSet())
        assertEquals("Nobody is asked about an M3U list", emptyList<String>(), app.requests)
    }

    @Test fun detail_works_when_info_fails() {
        val film = movie("m", name = "Salt (2024)")
        app.playlistWith(listOf(film))
        app.reply = { response("", 500) }
        val page = page(film)
        waitUntil("the failure") { page.state.value?.asking == Asking.FAILED }

        val state = page.state.value!!
        assertNull(state.facts)
        assertEquals("Salt (2024)", state.item.name)
        assertEquals("Play still works", ToPlay(null, 0), state.main)
        assertEquals("2024", state.year)

        app.reply = { response("""{"info":{"plot":"About it.","releasedate":"2019-01-01"}}""") }
        page.load()
        assertEquals("About it.", page.loaded().facts?.plot)
        assertEquals("2019", page.state.value?.year)
    }

    @Test fun a_page_is_there_before_the_answer() {
        val film = movie("m")
        app.playlistWith(listOf(film))
        val held = Held(response("""{"info":{"plot":"About it."}}"""))
        app.reply = held
        val page = page(film)
        assertEquals("Movie m", page.state.value?.item?.name)
        assertEquals(Asking.ASKING, page.state.value?.asking)
        held.release()
        assertEquals("About it.", page.loaded().facts?.plot)
        assertEquals(listOf("get_vod_info"), app.requests)

        // The second time it is known at once, and asked again quietly.
        app.reply = { response("", 500) }
        val again = page(film)
        assertEquals("About it.", again.state.value?.facts?.plot)
        waitUntil("the second question") { app.requests.size == 2 }
        waitUntil("its end") { again.state.value?.asking != Asking.ASKING }
        assertEquals("What is known is enough", Asking.DONE, again.state.value?.asking)
    }

    private fun newLogin(id: Long) = runBlocking {
        app.reply = { account() }
        app.playlists.edit(id, "Home", Source.Xtream(XtreamLogin(app.address, "demo", "other")))
    }

    @Test fun what_an_old_login_was_told_is_forgotten() {
        val film = movie("m")
        val id = app.playlistWith(listOf(film))
        app.reply = { response("""{"info":{"plot":"About it."}}""") }
        page(film).loaded()

        newLogin(id)
        app.reply = { response("", 500) }
        val again = page(film)
        waitUntil("the failure") { again.state.value?.asking == Asking.FAILED }
        assertNull(again.state.value?.facts)
    }

    @Test fun an_open_page_asks_again_after_a_new_login() {
        val film = movie("m")
        val id = app.playlistWith(listOf(film))
        app.reply = { response("""{"info":{"plot":"About it."}}""") }
        val page = page(film)
        page.loaded()

        newLogin(id)
        app.reply = { response("""{"info":{"plot":"Another one."}}""") }
        waitUntil("the new answer") { page.state.value?.facts?.plot == "Another one." }
    }

    @Test fun another_playlist_never_gets_the_facts_of_the_one_before() {
        val film = movie("m")
        val first = app.playlistWith(listOf(film))
        app.reply = { response("""{"info":{"plot":"Of the first."}}""") }
        val page = page(film)
        page.loaded()
        app.reply = { account() }
        val second = app.playlistWith(listOf(movie("m", name = "Another film")))
        val held = Held(response("""{"info":{"plot":"Of the second."}}"""))
        app.reply = held
        runBlocking { app.playlists.select(first) }
        val seen = java.util.concurrent.CopyOnWriteArrayList<Pair<Long, String?>>()
        CoroutineScope(Dispatchers.Main + watcher).launch { page.state.collect { if (it != null) seen += it.item.playlistId to it.facts?.plot } }
        waitUntil("the first one again") { page.state.value?.let { it.item.playlistId == first && it.facts != null } == true }

        runBlocking { app.playlists.select(second) }

        waitUntil("the second one") { page.state.value?.item?.name == "Another film" }
        assertNull(page.state.value?.facts)
        held.release()
        waitUntil("its facts") { page.state.value?.facts?.plot == "Of the second." }
        assertEquals("Mixed up", emptyList<Any>(), seen.filter { (id, plot) -> plot == if (id == first) "Of the second." else "Of the first." })
    }

    @Test fun an_open_page_uses_the_new_login_for_its_pictures() {
        val film = movie("m")
        val id = app.playlistWith(listOf(film))
        app.reply = { response("{}") }
        val page = page(film)
        fun address() = page.urls.value?.xtream(MOVIE, "m", "mkv").orEmpty()
        waitUntil("the login") { "/demo/secret/" in address() }

        newLogin(id)

        waitUntil("the new login") { "/demo/other/" in address() }
    }

    @Test fun a_new_name_alone_forgets_nothing() {
        val film = movie("m")
        val id = app.playlistWith(listOf(film))
        app.reply = { response("""{"info":{"plot":"About it."}}""") }
        page(film).loaded()
        runBlocking { app.playlists.edit(id, "Other", Source.Xtream(XtreamLogin(app.address, "demo", "secret"))) }
        app.reply = Held(response("", 500))
        assertEquals("About it.", page(film).state.value?.facts?.plot)
        (app.reply as Held).release()
    }

    @Test fun a_series_without_episodes_can_be_asked_for_again() {
        val show = series("s")
        app.playlistWith(listOf(show))
        app.reply = { response("""{"info":{"plot":"About it."},"episodes":[]}""") }
        val page = page(show)
        assertEquals("About it.", page.loaded().facts?.plot)

        app.reply = { response("", 500) }
        page.load()
        waitUntil("the failure") { page.state.value?.asking == Asking.FAILED }
        assertEquals("About it.", page.state.value?.facts?.plot)
    }

    @Test fun episodes_stay_when_the_next_answer_has_none() {
        val show = series("s")
        app.playlistWith(listOf(show))
        app.reply = { seriesInfo(2) }
        page(show).loaded()

        app.reply = { response("""{"info":[],"episodes":[]}""") }
        assertEquals(2, page(show).loaded().seasons.getValue(1).size)
        app.reply = { seriesInfo(3) }
        val grown = page(show)
        waitUntil("the new episode") { grown.state.value?.seasons?.get(1)?.size == 3 }
    }

    @Test fun the_main_button_goes_on_where_it_stopped() {
        val film = movie("m")
        val id = app.playlistWith(listOf(film))
        val page = page(film)
        assertEquals(ToPlay(null, 0), page.state.value?.main)

        watch(id, film, 605)
        waitUntil("the place") { page.state.value?.main == ToPlay(null, 600_000) }
    }

    @Test fun the_season_shown_is_the_one_to_go_on_with_until_another_is_chosen() {
        val show = series("s")
        val id = app.playlistWith(listOf(show))
        app.reply = { seriesInfo(1, 2, 1) }
        val page = page(show)
        assertEquals(1, page.loaded().season)
        assertEquals("101", page.state.value?.main?.episode?.key)

        watch(id, show, 2_999, "101")
        waitUntil("the next season") { page.state.value?.let { it.season == 2 && it.main?.episode?.key == "201" } == true }
        assertTrue(page.state.value!!.watches.containsKey("101"))

        page.choose(3)
        waitUntil("the choice") { page.state.value?.season == 3 }
        watch(id, show, 600, "202")
        waitUntil("the new place") { page.state.value?.main == ToPlay(page.state.value!!.seasons.getValue(2)[1], 595_000) }
        assertEquals(3, page.state.value?.season)
    }

    @Test fun a_page_closes_when_its_movie_is_gone() {
        val film = movie("m")
        val id = app.playlistWith(listOf(film, movie("n")))
        val page = page(film)
        assertFalse(page.isGone.value)

        runBlocking { app.replace(id, listOf(movie("n"))) }

        waitUntil("the end") { page.isGone.value }
    }

    @Test fun a_favorite_of_a_page_is_one_of_its_tab() {
        val film = movie("m")
        val id = app.playlistWith(listOf(film))
        val page = page(film)
        page.setFavorite(true)
        waitUntil("the star") { page.state.value?.isFavorite == true }
        assertEquals(1, runBlocking { app.db.libraryDao().shelves(id, MOVIE).first().favorites })

        app.makeFull("Favorite")
        page.setFavorite(false)
        waitUntil("no star") { page.state.value?.isFavorite == false }
        page.setFavorite(true)
        waitUntil("the message") { page.notSaved.value }
    }

    @Test fun each_tab_has_its_own_items_and_shelf() {
        val id = app.playlistWith(listOf(channel("1"), movie("m"), movie("n", "Action"), series("s")))
        val movies = app.vod(MOVIE)
        val shows = app.vod(SERIES)
        waitUntil("both") { movies.state.value != null && shows.state.value != null }
        assertEquals(2 to 1, movies.state.value!!.count to shows.state.value!!.count)

        movies.open(Shelf.Of("Action"))
        waitUntil("the category") { movies.state.value!!.count == 1 }
        assertEquals(Shelf.All, shows.state.value!!.shelf)
        waitUntil("the memory") { runBlocking { app.settings.shelf(id, MOVIE).first() } == Shelf.Of("Action") }
    }

    @Test fun continue_watching_can_be_taken_off_and_put_back() {
        val id = app.playlistWith(listOf(movie("m"), movie("n")))
        val movies = app.vod(MOVIE)
        CoroutineScope(Dispatchers.Main + watcher).launch { movies.started.collect {} }
        watch(id, movie("m"), 600)
        watch(id, movie("n"), 900)
        fun keys() = movies.started.value.orEmpty().map { it.item.key }
        waitUntil("both") { keys() == listOf("n", "m") }

        movies.removeFromContinue(movies.started.value!!.first().item)
        waitUntil("one") { keys() == listOf("m") }
        movies.undo(movies.undo.value!!)
        waitUntil("both again") { keys() == listOf("n", "m") }
    }
}
