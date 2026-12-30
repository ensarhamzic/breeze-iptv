package io.github.ensarhamzic.breeze.ui.player

import android.os.Looper
import android.os.SystemClock
import io.github.ensarhamzic.breeze.data.Aspect
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.data.db.ItemType.LIVE
import io.github.ensarhamzic.breeze.data.db.Shelf
import io.github.ensarhamzic.breeze.data.db.Watch
import io.github.ensarhamzic.breeze.data.db.items
import io.github.ensarhamzic.breeze.data.playlist.Source
import io.github.ensarhamzic.breeze.data.xtream.XtreamLogin
import io.github.ensarhamzic.breeze.playback.FailReason
import io.github.ensarhamzic.breeze.playback.PlayState
import io.github.ensarhamzic.breeze.ui.HOUR
import io.github.ensarhamzic.breeze.ui.Held
import io.github.ensarhamzic.breeze.ui.NOW
import io.github.ensarhamzic.breeze.ui.TestApp
import io.github.ensarhamzic.breeze.ui.channel
import io.github.ensarhamzic.breeze.ui.response
import io.github.ensarhamzic.breeze.ui.waitUntil
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class PlayerViewModelTest {
    @get:Rule val folder = TemporaryFolder()

    private lateinit var app: TestApp
    private var id = 0L

    /** Stands for the screen, which is what some values are read for. */
    private val watcher = Job()

    /** Made at its first use, after the playlist: a late "no playlist is active" would close what plays. */
    private val player by lazy {
        app.player { NOW + SystemClock.uptimeMillis() }.also {
            val scope = CoroutineScope(Dispatchers.Main + watcher)
            scope.launch { it.guide.collect {} }
            scope.launch { it.isFavorite.collect {} }
        }
    }

    @Before fun open() {
        app = TestApp(folder.root)
    }

    @After fun close() {
        watcher.cancel()
        app.close()
    }

    private fun list(vararg channels: Item): List<Item> {
        id = app.playlistWith(channels.toList())
        return channels.map { it.copy(playlistId = id) }
    }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)

    private fun await(what: String, condition: () -> Boolean) = waitUntil(what) {
        pass(20)
        condition()
    }

    private fun play(channel: Item, shelf: Shelf = Shelf.All) {
        player.open(channel, shelf)
        await("${channel.key} plays") { app.stream.opens.lastOrNull()?.item?.key == channel.key && app.stream.isOpen }
    }

    /** Lets the database answer what nothing here shows, before time goes on. */
    private fun settle() = repeat(20) {
        Thread.sleep(10)
        pass(1)
    }

    private fun recent(): List<String> = runBlocking { app.db.libraryDao().shelves(id, LIVE).first().recent }.let { count ->
        if (count == 0) emptyList() else runBlocking {
            val page = app.db.libraryDao().items(id, LIVE, Shelf.Recent)
                .load(androidx.paging.PagingSource.LoadParams.Refresh(null, 10, true))
            (page as androidx.paging.PagingSource.LoadResult.Page).data.map { it.key }
        }
    }

    @Test fun the_name_is_there_before_the_picture() {
        val (one) = list(channel("1"))
        player.open(one, Shelf.All)
        assertEquals("Channel 1", player.channel.value?.name)
        await("the stream") { app.stream.isOpen }
        assertEquals("${app.address}/live/demo/secret/1.ts", app.stream.opens.single().item.url)
    }

    @Test fun a_link_from_an_m3u_list_gets_its_login_back() {
        app.reply = { io.github.ensarhamzic.breeze.ui.list() }
        id = runBlocking { app.playlists.add("M3U", Source.M3u("${app.address}/get.php?username=demo&password=secret")) }
        val hidden = runBlocking { app.playlists.streamUrls(id) }.hide("http://example.test:8080/demo/secret/1")
        assertFalse("secret" in hidden)

        play(channel("k").copy(playlistId = id, url = hidden))

        assertEquals("http://example.test:8080/demo/secret/1", app.stream.opens.single().item.url)
    }

    @Test fun every_swipe_is_one_channel_even_when_they_come_quickly() {
        val (one) = list(channel("1"), channel("2"), channel("3"), channel("4"))
        play(one)
        repeat(3) { player.zap(1) }
        await("4") { player.channel.value?.key == "4" }
        await("the stream") { app.stream.isOpen && app.stream.opens.last().item.key == "4" }
        assertEquals("Those in between are never asked for", listOf("1", "4"), app.stream.opens.map { it.item.key })
        assertEquals(1, app.stream.mostOpen)

        player.zap(1)
        await("around the end") { player.channel.value?.key == "1" }
        player.zap(-1)
        await("around the start") { player.channel.value?.key == "4" }
    }

    @Test fun swipes_stay_on_the_shelf_that_the_channel_was_opened_from() {
        val (one) = list(channel("1", "News"), channel("2", "Sport"), channel("3", "News"))
        play(one, Shelf.Of("News"))
        player.zap(1)
        await("3") { player.channel.value?.key == "3" }
    }

    @Test fun a_channel_taken_off_the_favorites_still_has_its_neighbors() {
        val (one, two, three) = list(channel("1"), channel("2"), channel("3"))
        runBlocking { listOf(one, two, three).forEach { app.db.libraryDao().setFavorite(id, LIVE, it.key, true) } }
        play(two, Shelf.Favorites)
        await("the star") { player.isFavorite.value }
        player.setFavorite(false)
        await("no star") { !player.isFavorite.value }
        player.zap(1)
        await("3") { player.channel.value?.key == "3" }
    }

    @Test fun the_only_channel_of_a_shelf_is_not_opened_again() {
        val (one) = list(channel("1"))
        play(one)
        player.zap(1)
        pass(1_000)
        assertEquals(1, app.stream.opens.size)
    }

    @Test fun a_channel_that_disappears_plays_on_until_it_is_changed() {
        val (one, two) = list(channel("1"), channel("2"), channel("3"))
        play(two)
        runBlocking { app.replace(id, listOf(one, channel("3"))) }
        pass(5_000)
        assertEquals("2", player.channel.value?.key)
        assertEquals(1, app.stream.opens.size)
        player.zap(1)
        await("3") { player.channel.value?.key == "3" }
    }

    private fun watched(vararg keys: String) = runBlocking {
        keys.forEachIndexed { i, key -> app.db.libraryDao().recordWatch(Watch(id, LIVE, key, "", 0, 0, NOW - 1_000 + i)) }
    }

    private fun zapTo(key: String, step: Int = 1) {
        player.zap(step)
        await(key) { player.channel.value?.key == key }
    }

    @Test fun recently_watched_keeps_its_order_while_it_is_watched() {
        val (_, two) = list(channel("1"), channel("2"), channel("3"), channel("4"))
        watched("3", "2", "1")
        play(two, Shelf.Recent)
        settle()
        pass(12_000)
        await("it moved to the top") { recent() == listOf("2", "1", "3") }

        zapTo("3")
        pass(12_000)
        await("this one too") { recent() == listOf("3", "2", "1") }
        zapTo("1")
        zapTo("3", -1)
        zapTo("2", -1)

        // Opened from the list again, it is the order that is seen there.
        play(two, Shelf.Recent)
        settle()
        zapTo("1")
        zapTo("3")
    }

    @Test fun a_channel_that_is_gone_from_recently_watched_is_skipped() {
        val (one, two) = list(channel("1"), channel("2"), channel("3"), channel("4"))
        watched("4", "3", "2", "1")
        play(one, Shelf.Recent)
        settle()
        runBlocking { app.db.libraryDao().removeRecent(id, LIVE, "2") }
        runBlocking { app.replace(id, listOf(one, two, channel("4"))) }
        zapTo("4")
        zapTo("1")
    }

    @Test fun the_same_channel_from_another_list_has_the_neighbors_of_that_one() {
        val (one) = list(channel("1"), channel("2"), channel("3"))
        runBlocking { listOf("2", "1", "3").forEach { app.db.libraryDao().setFavorite(id, LIVE, it, true) } }
        play(one)
        player.open(one.copy(), Shelf.Favorites)
        settle()
        await("the star") { player.isFavorite.value }
        player.setFavorite(false)
        await("no star") { !player.isFavorite.value }
        zapTo("3")
    }

    @Test fun it_knows_whether_there_is_another_channel() {
        val (one) = list(channel("1"))
        CoroutineScope(Dispatchers.Main + watcher).launch { player.hasNeighbors.collect {} }
        play(one)
        await("alone") { !player.hasNeighbors.value }
        runBlocking { app.replace(id, listOf(one, channel("2"))) }
        await("two") { player.hasNeighbors.value }
    }

    @Test fun the_button_of_a_failed_channel_tries_again_and_never_pauses() {
        app.stream.onOpen = { app.stream.fail(FailReason.REFUSED) }
        val (one) = list(channel("1"))
        player.open(one, Shelf.All)
        await("it fails") { pass(1_000); player.controller.state.value is PlayState.Failed }
        val before = app.stream.opens.size
        player.togglePlaying()
        pass(100)
        await("another try") { app.stream.opens.size > before }
        await("it fails again") { pass(1_000); player.controller.state.value is PlayState.Failed }

        app.stream.onOpen = { app.stream.ready() }
        player.controller.networkReturned()
        await("it returns") { player.controller.state.value == PlayState.Playing }
    }

    @Test fun a_watch_counts_after_ten_seconds_of_playing_and_once() {
        val (one, two) = list(channel("1"), channel("2"))
        play(one)
        pass(5_000)
        assertEquals(emptyList<String>(), recent())
        player.togglePlaying()
        pass(8_000)
        assertEquals("A pause is not watching", emptyList<String>(), recent())
        player.togglePlaying()
        await("playing") { player.controller.state.value == PlayState.Playing }
        pass(7_000)
        await("it is there") { recent() == listOf("1") }

        runBlocking { app.db.libraryDao().removeRecent(id, LIVE, "1") }
        pass(20_000)
        assertEquals("Once for each opening", emptyList<String>(), recent())

        // The time of the one before does not count for the next.
        play(two)
        pass(5_000)
        assertEquals(emptyList<String>(), recent())
        pass(7_000)
        await("2") { recent() == listOf("2") }
    }

    @Test fun opening_it_again_counts_again() {
        val (one) = list(channel("1"))
        play(one)
        pass(12_000)
        await("it is there") { recent() == listOf("1") }
        player.close()
        runBlocking { app.db.libraryDao().removeRecent(id, LIVE, "1") }
        play(one)
        pass(12_000)
        await("it is there again") { recent() == listOf("1") }
    }

    @Test fun a_lost_login_stops_what_plays_and_is_said() {
        val (one, two) = list(channel("1"), channel("2"))
        play(one)
        app.box.lost = true
        player.open(two, Shelf.All)
        await("it is said") { player.isLoginLost.value }
        assertEquals("2", player.channel.value?.key)
        assertFalse(app.stream.isOpen)

        app.box.lost = false
        play(two)
        assertFalse(player.isLoginLost.value)
    }

    @Test fun closing_stops_the_stream_for_good() {
        val (one) = list(channel("1"))
        play(one)
        player.screen.enterFullScreen()
        player.close()
        assertNull(player.channel.value)
        assertNull(player.screen.fullScreen)
        pass(1_000)
        assertFalse(app.stream.isOpen)

        // Also while it is only about to open.
        player.open(one, Shelf.All)
        player.close()
        pass(2_000)
        assertEquals(1, app.stream.opens.size)
    }

    @Test fun another_playlist_closes_the_player() {
        val (one) = list(channel("1"))
        play(one)
        val other = runBlocking { app.playlists.add("Other", Source.Xtream(XtreamLogin(app.address, "demo2", "secret2"))) }
        assertEquals(other, app.activeId())
        await("it closes") { player.channel.value == null && !app.stream.isOpen }
    }

    @Test fun the_guide_is_that_of_the_channel() {
        val (one, two) = list(channel("1", epgId = "one"), channel("2"))
        for ((start, title) in listOf(-1 to "Evening News", 1 to "Weather", 2 to "Film", 3 to "Late Film")) {
            app.db.openHelper.writableDatabase.execSQL(
                "INSERT INTO Programme (playlistId, epgId, start, stop, title) VALUES (?, ?, ?, ?, ?)",
                arrayOf<Any>(id, "one", NOW + start * HOUR, NOW + (if (start < 0) 1 else start + 1) * HOUR, title),
            )
        }
        play(one)
        await("the guide") { player.guide.value?.now?.title == "Evening News" }
        assertEquals(listOf("Weather", "Film"), player.guide.value?.later?.map { it.title })
        play(two)
        await("none") { player.guide.value == null }
    }

    @Test fun a_channel_without_a_guide_gets_what_the_server_says_about_it_without_being_opened_again() {
        val (one, two) = list(channel("1"), channel("2", epgId = "two"))
        app.fillsGaps = true
        val answer = Held(
            response(
                "{\"epg_listings\":[" + listOf("Evening News", "Weather").withIndex().joinToString(",") { (i, title) ->
                    val start = NOW / 1_000 - 1_800 + i * 3_600
                    "{\"title\":\"$title\",\"start_timestamp\":$start,\"stop_timestamp\":${start + 3_600}}"
                } + "]}",
            ),
        )
        app.reply = { answer() }
        // Passed over quickly, so nobody wants to know.
        play(two)
        play(one)
        settle()
        assertEquals(emptyList<String>(), app.requests)

        await("it is asked") { app.requests == listOf("get_short_epg") }
        assertNull(player.guide.value)
        answer.release()

        await("the program") { player.guide.value?.now?.title == "Evening News" }
        await("the next one") { player.guide.value?.later?.map { it.title } == listOf("Weather") }
        assertEquals(1, app.stream.opens.count { it.item.key == "1" })
    }

    @Test fun the_aspect_ratio_is_remembered_and_holds_when_it_cannot_be_saved() {
        player.setAspect(Aspect.ZOOM)
        await("zoom") { player.aspect.value == Aspect.ZOOM }
        waitUntil("saved") { runBlocking { app.settings.aspect.first() } == Aspect.ZOOM }
        assertEquals(Aspect.ZOOM, app.player().let { again -> waitUntil("read") { again.aspect.value == Aspect.ZOOM }; again.aspect.value })

        app.settingsFull = true
        player.setAspect(Aspect.FILL)
        await("fill") { player.aspect.value == Aspect.FILL }
    }

    @Test fun a_favorite_that_cannot_be_saved_is_said() {
        val (one) = list(channel("1"))
        app.makeFull("Favorite")
        play(one)
        player.setFavorite(true)
        await("it is said") { player.notSaved.value }
        assertFalse(player.isFavorite.value)
        player.notSavedShown()
        assertFalse(player.notSaved.value)
    }

    @Test fun full_storage_does_not_disturb_watching() {
        val (one) = list(channel("1"))
        app.makeFull("Watch")
        play(one)
        pass(15_000)
        assertTrue(app.stream.isOpen)
        assertFalse(player.notSaved.value)
    }
}
