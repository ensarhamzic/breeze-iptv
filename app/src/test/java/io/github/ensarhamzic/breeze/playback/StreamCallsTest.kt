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
