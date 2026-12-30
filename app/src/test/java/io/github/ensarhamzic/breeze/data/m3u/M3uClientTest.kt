package io.github.ensarhamzic.breeze.data.m3u

import io.github.ensarhamzic.breeze.data.Downloads
import io.github.ensarhamzic.breeze.data.xtream.LoadError
import io.github.ensarhamzic.breeze.data.xtream.LoadException
import java.io.IOException
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class M3uClientTest {
    @get:Rule val folder = TemporaryFolder()

    private val server = MockWebServer()
    private val http = OkHttpClient()
    private val client = M3uClient(http)
    private lateinit var url: String

    @Before fun start() {
        server.start()
        url = server.url("/get.php?username=demo&password=secret").toString()
    }

    @After fun stop() = server.close()

    private fun reply(body: String, code: Int = 200) =
        server.enqueue(MockResponse.Builder().code(code).body(body).build())

    private suspend fun M3uClient.load(url: String, onEntry: suspend (M3uEntry) -> Unit) =
        read(url, Downloads(folder.root), "1", onEntry = onEntry)

    private fun entries(): List<M3uEntry> = runBlocking { buildList { client.load(url) { add(it) } } }

    private fun assertError(expected: LoadError, block: suspend () -> Unit) {
        try {
            runBlocking { block() }
        } catch (e: LoadException) {
            assertEquals(expected, e.error)
            assertNull(e.cause)
            assertEquals(expected.name, e.message)
            return
        }
        fail("Expected a LoadException")
    }

    @Test fun reads_every_entry() {
        reply("#EXTM3U\n#EXTINF:-1,One\nhttp://example.test/1.ts\n#EXTINF:-1,Two\nhttp://example.test/2.ts\n")

        val entries = entries()

        assertEquals(M3uEntry.Header(null), entries.first())
        assertEquals(listOf("One", "Two"), entries.filterIsInstance<M3uEntry.Media>().map { it.name })
    }

    @Test fun check_stops_at_the_first_media_entry() = runBlocking {
        val body = Stalling(FIRST, SECOND)
        server.enqueue(MockResponse.Builder().body(body).build())

        // Well under the time the rest is held back.
        withTimeout(2_000) { client.check(url) }

        assertFalse(body.restSent)
        assertEquals(0, http.dispatcher.runningCallsCount())
        body.release.countDown()
    }

    @Test fun check_needs_an_entry() {
        for (body in listOf("#EXTM3U\n", "#EXTM3U\n#EXTINF:-1,No address\n", "", "<html></html>")) {
            reply(body)
            assertError(LoadError.NOT_A_PLAYLIST) { client.check(url) }
        }
        reply("#EXTM3U\n")
        assertEquals(listOf(M3uEntry.Header(null)), entries())
        reply("<html></html>")
        assertError(LoadError.NOT_A_PLAYLIST) { client.load(url) {} }
    }

    @Test fun sends_the_login_from_the_address() {
        reply(FIRST)
        reply(FIRST)
        // "d\u00e9mo" and "p@ss word", as an address writes them.
        val address = "http://d%C3%A9mo:p%40ss%20word@${server.hostName}:${server.port}/list.m3u"

        runBlocking {
            client.check(address)
            client.load(address) {}
        }

        val expected = "Basic " + Base64.getEncoder().encodeToString("d\u00e9mo:p@ss word".toByteArray())
        repeat(2) { assertEquals(expected, server.takeRequest().headers["Authorization"]) }
    }

    @Test fun no_login_sends_no_authorization() {
        reply(FIRST)

        runBlocking { client.check(url) }

        assertNull(server.takeRequest().headers["Authorization"])
    }

    @Test fun the_login_does_not_follow_a_redirect_elsewhere() {
        val other = MockWebServer().apply { start() }
        other.use {
            other.enqueue(MockResponse.Builder().body(FIRST).build())
            server.enqueue(
                MockResponse.Builder().code(302).addHeader("Location", other.url("/list.m3u")).build(),
            )

            runBlocking { client.check("http://demo:secret@${server.hostName}:${server.port}/list.m3u") }

            assertTrue(server.takeRequest().headers["Authorization"] != null)
            assertNull(other.takeRequest().headers["Authorization"])
        }
    }

    @Test fun http_errors() {
        for ((code, error) in listOf(
            401 to LoadError.BAD_LOGIN, 403 to LoadError.BAD_LOGIN, 512 to LoadError.BAD_LOGIN,
            404 to LoadError.UNREACHABLE, 500 to LoadError.UNREACHABLE,
        )) {
            reply("#EXTM3U\n", code)
            assertError(error) { client.check(url) }
        }
    }

    @Test fun unreachable() {
        server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.ShutdownConnection).build())
        assertError(LoadError.UNREACHABLE) { client.check(url) }
        assertError(LoadError.UNREACHABLE) { client.check("not an address") }
        assertError(LoadError.UNREACHABLE) { client.check("http://nothing.invalid/list.m3u") }
    }

    @Test fun cut_response() {
        server.enqueue(
            MockResponse.Builder().body(FIRST).setHeader("Content-Length", FIRST.length + 10)
                .onResponseEnd(SocketEffect.ShutdownConnection).build(),
        )

        assertError(LoadError.INTERRUPTED) { client.load(url) {} }
    }

    @Test fun read_timeout_in_the_body() {
        val body = Stalling(FIRST, SECOND)
        server.enqueue(MockResponse.Builder().body(body).build())

        assertError(LoadError.INTERRUPTED) { M3uClient(http, 200.milliseconds).load(url) {} }
        body.release.countDown()
    }

    @Test fun errors_from_on_entry_pass_through() {
        for (thrown in listOf(IllegalStateException("boom"), IOException("disk"), CancellationException("stop"))) {
            reply(FIRST)
            try {
                runBlocking { client.load(url) { throw thrown } }
                fail("Expected $thrown")
            } catch (e: Exception) {
                assertSame(thrown, e)
            }
        }
    }

    @Test fun cancelling_stops_the_transfer() = runBlocking {
        val body = Stalling(FIRST, SECOND)
        server.enqueue(MockResponse.Builder().body(body).build())
        var outcome: Throwable? = null

        val job = launch(Dispatchers.Default) {
            try {
                client.load(url) {}
            } catch (e: Throwable) {
                outcome = e
                throw e
            }
        }
        withTimeout(5_000) { while (folder.root.list()!!.isEmpty()) delay(10) }
        withTimeout(2_000) { job.cancelAndJoin() }

        assertTrue(outcome is CancellationException)
        assertEquals(0, http.dispatcher.runningCallsCount())
        assertEquals(0, folder.root.list()!!.size)
        body.release.countDown()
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
        const val FIRST = "#EXTM3U\n#EXTINF:-1,One\nhttp://example.test/1.ts\n"
        const val SECOND = "#EXTINF:-1,Two\nhttp://example.test/2.ts\n"
    }
}
