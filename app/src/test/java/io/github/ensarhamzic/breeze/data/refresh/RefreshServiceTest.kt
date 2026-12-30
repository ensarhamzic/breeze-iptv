package io.github.ensarhamzic.breeze.data.refresh

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import io.github.ensarhamzic.breeze.data.Downloads
import io.github.ensarhamzic.breeze.data.FREE_FOR_LIST
import io.github.ensarhamzic.breeze.data.SettingsStore
import io.github.ensarhamzic.breeze.data.db.BreezeDb
import io.github.ensarhamzic.breeze.data.db.Category
import io.github.ensarhamzic.breeze.data.db.Episode
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.data.db.ItemType.LIVE
import io.github.ensarhamzic.breeze.data.db.ItemType.MOVIE
import io.github.ensarhamzic.breeze.data.db.ItemType.SERIES
import io.github.ensarhamzic.breeze.data.db.Playlist
import io.github.ensarhamzic.breeze.data.db.StagedCategory
import io.github.ensarhamzic.breeze.data.db.StagedEpisode
import io.github.ensarhamzic.breeze.data.db.StagedItem
import io.github.ensarhamzic.breeze.data.db.openBreezeDb
import io.github.ensarhamzic.breeze.data.m3u.M3uClient
import io.github.ensarhamzic.breeze.data.playlist.PlaylistRepository
import io.github.ensarhamzic.breeze.data.playlist.SecretBox
import io.github.ensarhamzic.breeze.data.playlist.SecretLostException
import io.github.ensarhamzic.breeze.data.playlist.Source
import io.github.ensarhamzic.breeze.data.playlist.StreamUrls
import io.github.ensarhamzic.breeze.data.refresh.RefreshState.Failed
import io.github.ensarhamzic.breeze.data.refresh.RefreshState.Idle
import io.github.ensarhamzic.breeze.data.refresh.RefreshState.Loading
import io.github.ensarhamzic.breeze.data.refresh.RefreshState.MuchSmaller
import io.github.ensarhamzic.breeze.data.xtream.LoadError
import io.github.ensarhamzic.breeze.data.xtream.XtreamClient
import io.github.ensarhamzic.breeze.data.xtream.XtreamLogin
import io.github.ensarhamzic.breeze.playback.isXtreamArchive
import java.io.File
import java.security.GeneralSecurityException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockResponseBody
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import okio.BufferedSink
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class RefreshServiceTest {
    @get:Rule val folder = TemporaryFolder()

    private val server = MockWebServer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val box = FakeSecretBox()
    private val labels = CatalogLabels(other = "Other", untitled = "Untitled")

    /** What was asked of the server: the `action`, or the path when there is none. */
    private val requests = CopyOnWriteArrayList<String>()
    private val replies = HashMap<String, () -> MockResponse>()
    private val lists by lazy { File(folder.root, "lists") }

    /** Runs when a finished refresh is about to be recorded. */
    @Volatile private var atTheEnd: () -> Unit = {}

    private lateinit var db: BreezeDb
    private lateinit var playlists: PlaylistRepository
    private lateinit var service: RefreshService

    @Before fun open() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val asked = request.url.queryParameter("action") ?: request.url.encodedPath
                requests += asked
                return replies[asked]?.invoke() ?: MockResponse.Builder().body("[]").build()
            }
        }
        server.start()
        replyAccount()
        // A file, because only that has the write-ahead log the app relies on.
        db = openBreezeDb(RuntimeEnvironment.getApplication(), File(folder.root, "test.db").path)
        val settings = SettingsStore(
            PreferenceDataStoreFactory.create(scope = scope) { File(folder.root, "settings.preferences_pb") },
        )
        val http = OkHttpClient()
        val xtream = XtreamClient(http)
        val m3u = M3uClient(http)
        playlists = PlaylistRepository(db.catalogDao(), box, settings, xtream, m3u)
        service = RefreshService(
            CatalogImporter(db, playlists, xtream, m3u, labels, Downloads(lists), clock = { atTheEnd(); NOW }), scope,
        )
    }

    @After fun close() {
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        db.close()
        server.close()
    }

    @Test fun episodes_that_were_asked_for_stay_with_their_series() = runBlocking<Unit> {
        reply("get_series", json(2, id = "series_id"))
        val id = playlists.add("Home", Source.Xtream(XtreamLogin(server.url("/").toString().trimEnd('/'), "demo", "secret")))
        service.refresh(id)
        val kept = texts("SELECT `key` FROM Item WHERE type = 'SERIES' LIMIT 1").single()!!
        db.catalogDao().insertEpisodes(
            listOf(Episode(id, kept, "e1", 1, 1, "One", null, null), Episode(id, "gone", "e2", 1, 1, "Two", null, null)),
        )

        service.refresh(id)

        assertEquals(listOf("e1"), texts("SELECT `key` FROM Episode"))
    }

    // Replies

    private fun reply(asked: String, body: String, code: Int = 200) {
        replies[asked] = { MockResponse.Builder().code(code).body(body).build() }
    }

    private fun reply(asked: String, body: MockResponseBody, end: SocketEffect? = null) {
        replies[asked] = {
            MockResponse.Builder().body(body).apply { if (end != null) onResponseEnd(end) }.build()
        }
    }

    private fun replyAccount(formats: String = "\"ts\"", expires: String = "null", connections: Int = 1) = reply(
        "/player_api.php",
        """{"user_info":{"auth":1,"exp_date":$expires,"max_connections":$connections,
            "allowed_output_formats":[$formats]}}""",
    )

    private fun replyCut(asked: String, body: String) {
        replies[asked] = {
            MockResponse.Builder().body(body).setHeader("Content-Length", body.length + 10)
                .onResponseEnd(SocketEffect.ShutdownConnection).build()
        }
    }

    private fun channel(number: Int, name: String = "New $number", group: String = "News") =
        "#EXTINF:-1 group-title=\"$group\",$name\nhttp://example.test:8080/demo/secret/$number.ts\n"

    private fun channels(count: Int) = (1..count).joinToString("", HEADER) { channel(it) }

    private fun movies(count: Int) = (1..count).joinToString("") {
        "#EXTINF:-1 group-title=\"Films\",Film $it\nhttp://example.test:8080/movie/demo/secret/$it.mkv\n"
    }

    private fun episode(
        id: Int,
        name: String,
        group: String = "Shows",
        logo: String = "",
    ) = "#EXTINF:-1 tvg-logo=\"$logo\" group-title=\"$group\",$name\n" +
        "http://example.test:8080/series/demo/secret/$id.mp4\n"

    private fun json(count: Int, id: String = "stream_id", category: Int = 1) =
        (1..count).joinToString(",", "[", "]") { """{"$id":$it,"name":"New $it","category_id":$category}""" }

    private fun categories(vararg names: Pair<Int, String>) =
        names.joinToString(",", "[", "]") { """{"category_id":"${it.first}","category_name":"${it.second}"}""" }

    // Playlists

    private fun m3uSource(password: String = "secret", path: String = "/list") =
        Source.M3u(server.url("$path?username=demo&password=$password").toString())

    private suspend fun addM3u(source: Source.M3u = m3uSource()): Long {
        val asked = source.url.substringAfter(server.port.toString()).substringBefore('?')
        val reply = replies[asked]
        reply(asked, channels(1))
        val id = playlists.add("Demo", source)
        if (reply == null) replies.remove(asked) else replies[asked] = reply
        requests.clear()
        return id
    }

    private fun xtreamSource(password: String = "secret") =
        Source.Xtream(XtreamLogin(server.url("/").toString().trimEnd('/'), "demo", password))

    private suspend fun addXtream(): Long = playlists.add("Demo", xtreamSource()).also { requests.clear() }

    private suspend fun oldItems(id: Long, count: Int, type: ItemType = LIVE) {
        db.catalogDao().insertItems(
            (1..count).map { Item(id, type, "old$it", "Old $it", "old $it", null, "c", it, null, null, null) },
        )
        db.catalogDao().insertCategories(listOf(Category(id, type, "c", "Old", 0)))
    }

    private fun smaller(before: Int, after: Int, type: ItemType = LIVE) =
        MuchSmaller(listOf(Shrunk(type, before, after)))

    // What is stored

    private fun <T> read(sql: String, row: (android.database.Cursor) -> T): List<T> =
        db.openHelper.readableDatabase.query(sql).use { cursor ->
            buildList { while (cursor.moveToNext()) add(row(cursor)) }
        }

    private fun texts(sql: String): List<String?> = read(sql) { it.getString(0) }

    private fun count(table: String, where: String = "1") =
        read("SELECT COUNT(*) FROM $table WHERE $where") { it.getInt(0) }.single()

    private fun names(id: Long, type: ItemType) =
        texts("SELECT name FROM Item WHERE playlistId = $id AND type = '$type' ORDER BY position")

    private fun categoryNames(id: Long, type: ItemType) =
        texts("SELECT name FROM Category WHERE playlistId = $id AND type = '$type' ORDER BY position")

    private suspend fun row(id: Long): Playlist = db.catalogDao().playlist(id)!!

    private fun assertOldKept(count: Int, type: ItemType = LIVE) {
        assertEquals(count, count("Item", "type = '$type' AND `key` LIKE 'old%'"))
        assertEquals(count, count("Item", "type = '$type'"))
        assertEquals(1, count("Category", "type = '$type' AND name = 'Old'"))
    }

    private fun assertNothingStaged() {
        for (table in STAGING) assertEquals(table, 0, count(table))
    }

    // From the plan

    @Test fun cut_m3u_keeps_old_list() = runBlocking {
        val id = addM3u()
        oldItems(id, 100)
        replyCut("/list", channels(10))

        assertEquals(Failed(LoadError.INTERRUPTED), service.refresh(id))

        assertOldKept(100)
        assertNothingStaged()
        assertEquals("INTERRUPTED", row(id).lastError)
        assertNull(row(id).updatedAt)
        assertEquals(Failed(LoadError.INTERRUPTED), service.state(id).value)
    }

    /** Without a length, a server that stops too early ends like a complete list. */
    @Test fun an_m3u_that_ends_within_an_entry_keeps_the_old_list() = runBlocking {
        val id = addM3u()
        oldItems(id, 100)
        reply("/list", channels(99) + channel(100).substringBefore(" 100"))

        assertEquals(Failed(LoadError.INTERRUPTED), service.refresh(id))

        assertOldKept(100)
        assertNothingStaged()
        assertEquals("INTERRUPTED", row(id).lastError)
    }

    @Test fun a_closing_line_without_an_address_does_not_stop_a_list() = runBlocking {
        val id = addM3u()
        reply("/list", channels(3) + "#EXTINF:-1,END\n")

        assertEquals(Idle, service.refresh(id))

        assertEquals(3, count("Item"))
    }

    private fun files(): List<File> = lists.walk().filter { it.isFile }.toList()

    @Test fun the_file_of_an_m3u_is_gone_whatever_happens() = runBlocking {
        lists.mkdirs()
        File(lists, "99").writeText("left by a killed import")
        val id = addM3u()
        val replies = listOf<() -> Unit>(
            { replyCut("/list", channels(10)) }, { reply("/list", channels(1) + "#EXTINF:-1,Cut") },
            { reply("/list", "<html>") }, { reply("/list", "", 500) }, { reply("/list", channels(10)) },
        )
        for (reply in replies) {
            reply()
            service.refresh(id)
            assertEquals(emptyList<File>(), files())
        }
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail BEFORE INSERT ON StagedItem BEGIN SELECT RAISE(ABORT, 'full'); END",
        )
        assertEquals(Failed(LoadError.STORAGE), service.refresh(id))
        assertEquals(emptyList<File>(), files())
    }

    @Test fun the_count_moves_while_an_m3u_arrives_and_stopping_deletes_its_file() = runBlocking {
        val id = addM3u()
        val release = CountDownLatch(1)
        reply("/list", object : MockResponseBody {
            override val contentLength = -1L

            override fun writeTo(sink: BufferedSink) {
                sink.writeUtf8(channels(5_000)).flush()
                // Later than the shortest time between two counts.
                Thread.sleep(500)
                sink.writeUtf8(channels(5_000)).flush()
                release.await(10, TimeUnit.SECONDS)
            }
        })
        val running = launch(Dispatchers.Default) { service.refresh(id) }

        withTimeout(5_000) { service.state(id).first { it is Loading && it.count > 4_000 } }
        assertEquals("Nothing is read before all is there", 0, count("StagedItem"))
        val path = files().single().relativeTo(folder.root).path
        assertFalse(path, "demo" in path || "secret" in path)

        service.stop(id)
        running.join()
        release.countDown()
        assertEquals(emptyList<File>(), files())
    }

    @Test fun an_m3u_that_is_too_large_or_has_no_room_keeps_the_old_list() = runBlocking {
        val id = addM3u()
        oldItems(id, 2)
        // More than what is written before the space is looked at again.
        reply("/list", channels(20_000))
        val m3u = M3uClient(OkHttpClient())
        for ((downloads, error) in listOf(
            Downloads(lists, maxSize = 100_000) to LoadError.INTERRUPTED,
            Downloads(lists, FREE_FOR_LIST, freeSpace = { FREE_FOR_LIST - 1 }) to LoadError.STORAGE,
            // It gets full on the way.
            Downloads(lists, FREE_FOR_LIST, freeSpace = { if (files().isEmpty()) FREE_FOR_LIST else 0 }) to LoadError.STORAGE,
        )) {
            val importer = CatalogImporter(db, playlists, XtreamClient(OkHttpClient()), m3u, labels, downloads)
            assertEquals(Failed(error), importer.refresh(id, null, {}, {}, {}).state)
            assertOldKept(2)
        }
    }

    @Test fun less_than_half_asks_first() = runBlocking {
        val id = addM3u()
        oldItems(id, 100)
        db.catalogDao().setLastError(id, row(id).secret, "UNREACHABLE")
        reply("/list", channels(49))

        assertEquals(smaller(100, 49), service.refresh(id))

        assertOldKept(100)
        assertNothingStaged()
        assertNull(row(id).updatedAt)
        assertNull(row(id).lastError)
        assertEquals(smaller(100, 49), service.state(id).value)
    }

    @Test fun exactly_half_is_not_much_smaller() = runBlocking {
        val id = addM3u()
        oldItems(id, 100)
        reply("/list", channels(50))

        assertEquals(Idle, service.refresh(id))

        assertEquals(50, count("Item"))
    }

    @Test fun empty_ok_response_keeps_old_list() = runBlocking {
        val id = addXtream()
        oldItems(id, 100)

        assertEquals(smaller(100, 0), service.refresh(id))

        assertOldKept(100)
    }

    @Test fun empty_m3u_keeps_old_list() = runBlocking {
        val id = addM3u()
        oldItems(id, 100)
        reply("/list", HEADER)

        assertEquals(smaller(100, 0), service.refresh(id))

        assertOldKept(100)
    }

    @Test fun accept_smaller_replaces() = runBlocking {
        val id = addM3u()
        oldItems(id, 100)
        reply("/list", channels(49))
        service.refresh(id)

        assertEquals(Idle, service.refresh(id, acceptSmaller = true))

        assertEquals((1..49).map { "New $it" }, names(id, LIVE))
        assertEquals(listOf("News"), categoryNames(id, LIVE))
        assertEquals(NOW, row(id).updatedAt)
        assertEquals(Idle, service.state(id).value)
    }

    @Test fun live_is_ready_before_movies() = runBlocking {
        val id = addXtream()
        oldItems(id, 3, LIVE)
        oldItems(id, 3, MOVIE)
        oldItems(id, 3, SERIES)
        reply("get_live_streams", json(5))
        reply("get_vod_streams", """[{"stream_id":1,"name":"Film"},{"strea""")

        assertEquals(Failed(LoadError.INTERRUPTED), service.refresh(id))

        assertEquals((1..5).map { "New $it" }, names(id, LIVE))
        assertOldKept(3, MOVIE)
        assertOldKept(3, SERIES)
        assertFalse("get_series" in requests)
        assertNull(row(id).updatedAt)
        assertEquals("INTERRUPTED", row(id).lastError)
        assertNothingStaged()
    }

    @Test fun one_table_change_per_type() = runBlocking {
        val id = addXtream()
        reply("get_live_streams", json(5_000))
        reply("get_vod_streams", json(5_000))
        reply("get_series", json(5_000, id = "series_id"))
        val changes = AtomicInteger()
        val ready = CountDownLatch(1)
        val watching = launch(Dispatchers.IO) {
            // The first one only says that watching has begun.
            db.invalidationTracker.createFlow("Item").collect {
                if (ready.count > 0) ready.countDown() else changes.incrementAndGet()
            }
        }
        ready.await(5, TimeUnit.SECONDS)

        service.refresh(id)
        withTimeout(5_000) { while (changes.get() == 0) delay(10) }
        delay(300)
        watching.cancelAndJoin()

        assertEquals(15_000, count("Item"))
        assertTrue("${changes.get()} changes", changes.get() in 1..3)
    }

    @Test fun second_call_joins_first() = runBlocking {
        val id = addM3u()
        val body = Stalling(HEADER, channel(1))
        reply("/list", body)

        val first = async(Dispatchers.Default) { service.refresh(id) }
        body.started.await(5, TimeUnit.SECONDS)
        val second = async(Dispatchers.Default) { service.refresh(id) }
        delay(100)
        body.release.countDown()

        assertEquals(listOf(Idle, Idle), awaitAll(first, second))
        assertEquals(listOf("/list"), requests)
        service.refresh(id)
        assertEquals(2, requests.size)
    }

    @Test fun leftover_staging_is_cleared() = runBlocking {
        val id = addM3u()
        val other = addM3u(m3uSource(path = "/other"))
        for (owner in listOf(id, other)) {
            val item = Item(owner, LIVE, "left", "Left", "left", null, "left", 0, null, null, null)
            db.stagingDao().addItems(listOf(StagedItem(item)))
            db.stagingDao().addCategories(listOf(StagedCategory(Category(owner, LIVE, "left", "Left", 0))))
            db.stagingDao().addEpisodes(listOf(StagedEpisode(Episode(owner, "s", "e", 1, 1, "Left", null, null))))
        }
        reply("/list", channels(2))

        service.refresh(id)

        assertEquals(listOf("New 1", "New 2"), names(id, LIVE))
        assertEquals(0, count("Episode"))
        assertNothingStaged()
    }

    @Test fun missing_category_goes_to_other() = runBlocking {
        val id = addXtream()
        reply("get_live_categories", categories(9 to "Sport", 2 to "Other", 5 to "Empty", 9 to "Again"))
        reply(
            "get_live_streams",
            """[{"stream_id":1,"name":"None"},{"stream_id":2,"name":"Unknown","category_id":77},
                {"stream_id":3,"name":"Own","category_id":2},{"stream_id":4,"name":"Match","category_id":"9"},
                {"stream_id":5,"name":"Blank","category_id":""}]""",
        )

        service.refresh(id)

        assertEquals(listOf("Sport", "Other", "Other"), categoryNames(id, LIVE))
        assertEquals(listOf("9", "2", ""), texts("SELECT `key` FROM Category ORDER BY position"))
        assertEquals(
            listOf("", "", "2", "9", ""),
            texts("SELECT categoryKey FROM Item ORDER BY position"),
        )
    }

    @Test fun m3u_series_become_one_item() = runBlocking {
        val id = addM3u()
        reply(
            "/list",
            HEADER + episode(1, "Dark S01 E01") + channel(9) +
                episode(2, "DARK S01 E02", logo = "http://example.test/dark.png") +
                episode(3, "Dark S02 E01", logo = "http://example.test/later.png"),
        )

        service.refresh(id)

        assertEquals(listOf("Dark"), names(id, SERIES))
        assertEquals(listOf("http://example.test/dark.png"), texts("SELECT logo FROM Item WHERE type = 'SERIES'"))
        val series = texts("SELECT `key` FROM Item WHERE type = 'SERIES'").single()!!
        assertTrue(series, Regex("[0-9a-f]{16}").matches(series))
        assertEquals(3, count("Episode", "seriesKey = '$series'"))
        assertEquals(
            listOf("1/1 Dark S01 E01 mp4", "1/2 DARK S01 E02 mp4", "2/1 Dark S02 E01 mp4"),
            texts("SELECT season || '/' || number || ' ' || name || ' ' || ext FROM Episode ORDER BY season, number"),
        )
        assertEquals(listOf("Shows"), categoryNames(id, SERIES))
        assertEquals(1, count("Item", "type = 'LIVE'"))
    }

    // What counts as smaller

    @Test fun a_smaller_type_waits_while_the_others_go_on() = runBlocking {
        val id = addXtream()
        oldItems(id, 10, LIVE)
        oldItems(id, 10, MOVIE)
        oldItems(id, 10, SERIES)
        reply("get_live_streams", json(4))
        reply("get_vod_streams", json(12))
        reply("get_series", json(1, id = "series_id"))

        assertEquals(MuchSmaller(listOf(Shrunk(LIVE, 10, 4), Shrunk(SERIES, 10, 1))), service.refresh(id))

        assertOldKept(10, LIVE)
        assertEquals(12, names(id, MOVIE).size)
        assertOldKept(10, SERIES)
        assertNull(row(id).updatedAt)
        assertNothingStaged()
    }

    @Test fun a_failure_matters_more_than_a_smaller_type() = runBlocking {
        val id = addXtream()
        oldItems(id, 10, LIVE)
        reply("get_live_streams", json(1))
        reply("get_vod_streams", "", 500)

        assertEquals(Failed(LoadError.UNREACHABLE), service.refresh(id))

        assertOldKept(10, LIVE)
        assertEquals("UNREACHABLE", row(id).lastError)
    }

    @Test fun one_smaller_type_holds_back_the_whole_m3u() = runBlocking {
        val id = addM3u()
        oldItems(id, 10, LIVE)
        oldItems(id, 10, MOVIE)
        reply("/list", channels(20) + movies(4))

        assertEquals(smaller(10, 4, MOVIE), service.refresh(id))

        assertOldKept(10, LIVE)
        assertOldKept(10, MOVIE)
    }

    @Test fun an_empty_list_is_fine_when_there_was_nothing() = runBlocking {
        val id = addXtream()

        assertEquals(Idle, service.refresh(id))

        assertEquals(NOW, row(id).updatedAt)
        assertEquals(0, count("Category"))
    }

    @Test fun a_dismissed_question_comes_back_with_the_next_refresh() = runBlocking {
        val id = addM3u()
        oldItems(id, 100)
        reply("/list", channels(49))
        service.refresh(id)

        service.dismiss(id)
        assertEquals(Idle, service.state(id).value)
        assertOldKept(100)

        assertEquals(smaller(100, 49), service.refresh(id))
        assertEquals(smaller(100, 49), service.state(id).value)
    }

    @Test fun only_a_question_can_be_dismissed() = runBlocking {
        val id = addM3u()
        reply("/list", "", 500)
        service.refresh(id)

        service.dismiss(id)

        assertEquals(Failed(LoadError.UNREACHABLE), service.state(id).value)
    }

    // What accepting allows

    @Test fun accepting_does_not_allow_an_empty_list() = runBlocking {
        val id = addM3u()
        oldItems(id, 100)
        reply("/list", channels(49))
        service.refresh(id)
        reply("/list", HEADER)

        assertEquals(smaller(100, 0), service.refresh(id, acceptSmaller = true))
        assertOldKept(100)

        // Now the person has seen that it is empty.
        assertEquals(Idle, service.refresh(id, acceptSmaller = true))
        assertEquals(0, count("Item"))
    }

    @Test fun accepting_allows_about_what_was_shown() = runBlocking {
        val id = addM3u()
        oldItems(id, 100)
        reply("/list", channels(49))
        service.refresh(id)
        reply("/list", channels(48))

        assertEquals(Idle, service.refresh(id, acceptSmaller = true))

        assertEquals(48, count("Item"))
    }

    @Test fun accepting_channels_does_not_accept_missing_movies() = runBlocking {
        val id = addXtream()
        oldItems(id, 100, LIVE)
        oldItems(id, 100, MOVIE)
        reply("get_live_streams", json(49))
        reply("get_vod_streams", json(100))
        assertEquals(smaller(100, 49), service.refresh(id))
        reply("get_vod_streams", "[]")

        assertEquals(smaller(100, 0, MOVIE), service.refresh(id, acceptSmaller = true))

        assertEquals(49, names(id, LIVE).size)
        assertEquals(100, names(id, MOVIE).size)
    }

    @Test fun accepting_channels_of_an_m3u_does_not_accept_missing_movies() = runBlocking {
        val id = addM3u()
        oldItems(id, 100, LIVE)
        oldItems(id, 10, MOVIE)
        reply("/list", channels(49) + movies(10))
        assertEquals(smaller(100, 49), service.refresh(id))
        reply("/list", channels(49))

        assertEquals(MuchSmaller(listOf(Shrunk(LIVE, 100, 49), Shrunk(MOVIE, 10, 0))), service.refresh(id, acceptSmaller = true))

        assertOldKept(100, LIVE)
        assertOldKept(10, MOVIE)
    }

    @Test fun accepting_an_m3u_that_no_longer_changes_asks_only_once_more() = runBlocking {
        val id = addM3u()
        oldItems(id, 100, LIVE)
        oldItems(id, 10, MOVIE)
        reply("/list", channels(49) + movies(10))
        service.refresh(id)
        reply("/list", channels(49))
        // Both of the types that would shrink are in the counts.
        assertEquals(MuchSmaller(listOf(Shrunk(LIVE, 100, 49), Shrunk(MOVIE, 10, 0))), service.refresh(id, acceptSmaller = true))

        assertEquals(Idle, service.refresh(id, acceptSmaller = true))

        assertEquals(49, names(id, LIVE).size)
        assertEquals(0, names(id, MOVIE).size)
    }

    @Test fun an_accepted_count_is_forgotten_once_the_type_is_replaced() = runBlocking {
        val id = addXtream()
        oldItems(id, 100, LIVE)
        reply("get_live_streams", json(49))
        assertEquals(smaller(100, 49), service.refresh(id))
        reply("get_vod_streams", "", 500)
        assertEquals(Failed(LoadError.UNREACHABLE), service.refresh(id, acceptSmaller = true))
        assertEquals(49, names(id, LIVE).size)
        reply("get_live_streams", json(100))
        assertEquals(Failed(LoadError.UNREACHABLE), service.refresh(id))
        reply("get_live_streams", json(49))
        reply("get_vod_streams", "[]")

        assertEquals(smaller(100, 49), service.refresh(id, acceptSmaller = true))

        assertEquals(100, names(id, LIVE).size)
    }

    @Test fun accepting_what_was_never_shown_asks() = runBlocking {
        val id = addM3u()
        oldItems(id, 100)
        reply("/list", channels(49))

        assertEquals(smaller(100, 49), service.refresh(id, acceptSmaller = true))

        assertOldKept(100)
    }

    @Test fun a_waiting_accept_uses_the_counts_that_were_shown() = runBlocking {
        val id = addM3u()
        oldItems(id, 100)
        reply("/list", channels(49))
        service.refresh(id)
        val body = Stalling(channels(9), channel(10))
        reply("/list", body)

        val plain = async(Dispatchers.Default) { service.refresh(id) }
        body.started.await(5, TimeUnit.SECONDS)
        val accepting = async(start = CoroutineStart.UNDISPATCHED) { service.refresh(id, acceptSmaller = true) }
        body.release.countDown()

        assertEquals(smaller(100, 10), plain.await())
        assertEquals(smaller(100, 10), accepting.await())
        assertOldKept(100)
    }

    // What gets stored

    @Test fun the_first_of_two_equal_keys_stays() = runBlocking {
        val xtream = addXtream()
        reply(
            "get_live_streams",
            """[{"stream_id":7,"name":"First"},{"stream_id":7,"name":"Second"},{"stream_id":8,"name":"Third"}]""",
        )
        service.refresh(xtream)
        assertEquals(listOf("First", "Third"), names(xtream, LIVE))

        val m3u = addM3u()
        // Far enough apart to be written in different batches.
        val filler = (100..1_300).joinToString("") { channel(it) }
        reply(
            "/list",
            HEADER + channel(1, "First") + episode(1, "Dark S01 E01") + filler +
                channel(1, "Second", group = "Unused") + episode(1, "Light S01 E01", logo = "http://example.test/a.png"),
        )
        service.refresh(m3u)
        assertEquals("First", names(m3u, LIVE).first())
        assertFalse("Second" in names(m3u, LIVE))
        assertEquals(listOf("News"), categoryNames(m3u, LIVE))
        // The only episode of the second series was a repeat, so there is no such series.
        assertEquals(listOf("Dark"), names(m3u, SERIES))
        assertEquals(1, count("Episode"))
    }

    @Test fun a_series_logo_can_come_in_a_later_batch() = runBlocking {
        val id = addM3u()
        reply(
            "/list",
            HEADER + episode(1, "Dark S01 E01") + (100..1_300).joinToString("") { channel(it) } +
                episode(2, "Dark S01 E02", logo = "http://example.test/dark.png"),
        )

        service.refresh(id)

        assertEquals(
            listOf("http://example.test/dark.png"),
            texts("SELECT logo FROM Item WHERE type = 'SERIES'"),
        )
    }

    @Test fun episodes_with_the_same_number_are_both_kept() = runBlocking {
        val id = addM3u()
        reply("/list", HEADER + episode(1, "Dark S01 E01") + episode(2, "Dark S01 E01"))

        service.refresh(id)

        assertEquals(2, count("Episode"))
        assertEquals(1, count("Item"))
    }

    @Test fun the_same_title_in_two_groups_is_two_series() = runBlocking {
        val id = addM3u()
        reply("/list", HEADER + episode(1, "Dark S01 E01", "DE") + episode(2, "Dark S01 E01", "EN"))

        service.refresh(id)

        assertEquals(listOf("Dark", "Dark"), names(id, SERIES))
        assertEquals(listOf("DE", "EN"), categoryNames(id, SERIES))
    }

    @Test fun m3u_categories_keep_the_order_they_appear_in() = runBlocking {
        val id = addM3u()
        reply(
            "/list",
            HEADER + channel(1, group = "Zulu") + channel(2, group = "") + channel(3, group = "Other") +
                channel(4, group = "Alfa") + channel(5, group = "Zulu"),
        )

        service.refresh(id)

        assertEquals(listOf("Zulu", "Other", "Alfa", "Other"), categoryNames(id, LIVE))
        assertEquals(listOf("Zulu", "Other", "Alfa", ""), texts("SELECT `key` FROM Category ORDER BY position"))
    }

    @Test fun names_and_guide_ids_are_cleaned() = runBlocking {
        val id = addXtream()
        reply(
            "get_live_streams",
            """[{"stream_id":1,"name":"Šport","epg_channel_id":" HRT1.hr "},{"stream_id":2,"name":" "},
                {"stream_id":3,"epg_channel_id":"  "}]""",
        )
        reply("get_vod_streams", """[{"stream_id":1,"name":"Film","container_extension":"mkv"}]""")

        service.refresh(id)

        assertEquals(listOf("Šport", "Untitled", "Untitled"), names(id, LIVE))
        assertEquals(
            listOf("sport", "untitled", "untitled"),
            texts("SELECT searchName FROM Item WHERE type = 'LIVE' ORDER BY position"),
        )
        assertEquals(
            listOf("hrt1.hr", null, null),
            texts("SELECT epgId FROM Item WHERE type = 'LIVE' ORDER BY position"),
        )
        assertEquals(listOf("mkv"), texts("SELECT ext FROM Item WHERE type = 'MOVIE'"))
    }

    @Test fun m3u_links_are_stored_without_the_login() = runBlocking {
        val id = addM3u()
        val logo = "http://example.test:8080/logo.php?username=demo&password=secret"
        reply(
            "/list",
            "#EXTM3U url-tvg=\"http://example.test:8080/xmltv.php?username=demo&password=secret," +
                "http://example.test/epg/demo/secret/b.xml.gz\"\n" +
                "#EXTINF:-1 tvg-logo=\"$logo\",One\nhttp://example.test:8080/live/demo/secret/1.M3U8?a=1.x\n" +
                "#EXTINF:-1,Two\nhttp://example.test:8080/demo/secret\n",
        )

        service.refresh(id)

        val urls = StreamUrls(m3uSource())
        val links = texts("SELECT url FROM Item ORDER BY position").map { it!! }
        val logos = texts("SELECT logo FROM Item WHERE logo IS NOT NULL").map { it!! }
        val guides = row(id).guideUrl!!.lines()
        for (stored in links + logos + guides) {
            assertFalse(stored, "demo" in stored || "secret" in stored)
        }
        assertEquals("http://example.test:8080/live/demo/secret/1.M3U8?a=1.x", urls.reveal(links[0]))
        assertEquals(logo, urls.reveal(logos.single()))
        assertEquals(
            listOf(
                "http://example.test:8080/xmltv.php?username=demo&password=secret",
                "http://example.test/epg/demo/secret/b.xml.gz",
            ),
            guides.map(urls::reveal),
        )
        assertEquals(listOf("m3u8", null), texts("SELECT ext FROM Item ORDER BY position"))
    }

    @Test fun m3u_keys_survive_a_new_password() = runBlocking {
        val id = addM3u()
        reply("/list", channels(2))
        service.refresh(id)
        val before = texts("SELECT `key` FROM Item ORDER BY position")

        reply("/list", channels(2).replace("secret", "changed"))
        playlists.edit(id, "Demo", m3uSource("changed"))
        service.refresh(id)

        assertEquals(before, texts("SELECT `key` FROM Item ORDER BY position"))
        assertTrue(before.toString(), before.all { Regex("[0-9a-f]{16}").matches(it!!) })
        assertNotEquals(before[0], before[1])
    }

    @Test fun m3u_keys_do_not_depend_on_the_spelling_of_the_login() = runBlocking {
        val id = addM3u()
        val list = channels(2) + movies(2) + episode(1, "Dark S01 E01") + episode(2, "Dark S01 E02")
        reply("/list", list)
        service.refresh(id)
        val sql = "SELECT type || `key` FROM Item UNION SELECT `key` FROM Episode ORDER BY 1"
        val before = texts(sql)
        assertEquals(7, before.size)

        for (spelling in listOf("a%2Fb%20c", "a%2fb%20c", "a/b c")) {
            reply("/list", list.replace("secret", spelling))
            playlists.edit(id, "Demo", m3uSource("a%2Fb%20c"))
            service.refresh(id)

            assertEquals(spelling, before, texts(sql))
            assertEquals(
                "http://example.test:8080/demo/$spelling/1.ts",
                playlists.streamUrls(id).reveal(texts("SELECT url FROM Item WHERE type = 'LIVE' ORDER BY position")[0]!!),
            )
        }
    }

    @Test fun different_links_never_share_a_key() = runBlocking {
        val id = addM3u()
        val folders = listOf("demo", "secret", "\u00010\u0001", "\u0001\u00010\u0001\u0001", "0", "demo/demo", "demo\u0001")
        reply("/list", folders.joinToString("", HEADER) { "#EXTINF:-1,One\nhttp://example.test:8080/$it/1.ts\n" })

        service.refresh(id)

        assertEquals(folders.size, count("Item"))
    }

    // The account

    @Test fun an_extension_that_cannot_be_sealed_does_not_stop_the_refresh() = runBlocking {
        val id = addXtream()
        replyAccount(formats = "\"m3u8\"", connections = 3)
        reply("get_live_streams", json(2))
        box.sealFails = true

        assertEquals(Idle, service.refresh(id))

        assertEquals("ts", playlists.streamUrls(id).liveExt)
        assertEquals(3, row(id).maxConnections)
        assertEquals(2, count("Item"))
    }

    @Test fun a_provider_without_movies_still_gets_its_series() = runBlocking {
        val id = addXtream()
        reply("get_vod_categories", "null")
        reply("get_vod_streams", "null")
        reply("get_series", json(2, id = "series_id"))

        assertEquals(Idle, service.refresh(id))
        assertEquals(2, names(id, SERIES).size)

        oldItems(id, 5, MOVIE)
        assertEquals(smaller(5, 0, MOVIE), service.refresh(id))
        assertOldKept(5, MOVIE)
    }

    @Test fun refresh_updates_the_account() = runBlocking {
        val id = addXtream()
        replyAccount(formats = "\"m3u8\"", expires = "4000000000", connections = 3)

        assertEquals(Idle, service.refresh(id))

        assertEquals(4_000_000_000_000, row(id).expiresAt)
        assertEquals(3, row(id).maxConnections)
        assertEquals("m3u8", playlists.streamUrls(id).liveExt)
        assertEquals(xtreamSource(), playlists.source(id))
        assertEquals(NOW, row(id).updatedAt)
    }

    private fun archives(id: Long) =
        read("SELECT name, archiveDays, archiveUrl FROM Item WHERE playlistId = $id ORDER BY position") {
            Triple(it.getString(0), if (it.isNull(1)) null else it.getInt(1), it.getString(2))
        }

    @Test fun an_xtream_refresh_brings_the_archives_and_the_time_zone() = runBlocking {
        val id = addXtream()
        reply(
            "/player_api.php",
            """{"user_info":{"auth":1},"server_info":{"timezone":"Europe/Belgrade"}}""",
        )
        reply("get_live_streams", """[{"stream_id":1,"name":"One","tv_archive":1,"tv_archive_duration":"3"},{"stream_id":2,"name":"Two","tv_archive":0}]""")

        assertEquals(Idle, service.refresh(id))

        assertEquals(listOf(Triple("One", 3, null), Triple("Two", null, null)), archives(id))
        assertEquals("Europe/Belgrade", row(id).serverZone)
        // A server that stops saying it has not moved.
        replyAccount()
        service.refresh(id)
        assertEquals("Europe/Belgrade", row(id).serverZone)
    }

    private fun withCatchup(attributes: String, number: Int) =
        "#EXTINF:-1 $attributes,New $number\nhttp://example.test:8080/demo/secret/$number.ts\n"

    @Test fun an_m3u_refresh_stores_archives_without_the_login() = runBlocking {
        val id = addM3u()
        reply(
            "/list",
            HEADER + withCatchup("catchup=\"default\" catchup-days=\"4\" catchup-source=\"http://example.test/demo/secret/{utc}?p=secret\"", 1) +
                withCatchup("catchup=\"shift\"", 2) + withCatchup("catchup=\"xc\" catchup-days=\"0\"", 3) +
                withCatchup("catchup=\"unknown\" catchup-days=\"4\"", 4) + withCatchup("", 5),
        )

        assertEquals(Idle, service.refresh(id))

        val found = archives(id)
        assertEquals(listOf(4, 5, null, null, null), found.map { it.second })
        assertTrue(found.drop(2).all { it.third == null })
        assertFalse(found.toString(), "demo" in found.toString() || "secret" in found.toString())
        val urls = playlists.streamUrls(id)
        assertEquals("http://example.test/demo/secret/{utc}?p=secret", urls.reveal(found[0].third!!))
        assertEquals("http://example.test:8080/demo/secret/2.ts?utc={utc}&lutc={lutc}", urls.reveal(found[1].third!!))
        assertEquals("Nothing needs the time zone", listOf("/list"), requests)
    }

    @Test fun the_server_of_an_m3u_list_is_asked_for_its_time_zone_if_a_link_needs_it() = runBlocking {
        val id = addM3u(m3uSource(path = "/get.php"))
        reply("/get.php", HEADER + withCatchup("catchup=\"xc\" catchup-days=\"2\"", 1))
        reply("/player_api.php", """{"user_info":{"auth":1},"server_info":{"timezone":"Europe/Belgrade"}}""")
        assertEquals(Idle, service.refresh(id))
        assertEquals("Europe/Belgrade", row(id).serverZone)

        // It does not matter for the list whether that works.
        reply("/player_api.php", "", 500)
        assertEquals(Idle, service.refresh(id))
        assertEquals("Europe/Belgrade", row(id).serverZone)
        assertEquals(listOf(2), archives(id).map { it.second })
    }

    @Test fun an_xc_archive_is_stored_as_one_of_an_xtream_server() = runBlocking {
        val id = addM3u()
        reply("/list", HEADER + withCatchup("catchup=\"xc\"", 1) + withCatchup("catchup=\"append\" catchup-source=\"?at={H}\"", 2))
        assertEquals(Idle, service.refresh(id))
        assertEquals(listOf(true, false), archives(id).map { isXtreamArchive(it.third!!) })
        assertFalse("${archives(id)}", "secret" in archives(id).toString())
    }

    @Test fun a_rejected_login_leaves_everything_untouched() = runBlocking {
        replyAccount(expires = "4000000000", connections = 3)
        val id = addXtream()
        oldItems(id, 5)
        service.state(id)
        reply("/player_api.php", "", 512)
        assertEquals(Failed(LoadError.BAD_LOGIN), service.refresh(id))
        reply("/player_api.php", """{"user_info":{"auth":1,"status":"Expired","max_connections":9}}""")
        assertEquals(Failed(LoadError.EXPIRED), service.refresh(id))

        assertEquals(listOf("/player_api.php", "/player_api.php"), requests)
        assertOldKept(5)
        assertEquals(3, row(id).maxConnections)
        assertEquals(4_000_000_000_000, row(id).expiresAt)
        assertEquals("EXPIRED", row(id).lastError)
    }

    @Test fun a_lost_login_has_to_be_entered_again() = runBlocking {
        val id = addXtream()
        oldItems(id, 5)
        box.lost = true

        assertEquals(Failed(LoadError.BAD_LOGIN), service.refresh(id))

        assertOldKept(5)
        assertEquals("BAD_LOGIN", row(id).lastError)
    }

    // Calls

    @Test fun a_success_clears_the_last_error() = runBlocking {
        val id = addM3u()
        reply("/list", "<html>", 200)
        assertEquals(Failed(LoadError.NOT_A_PLAYLIST), service.refresh(id))
        reply("/list", channels(1))

        assertEquals(Idle, service.refresh(id))

        assertNull(row(id).lastError)
        assertEquals(Idle, service.state(id).value)
    }

    @Test fun the_count_is_true_at_the_end() = runBlocking {
        val id = addM3u()
        reply("/list", channels(2_345))
        val seen = CopyOnWriteArrayList<RefreshState>()
        val watching = launch(Dispatchers.Unconfined) { service.state(id).collect { seen += it } }

        service.refresh(id)
        watching.cancelAndJoin()

        val counts = seen.filterIsInstance<Loading>().map { it.count }
        assertEquals(2_345, counts.last())
        assertEquals(counts.sorted(), counts)
        assertEquals(Idle, seen.last())
    }

    @Test fun a_refresh_outlives_its_caller() = runBlocking {
        val id = addM3u()
        val body = Stalling(HEADER, channel(1))
        reply("/list", body)
        val caller = launch(Dispatchers.Default) { service.refresh(id) }
        body.started.await(5, TimeUnit.SECONDS)

        caller.cancelAndJoin()
        body.release.countDown()

        withTimeout(5_000) { service.state(id).first { it == Idle } }
        assertEquals(1, count("Item"))
        assertEquals(1, requests.size)
    }

    @Test fun accepting_waits_for_the_running_refresh() = runBlocking {
        val id = addM3u()
        oldItems(id, 100)
        reply("/list", channels(1))
        assertEquals(smaller(100, 1), service.refresh(id))
        requests.clear()
        val body = Stalling(HEADER, channel(1))
        reply("/list", body)

        val plain = async(Dispatchers.Default) { service.refresh(id) }
        body.started.await(5, TimeUnit.SECONDS)
        val accepting = async(Dispatchers.Default) { service.refresh(id, acceptSmaller = true) }
        // Goes away before its turn comes; what the person agreed to still happens.
        val gone = launch(Dispatchers.Default) { service.refresh(id, acceptSmaller = true) }
        delay(100)
        gone.cancelAndJoin()
        assertEquals(1, requests.size)
        body.release.countDown()

        assertEquals(smaller(100, 1), plain.await())
        assertEquals(Idle, accepting.await())
        assertEquals(1, count("Item"))
        assertEquals(2, requests.size)
    }

    @Test fun two_playlists_refresh_at_the_same_time() = runBlocking {
        val first = addM3u(m3uSource(path = "/first"))
        val second = addM3u(m3uSource(path = "/second"))
        val slow = Stalling(channels(1_500), channel(9_999))
        reply("/first", slow)
        reply("/second", channels(1_200))

        val running = async(Dispatchers.Default) { service.refresh(first) }
        slow.started.await(5, TimeUnit.SECONDS)
        assertEquals(Idle, withTimeout(10_000) { service.refresh(second) })
        assertTrue(running.isActive)
        slow.release.countDown()

        assertEquals(Idle, running.await())
        assertEquals(1_501, names(first, LIVE).size)
        assertEquals(1_200, names(second, LIVE).size)
        assertNothingStaged()
    }

    @Test fun a_call_at_the_very_end_starts_another_refresh() = runBlocking {
        for (id in listOf(addM3u(), addXtream())) {
            requests.clear()
            reply("/list", channels(1))
            var late: Deferred<RefreshState>? = null
            atTheEnd = {
                atTheEnd = {}
                assertNothingStagedFor(id)
                late = async(Dispatchers.Default, CoroutineStart.UNDISPATCHED) { service.refresh(id) }
            }

            assertEquals(Idle, service.refresh(id))
            assertEquals(Idle, late!!.await())

            val first = requests.first()
            assertEquals(2, requests.count { it == first })
        }
    }

    @Test fun a_retry_on_a_published_failure_asks_the_server_again() = runBlocking {
        val id = addM3u()
        reply("/list", "", 500)
        var retried: Deferred<RefreshState>? = null
        val watching = launch(Dispatchers.Unconfined) {
            service.state(id).collect {
                if (it is Failed && retried == null) {
                    reply("/list", channels(1))
                    retried = async(Dispatchers.Default, CoroutineStart.UNDISPATCHED) { service.refresh(id) }
                }
            }
        }

        assertEquals(Failed(LoadError.UNREACHABLE), service.refresh(id))
        assertEquals(Idle, retried!!.await())
        watching.cancelAndJoin()

        assertEquals(2, requests.size)
    }

    @Test fun a_refresh_that_breaks_down_does_not_stay_loading() = runBlocking {
        val id = addM3u()
        oldItems(id, 1)
        reply("/list", channels(1))
        atTheEnd = { throw OutOfMemoryError("test") }

        val thrown = runCatching { service.refresh(id) }.exceptionOrNull()

        assertTrue("$thrown", thrown is OutOfMemoryError)
        assertEquals(Failed(LoadError.INTERRUPTED), service.state(id).value)
        assertOldKept(1)
        atTheEnd = {}
        assertEquals(Idle, service.refresh(id))
    }

    /** Seen from the connection that writes, which knows what is not committed yet. */
    private fun assertNothingStagedFor(id: Long) {
        // Within an M3U swap that connection is busy, and other ones still see the old rows.
        if (texts("SELECT kind FROM Playlist WHERE id = $id").single() == "M3U") return
        assertNothingStaged()
    }

    // Changes while a refresh runs

    @Test fun an_edited_source_starts_over() = runBlocking {
        val id = addM3u()
        val body = Stalling(channels(1_500), channel(9_999))
        reply("/list", body)
        reply("/new", channels(3))
        val running = async(Dispatchers.Default) { service.refresh(id) }
        body.started.await(5, TimeUnit.SECONDS)

        playlists.edit(id, "Demo", m3uSource(path = "/new"))
        body.release.countDown()

        assertEquals(Idle, running.await())
        assertEquals(listOf("New 1", "New 2", "New 3"), names(id, LIVE))
        assertEquals(NOW, row(id).updatedAt)
        assertNothingStaged()
    }

    @Test fun a_failure_of_a_replaced_source_is_not_reported() = runBlocking {
        val id = addM3u()
        val body = Stalling(channels(1), "", missing = 10)
        reply("/list", body, SocketEffect.ShutdownConnection)
        reply("/new", channels(3))
        val running = async(Dispatchers.Default) { service.refresh(id) }
        body.started.await(5, TimeUnit.SECONDS)

        playlists.edit(id, "Demo", m3uSource(path = "/new"))
        body.release.countDown()

        assertEquals(Idle, running.await())
        assertNull(row(id).lastError)
        assertEquals(3, count("Item"))
    }

    @Test fun accepting_does_not_carry_over_to_a_new_source() = runBlocking {
        val id = addM3u()
        oldItems(id, 100)
        reply("/list", channels(1))
        service.refresh(id)
        val body = Stalling(HEADER, channel(1))
        reply("/list", body)
        reply("/new", channels(3))
        val running = async(Dispatchers.Default) { service.refresh(id, acceptSmaller = true) }
        body.started.await(5, TimeUnit.SECONDS)

        playlists.edit(id, "Demo", m3uSource(path = "/new"))
        body.release.countDown()

        assertEquals(smaller(100, 3), running.await())
        assertOldKept(100)
    }

    @Test fun renaming_does_not_disturb_a_refresh() = runBlocking {
        val id = addM3u()
        val body = Stalling(HEADER, channel(1))
        reply("/list", body)
        val running = async(Dispatchers.Default) { service.refresh(id) }
        body.started.await(5, TimeUnit.SECONDS)

        playlists.edit(id, "Renamed", m3uSource())
        body.release.countDown()

        assertEquals(Idle, running.await())
        assertEquals("Renamed", row(id).name)
        assertEquals(1, requests.size)
    }

    @Test fun removing_the_playlist_ends_the_refresh_quietly() = runBlocking {
        val id = addM3u()
        val body = Stalling(channels(1_500), channel(9_999))
        reply("/list", body)
        val running = async(Dispatchers.Default) { service.refresh(id) }
        body.started.await(5, TimeUnit.SECONDS)

        playlists.remove(id)
        body.release.countDown()

        assertEquals(Idle, running.await())
        assertEquals(Idle, service.state(id).value)
        for (table in STAGING + listOf("Item", "Category", "Episode", "Playlist")) assertEquals(table, 0, count(table))
        assertEquals(Idle, service.refresh(id))
    }

    // Storage

    @Test fun stopping_ends_every_refresh_and_forgets_what_it_asked() = runBlocking {
        val id = addM3u()
        oldItems(id, 100)
        reply("/list", channels(10))
        assertEquals(smaller(100, 10), service.refresh(id))
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        replies["/list"] = {
            started.countDown()
            release.await(10, TimeUnit.SECONDS)
            MockResponse.Builder().body(channels(100)).build()
        }
        val running = scope.launch { service.refresh(id) }
        started.await(10, TimeUnit.SECONDS)
        // Waits for the first one.
        val waiting = scope.launch { service.refresh(id, acceptSmaller = true) }

        withTimeout(5_000) { service.stop(id) }

        assertEquals(Idle, service.state(id).value)
        assertNothingStaged()
        assertOldKept(100)
        release.countDown()
        withTimeout(5_000) { running.join(); waiting.join() }
        reply("/list", channels(10))
        assertEquals("Nothing is accepted any more", smaller(100, 10), service.refresh(id, acceptSmaller = true))
    }

    @Test fun a_full_disk_keeps_the_old_list() = runBlocking {
        val id = addM3u()
        oldItems(id, 1_000)
        reply("/list", channels(5_000))
        limitPages(pragma("page_count") + 20)

        assertEquals(Failed(LoadError.STORAGE), service.refresh(id))

        assertOldKept(1_000)
        assertNull(row(id).updatedAt)
        assertEquals(Failed(LoadError.STORAGE), service.state(id).value)

        limitPages(1_000_000)
        assertEquals(Idle, service.refresh(id))
        assertEquals(5_000, count("Item"))
    }

    private fun limitPages(count: Int) {
        assertEquals(count, pragma("max_page_count = $count"))
    }

    /** In a transaction, because only that is sure to use the connection that writes. */
    private fun pragma(text: String): Int = with(db.openHelper.writableDatabase) {
        beginTransaction()
        try {
            query("PRAGMA $text").use {
                it.moveToFirst()
                it.getInt(0)
            }
        } finally {
            endTransaction()
        }
    }

    @Test fun a_disk_that_fills_up_during_the_swap_keeps_the_old_list() = runBlocking {
        val id = addM3u()
        oldItems(id, 1_000)
        reply("/list", channels(5_000))
        // Makes only the last step fail, after the old rows have been deleted.
        db.openHelper.writableDatabase.execSQL(
            "CREATE TEMP TRIGGER full BEFORE INSERT ON Category BEGIN SELECT RAISE(ABORT, 'full'); END",
        )

        assertEquals(Failed(LoadError.STORAGE), service.refresh(id))

        assertOldKept(1_000)
        assertEquals("STORAGE", row(id).lastError)
        assertNothingStaged()
    }

    @Test fun an_m3u_that_cannot_be_recorded_is_not_swapped() = runBlocking {
        val id = addM3u()
        oldItems(id, 10)
        reply("/list", channels(20))
        db.openHelper.writableDatabase.execSQL(
            "CREATE TEMP TRIGGER full BEFORE UPDATE OF updatedAt ON Playlist BEGIN SELECT RAISE(ABORT, 'full'); END",
        )

        assertEquals(Failed(LoadError.STORAGE), service.refresh(id))

        assertOldKept(10)
        assertEquals("STORAGE", row(id).lastError)
        assertNothingStaged()
    }

    @Test fun states_and_errors_hold_no_login() = runBlocking {
        val id = addXtream()
        reply("get_live_streams", "<html>demo secret</html>")

        val state = service.refresh(id)

        for (text in listOf(state.toString(), row(id).lastError!!)) {
            assertFalse("demo" in text || "secret" in text || server.hostName in text)
        }
    }

    /**
     * Sends [first], then holds [rest] back until [release]. The announced length is [missing] bytes
     * more than that.
     */
    private class Stalling(
        private val first: String,
        private val rest: String,
        private val missing: Int = 0,
    ) : MockResponseBody {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)

        override val contentLength = (first.length + rest.length + missing).toLong()

        override fun writeTo(sink: BufferedSink) {
            sink.writeUtf8(first).flush()
            started.countDown()
            release.await(10, TimeUnit.SECONDS)
            sink.writeUtf8(rest).flush()
        }
    }

    /** Like the real one, it never seals the same text to the same bytes. */
    private class FakeSecretBox : SecretBox {
        private val sealed = AtomicInteger()
        @Volatile var lost = false
        @Volatile var sealFails = false

        override fun seal(text: String): ByteArray {
            if (sealFails) throw GeneralSecurityException("test")
            return byteArrayOf(sealed.incrementAndGet().toByte()) + text.reversed().toByteArray()
        }

        override fun open(data: ByteArray): String {
            if (lost) throw SecretLostException()
            return String(data, 1, data.size - 1).reversed()
        }
    }

    private companion object {
        const val NOW = 1_790_000_000_000
        const val HEADER = "#EXTM3U\n"
        val STAGING = listOf("StagedItem", "StagedCategory", "StagedEpisode")
    }
}
