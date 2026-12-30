package io.github.ensarhamzic.breeze.playback

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class StreamCallsTest {
    private val server = MockWebServer()
    private val other = MockWebServer()
    private val http = OkHttpClient()

    @Before fun open() {
        server.start()
        other.start()
    }

    @After fun close() {
        server.close()
        other.close()
    }

    private fun address(path: String, login: String = "") = server.url(path).toString().replace("://", "://$login")

    private fun StreamCalls.get(url: String) = newCall(Request.Builder().url(url).build()).execute()

    private fun body(text: String) = MockResponse.Builder().body(text).build()

    private fun redirect(to: String) = MockResponse.Builder().code(302).addHeader("Location", to).build()

    @Test fun the_login_before_the_host_is_sent_decoded() {
        server.enqueue(body("x"))
        val url = address("/1.ts", "d%C3%A9mo:se%40cret@")
        StreamCalls(http, url).get(url).close()
        val sent = server.takeRequest().headers["Authorization"]
        assertEquals(Credentials.basic("d\u00e9mo", "se@cret", Charsets.UTF_8), sent)
    }

    private fun StreamCalls.get(from: Long?) = newCall(
        Request.Builder().url(address("/m.mkv")).apply { if (from != null) header("Range", "bytes=$from-") }.build(),
    ).execute()

    @Test fun the_first_request_for_a_movie_shows_whether_it_can_begin_anywhere() {
        server.enqueue(MockResponse.Builder().code(206).body("x").build())
        server.enqueue(MockResponse.Builder().code(206).body("x").build())
        val calls = StreamCalls(http, address("/m.mkv"), inParts = true)
        calls.get(null).close()
        assertEquals("bytes=0-", server.takeRequest().headers["Range"])
        calls.get(500).close()
        assertEquals("bytes=500-", server.takeRequest().headers["Range"])
        assertFalse(calls.ignoresRange)
    }

    @Test fun a_server_that_starts_over_is_not_read() {
        repeat(2) { server.enqueue(body("x")) }
        val calls = StreamCalls(http, address("/m.mkv"), inParts = true)
        calls.get(null).use { assertEquals("From the start is fine", "x", it.body.string()) }
        assertTrue(calls.ignoresRange)
        try {
            calls.get(500).close()
            fail()
        } catch (e: RangeIgnoredException) {
            assertEquals(0, calls.active)
        }
    }

    private fun part(code: Int, range: String) = MockResponse.Builder().code(code).addHeader("Content-Range", range).body("x").build()

    @Test fun it_is_noticed_when_a_part_behind_the_end_is_asked_for() {
        fun asked(vararg answers: MockResponse, from: Long, hidesLength: Boolean = false): Boolean {
            val calls = StreamCalls(http, address("/m.mkv"), inParts = true, hidesLength)
            answers.forEach(server::enqueue)
            calls.get(null).close()
            assertFalse(calls.askedPastEnd)
            calls.get(from).close()
            return calls.askedPastEnd
        }
        val whole = part(206, "bytes 0-99/100")
        assertFalse(asked(whole, part(206, "bytes 99-99/100"), from = 99))
        assertTrue(asked(whole, part(416, "bytes */100"), from = 100))
        assertTrue("The length is not known", asked(part(206, "bytes 0-99/*"), part(416, "bytes */*"), from = 5))
        assertTrue("The answer makes no sense", asked(whole, part(206, "bytes 500-99/100"), from = 500))
    }

    @Test fun the_length_can_be_kept_back() {
        server.enqueue(body("abc"))
        StreamCalls(http, address("/m.mkv"), inParts = true, hidesLength = true).get(null).use {
            assertEquals(-1, it.body.contentLength())
            assertEquals("abc", it.body.string())
        }
    }

    @Test fun live_streams_are_not_asked_for_in_parts() {
        server.enqueue(body("x"))
        val calls = StreamCalls(http, address("/1.ts"))
        calls.get(null).close()
        assertNull(server.takeRequest().headers["Range"])
        assertFalse(calls.ignoresRange)
    }

    @Test fun nothing_is_sent_without_a_login() {
        server.enqueue(body("x"))
        val url = address("/1.ts")
        StreamCalls(http, url).get(url).close()
        assertNull(server.takeRequest().headers["Authorization"])
    }

    @Test fun the_login_never_follows_a_redirect_to_another_server() {
        server.enqueue(redirect(other.url("/2.ts").toString()))
        other.enqueue(body("x"))
        val url = address("/1.ts", "demo:secret@")
        StreamCalls(http, url).get(url).use { assertEquals("x", it.body.string()) }
        assertTrue(server.takeRequest().headers["Authorization"] != null)
        assertNull(other.takeRequest().headers["Authorization"])
    }

    private val certificate = HeldCertificate.Builder().addSubjectAlternativeName("localhost").addSubjectAlternativeName("127.0.0.1").build()
    private val certificates = HandshakeCertificates.Builder().heldCertificate(certificate)
        .addTrustedCertificate(certificate.certificate).build()

    /** As in the app, but trusting the certificate of these tests. */
    private val secure = OkHttpClient.Builder()
        .sslSocketFactory(certificates.sslSocketFactory(), certificates.trustManager).build().forStreams()

    private fun followed(from: MockWebServer, to: MockWebServer, toHost: String): String? {
        from.enqueue(redirect(to.url("/2.ts").newBuilder().host(toHost).build().toString()))
        to.enqueue(body("x"))
        val url = from.url("/1.ts").newBuilder().host("localhost").username("demo").password("secret").build().toString()
        StreamCalls(secure, url).get(url).use { assertEquals("x", it.body.string()) }
        assertEquals(Credentials.basic("demo", "secret"), from.takeRequest().headers["Authorization"])
        return to.takeRequest().headers["Authorization"]
    }

    private fun secureServer() = MockWebServer().apply {
        useHttps(certificates.sslSocketFactory())
        start()
    }

    @Test fun the_login_survives_a_change_between_http_and_https() {
        secureServer().use { tls ->
            assertEquals(Credentials.basic("demo", "secret"), followed(server, tls, "localhost"))
            assertEquals(Credentials.basic("demo", "secret"), followed(tls, server, "localhost"))
        }
    }

    @Test fun the_login_does_not_go_to_another_host_with_the_change() {
        secureServer().use { tls ->
            assertNull(followed(server, tls, "127.0.0.1"))
            assertNull(followed(tls, server, "127.0.0.1"))
        }
    }

    @Test fun parts_of_a_playlist_get_the_login_only_from_the_same_server() {
        server.enqueue(body("x"))
        other.enqueue(body("x"))
        val calls = StreamCalls(http, address("/live.m3u8", "demo:secret@"))
        calls.get(address("/part1.ts")).close()
        calls.get(other.url("/part2.ts").toString()).close()
        assertEquals(Credentials.basic("demo", "secret"), server.takeRequest().headers["Authorization"])
        assertNull(other.takeRequest().headers["Authorization"])
    }

    @Test fun recognizes_a_playlist_and_leaves_the_content_whole() {
        for ((text, expected) in listOf(
            "#EXTM3U\n#EXT-X-VERSION:3\n" to true,
            "\uFEFF\n #EXTM3U\n" to true,
            "G@not a playlist" to false,
            "" to false,
        )) {
            server.enqueue(body(text))
            val url = address("/1")
            val calls = StreamCalls(http, url)
            assertEquals(text, calls.get(url).use { it.body.source().readUtf8() })
            assertEquals(text, expected, calls.sawPlaylist)
        }
    }

    @Test fun closing_ends_a_read_that_would_wait() {
        // Sends a little and then nothing, without closing.
        server.enqueue(MockResponse.Builder().body(Buffer().write(ByteArray(100_000))).throttleBody(1_000, 1, TimeUnit.HOURS).build())
        val url = address("/1.ts")
        val calls = StreamCalls(http, url)
        val response = calls.get(url)
        val reader = thread {
            try {
                response.body.source().readByteArray()
            } catch (_: IOException) {
            }
        }
        Thread.sleep(200)
        assertEquals(1, calls.active)
        assertTrue(reader.isAlive)
        calls.close()
        reader.join(2_000)
        assertFalse(reader.isAlive)
        response.close()
        assertEquals(0, calls.active)
    }

    @Test fun nothing_can_be_opened_after_closing() {
        val url = address("/1.ts")
        val calls = StreamCalls(http, url)
        calls.close()
        try {
            calls.get(url)
            fail()
        } catch (_: IOException) {
        }
        assertEquals(0, server.requestCount)
    }

    @Test fun finished_calls_are_not_kept() {
        val url = address("/1.ts")
        val calls = StreamCalls(http, url)
        repeat(5) {
            server.enqueue(body("x"))
            calls.get(url).use { it.body.string() }
        }
        assertEquals(0, calls.active)
    }
}
