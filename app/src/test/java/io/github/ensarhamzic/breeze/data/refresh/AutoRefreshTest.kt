package io.github.ensarhamzic.breeze.data.refresh

import io.github.ensarhamzic.breeze.data.Downloads
import io.github.ensarhamzic.breeze.data.RefreshEvery
import io.github.ensarhamzic.breeze.data.db.BreezeDb
import io.github.ensarhamzic.breeze.data.db.Playlist
import io.github.ensarhamzic.breeze.data.db.openBreezeDb
import io.github.ensarhamzic.breeze.data.guide.GuideImporter
import io.github.ensarhamzic.breeze.data.m3u.M3uClient
import io.github.ensarhamzic.breeze.data.playlist.PlaylistRepository
import io.github.ensarhamzic.breeze.data.playlist.SecretBox
import io.github.ensarhamzic.breeze.data.playlist.Source
import io.github.ensarhamzic.breeze.data.settingsStore
import io.github.ensarhamzic.breeze.data.SettingsStore
import io.github.ensarhamzic.breeze.data.xtream.LoadError
import io.github.ensarhamzic.breeze.data.xtream.LoadException
import io.github.ensarhamzic.breeze.data.xtream.XtreamClient
import io.github.ensarhamzic.breeze.data.xtream.XtreamLogin
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okio.Buffer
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
import org.robolectric.RuntimeEnvironment

private const val START = 1_800_000_000_000

private const val ACCOUNT = "/player_api.php"
private const val LIVE = "get_live_streams"
private const val GUIDE = "/xmltv.php"

/** The one check behind the background job and opening the app. */
@RunWith(RobolectricTestRunner::class)
class AutoRefreshTest {
    @get:Rule val folder = TemporaryFolder()

    private val server = MockWebServer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** What was asked of the server: the `action`, or the path when there is none. */
    private val requests = CopyOnWriteArrayList<String>()
    private val replies = HashMap<String, () -> MockResponse>()

    @Volatile private var now = START
    @Volatile private var online = true

    /** Right before a playlist is changed or removed. */
    private var atChange: suspend () -> Unit = {}

    private lateinit var db: BreezeDb
    private lateinit var settings: SettingsStore
    private lateinit var playlists: PlaylistRepository
    private lateinit var service: RefreshService
    private lateinit var auto: AutoRefresh

    @Before fun open() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val asked = request.url.queryParameter("action") ?: request.url.encodedPath
                requests += asked
                return replies[asked]?.invoke() ?: MockResponse.Builder().body("[]").build()
            }
        }
        server.start()
        reply(ACCOUNT, """{"user_info":{"auth":1,"max_connections":1,"allowed_output_formats":["ts"]}}""")
        reply(LIVE, """[{"stream_id":1,"name":"One","epg_channel_id":"one.hr"}]""")
        replyGuide()
        db = openBreezeDb(RuntimeEnvironment.getApplication(), File(folder.root, "test.db").path)
        settings = settingsStore(scope) { File(folder.root, "settings.preferences_pb") }
        val http = OkHttpClient()
        val xtream = XtreamClient(http)
        val m3u = M3uClient(http)
        playlists = PlaylistRepository(db.catalogDao(), PlainBox, settings, xtream, m3u) { id, change ->
            auto.whileStopped(id) {
                atChange()
                change()
            }
        }
        val labels = CatalogLabels(other = "Other", untitled = "Untitled")
        service = RefreshService(CatalogImporter(db, playlists, xtream, m3u, labels, Downloads(File(folder.root, "lists")), clock = { now }), scope)
        val guide = GuideImporter(db, playlists, http, Downloads(File(folder.root, "guide")), clock = { now })
        auto = AutoRefresh(db.catalogDao(), playlists, settings, service, guide, online = { online }, clock = { now })
    }

    @After fun close() {
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        db.close()
        server.close()
    }

    private fun reply(asked: String, body: String, code: Int = 200) {
        replies[asked] = { MockResponse.Builder().code(code).body(body).build() }
    }

    private fun replyGuide() {
        val format = DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(ZoneOffset.UTC)
        replies[GUIDE] = {
            val start = format.format(Instant.ofEpochMilli(now))
            val stop = format.format(Instant.ofEpochMilli(now + 1.hours.inWholeMilliseconds))
            val programme = """<programme start="$start +0000" stop="$stop +0000" channel="one.hr">""" +
                "<title>News</title></programme>"
            MockResponse.Builder().body("<tv>$programme</tv>").build()
        }
    }

    private fun login(password: String = "secret") =
        Source.Xtream(XtreamLogin(server.url("/").toString().trimEnd('/'), "demo", password))

    private suspend fun add(source: Source = login()): Long =
        playlists.add("Demo", source).also { requests.clear() }

    private suspend fun row(id: Long): Playlist = db.catalogDao().playlist(id)!!

    private suspend fun every(value: RefreshEvery) = settings.update { it.copy(refreshEvery = value) }

    private fun pass(time: kotlin.time.Duration) {
        now += time.inWholeMilliseconds
    }

    /** What one check of the playlist asks the server for. */
    private suspend fun check(id: Long): List<String> {
        requests.clear()
        auto.check(id)
        return requests.toList()
    }

    private fun List<String>.askedForList() = ACCOUNT in this

    private fun List<String>.askedForGuide() = GUIDE in this

    @Test fun loads_the_list_and_then_the_guide() = runBlocking {
        val id = add()

        val asked = check(id)

        assertEquals(ACCOUNT, asked.first())
        assertEquals(GUIDE, asked.last())
        assertEquals(START, row(id).updatedAt)
        assertEquals(START, row(id).guideUpdatedAt)
    }

    @Test fun leaves_a_fresh_playlist_alone() = runBlocking {
        val id = add()
        check(id)

        pass(11.hours)

        assertEquals(emptyList<String>(), check(id))
    }

    @Test fun the_guide_is_refreshed_without_a_stale_list() = runBlocking {
        val id = add()
        check(id)

        pass(12.hours)

        assertEquals(listOf(GUIDE), check(id))
        assertEquals(START, row(id).updatedAt)
        assertEquals(now, row(id).guideUpdatedAt)
    }

    @Test fun manual_asks_nothing_also_about_a_list_that_was_never_loaded() = runBlocking {
        every(RefreshEvery.MANUAL)
        val id = add()

        assertEquals(emptyList<String>(), check(id))
        assertNull(row(id).triedAt)
        assertNull(row(id).guideTriedAt)
    }

    @Test fun manual_also_stops_the_guide() = runBlocking {
        val id = add()
        check(id)
        every(RefreshEvery.MANUAL)

        pass(999.hours)

        assertEquals(emptyList<String>(), check(id))
    }

    /** What a refresh the person asked for does after the list. */
    private suspend fun askedGuide(id: Long): List<String> {
        requests.clear()
        auto.loadGuide(id)
        return requests.toList()
    }

    @Test fun a_guide_that_was_asked_for_loads_whatever_the_setting() = runBlocking {
        val id = add()
        every(RefreshEvery.MANUAL)
        service.refresh(id)

        assertEquals(listOf(GUIDE), askedGuide(id))
        assertEquals(START, row(id).guideUpdatedAt)
        pass(11.hours)
        assertEquals("still fresh", emptyList<String>(), askedGuide(id))
        pass(1.hours)
        assertEquals(listOf(GUIDE), askedGuide(id))
    }

    @Test fun a_guide_that_was_asked_for_does_not_wait_after_a_failure() = runBlocking {
        val id = add()
        reply(GUIDE, "", 500)
        check(id)
        assertEquals(emptyList<String>(), check(id))

        assertEquals(listOf(GUIDE), askedGuide(id))
    }

    @Test fun a_clock_moved_back_refreshes_both() = runBlocking {
        val id = add()
        check(id)

        pass((-48).hours)

        val asked = check(id)
        assertTrue(asked.askedForList() && asked.askedForGuide())
    }

    @Test fun the_attempt_time_is_stored_before_the_request() = runBlocking {
        val id = add()
        val stored = CopyOnWriteArrayList<Long?>()
        val account = replies.getValue(ACCOUNT)
        replies[ACCOUNT] = {
            runBlocking { stored += row(id).triedAt }
            account()
        }
        val guide = replies.getValue(GUIDE)
        replies[GUIDE] = {
            runBlocking { stored += row(id).guideTriedAt }
            guide()
        }

        check(id)

        assertEquals(listOf(START, START), stored.toList())
    }

    @Test fun a_failed_list_is_tried_again_after_an_hour() = runBlocking {
        val id = add(m3uWithoutGuide())
        reply("/list", "", code = 500)
        assertEquals(listOf("/list"), check(id))

        pass(59.minutes)
        assertEquals(emptyList<String>(), check(id))

        pass(1.minutes)
        assertEquals(listOf("/list"), check(id))
    }

    private fun m3uWithoutGuide(): Source {
        reply("/list", "#EXTM3U\n#EXTINF:-1 tvg-id=\"one.hr\",One\nhttp://example.test:8080/1.ts\n")
        return Source.M3u(server.url("/list").toString())
    }

    @Test fun a_much_smaller_list_is_tried_again_after_an_hour() = runBlocking {
        reply(LIVE, """[{"stream_id":1,"name":"One"},{"stream_id":2,"name":"Two"},{"stream_id":3,"name":"Three"}]""")
        val id = add()
        check(id)
        reply(LIVE, "[]")

        pass(24.hours)
        assertTrue(check(id).askedForList())
        assertEquals(START, row(id).updatedAt)

        pass(59.minutes)
        assertEquals(emptyList<String>(), check(id))

        pass(1.minutes)
        assertTrue(check(id).askedForList())
    }

    @Test fun a_failed_guide_is_tried_again_after_an_hour() = runBlocking {
        val id = add()
        reply(GUIDE, "", code = 500)
        assertTrue(check(id).askedForGuide())

        pass(59.minutes)
        assertEquals(emptyList<String>(), check(id))

        pass(1.minutes)
        assertEquals(listOf(GUIDE), check(id))
    }

    @Test fun a_cut_guide_is_tried_again_after_an_hour_and_a_complete_one_after_twelve() = runBlocking {
        val id = add()
        val complete = replies.getValue(GUIDE)
        cutGuide()
        assertTrue(check(id).askedForGuide())
        assertNull(row(id).guideUpdatedAt)
        assertEquals("What arrived is there", 1, programmes())

        pass(59.minutes)
        assertEquals(emptyList<String>(), check(id))
        pass(1.minutes)
        assertEquals(listOf(GUIDE), check(id))

        replies[GUIDE] = complete
        pass(1.hours)
        assertEquals(listOf(GUIDE), check(id))
        assertEquals(now, row(id).guideUpdatedAt)
        pass(12.hours - 1.minutes)
        assertEquals(emptyList<String>(), check(id))
        pass(1.minutes)
        assertEquals(listOf(GUIDE), check(id))
    }

    @Test fun manual_does_not_try_a_cut_guide_again() = runBlocking {
        val id = add()
        cutGuide()
        check(id)
        every(RefreshEvery.MANUAL)

        pass(999.hours)

        assertEquals(emptyList<String>(), check(id))
    }

    private fun cutGuide() {
        val complete = replies.getValue(GUIDE)
        replies[GUIDE] = {
            val text = complete().body!!.let { body -> Buffer().also(body::writeTo).readUtf8() }
            MockResponse.Builder().body(text.substringBefore("</tv>")).build()
        }
    }

    private fun programmes(): Int =
        db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM Programme").use { it.moveToFirst(); it.getInt(0) }

    @Test fun the_guide_is_tried_after_a_failed_list() = runBlocking {
        val id = add()
        check(id)
        reply(ACCOUNT, "", code = 500)

        pass(24.hours)

        assertEquals(listOf(ACCOUNT, GUIDE), check(id))
        assertEquals(now, row(id).guideUpdatedAt)
    }

    @Test fun an_attempt_time_in_the_future_does_not_block() = runBlocking {
        val id = add()
        reply(ACCOUNT, "", code = 500)
        check(id)

        pass((-1).minutes)

        assertTrue(check(id).askedForList())
    }

    @Test fun a_new_source_clears_both_waits() = runBlocking {
        val id = add()
        reply(GUIDE, "", code = 500)
        check(id)

        playlists.edit(id, "Demo", login("changed"))

        assertNull(row(id).triedAt)
        assertNull(row(id).guideTriedAt)
        replyGuide()
        val asked = check(id)
        assertTrue(asked.askedForList() && asked.askedForGuide())
    }

    @Test fun a_new_name_keeps_the_waits() = runBlocking {
        val id = add()
        check(id)

        playlists.edit(id, "Other name", login())

        assertEquals(START, row(id).triedAt)
        assertEquals(START, row(id).guideTriedAt)
    }

    @Test fun a_playlist_without_guide_ids_asks_for_no_guide() = runBlocking {
        reply(LIVE, """[{"stream_id":1,"name":"One"}]""")
        val id = add()

        val asked = check(id)

        assertTrue(asked.askedForList())
        assertTrue(!asked.askedForGuide())
        assertNull(row(id).guideTriedAt)
    }

    @Test fun a_playlist_without_a_guide_address_asks_for_no_guide() = runBlocking {
        val id = add(m3uWithoutGuide())

        assertEquals(listOf("/list"), check(id))
        assertNull(row(id).guideTriedAt)
    }

    @Test fun all_playlists_are_checked_and_a_failing_one_stops_nothing() = runBlocking {
        val first = add(m3uWithoutGuide())
        val second = add()
        reply("/list", "", code = 500)
        requests.clear()

        auto.checkAll()

        assertNull(row(first).updatedAt)
        assertEquals(START, row(second).updatedAt)
    }

    @Test fun a_lost_login_stops_nothing() = runBlocking {
        val first = add()
        val second = add()
        db.openHelper.writableDatabase.execSQL("UPDATE Playlist SET secret = x'00' WHERE id = $first")

        auto.checkAll()

        assertEquals(START, row(second).updatedAt)
    }

    @Test fun opening_checks_only_the_active_playlist() = runBlocking {
        val first = add()
        val second = add()
        playlists.select(first)

        auto.checkActive()

        assertEquals(START, row(first).updatedAt)
        assertNull(row(second).updatedAt)
    }

    @Test fun two_checks_at_once_load_each_thing_once() = runBlocking {
        val id = add()

        List(2) { async(Dispatchers.Default) { auto.check(id) } }.awaitAll()

        assertEquals(1, requests.count { it == ACCOUNT })
        assertEquals(1, requests.count { it == GUIDE })
        assertEquals(GUIDE, requests.last())
    }

    @Test fun a_stopped_check_is_cancelled() = runBlocking {
        val id = add()
        val asked = CountDownLatch(1)
        val answer = CountDownLatch(1)
        replies[GUIDE] = {
            asked.countDown()
            answer.await(10, TimeUnit.SECONDS)
            MockResponse.Builder().code(500).build()
        }
        val check = launch(Dispatchers.Default) { auto.check(id) }
        assertTrue(asked.await(10, TimeUnit.SECONDS))

        check.cancelAndJoin()
        answer.countDown()

        assertTrue(check.isCancelled)
        assertEquals(START, row(id).guideTriedAt)
    }

    @Test fun without_a_network_nothing_is_asked_and_no_attempt_counts() = runBlocking {
        val id = add()
        db.openHelper.writableDatabase.execSQL("UPDATE Playlist SET lastError = 'UNREACHABLE'")
        online = false

        assertEquals(emptyList<String>(), check(id))
        assertNull(row(id).triedAt)
        assertNull(row(id).guideTriedAt)
        assertEquals("UNREACHABLE", row(id).lastError)

        online = true
        val asked = check(id)
        assertTrue(asked.askedForList() && asked.askedForGuide())
    }

    @Test fun a_network_lost_after_the_list_leaves_the_guide_for_later() = runBlocking {
        val id = add()
        replies["get_series"] = {
            online = false
            MockResponse.Builder().body("[]").build()
        }

        assertTrue(!check(id).askedForGuide())
        assertEquals(START, row(id).triedAt)
        assertEquals(START, row(id).updatedAt)
        assertNull(row(id).guideTriedAt)
    }

    @Test fun the_guide_waits_for_a_list_that_a_stopped_check_left_running() = runBlocking {
        val id = add()
        check(id)
        pass(24.hours)
        requests.clear()
        val asked = CountDownLatch(1)
        val answer = CountDownLatch(1)
        replies[LIVE] = {
            asked.countDown()
            answer.await(10, TimeUnit.SECONDS)
            MockResponse.Builder().body("""[{"stream_id":1,"name":"One","epg_channel_id":"one.hr"}]""").build()
        }
        val stopped = launch(Dispatchers.Default) { auto.check(id) }
        assertTrue(asked.await(10, TimeUnit.SECONDS))
        stopped.cancelAndJoin()

        val next = launch(Dispatchers.Default) { auto.check(id) }
        // It cannot finish while the list is loading, however long it is given.
        assertNull(withTimeoutOrNull(1_000) { next.join() })
        assertTrue(!requests.askedForGuide())

        answer.countDown()
        withTimeout(10_000) { next.join() }
        assertEquals(GUIDE, requests.last())
        assertEquals(1, requests.count { it == GUIDE })
    }

    // Changing a playlist while it loads

    /** An answer that is only given at the end of the test. */
    private inner class Hold(asked: String) {
        private val arrived = CountDownLatch(1)
        private val release = CountDownLatch(1)
        private val answer = replies.getValue(asked)

        init {
            replies[asked] = {
                arrived.countDown()
                release.await(10, TimeUnit.SECONDS)
                answer()
            }
        }

        fun await() = assertTrue(arrived.await(10, TimeUnit.SECONDS))

        fun letGo() = release.countDown()
    }

    private fun count(table: String): Int =
        db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM $table").use { it.moveToFirst(); it.getInt(0) }

    @Test fun a_new_login_stops_the_list_that_is_loading() = runBlocking {
        val id = add()
        val hold = Hold(LIVE)
        val loading = scope.launch { service.refresh(id) }
        hold.await()

        var wasStopped = false
        atChange = { wasStopped = withTimeoutOrNull(500) { service.awaitRunning(id) } != null }
        // Returns although the server has not answered yet.
        withTimeout(5_000) { playlists.edit(id, "Demo", login("changed")) }

        assertTrue("Ended before the change was written", wasStopped)
        withTimeout(1_000) { loading.join() }
        assertEquals(RefreshState.Idle, service.state(id).value)
        hold.letGo()
        service.awaitRunning(id)
        assertEquals(0, count("Item"))
        assertEquals(0, count("StagedItem"))
        assertNull(row(id).updatedAt)
        assertNull(row(id).lastError)
    }

    @Test fun a_new_login_stops_the_guide_that_is_loading() = runBlocking {
        val id = add()
        val hold = Hold(GUIDE)
        val check = scope.async { auto.check(id) }
        hold.await()

        withTimeout(5_000) { playlists.edit(id, "Demo", login("changed")) }

        withTimeout(5_000) { check.await() }
        hold.letGo()
        assertEquals(0, count("Programme"))
        assertNull(row(id).guideUpdatedAt)
        assertEquals(GuideState.IDLE, auto.guide(id).value)
    }

    @Test fun a_removed_playlist_stops_loading_and_the_others_go_on() = runBlocking {
        val first = add()
        val second = add()
        val hold = Hold(GUIDE)
        val check = scope.async { auto.checkAll() }
        hold.await()

        withTimeout(5_000) { playlists.remove(first) }
        hold.letGo()
        withTimeout(10_000) { check.await() }

        assertNull(db.catalogDao().playlist(first))
        assertEquals(START, row(second).guideUpdatedAt)
        assertEquals("Only of the second one", 1, count("Programme"))
        assertEquals(0, count("StagedProgramme"))
    }

    @Test fun a_new_name_or_a_wrong_login_stops_nothing() = runBlocking {
        val id = add()
        val hold = Hold(LIVE)
        val loading = scope.async { service.refresh(id) }
        hold.await()

        playlists.edit(id, "Other", login())
        reply(ACCOUNT, "", 512)
        try {
            playlists.edit(id, "Other", login("wrong"))
        } catch (e: LoadException) {
            assertEquals(LoadError.BAD_LOGIN, e.error)
        }
        hold.letGo()

        withTimeout(10_000) { loading.await() }
        assertEquals(1, count("Item"))
    }

    @Test fun nothing_begins_to_load_while_a_playlist_is_changed() = runBlocking {
        val id = add()

        auto.whileStopped(id) {
            // It is given a chance, and finds that it is not its turn.
            val check = scope.launch { auto.check(id) }
            assertNull(withTimeoutOrNull(300) { check.join() })
            assertEquals(emptyList<String>(), requests)
        }

        withTimeout(10_000) { while (row(id).guideUpdatedAt == null) kotlinx.coroutines.delay(20) }
    }

    // What the person sees of the guide

    @Test fun refreshing_now_also_loads_a_guide_that_is_still_fresh() = runBlocking {
        val id = add()
        check(id)
        requests.clear()
        pass(1.hours)

        auto.loadGuide(id, evenFresh = true)

        assertEquals(listOf(GUIDE), requests)
        assertEquals(now, row(id).guideUpdatedAt)
    }

    @Test fun the_guide_says_that_it_is_loading_and_that_it_failed() = runBlocking {
        val id = add()
        service.refresh(id)
        assertEquals(GuideState.IDLE, auto.guide(id).value)
        val hold = Hold(GUIDE)
        val loading = scope.launch { auto.loadGuide(id) }
        hold.await()
        assertEquals(GuideState.LOADING, auto.guide(id).value)
        hold.letGo()
        loading.join()
        assertEquals(GuideState.IDLE, auto.guide(id).value)

        reply(GUIDE, "", 500)
        pass(1.minutes)
        auto.loadGuide(id, evenFresh = true)
        assertEquals(GuideState.FAILED, auto.guide(id).value)

        replyGuide()
        cutGuide()
        pass(1.minutes)
        auto.loadGuide(id, evenFresh = true)
        assertEquals("Only a part has arrived", GuideState.FAILED, auto.guide(id).value)

        replyGuide()
        pass(1.minutes)
        auto.loadGuide(id, evenFresh = true)
        assertEquals(GuideState.IDLE, auto.guide(id).value)
    }

    private object PlainBox : SecretBox {
        override fun seal(text: String) = text.toByteArray()

        override fun open(data: ByteArray): String {
            check(data.size > 1)
            return String(data)
        }
    }
}
