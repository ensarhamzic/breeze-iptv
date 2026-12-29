package io.github.ensarhamzic.breeze.data.xtream

import io.github.ensarhamzic.breeze.data.db.ItemType
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockResponseBody
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okio.BufferedSink
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private const val KB = 1024
private const val MB = 1024 * KB

private const val ACCOUNT = """{"user_info":{"auth":1,"status":"Active"}}"""

/** What happens to answers that no honest server sends. */
class XtreamLimitsTest {
    private val server = MockWebServer()
    private val http = OkHttpClient()
    private val client = XtreamClient(http, readTimeout = 2.seconds)
    private val login by lazy { XtreamLogin(server.url("/").toString(), "demo", "secret") }

    @Before fun start() = server.start()

    @After fun stop() = server.close()

    /** Sends [start], then repeats [piece] until the client hangs up, but at most [limit] bytes. */
    private class Endless(private val start: String, private val piece: String, private val limit: Long) :
        MockResponseBody {
        override val contentLength = -1L
        val sent = AtomicLong()
        val ended = CountDownLatch(1)

        override fun writeTo(sink: BufferedSink) {
            try {
                sink.writeUtf8(start)
                val chunk = piece.repeat(8 * KB / piece.length)
                while (sent.get() < limit) {
                    sink.writeUtf8(chunk).flush()
                    sent.addAndGet(chunk.length.toLong())
                }
            } catch (e: IOException) {
                // Hung up.
            } finally {
                ended.countDown()
            }
        }
    }

    private fun assertGivesUp(start: String, piece: String, load: suspend () -> Unit) {
        val body = Endless(start, piece, limit = 48L * MB)
        server.enqueue(MockResponse.Builder().body(body).build())

        val error = assertThrows(LoadException::class.java) { runBlocking { load() } }

        assertEquals("$start$piece", LoadError.NOT_A_PLAYLIST, error.error)
        assertEquals(0, http.dispatcher.runningCallsCount())
        assertTrue("the server noticed", body.ended.await(5, TimeUnit.SECONDS))
        // What is on its way when the client stops counts as sent too.
        assertTrue("$start$piece sent ${body.sent}", body.sent.get() < 16L * MB)
    }

    private fun reply(body: String) = server.enqueue(MockResponse.Builder().body(body).build())

    private fun items(): List<XtreamItem> =
        runBlocking { buildList { client.items(login, ItemType.LIVE) { add(it) } } }

    private fun assertAccountGivesUp(start: String, piece: String) =
        assertGivesUp(start, piece) { client.account(login) }

    /** The entry before the endless one still arrives. */
    private fun assertItemsGiveUp(start: String, piece: String) {
        val arrived = ArrayList<String>()
        assertGivesUp("""[{"stream_id":1,"name":"One"},{"stream_id":2,$start""", piece) {
            client.items(login, ItemType.LIVE) { arrived += it.name }
        }
        assertEquals(listOf("One"), arrived)
    }

    @Test fun account_gives_up_on_endless_blank_space() {
        assertAccountGivesUp("", " \n")
        assertAccountGivesUp("{", " \n")
        assertAccountGivesUp(ACCOUNT, " \n")
    }

    @Test fun account_gives_up_on_an_endless_string() {
        assertAccountGivesUp("""{"user_info":{"status":"""", "x")
        assertAccountGivesUp("""{"server_info":"""", "x")
    }

    @Test fun account_gives_up_on_endless_fields() = assertAccountGivesUp("""{"user_info":{""", """"a":1,""")

    @Test fun items_give_up_on_an_endless_known_field() = assertItemsGiveUp(""""name":"""", "x")

    /** Text with escapes leaves the buffer while it is read, and gathers elsewhere. */
    @Test fun items_give_up_on_an_endless_string_with_escapes() {
        assertItemsGiveUp(""""name":"""", """x\n""")
        assertItemsGiveUp(""""name":"""", """\"""")
    }

    @Test fun items_give_up_on_an_endless_skipped_field() {
        assertItemsGiveUp(""""unknown":"""", "x")
        assertItemsGiveUp(""""unknown":{"deeper":["""", "x")
    }

    @Test fun items_give_up_on_other_endless_tokens() {
        assertItemsGiveUp(""""stream_icon":""", "1")
        assertItemsGiveUp("\"", "x")
        assertItemsGiveUp("", " ")
    }

    @Test fun categories_give_up_on_an_endless_name() =
        assertGivesUp("""[{"category_id":1,"category_name":"""", "x") { client.categories(login, ItemType.LIVE) }

    @Test fun an_embedded_image_is_dropped_and_the_item_stays() {
        val image = "image/png;base64," + """iVBORw0KGgo\/+=""".repeat(500 * KB / 15)
        val address = "http://example.test:8080/a.png"
        reply(
            """[{"stream_id":1,"name":"One","stream_icon":"data:$image"},
            {"stream_id":2,"name":"Two","stream_icon":"$address"},
            {"series_id":3,"stream_id":3,"name":"Three","cover":" DATA:$image"},
            {"stream_id":4,"name":"Four","stream_icon":"Data:$image","cover":"$address"}]""",
        )

        val items = items()

        assertEquals(listOf("One", "Two", "Three", "Four"), items.map { it.name })
        assertEquals(listOf(null, address, null, address), items.map { it.logo })
    }

    @Test fun an_embedded_backdrop_is_dropped() {
        val address = "http://example.test:8080/b.png"
        fun backdrop(json: String): String? {
            reply("""{"info":{"plot":"Plot","backdrop_path":$json}}""")
            return runBlocking { client.movie(login, "1") }.also { assertEquals("Plot", it.plot) }.backdrop
        }

        assertEquals(null, backdrop(""""data:image/png;base64,AA""""))
        assertEquals(null, backdrop("""["data:image/png;base64,AA"]"""))
        assertEquals(address, backdrop("""["data:image/png;base64,AA","$address"]"""))
    }

    @Test fun only_single_values_are_limited() {
        // Quotes and backslashes at the end of a text are where counting could lose its place.
        val names = listOf("""a\"""", """b\\""", """c\\\"""", "", """\u0022""", "[{,:")
        val shown = listOf("a\"", "b\\", "c\\\"", "", "\"", "[{,:")
        val entry = names.joinToString(",") { """{"stream_id":1,"name":"$it","extra":[1,{"a":[]}, null ]}""" }
        val times = 3 * MB / entry.length
        reply(List(times) { entry }.joinToString(",", "[", "]"))

        val items = items()

        assertEquals(times * names.size, items.size)
        assertEquals(shown, items.takeLast(names.size).map { it.name })
    }
}
