package io.github.ensarhamzic.breeze.data.xtream

import io.github.ensarhamzic.breeze.data.db.ItemType
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockResponseBody
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import okio.BufferedSink
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class XtreamClientTest {
    private val server = MockWebServer()
    private val client = XtreamClient(OkHttpClient(), clock = { NOW })
    private lateinit var login: XtreamLogin

    @Before fun start() {
        server.start()
        login = XtreamLogin(server.url("/").toString(), "demo", "secret")
    }

    @After fun stop() = server.close()

    private fun reply(body: String, code: Int = 200) =
        server.enqueue(MockResponse.Builder().code(code).body(body).build())

    private fun items(type: ItemType = ItemType.LIVE): List<XtreamItem> = runBlocking {
        buildList { client.items(login, type) { add(it) } }
    }

    private fun account(userInfo: String): Account {
        reply("""{"user_info":$userInfo,"server_info":{"url":"example.test","ports":[1,2]}}""")
        return runBlocking { client.account(login) }
    }

    private fun loadError(block: suspend () -> Unit): LoadException {
        try {
            runBlocking { block() }
        } catch (e: LoadException) {
            return e
        }
        fail("Expected a LoadException")
        throw AssertionError()
    }

    private fun assertError(expected: LoadError, block: suspend () -> Unit) =
        assertEquals(expected, loadError(block).error)

    @Test fun number_or_text_or_null_field() {
        reply(
            """[
            {"stream_id":7,"name":"One","stream_icon":"","category_id":null,"epg_channel_id":"","extra":{"a":[1]}},
            {"stream_id":"7","name":null,"stream_icon":"http://example.test/a.png","category_id":3,"epg_channel_id":5},
            {"stream_id":null,"name":"No id"},
            {"stream_id":"","name":"Empty id"},
            "junk",
            {"name":123,"stream_id":8,"category_id":"4","container_extension":"mkv"}
            ]""",
        )

        assertEquals(
            listOf(
                XtreamItem("7", "One", null, null, null, null),
                XtreamItem("7", "", "http://example.test/a.png", "3", "5", null),
                XtreamItem("8", "123", null, "4", null, "mkv"),
            ),
            items(),
        )
    }

    // The short guide

    private fun shortGuide(body: String): List<ShortProgramme> {
        reply(body)
        return runBlocking { client.shortGuide(login, "7") }
    }

    private fun base64(text: String) = Base64.getEncoder().encodeToString(text.toByteArray())

    private fun listing(title: String, start: Any?, stop: Any?, more: String = "") =
        "{\"id\":\"1\",\"title\":\"$title\",\"start_timestamp\":$start,\"stop_timestamp\":$stop$more}"

    @Test fun reads_a_short_guide() {
        val found = shortGuide(
            "{\"epg_listings\":[" +
                listing(base64("Vesti: Čačak"), "\"1800003600\"", "\"1800007200\"", ",\"channel_id\":null,\"extra\":[1]") + "," +
                listing(base64("Now"), 1800000000, 1800003600) + "]}",
        )

        assertEquals(
            listOf(
                ShortProgramme(1_800_000_000_000, 1_800_003_600_000, "Now"),
                ShortProgramme(1_800_003_600_000, 1_800_007_200_000, "Vesti: Čačak"),
            ),
            found,
        )
        val url = server.takeRequest().url
        assertEquals("/player_api.php", url.encodedPath)
        assertEquals(
            listOf("get_short_epg", "7", "4", "demo", "secret"),
            listOf("action", "stream_id", "limit", "username", "password").map(url::queryParameter),
        )
    }

    @Test fun titles_are_only_decoded_when_all_of_them_are_encoded() {
        fun titles(vararg titles: String) = shortGuide(
            "{\"epg_listings\":[" + titles.withIndex().joinToString(",") { (i, title) -> listing(title, 100 + i, 101 + i) } + "]}",
        ).map { it.title }

        assertEquals(listOf("News", "Film"), titles("News", "Film"))
        assertEquals(listOf("Football", "TV 5"), titles("Football", "TV 5"))
        // "abcd" could be either, but its neighbor could not.
        assertEquals(listOf("QUJD", "The Film"), titles("QUJD", "The Film"))
        assertEquals(listOf("ABC", "Film"), titles("QUJD", base64("Film")))
        assertEquals(listOf("Film"), titles(base64(" Film\n")))
        assertEquals(1_000, titles("x y".repeat(2_000)).single().length)
    }

    @Test fun listings_without_a_title_or_a_time_are_left_out() {
        val found = shortGuide(
            "{\"epg_listings\":[" + listOf(
                listing("", 100, 200), listing(" ", 100, 200),
                "{\"title\":null,\"start_timestamp\":100,\"stop_timestamp\":200}",
                listing("No start", null, 200), listing("No start", "\"\"", 200), listing("Zero", 0, 200),
                "{\"title\":\"Only text\",\"start\":\"2026-12-30 12:00:00\",\"end\":\"2026-12-30 13:00:00\"}",
                listing("Too late", 9223372036854775, 9223372036854775807),
                "7", "null",
                listing("Good one", 400, 500),
            ).joinToString(",") + "]}",
        )

        assertEquals(listOf(ShortProgramme(400_000, 500_000, "Good one")), found)
        assertEquals(emptyList<ShortProgramme>(), shortGuide("{\"epg_listings\":[" + listing(base64(" "), 100, 200) + "]}"))
        assertEquals(emptyList<ShortProgramme>(), shortGuide("{\"epg_listings\":[" + listing("Backwards", 300, 200) + "]}"))
    }

    @Test fun a_missing_end_is_found_in_another_way() {
        val texts = ",\"start\":\"2026-12-30 12:00:00\",\"end\":\"2026-12-30 12:01:00\""
        val found = shortGuide(
            "{\"epg_listings\":[" + listOf(
                listing("From the texts", 100, null, texts), listing("Until the next", 200, "\"\""), listing("The last", 300, null),
            ).joinToString(",") + "]}",
        )

        assertEquals(
            listOf(ShortProgramme(100_000, 160_000, "From the texts"), ShortProgramme(200_000, 300_000, "Until the next")), found,
        )
        val stop = shortGuide("{\"epg_listings\":[{\"title\":\"A b\",\"start_timestamp\":100,\"end_timestamp\":150}]}")
        assertEquals(listOf(ShortProgramme(100_000, 150_000, "A b")), stop)
    }

    @Test fun an_impossible_end_does_not_hide_a_good_one() {
        val texts = ",\"start\":\"2026-12-30 12:00:00\",\"end\":\"2026-12-30 12:01:00\""
        val found = shortGuide(
            "{\"epg_listings\":[" + listOf(
                listing("Other field", 100, 100, ",\"end_timestamp\":150"), listing("From the texts", 200, 5, texts),
                listing("Until the next", 300, 300), listing("The last", 400, 450),
            ).joinToString(",") + "]}",
        )

        assertEquals(listOf(100L to 150L, 200L to 260L, 300L to 400L, 400L to 450L), found.map { it.start / 1_000 to it.stop / 1_000 })
    }

    @Test fun a_channel_can_have_no_short_guide() {
        for (body in listOf("{\"epg_listings\":[]}", "{\"epg_listings\":null}", "{\"epg_listings\":\"\"}", "{\"epg_listings\":{}}", "[]", "null")) {
            assertEquals(body, emptyList<ShortProgramme>(), shortGuide(body))
        }
    }

    @Test fun a_refused_login_for_the_short_guide_is_recognized() {
        for (code in listOf(401, 403, 512)) {
            reply("", code)
            assertError(LoadError.BAD_LOGIN) { client.shortGuide(login, "7") }
        }
        for (user in listOf("{\"auth\":0}", "{\"auth\":\"0\"}", "{\"auth\":1,\"status\":\"Expired\"}", "{\"status\":\"Banned\"}")) {
            reply("{\"user_info\":$user}")
            assertError(LoadError.BAD_LOGIN) { client.shortGuide(login, "7") }
        }
        reply("", 500)
        assertError(LoadError.UNREACHABLE) { client.shortGuide(login, "7") }
        // The answer of a server that does not know the action.
        reply("{\"user_info\":{\"auth\":1}}")
        assertError(LoadError.NOT_A_PLAYLIST) { client.shortGuide(login, "7") }
        reply("<html>")
        assertError(LoadError.NOT_A_PLAYLIST) { client.shortGuide(login, "7") }
    }

    @Test fun each_type_has_its_actions_and_fields() {
        reply("""[{"stream_id":1,"name":"Film","stream_icon":"i","container_extension":"mp4"}]""")
        reply("""[{"series_id":2,"name":"Show","cover":"c","category_id":"9"}]""")
        ItemType.entries.forEach { reply("""[{"category_id":1,"category_name":"News","parent_id":0}]""") }

        assertEquals(listOf(XtreamItem("1", "Film", "i", null, null, "mp4")), items(ItemType.MOVIE))
        assertEquals(listOf(XtreamItem("2", "Show", "c", "9", null, null)), items(ItemType.SERIES))
        ItemType.entries.forEach {
            assertEquals(listOf(XtreamCategory("1", "News")), runBlocking { client.categories(login, it) })
        }

        assertEquals(
            listOf(
                "get_vod_streams", "get_series", "get_live_categories", "get_vod_categories",
                "get_series_categories",
            ),
            List(5) { server.takeRequest().url.queryParameter("action") },
        )
    }

    @Test fun login_is_encoded_and_sub_path_kept() {
        reply("""[]""")
        val odd = XtreamLogin(server.url("/panel/get.php?x=1").toString(), "a b&c", "p+q=#/%")

        runBlocking { client.categories(odd, ItemType.LIVE) }

        val url = server.takeRequest().url
        assertEquals("/panel/player_api.php", url.encodedPath)
        assertEquals("a b&c", url.queryParameter("username"))
        assertEquals("p+q=#/%", url.queryParameter("password"))
    }

    @Test fun account_without_action() {
        val account = account(
            """{"auth":1,"status":"Active","exp_date":"1799316366","max_connections":"1",
            "allowed_output_formats":["m3u8","ts"]}""",
        )

        assertEquals(Account(1_799_316_366_000, 1, "ts"), account)
        assertNull(server.takeRequest().url.queryParameter("action"))
    }

    @Test fun account_without_expiry() {
        assertNull(account("""{"auth":"1","exp_date":null}""").expiresAt)
        assertNull(account("""{"auth":true,"exp_date":"","max_connections":2}""").expiresAt)
    }

    @Test fun bad_login() {
        for (info in listOf("""{"auth":0}""", """{"auth":"0"}""", """{"auth":1,"status":"Banned"}""", """{"auth":1,"status":"Disabled"}""")) {
            assertError(LoadError.BAD_LOGIN) { account(info) }
        }
        for (code in listOf(401, 403, 512)) {
            reply("", code)
            assertError(LoadError.BAD_LOGIN) { client.account(login) }
        }
    }

    @Test fun expired_login() {
        assertError(LoadError.EXPIRED) { account("""{"auth":1,"status":"Expired"}""") }
        assertError(LoadError.EXPIRED) { account("""{"auth":0,"status":"Expired"}""") }
        assertError(LoadError.EXPIRED) {
            account("""{"auth":1,"status":"Active","exp_date":"${NOW / 1000 - 1}"}""")
        }
        assertEquals(NOW + 1000, account("""{"auth":1,"exp_date":${NOW / 1000 + 1}}""").expiresAt)
    }

    @Test fun http_errors_after_login() {
        for ((code, error) in listOf(
            401 to LoadError.BAD_LOGIN, 403 to LoadError.BAD_LOGIN, 404 to LoadError.UNREACHABLE,
            500 to LoadError.UNREACHABLE, 512 to LoadError.UNREACHABLE,
        )) {
            reply("[]", code)
            assertError(error) { client.categories(login, ItemType.LIVE) }
        }
        reply("", 500)
        assertError(LoadError.UNREACHABLE) { client.account(login) }
    }

    @Test fun unreachable() {
        val closed = MockWebServer().apply { start() }
        val url = closed.url("/").toString()
        closed.close()

        assertError(LoadError.UNREACHABLE) { client.account(login.copy(server = url)) }
        assertError(LoadError.UNREACHABLE) { client.account(login.copy(server = "http://nothing.invalid")) }
        assertError(LoadError.UNREACHABLE) { client.account(login.copy(server = "not an address")) }

        server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.ShutdownConnection).build())
        assertError(LoadError.UNREACHABLE) { client.account(login) }
    }

    @Test fun cut_response() {
        val whole = """[{"stream_id":1}]"""
        // Complete JSON, but shorter than announced.
        server.enqueue(
            MockResponse.Builder().body(whole).setHeader("Content-Length", whole.length + 10)
                .onResponseEnd(SocketEffect.ShutdownConnection).build(),
        )
        assertError(LoadError.INTERRUPTED) { client.items(login, ItemType.LIVE) {} }

        // JSON that ends early: between values, inside a string and inside a literal.
        for (cut in listOf("""[{"stream_id":1},""", """[{"stream_id":1},{"name":"Ne""", """[{"stream_id":nu""", "{")) {
            reply(cut)
            assertError(LoadError.INTERRUPTED) { client.items(login, ItemType.LIVE) {} }
        }

        // A chunked body that stops without its last chunk.
        server.enqueue(
            MockResponse.Builder().body("5\r\n[{\"st\r\n").removeHeader("Content-Length")
                .addHeader("Transfer-Encoding", "chunked")
                .onResponseEnd(SocketEffect.ShutdownConnection).build(),
        )
        assertError(LoadError.INTERRUPTED) { client.items(login, ItemType.LIVE) {} }

        // A connection dropped in the middle.
        server.enqueue(
            MockResponse.Builder().body("[" + """{"stream_id":1},""".repeat(10_000) + "{}]")
                .onResponseBody(SocketEffect.CloseSocket()).build(),
        )
        assertError(LoadError.INTERRUPTED) { client.items(login, ItemType.LIVE) {} }
    }

    @Test fun read_timeout_in_the_body() {
        val impatient = XtreamClient(OkHttpClient(), readTimeout = 200.milliseconds)
        val body = Stalling("""[{"stream_id":1},""", "{}]")
        server.enqueue(MockResponse.Builder().body(body).build())

        assertError(LoadError.INTERRUPTED) { impatient.items(login, ItemType.LIVE) {} }
        body.release.countDown()
    }

    @Test fun html_instead_of_json() {
        for (body in listOf("<html><body>Blocked</body></html>", "", "  ", "Not found", "false", "\"no\"")) {
            reply(body)
            assertError(LoadError.NOT_A_PLAYLIST) { client.account(login) }
        }
        for (body in listOf("""{"user_info":null}""", """{"user_info":[]}""", "[]", "{}", """{"user_info" 1}""" + " ".repeat(20_000))) {
            reply(body)
            assertError(LoadError.NOT_A_PLAYLIST) { client.account(login) }
        }
        for (body in listOf("""{"user_info":{"auth":0}}""", "<html>")) {
            reply(body)
            assertError(LoadError.NOT_A_PLAYLIST) { client.items(login, ItemType.LIVE) {} }
        }
    }

    @Test fun empty_and_keyed_lists() {
        reply("{}")
        reply("[]")
        reply("\uFEFF \n" + """{"0":{"stream_id":1},"1":{"stream_id":2}}""")

        assertEquals(emptyList<XtreamItem>(), items())
        assertEquals(emptyList<XtreamItem>(), items())
        assertEquals(listOf("1", "2"), items().map { it.key })
    }

    @Test fun live_ext_prefers_ts() {
        assertEquals("ts", account("""{"auth":1,"allowed_output_formats":["m3u8","ts"]}""").liveExt)
        assertEquals("m3u8", account("""{"auth":1,"allowed_output_formats":["m3u8"]}""").liveExt)
        assertEquals("ts", account("""{"auth":1,"allowed_output_formats":[]}""").liveExt)
        assertEquals("ts", account("""{"auth":1}""").liveExt)
    }

    @Test fun movie_details() {
        reply(
            """{"info":{"plot":"","description":"A story","genre":"Drama","releasedate":"2019-05-01",
            "duration_secs":"5400","backdrop_path":["","http://example.test/b.jpg"]},"movie_data":{"stream_id":1}}""",
        )
        reply("""{"info":{"plot":"P","duration_secs":60,"backdrop_path":"b"},"movie_data":{}}""")
        reply("""{"info":[],"movie_data":{}}""")

        runBlocking {
            assertEquals(
                MovieInfo("A story", "Drama", "2019", 5400, "http://example.test/b.jpg"),
                client.movie(login, "1"),
            )
            assertEquals(MovieInfo("P", null, null, 60, "b"), client.movie(login, "2"))
            assertEquals(MovieInfo(null, null, null, null, null), client.movie(login, "3"))
        }
        val url = server.takeRequest().url
        assertEquals("get_vod_info", url.queryParameter("action"))
        assertEquals("1", url.queryParameter("vod_id"))
    }

    @Test fun episodes_as_map_or_list() {
        val first = """{"id":"11","episode_num":1,"title":"Pilot","container_extension":"mkv","season":1,"info":[]}"""
        val second = """{"id":12,"episode_num":"2","title":null}"""
        reply("""{"seasons":[],"info":{"plot":"P","genre":"G"},"episodes":{"1":[$first,$second]}}""")
        reply("""{"seasons":[],"info":{"plot":"P","genre":"G"},"episodes":[[$first,$second]]}""")
        reply("""{"info":[],"episodes":[]}""")
        val expected = SeriesInfo(
            "P",
            "G",
            listOf(XtreamEpisode("11", 1, 1, "Pilot", "mkv"), XtreamEpisode("12", 1, 2, "", null)),
        )

        runBlocking {
            assertEquals(expected, client.series(login, "5"))
            assertEquals(expected, client.series(login, "5"))
            assertEquals(SeriesInfo(null, null, emptyList()), client.series(login, "6"))
        }
        val url = server.takeRequest().url
        assertEquals("get_series_info", url.queryParameter("action"))
        assertEquals("5", url.queryParameter("series_id"))
    }

    @Test fun error_text_has_no_login() {
        // The drop comes first: on a reused connection OkHttp would silently try again.
        server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.ShutdownConnection).build())
        val dropped = loadError { client.account(login) }
        reply("", 512)
        val rejected = loadError { client.account(login) }

        for (error in listOf(rejected, dropped)) {
            assertEquals(error.error.name, error.message)
            assertNull(error.cause)
            assertEquals(0, error.suppressed.size)
        }
        for (text in listOf(rejected.toString(), dropped.toString(), login.toString())) {
            assertFalse(text.contains("demo"))
            assertFalse(text.contains("secret"))
            assertFalse(text.contains(server.hostName))
        }
    }

    @Test fun null_instead_of_a_list_is_an_empty_list() {
        for (body in listOf("null", " \n null \n", "\uFEFFnull")) {
            reply(body)
            assertEquals(emptyList<XtreamItem>(), items(ItemType.MOVIE))
            reply(body)
            assertEquals(emptyList<XtreamCategory>(), runBlocking { client.categories(login, ItemType.MOVIE) })
        }
    }

    @Test fun other_answers_without_a_list_are_not_a_playlist() {
        for (body in listOf("", "false", "0", "\"\"", "nul", "nullable", "null []", "nothing here", "{\"error\":1}")) {
            reply(body)
            assertError(LoadError.NOT_A_PLAYLIST) { items(ItemType.MOVIE) }
        }
        reply("null")
        assertError(LoadError.NOT_A_PLAYLIST) { client.account(login) }
    }

    @Test fun errors_from_on_item_pass_through() {
        for (thrown in listOf(IllegalStateException("boom"), java.io.IOException("disk"), CancellationException("stop"))) {
            reply("""[{"stream_id":1}]""")
            try {
                runBlocking { client.items(login, ItemType.LIVE) { throw thrown } }
                fail("Expected $thrown")
            } catch (e: Exception) {
                assertSame(thrown, e)
            }
        }
    }

    @Test fun items_arrive_before_the_body_ends() = runBlocking {
        val body = Stalling("""[{"stream_id":1},""", """{"stream_id":2}]""")
        server.enqueue(MockResponse.Builder().body(body).build())
        val keys = mutableListOf<String>()
        var restHeldBack = false

        client.items(login, ItemType.LIVE) {
            if (keys.isEmpty()) {
                restHeldBack = !body.restSent
                body.release.countDown()
            }
            keys += it.key
        }

        assertTrue(restHeldBack)
        assertEquals(listOf("1", "2"), keys)
    }

    @Test fun cancelling_in_the_body_stops_the_call() = runBlocking {
        val http = OkHttpClient()
        val body = Stalling("""[{"stream_id":1},""", """{"stream_id":2}]""")
        server.enqueue(MockResponse.Builder().body(body).build())
        val arrived = CompletableDeferred<Unit>()
        val keys = mutableListOf<String>()
        var outcome: Throwable? = null

        val job = launch(Dispatchers.Default) {
            try {
                XtreamClient(http).items(login, ItemType.LIVE) {
                    keys += it.key
                    arrived.complete(Unit)
                }
            } catch (e: Throwable) {
                outcome = e
                throw e
            }
        }
        withTimeout(5_000) { arrived.await() }
        // Well under the 60 s the read would otherwise wait.
        withTimeout(2_000) { job.cancelAndJoin() }

        assertTrue(outcome is CancellationException)
        assertEquals(listOf("1"), keys)
        assertEquals(0, http.dispatcher.runningCallsCount())
        body.release.countDown()
    }

    @Test fun cancelling_before_the_headers_stops_the_call() = runBlocking {
        server.enqueue(MockResponse.Builder().headersDelay(30, TimeUnit.SECONDS).body("[]").build())
        val call = async(Dispatchers.Default) { client.categories(login, ItemType.LIVE) }
        server.takeRequest(5, TimeUnit.SECONDS)

        withTimeout(2_000) { call.cancelAndJoin() }

        assertTrue(call.isCancelled)
    }

    @Test fun redirects_are_followed() {
        server.enqueue(
            MockResponse.Builder().code(302).addHeader("Location", server.url("/elsewhere")).build(),
        )
        reply("[]")

        runBlocking { client.categories(login, ItemType.LIVE) }

        assertEquals(2, server.requestCount)
    }

    @Test fun normalizes_server() {
        val expected = "http://example.test:8080"
        for (input in listOf(
            " example.test:8080/ ",
            "http://example.test:8080//",
            "example.test:8080/player_api.php?username=demo&password=secret",
            "HTTP://Example.Test:8080/get.php?username=demo&password=secret#x",
            "example.test:8080/?next=http://other.test",
        )) {
            assertEquals(expected, normalizeServer(input))
        }
        assertEquals("https://example.test/iptv", normalizeServer("https://example.test:443/iptv/get.php"))
        assertEquals("http://example.test/a/b", normalizeServer("example.test/a/b/"))
        for (input in listOf("", "  ", "http://", "ftp://example.test", "not an address")) {
            assertError(LoadError.UNREACHABLE) { normalizeServer(input) }
        }
    }

    /** Sends [first], then holds [rest] back until [release]. */
    private class Stalling(private val first: String, private val rest: String) : MockResponseBody {
        val release = CountDownLatch(1)

        @Volatile var restSent = false
            private set

        override val contentLength = (first.length + rest.length).toLong()

        override fun writeTo(sink: BufferedSink) {
            sink.writeUtf8(first).flush()
            release.await(3, TimeUnit.SECONDS)
            restSent = true
            sink.writeUtf8(rest).flush()
        }
    }

    private companion object {
        const val NOW = 1_790_000_000_000
    }
}
